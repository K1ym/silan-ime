#![cfg(windows)]

//! Native Windows 11 Mica/Acrylic floating panels for:
//! 1. Ask Silan Multi-Turn Chat & Selected-Text Rewrite (`Ctrl+Shift+Space` / `Ctrl+Shift+R`)
//! 2. Settings & Silan v0.3 Pairing Dialog (DPAPI-protected tokens + dual-tier OpenAI config)

use crate::ServerState;
use silan_ime_core::ai::{run_assist, AssistTask, ChatRole, RewriteAction};
use silan_ime_core::palette::SkinId;
use silan_ime_core::silan_auth::{check_health, disconnect, exchange_pairing_token};
use std::cell::RefCell;
use std::sync::Arc;
use windows::core::{PCWSTR, w};
use windows::Win32::Foundation::{BOOL, HWND, LPARAM, LRESULT, WPARAM};
use windows::Win32::Graphics::Dwm::{
    DwmSetWindowAttribute, DWMWCP_ROUND, DWMWA_SYSTEMBACKDROP_TYPE, DWMWA_USE_IMMERSIVE_DARK_MODE,
    DWMWA_WINDOW_CORNER_PREFERENCE,
};
use windows::Win32::Graphics::Gdi::{GetStockObject, DEFAULT_GUI_FONT, HFONT};
use windows::Win32::System::LibraryLoader::GetModuleHandleW;
use windows::Win32::UI::WindowsAndMessaging::{
    CreateWindowExW, DefWindowProcW, GetForegroundWindow, GetWindowTextLengthW, GetWindowTextW,
    MessageBoxW, PostMessageW, RegisterClassW, SendMessageW, SetForegroundWindow, SetWindowTextW,
    ShowWindow, HMENU, MB_ICONINFORMATION, MB_OK, SW_HIDE, SW_SHOW, WM_APP, WM_CLOSE, WM_COMMAND,
    WM_SETFONT, WNDCLASSW, WS_BORDER, WS_CAPTION, WS_CHILD, WS_EX_TOPMOST, WS_OVERLAPPED,
    WS_SYSMENU, WS_TABSTOP, WS_VISIBLE, WS_VSCROLL,
};

const DWMSBT_MAINWINDOW: u32 = 2; // Windows 11 Mica

const ES_MULTILINE: u32 = 0x0004;
const ES_AUTOVSCROLL: u32 = 0x0040;
const ES_AUTOHSCROLL: u32 = 0x0080;
const ES_READONLY: u32 = 0x0800;
const ES_PASSWORD: u32 = 0x0020;
const BS_PUSHBUTTON: u32 = 0x0000;
const BS_AUTOCHECKBOX: u32 = 0x0003;
const BM_GETCHECK: u32 = 0x00F0;
const BM_SETCHECK: u32 = 0x00F1;

const IDC_ASK_HISTORY: usize = 2001;
const IDC_ASK_INPUT: usize = 2002;
const IDC_ASK_SEND: usize = 2003;
const IDC_ASK_INSERT: usize = 2004;
const IDC_ASK_COPY: usize = 2005;
const IDC_ASK_NEW: usize = 2006;
const IDC_REWRITE_POLISH: usize = 2010;
const IDC_REWRITE_EN: usize = 2011;
const IDC_REWRITE_ZH: usize = 2012;
const IDC_REWRITE_SHORT: usize = 2013;
const IDC_REWRITE_FORMAL: usize = 2014;

const IDC_SET_SILAN_URL: usize = 3001;
const IDC_SET_PAIR_TOKEN: usize = 3002;
const IDC_SET_PAIR_BTN: usize = 3003;
const IDC_SET_HEALTH_BTN: usize = 3004;
const IDC_SET_DISCONNECT_BTN: usize = 3005;
const IDC_SET_OAI_URL: usize = 3010;
const IDC_SET_OAI_KEY: usize = 3011;
const IDC_SET_OAI_MODEL: usize = 3012;
const IDC_SET_OAI_FAST_MODEL: usize = 3013;
const IDC_SET_SYNC_CHK: usize = 3020;
const IDC_SET_POLISH_CHK: usize = 3021;
const IDC_SET_GLASS_CHK: usize = 3022;
const IDC_SET_SAVE_BTN: usize = 3030;
const IDC_SET_STATUS: usize = 3031;

const WM_PANEL_RENDER: u32 = WM_APP + 50;

struct AskPanelState {
    hwnd: HWND,
    history_edit: HWND,
    input_edit: HWND,
    prev_foreground: HWND,
    selected_text: Option<String>,
    state: Arc<ServerState>,
}

struct SettingsPanelState {
    hwnd: HWND,
    silan_url: HWND,
    pair_token: HWND,
    oai_url: HWND,
    oai_key: HWND,
    oai_model: HWND,
    oai_fast: HWND,
    sync_chk: HWND,
    polish_chk: HWND,
    glass_chk: HWND,
    status_lbl: HWND,
    state: Arc<ServerState>,
}

thread_local! {
    static ASK_PANEL: RefCell<Option<AskPanelState>> = const { RefCell::new(None) };
    static SETTINGS_PANEL: RefCell<Option<SettingsPanelState>> = const { RefCell::new(None) };
}

fn to_wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

fn get_control_text(hwnd: HWND) -> String {
    unsafe {
        let len = GetWindowTextLengthW(hwnd);
        if len <= 0 {
            return String::new();
        }
        let mut buf = vec![0u16; (len + 1) as usize];
        let n = GetWindowTextW(hwnd, &mut buf) as usize;
        String::from_utf16_lossy(&buf[..n])
    }
}

fn set_control_text(hwnd: HWND, text: &str) {
    let w = to_wide(text);
    unsafe {
        let _ = SetWindowTextW(hwnd, PCWSTR(w.as_ptr()));
    }
}

fn set_font(hwnd: HWND) {
    unsafe {
        let font = HFONT(GetStockObject(DEFAULT_GUI_FONT).0);
        SendMessageW(hwnd, WM_SETFONT, WPARAM(font.0 as usize), LPARAM(1));
    }
}

fn apply_win11_mica(hwnd: HWND) {
    let dark = crate::candidate_wnd::is_system_dark_mode();
    unsafe {
        let dark_val = BOOL::from(dark);
        let _ = DwmSetWindowAttribute(
            hwnd,
            DWMWA_USE_IMMERSIVE_DARK_MODE,
            &dark_val as *const _ as *const _,
            std::mem::size_of::<BOOL>() as u32,
        );
        let corner = DWMWCP_ROUND;
        let _ = DwmSetWindowAttribute(
            hwnd,
            DWMWA_WINDOW_CORNER_PREFERENCE,
            &corner as *const _ as *const _,
            std::mem::size_of_val(&corner) as u32,
        );
        let backdrop = DWMSBT_MAINWINDOW;
        let _ = DwmSetWindowAttribute(
            hwnd,
            DWMWA_SYSTEMBACKDROP_TYPE,
            &backdrop as *const _ as *const _,
            std::mem::size_of::<u32>() as u32,
        );
    }
}

fn create_ctrl(
    parent: HWND,
    class: PCWSTR,
    text: &str,
    style: u32,
    x: i32,
    y: i32,
    w: i32,
    h: i32,
    id: usize,
) -> HWND {
    let tw = to_wide(text);
    let hinst = unsafe { GetModuleHandleW(None).unwrap_or_default() };
    let hwnd = unsafe {
        CreateWindowExW(
            Default::default(),
            class,
            PCWSTR(tw.as_ptr()),
            windows::Win32::UI::WindowsAndMessaging::WINDOW_STYLE(style),
            x,
            y,
            w,
            h,
            parent,
            HMENU(id as *mut _),
            hinst,
            None,
        )
        .unwrap_or_default()
    };
    set_font(hwnd);
    hwnd
}

pub fn open_ask_panel(state: Arc<ServerState>, initial_selection: Option<String>) {
    let prev_fg = unsafe { GetForegroundWindow() };
    let created = ASK_PANEL.with(|cell| cell.borrow().is_some());
    if !created {
        let hinst = unsafe { GetModuleHandleW(None).unwrap_or_default() };
        let cls = w!("SilanAskPanelWnd");
        let wc = WNDCLASSW {
            lpfnWndProc: Some(ask_wnd_proc),
            hInstance: hinst.into(),
            lpszClassName: cls,
            ..Default::default()
        };
        unsafe {
            RegisterClassW(&wc);
        }
        let hwnd = unsafe {
            CreateWindowExW(
                WS_EX_TOPMOST,
                cls,
                w!("Silan · 多轮对话与改写"),
                WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU,
                220,
                160,
                560,
                460,
                HWND::default(),
                None,
                hinst,
                None,
            )
            .unwrap_or_default()
        };
        apply_win11_mica(hwnd);

        let base_btn = WS_CHILD.0 | WS_VISIBLE.0 | WS_TABSTOP.0 | BS_PUSHBUTTON;
        let _ = create_ctrl(hwnd, w!("BUTTON"), "润色", base_btn, 14, 10, 74, 28, IDC_REWRITE_POLISH);
        let _ = create_ctrl(hwnd, w!("BUTTON"), "译成英文", base_btn, 94, 10, 84, 28, IDC_REWRITE_EN);
        let _ = create_ctrl(hwnd, w!("BUTTON"), "译成中文", base_btn, 184, 10, 84, 28, IDC_REWRITE_ZH);
        let _ = create_ctrl(hwnd, w!("BUTTON"), "精简", base_btn, 274, 10, 68, 28, IDC_REWRITE_SHORT);
        let _ = create_ctrl(hwnd, w!("BUTTON"), "更正式", base_btn, 348, 10, 76, 28, IDC_REWRITE_FORMAL);
        let _ = create_ctrl(hwnd, w!("BUTTON"), "新对话", base_btn, 452, 10, 80, 28, IDC_ASK_NEW);

        let history_edit = create_ctrl(
            hwnd,
            w!("EDIT"),
            "",
            WS_CHILD.0 | WS_VISIBLE.0 | WS_BORDER.0 | WS_VSCROLL.0 | ES_MULTILINE | ES_AUTOVSCROLL | ES_READONLY,
            14,
            46,
            518,
            262,
            IDC_ASK_HISTORY,
        );
        let input_edit = create_ctrl(
            hwnd,
            w!("EDIT"),
            "",
            WS_CHILD.0 | WS_VISIBLE.0 | WS_BORDER.0 | WS_TABSTOP.0 | ES_AUTOHSCROLL,
            14,
            318,
            430,
            30,
            IDC_ASK_INPUT,
        );
        let _ = create_ctrl(hwnd, w!("BUTTON"), "发送", base_btn, 452, 318, 80, 30, IDC_ASK_SEND);
        let _ = create_ctrl(hwnd, w!("BUTTON"), "放进输入框", base_btn, 14, 360, 120, 32, IDC_ASK_INSERT);
        let _ = create_ctrl(hwnd, w!("BUTTON"), "复制最新回复", base_btn, 144, 360, 120, 32, IDC_ASK_COPY);

        ASK_PANEL.with(|cell| {
            *cell.borrow_mut() = Some(AskPanelState {
                hwnd,
                history_edit,
                input_edit,
                prev_foreground: prev_fg,
                selected_text: initial_selection.clone(),
                state: state.clone(),
            });
        });
    }

    ASK_PANEL.with(|cell| {
        if let Some(p) = cell.borrow_mut().as_mut() {
            if prev_fg != p.hwnd {
                p.prev_foreground = prev_fg;
            }
            p.selected_text = initial_selection;
            render_ask_transcript(p);
            unsafe {
                let _ = ShowWindow(p.hwnd, SW_SHOW);
                let _ = SetForegroundWindow(p.hwnd);
            }
        }
    });
}

fn render_ask_transcript(p: &AskPanelState) {
    let mut out = String::new();
    if let Some(ref sel) = p.selected_text {
        let preview: String = sel.chars().take(120).collect();
        out.push_str(&format!("[已选中原文] {preview}\r\n\r\n"));
    }
    let session = p.state.ask_session.lock().unwrap();
    if session.messages.is_empty() && out.is_empty() {
        out.push_str("输入任意问题直接与 Silan 对话，或选中文本按 Ctrl+Shift+R 改写。\r\n");
    } else {
        for m in &session.messages {
            let prefix = match m.role {
                ChatRole::User => "你：",
                ChatRole::Assistant => "Silan：",
            };
            out.push_str(prefix);
            out.push_str(&m.text.replace('\n', "\r\n"));
            out.push_str("\r\n");
            if !m.citations.is_empty() {
                out.push_str("  [记忆依据] ");
                let joined: Vec<&str> = m.citations.iter().map(|c| c.excerpt.as_str()).collect();
                out.push_str(&joined.join(" · "));
                out.push_str("\r\n");
            }
            out.push_str("\r\n");
        }
    }
    set_control_text(p.history_edit, &out);
}

fn trigger_ask_or_rewrite(
    hwnd: HWND,
    state: Arc<ServerState>,
    task: AssistTask,
    prefer_fast: bool,
    prompt: String,
    selected_text: Option<String>,
) {
    let (cfg, secrets, signer) = state.snapshot_ai_context();
    let history = {
        let mut sess = state.ask_session.lock().unwrap();
        let prev = sess.messages.clone();
        sess.push_user(prompt.clone());
        prev
    };
    let flat_input = if task == AssistTask::AskSilan && !history.is_empty() {
        let sess = silan_ime_core::ai::AskSilanSession {
            messages: history.clone(),
        };
        sess.build_flat_input(&prompt)
    } else {
        prompt.clone()
    };

    unsafe {
        let _ = PostMessageW(hwnd, WM_PANEL_RENDER, WPARAM(0), LPARAM(0));
    }
    let hwnd_raw = hwnd.0 as isize;
    std::thread::spawn(move || {
        let sys = match task {
            AssistTask::Rewrite => "你是 Silan 输入法内置文本改写助手，只输出改写后的最终文本，不要解释。",
            _ => "你是 Silan，一个克制、精准、熟悉用户上下文的个人智能助手。回复简洁可直接粘贴使用。",
        };
        let res = run_assist(
            &cfg,
            &secrets,
            signer.as_ref(),
            task,
            prefer_fast,
            sys,
            &flat_input,
            selected_text.as_deref(),
            None,
            &history,
            |_| {},
        );
        {
            let mut sess = state.ask_session.lock().unwrap();
            match res {
                Ok(ok) => sess.push_assistant(ok.full_text, ok.citations),
                Err(err) => sess.push_assistant(format!("[错误] {err}"), vec![]),
            }
        }
        unsafe {
            let _ = PostMessageW(HWND(hwnd_raw as *mut _), WM_PANEL_RENDER, WPARAM(0), LPARAM(0));
        }
    });
}

unsafe extern "system" fn ask_wnd_proc(
    hwnd: HWND,
    msg: u32,
    wparam: WPARAM,
    lparam: LPARAM,
) -> LRESULT {
    match msg {
        WM_PANEL_RENDER => {
            ASK_PANEL.with(|cell| {
                if let Some(p) = cell.borrow().as_ref() {
                    render_ask_transcript(p);
                }
            });
            LRESULT(0)
        }
        WM_COMMAND => {
            let id = (wparam.0 & 0xFFFF) as usize;
            ASK_PANEL.with(|cell| {
                let binding = cell.borrow();
                let Some(p) = binding.as_ref() else {
                    return;
                };
                match id {
                    IDC_ASK_SEND => {
                        let q = get_control_text(p.input_edit).trim().to_string();
                        if !q.is_empty() {
                            set_control_text(p.input_edit, "");
                            trigger_ask_or_rewrite(
                                p.hwnd,
                                p.state.clone(),
                                AssistTask::AskSilan,
                                false,
                                q,
                                p.selected_text.clone(),
                            );
                        }
                    }
                    IDC_REWRITE_POLISH
                    | IDC_REWRITE_EN
                    | IDC_REWRITE_ZH
                    | IDC_REWRITE_SHORT
                    | IDC_REWRITE_FORMAL => {
                        let action = match id {
                            IDC_REWRITE_POLISH => RewriteAction::Polish,
                            IDC_REWRITE_EN => RewriteAction::TranslateEn,
                            IDC_REWRITE_ZH => RewriteAction::TranslateZh,
                            IDC_REWRITE_SHORT => RewriteAction::Shorten,
                            _ => RewriteAction::Formal,
                        };
                        let target = p
                            .selected_text
                            .clone()
                            .filter(|s| !s.trim().is_empty())
                            .or_else(|| {
                                let t = get_control_text(p.input_edit);
                                if t.trim().is_empty() { None } else { Some(t) }
                            });
                        if let Some(sel) = target {
                            trigger_ask_or_rewrite(
                                p.hwnd,
                                p.state.clone(),
                                AssistTask::Rewrite,
                                action.prefers_fast_model(),
                                action.instruction().to_string(),
                                Some(sel),
                            );
                        }
                    }
                    IDC_ASK_NEW => {
                        p.state.ask_session.lock().unwrap().clear();
                        render_ask_transcript(p);
                    }
                    IDC_ASK_COPY => {
                        let last = p
                            .state
                            .ask_session
                            .lock()
                            .unwrap()
                            .messages
                            .iter()
                            .rev()
                            .find(|m| m.role == ChatRole::Assistant)
                            .map(|m| m.text.clone());
                        if let Some(txt) = last {
                            let _ = crate::clipboard::set_clipboard_text(&txt);
                        }
                    }
                    IDC_ASK_INSERT => {
                        let last = p
                            .state
                            .ask_session
                            .lock()
                            .unwrap()
                            .messages
                            .iter()
                            .rev()
                            .find(|m| m.role == ChatRole::Assistant)
                            .map(|m| m.text.clone());
                        if let Some(txt) = last {
                            let target_fg = p.prev_foreground;
                            let _ = ShowWindow(p.hwnd, SW_HIDE);
                            let _ = SetForegroundWindow(target_fg);
                            std::thread::spawn(move || {
                                std::thread::sleep(std::time::Duration::from_millis(90));
                                crate::clipboard::send_unicode_text(&txt);
                            });
                        }
                    }
                    _ => {}
                }
            });
            LRESULT(0)
        }
        WM_CLOSE => {
            let _ = ShowWindow(hwnd, SW_HIDE);
            LRESULT(0)
        }
        _ => DefWindowProcW(hwnd, msg, wparam, lparam),
    }
}

pub fn open_settings_panel(state: Arc<ServerState>) {
    let created = SETTINGS_PANEL.with(|cell| cell.borrow().is_some());
    if !created {
        let hinst = unsafe { GetModuleHandleW(None).unwrap_or_default() };
        let cls = w!("SilanSettingsPanelWnd");
        let wc = WNDCLASSW {
            lpfnWndProc: Some(settings_wnd_proc),
            hInstance: hinst.into(),
            lpszClassName: cls,
            ..Default::default()
        };
        unsafe {
            RegisterClassW(&wc);
        }
        let hwnd = unsafe {
            CreateWindowExW(
                WS_EX_TOPMOST,
                cls,
                w!("Silan 输入法 · 设置与 Silan v0.3 配对"),
                WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU,
                260,
                140,
                560,
                520,
                HWND::default(),
                None,
                hinst,
                None,
            )
            .unwrap_or_default()
        };
        apply_win11_mica(hwnd);

        let lbl = WS_CHILD.0 | WS_VISIBLE.0;
        let edt = WS_CHILD.0 | WS_VISIBLE.0 | WS_BORDER.0 | WS_TABSTOP.0 | ES_AUTOHSCROLL;
        let btn = WS_CHILD.0 | WS_VISIBLE.0 | WS_TABSTOP.0 | BS_PUSHBUTTON;
        let chk = WS_CHILD.0 | WS_VISIBLE.0 | WS_TABSTOP.0 | BS_AUTOCHECKBOX;

        let _ = create_ctrl(hwnd, w!("STATIC"), "── 配对自己的 Silan 后端 (DPoP v0.3) ──", lbl, 16, 14, 480, 20, 0);
        let _ = create_ctrl(hwnd, w!("STATIC"), "Silan 地址:", lbl, 16, 42, 95, 22, 0);
        let silan_url = create_ctrl(hwnd, w!("EDIT"), "", edt, 118, 40, 412, 24, IDC_SET_SILAN_URL);

        let _ = create_ctrl(hwnd, w!("STATIC"), "一次性配对码:", lbl, 16, 74, 95, 22, 0);
        let pair_token = create_ctrl(hwnd, w!("EDIT"), "", edt, 118, 72, 240, 24, IDC_SET_PAIR_TOKEN);
        let _ = create_ctrl(hwnd, w!("BUTTON"), "配对", btn, 366, 71, 52, 26, IDC_SET_PAIR_BTN);
        let _ = create_ctrl(hwnd, w!("BUTTON"), "检测", btn, 424, 71, 50, 26, IDC_SET_HEALTH_BTN);
        let _ = create_ctrl(hwnd, w!("BUTTON"), "断开", btn, 480, 71, 50, 26, IDC_SET_DISCONNECT_BTN);

        let _ = create_ctrl(hwnd, w!("STATIC"), "── 独立模式 · OpenAI 兼容接口 (未配对 Silan 时使用) ──", lbl, 16, 114, 500, 20, 0);
        let _ = create_ctrl(hwnd, w!("STATIC"), "Base URL:", lbl, 16, 144, 95, 22, 0);
        let oai_url = create_ctrl(hwnd, w!("EDIT"), "", edt, 118, 142, 412, 24, IDC_SET_OAI_URL);

        let _ = create_ctrl(hwnd, w!("STATIC"), "API Key:", lbl, 16, 176, 95, 22, 0);
        let oai_key = create_ctrl(hwnd, w!("EDIT"), "", edt | ES_PASSWORD, 118, 174, 412, 24, IDC_SET_OAI_KEY);

        let _ = create_ctrl(hwnd, w!("STATIC"), "主模型:", lbl, 16, 208, 95, 22, 0);
        let oai_model = create_ctrl(hwnd, w!("EDIT"), "", edt, 118, 206, 412, 24, IDC_SET_OAI_MODEL);

        let _ = create_ctrl(hwnd, w!("STATIC"), "轻量快模型:", lbl, 16, 240, 95, 22, 0);
        let oai_fast = create_ctrl(hwnd, w!("EDIT"), "", edt, 118, 238, 412, 24, IDC_SET_OAI_FAST_MODEL);

        let _ = create_ctrl(hwnd, w!("STATIC"), "── 外观、语音与隐私 ──", lbl, 16, 282, 400, 20, 0);
        let glass_chk = create_ctrl(hwnd, w!("BUTTON"), "启用液态玻璃候选窗 (Win11 原生 Acrylic 毛玻璃)", chk, 16, 308, 460, 24, IDC_SET_GLASS_CHK);
        let polish_chk = create_ctrl(hwnd, w!("BUTTON"), "语音成文后自动 AI 润色 (Alt+V 全局语音)", chk, 16, 338, 460, 24, IDC_SET_POLISH_CHK);
        let sync_chk = create_ctrl(hwnd, w!("BUTTON"), "同步非敏感打字句子到已配对的 Silan 记忆（自动屏蔽密码管理器）", chk, 16, 368, 500, 24, IDC_SET_SYNC_CHK);

        let status_lbl = create_ctrl(hwnd, w!("STATIC"), "就绪", lbl, 16, 406, 514, 24, IDC_SET_STATUS);
        let _ = create_ctrl(hwnd, w!("BUTTON"), "保存设置", btn, 410, 440, 120, 32, IDC_SET_SAVE_BTN);

        SETTINGS_PANEL.with(|cell| {
            *cell.borrow_mut() = Some(SettingsPanelState {
                hwnd,
                silan_url,
                pair_token,
                oai_url,
                oai_key,
                oai_model,
                oai_fast,
                sync_chk,
                polish_chk,
                glass_chk,
                status_lbl,
                state: state.clone(),
            });
        });
    }

    SETTINGS_PANEL.with(|cell| {
        if let Some(p) = cell.borrow().as_ref() {
            let (cfg, secrets, _) = p.state.snapshot_ai_context();
            set_control_text(p.silan_url, &cfg.silan_server_url);
            set_control_text(p.oai_url, &cfg.openai_base_url);
            set_control_text(p.oai_key, &secrets.openai_api_key);
            set_control_text(p.oai_model, &cfg.openai_model);
            set_control_text(p.oai_fast, &cfg.openai_fast_model);
            unsafe {
                SendMessageW(
                    p.glass_chk,
                    BM_SETCHECK,
                    WPARAM(usize::from(cfg.skin == SkinId::LiquidGlass)),
                    LPARAM(0),
                );
                SendMessageW(
                    p.polish_chk,
                    BM_SETCHECK,
                    WPARAM(usize::from(cfg.voice_auto_polish)),
                    LPARAM(0),
                );
                SendMessageW(
                    p.sync_chk,
                    BM_SETCHECK,
                    WPARAM(usize::from(cfg.silan_typing_sync_enabled)),
                    LPARAM(0),
                );
                let status = if cfg.is_silan_paired() {
                    format!("已配对 Silan · deviceId={}", cfg.silan_device_id)
                } else {
                    "未配对 Silan（独立模式可用）".into()
                };
                set_control_text(p.status_lbl, &status);
                let _ = ShowWindow(p.hwnd, SW_SHOW);
                let _ = SetForegroundWindow(p.hwnd);
            }
        }
    });
}

fn is_checked(hwnd: HWND) -> bool {
    unsafe { SendMessageW(hwnd, BM_GETCHECK, WPARAM(0), LPARAM(0)).0 != 0 }
}

unsafe extern "system" fn settings_wnd_proc(
    hwnd: HWND,
    msg: u32,
    wparam: WPARAM,
    lparam: LPARAM,
) -> LRESULT {
    match msg {
        WM_COMMAND => {
            let id = (wparam.0 & 0xFFFF) as usize;
            SETTINGS_PANEL.with(|cell| {
                let binding = cell.borrow();
                let Some(p) = binding.as_ref() else {
                    return;
                };
                match id {
                    IDC_SET_SAVE_BTN => {
                        let url = get_control_text(p.oai_url).trim().to_string();
                        let key = get_control_text(p.oai_key).trim().to_string();
                        let model = get_control_text(p.oai_model).trim().to_string();
                        let fast = get_control_text(p.oai_fast).trim().to_string();
                        let silan_url = get_control_text(p.silan_url).trim().to_string();
                        let glass = is_checked(p.glass_chk);
                        let polish = is_checked(p.polish_chk);
                        let sync = is_checked(p.sync_chk);
                        p.state.update_config_and_secrets(|cfg, secrets| {
                            cfg.openai_base_url = url;
                            cfg.openai_model = model;
                            cfg.openai_fast_model = fast;
                            cfg.silan_server_url = silan_url;
                            cfg.skin = if glass { SkinId::LiquidGlass } else { SkinId::PaperElevated };
                            cfg.voice_auto_polish = polish;
                            cfg.silan_typing_sync_enabled = sync;
                            secrets.openai_api_key = key;
                        });
                        set_control_text(p.status_lbl, "设置已加密保存（DPAPI）");
                    }
                    IDC_SET_PAIR_BTN => {
                        let server = get_control_text(p.silan_url).trim().to_string();
                        let tok = get_control_text(p.pair_token).trim().to_string();
                        if server.is_empty() || tok.is_empty() {
                            set_control_text(p.status_lbl, "请填写 Silan 地址与一次性配对码");
                            return;
                        }
                        let signer = p.state.ensure_dpop_signer();
                        let label = format!("Silan Windows IME ({})", std::env::var("COMPUTERNAME").unwrap_or_else(|_| "PC".into()));
                        match exchange_pairing_token(&server, &tok, &label, &signer) {
                            Ok(grant) => {
                                let dev = grant.device_id.clone().unwrap_or_default();
                                p.state.update_config_and_secrets(|cfg, secrets| {
                                    cfg.silan_server_url = server.clone();
                                    cfg.silan_device_id = grant.device_id.unwrap_or_default();
                                    cfg.silan_compartment_id = grant.compartment_id.unwrap_or_default();
                                    cfg.silan_authority_epoch = grant.authority_epoch;
                                    cfg.silan_scopes = grant.scopes;
                                    cfg.silan_access_expires_at_ms = grant.access_expires_at_ms;
                                    cfg.silan_renewal_expires_at_ms = grant.renewal_expires_at_ms;
                                    secrets.silan_access_token = grant.access_token;
                                    if let Some(rt) = grant.refresh_token {
                                        secrets.silan_refresh_token = rt;
                                    }
                                });
                                set_control_text(p.pair_token, "");
                                set_control_text(p.status_lbl, &format!("配对成功 · deviceId={dev}"));
                            }
                            Err(e) => {
                                set_control_text(p.status_lbl, &format!("配对失败: {e}"));
                            }
                        }
                    }
                    IDC_SET_HEALTH_BTN => {
                        let (cfg, secrets, signer) = p.state.snapshot_ai_context();
                        if let Some(s) = signer {
                            match check_health(&cfg.silan_server_url, &secrets.silan_access_token, &s) {
                                Ok(h) => {
                                    let msg = format!(
                                        "连接正常 · protocol={} epoch={} scopes={}",
                                        h.protocol_version,
                                        h.authority_epoch,
                                        h.scopes.join(" ")
                                    );
                                    set_control_text(p.status_lbl, &msg);
                                }
                                Err(e) => set_control_text(p.status_lbl, &format!("健康检查失败: {e}")),
                            }
                        }
                    }
                    IDC_SET_DISCONNECT_BTN => {
                        let (cfg, secrets, signer) = p.state.snapshot_ai_context();
                        if cfg.is_silan_paired() {
                            if let Some(s) = signer {
                                let _ = disconnect(
                                    &cfg.silan_server_url,
                                    &secrets.silan_access_token,
                                    &cfg.silan_device_id,
                                    false,
                                    &s,
                                );
                            }
                            p.state.update_config_and_secrets(|c, sec| {
                                c.silan_device_id.clear();
                                c.silan_compartment_id.clear();
                                c.silan_scopes.clear();
                                c.silan_typing_sync_enabled = false;
                                sec.clear_silan_session();
                            });
                            set_control_text(p.status_lbl, "已断开 Silan 配对");
                            let msg = to_wide("已安全断开与 Silan 的配对。");
                            let title = to_wide("Silan 输入法");
                            let _ = MessageBoxW(p.hwnd, PCWSTR(msg.as_ptr()), PCWSTR(title.as_ptr()), MB_OK | MB_ICONINFORMATION);
                        }
                    }
                    _ => {}
                }
            });
            LRESULT(0)
        }
        WM_CLOSE => {
            let _ = ShowWindow(hwnd, SW_HIDE);
            LRESULT(0)
        }
        _ => DefWindowProcW(hwnd, msg, wparam, lparam),
    }
}
