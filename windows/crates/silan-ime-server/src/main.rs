#![cfg_attr(windows, windows_subsystem = "windows")]

//! Silan IME Windows Background Server (`silan_ime_server.exe`).
//! Hosts librime v1.19.0, Windows 11 Liquid Glass Direct2D candidate window, system tray,
//! global hotkeys (Ask Silan `Ctrl+Shift+Space`, Rewrite `Ctrl+Shift+R`, Voice `Alt+V`),
//! Silan v0.3 DPoP session refresh, and privacy-guarded typing data sync.

#[cfg(windows)]
mod audio;
#[cfg(windows)]
mod candidate_wnd;
#[cfg(windows)]
mod clipboard;
#[cfg(windows)]
mod dpapi;
#[cfg(windows)]
mod panel_wnd;
#[cfg(windows)]
mod pipe_server;
#[cfg(windows)]
mod rime;
#[cfg(windows)]
mod tray;

#[cfg(not(windows))]
fn main() {
    eprintln!("silan_ime_server is a Windows-only binary.");
}

#[cfg(windows)]
use silan_ime_core::ai::{run_assist, AskSilanSession, AssistTask};
#[cfg(windows)]
use silan_ime_core::config::{
    SecretBundle, SilanConfig, SCHEMA_PINYIN, SCHEMA_PINYIN_FUZZY, SCHEMA_SHUANGPIN_XIAOHE,
};
#[cfg(windows)]
use silan_ime_core::dpop::DpopSigner;
#[cfg(windows)]
use silan_ime_core::events::{
    is_sensitive_process, upload_single_event, TypingEvent, TypingEventType, UploadOutcome,
};
#[cfg(windows)]
use silan_ime_core::ipc::{CaretRect, IpcRequest, IpcResponse};
#[cfg(windows)]
use silan_ime_core::palette::SkinId;
#[cfg(windows)]
use silan_ime_core::silan_auth::{now_epoch_ms, refresh_session};
#[cfg(windows)]
use silan_ime_core::voice::transcribe_audio;

#[cfg(windows)]
use std::cell::RefCell;
#[cfg(windows)]
use std::path::PathBuf;
#[cfg(windows)]
use std::sync::atomic::{AtomicBool, AtomicIsize, Ordering};
#[cfg(windows)]
use std::sync::{Arc, Mutex};
#[cfg(windows)]
use windows::core::w;
#[cfg(windows)]
use windows::Win32::Foundation::{ERROR_ALREADY_EXISTS, GetLastError, HWND, LPARAM, LRESULT, WPARAM};
#[cfg(windows)]
use windows::Win32::System::LibraryLoader::GetModuleHandleW;
#[cfg(windows)]
use windows::Win32::System::Threading::CreateMutexW;
#[cfg(windows)]
use windows::Win32::UI::HiDpi::{
    SetProcessDpiAwarenessContext, DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2,
};
#[cfg(windows)]
use windows::Win32::UI::Input::KeyboardAndMouse::{
    RegisterHotKey, UnregisterHotKey, MOD_ALT, MOD_CONTROL, MOD_SHIFT,
};
#[cfg(windows)]
use windows::Win32::UI::WindowsAndMessaging::{
    CreateWindowExW, DefWindowProcW, DispatchMessageW, FindWindowW, GetMessageW, PostMessageW,
    PostQuitMessage, RegisterClassW, TranslateMessage, MSG, WM_APP, WM_COMMAND, WM_HOTKEY,
    WM_LBUTTONDBLCLK, WM_LBUTTONUP, WM_RBUTTONUP, WNDCLASSW,
};

#[cfg(windows)]
const WM_UPDATE_CANDIDATES: u32 = WM_APP + 20;
#[cfg(windows)]
const WM_OPEN_SETTINGS: u32 = WM_APP + 21;
#[cfg(windows)]
const HOTKEY_ASK_SILAN: i32 = 1;
#[cfg(windows)]
const HOTKEY_REWRITE: i32 = 2;
#[cfg(windows)]
const HOTKEY_VOICE: i32 = 3;

#[cfg(windows)]
pub struct ServerState {
    pub rime: Mutex<Option<rime::RimeEngine>>,
    pub config: Mutex<SilanConfig>,
    pub secrets: Mutex<SecretBundle>,
    pub dpop: Mutex<Option<DpopSigner>>,
    pub candidate_vm: Mutex<candidate_wnd::CandidateViewModel>,
    pub ask_session: Mutex<AskSilanSession>,
    pub active_recorder: Mutex<Option<audio::AudioRecorder>>,
    pub config_path: PathBuf,
    pub secrets_path: PathBuf,
    pub msg_hwnd: AtomicIsize,
    pub shutting_down: AtomicBool,
}

#[cfg(windows)]
impl ServerState {
    pub fn is_shutting_down(&self) -> bool {
        self.shutting_down.load(Ordering::Acquire)
    }

    pub fn notify_ui_update(&self) {
        let raw = self.msg_hwnd.load(Ordering::Acquire);
        if raw != 0 {
            unsafe {
                let _ = PostMessageW(HWND(raw as *mut _), WM_UPDATE_CANDIDATES, WPARAM(0), LPARAM(0));
            }
        }
    }

    pub fn ensure_dpop_signer(&self) -> DpopSigner {
        let mut guard = self.dpop.lock().unwrap();
        if let Some(ref s) = *guard {
            return s.clone();
        }
        let existing = self.secrets.lock().unwrap().dpop_private_key_pem.clone();
        let signer = if !existing.is_empty() {
            DpopSigner::from_pkcs8_pem(&existing).unwrap_or_else(|_| DpopSigner::generate())
        } else {
            DpopSigner::generate()
        };
        if let Ok(pem) = signer.to_pkcs8_pem() {
            let mut sec = self.secrets.lock().unwrap();
            if sec.dpop_private_key_pem != pem {
                sec.dpop_private_key_pem = pem;
                let _ = dpapi::save_secrets(&self.secrets_path, &sec);
            }
        }
        *guard = Some(signer.clone());
        signer
    }

    pub fn snapshot_ai_context(&self) -> (SilanConfig, SecretBundle, Option<DpopSigner>) {
        // Proactively refresh Silan access token if within 2 minutes of expiry.
        let need_refresh = {
            let cfg = self.config.lock().unwrap();
            let sec = self.secrets.lock().unwrap();
            cfg.is_silan_paired()
                && !sec.silan_refresh_token.is_empty()
                && cfg.silan_access_expires_at_ms > 0
                && now_epoch_ms() + 120_000 >= cfg.silan_access_expires_at_ms
        };
        if need_refresh {
            let server = self.config.lock().unwrap().silan_server_url.clone();
            let rt = self.secrets.lock().unwrap().silan_refresh_token.clone();
            let signer = self.ensure_dpop_signer();
            if let Ok(grant) = refresh_session(&server, &rt, &signer) {
                self.update_config_and_secrets(|cfg, sec| {
                    cfg.silan_access_expires_at_ms = grant.access_expires_at_ms;
                    cfg.silan_renewal_expires_at_ms = grant.renewal_expires_at_ms;
                    cfg.silan_authority_epoch = grant.authority_epoch;
                    sec.silan_access_token = grant.access_token;
                    if let Some(new_rt) = grant.refresh_token {
                        sec.silan_refresh_token = new_rt;
                    }
                });
            }
        }

        let cfg = self.config.lock().unwrap().clone();
        let sec = self.secrets.lock().unwrap().clone();
        let signer = if cfg.is_silan_paired() {
            Some(self.ensure_dpop_signer())
        } else {
            None
        };
        (cfg, sec, signer)
    }

    pub fn update_config_and_secrets<F>(&self, f: F)
    where
        F: FnOnce(&mut SilanConfig, &mut SecretBundle),
    {
        let mut cfg = self.config.lock().unwrap();
        let mut sec = self.secrets.lock().unwrap();
        f(&mut cfg, &mut sec);
        let _ = cfg.save(&self.config_path);
        let _ = dpapi::save_secrets(&self.secrets_path, &sec);
        let skin = cfg.skin;
        let horiz = cfg.horizontal_candidates;
        drop(sec);
        drop(cfg);
        if let Ok(mut vm) = self.candidate_vm.lock() {
            vm.skin = skin;
            vm.horizontal = horiz;
        }
        self.notify_ui_update();
    }

    fn maybe_upload_typing_commit(self: &Arc<Self>, text: &str, process_name: &str, is_password: bool) {
        if is_password || is_sensitive_process(process_name) || text.chars().count() < 2 {
            return;
        }
        let cfg_sync = self.config.lock().unwrap().silan_typing_sync_enabled;
        if !cfg_sync {
            return;
        }
        let (cfg, secrets, signer) = self.snapshot_ai_context();
        if !cfg.is_silan_paired() || secrets.silan_access_token.is_empty() {
            return;
        }
        let Some(signer) = signer else {
            return;
        };
        let app_pkg = if cfg.silan_include_app_name {
            process_name.to_string()
        } else {
            String::new()
        };
        let ev = TypingEvent::new(TypingEventType::TypingCapture, text.to_string(), app_pkg)
            .with_space_id(cfg.active_space_id());
        let st = self.clone();
        std::thread::spawn(move || {
            if let Ok(UploadOutcome::CompartmentShredded) = upload_single_event(
                &cfg.silan_server_url,
                &secrets.silan_access_token,
                &signer,
                &ev,
            ) {
                // Backend compartment was permanently forgotten (HTTP 410): stop syncing until re-paired.
                st.update_config_and_secrets(|c, _| {
                    c.silan_typing_sync_enabled = false;
                });
            }
        });
    }

    pub fn handle_ipc_request(self: &Arc<Self>, req: IpcRequest, owned_sessions: &mut Vec<u64>) -> IpcResponse {
        match req {
            IpcRequest::Ping => IpcResponse::Pong {
                version: silan_ime_core::VERSION.to_string(),
            },
            IpcRequest::CreateSession {
                process_name,
                is_password,
                ..
            } => {
                let mut guard = self.rime.lock().unwrap();
                let Some(engine) = guard.as_mut() else {
                    return IpcResponse::Error {
                        message: "Rime engine not ready".into(),
                    };
                };
                let (sid, ascii_mode, schema_id) = engine.create_session(process_name, is_password);
                owned_sessions.push(sid);
                IpcResponse::SessionCreated {
                    session_id: sid,
                    ascii_mode,
                    schema_id,
                }
            }
            IpcRequest::DestroySession { session_id } => {
                owned_sessions.retain(|&s| s != session_id);
                if let Some(engine) = self.rime.lock().unwrap().as_mut() {
                    engine.destroy_session(session_id);
                }
                self.hide_candidates();
                IpcResponse::Ok
            }
            IpcRequest::FocusIn {
                session_id,
                process_name,
                is_password,
            } => {
                if let Some(engine) = self.rime.lock().unwrap().as_mut() {
                    engine.set_focus(session_id, process_name, is_password);
                }
                IpcResponse::Ok
            }
            IpcRequest::FocusOut { session_id } => {
                if let Some(engine) = self.rime.lock().unwrap().as_mut() {
                    engine.clear_composition(session_id);
                }
                self.hide_candidates();
                IpcResponse::Ok
            }
            IpcRequest::UpdateCaret { rect, .. } => {
                if let Ok(mut vm) = self.candidate_vm.lock() {
                    vm.caret = Some(rect);
                }
                self.notify_ui_update();
                IpcResponse::Ok
            }
            IpcRequest::ProcessKey {
                session_id,
                vk,
                key_up,
                shift,
                ctrl,
                alt,
                caps_lock,
                ..
            } => {
                let shift_toggles = self.config.lock().unwrap().shift_toggles_ascii;
                let (resp, proc_info) = {
                    let mut guard = self.rime.lock().unwrap();
                    let Some(engine) = guard.as_mut() else {
                        return IpcResponse::unhandled(false, String::new());
                    };
                    let r = engine.process_key(
                        session_id,
                        vk,
                        key_up,
                        shift,
                        ctrl,
                        alt,
                        caps_lock,
                        shift_toggles,
                    );
                    let p = engine
                        .session_process_info(session_id)
                        .map(|(n, pwd)| (n.to_string(), pwd));
                    (r, p)
                };
                self.sync_candidate_vm_from_response(&resp);
                if let IpcResponse::KeyResult {
                    commit_text: Some(ref committed),
                    ..
                } = resp
                {
                    if let Some((pname, is_pwd)) = proc_info {
                        self.maybe_upload_typing_commit(committed, &pname, is_pwd);
                    }
                }
                resp
            }
            IpcRequest::SelectCandidate { session_id, index } => {
                let resp = {
                    let mut guard = self.rime.lock().unwrap();
                    let Some(engine) = guard.as_mut() else {
                        return IpcResponse::Ok;
                    };
                    engine.select_candidate(session_id, index)
                };
                self.sync_candidate_vm_from_response(&resp);
                resp
            }
            IpcRequest::ChangePage {
                session_id,
                backward,
            } => {
                let resp = {
                    let mut guard = self.rime.lock().unwrap();
                    let Some(engine) = guard.as_mut() else {
                        return IpcResponse::Ok;
                    };
                    engine.change_page(session_id, backward)
                };
                self.sync_candidate_vm_from_response(&resp);
                resp
            }
            IpcRequest::CommitComposition { session_id } => {
                let resp = {
                    let mut guard = self.rime.lock().unwrap();
                    let Some(engine) = guard.as_mut() else {
                        return IpcResponse::Ok;
                    };
                    engine.commit_composition(session_id)
                };
                self.sync_candidate_vm_from_response(&resp);
                resp
            }
            IpcRequest::ClearComposition { session_id } => {
                if let Some(engine) = self.rime.lock().unwrap().as_mut() {
                    engine.clear_composition(session_id);
                }
                self.hide_candidates();
                IpcResponse::Ok
            }
            IpcRequest::ToggleAsciiMode { session_id } => {
                let resp = {
                    let mut guard = self.rime.lock().unwrap();
                    let Some(engine) = guard.as_mut() else {
                        return IpcResponse::Ok;
                    };
                    engine.toggle_ascii_mode(session_id)
                };
                self.sync_candidate_vm_from_response(&resp);
                resp
            }
            IpcRequest::GetStatus { session_id } => {
                let guard = self.rime.lock().unwrap();
                match guard.as_ref() {
                    Some(engine) => engine.get_status(session_id),
                    None => IpcResponse::Error {
                        message: "Rime not ready".into(),
                    },
                }
            }
        }
    }

    pub fn cleanup_disconnected_session(&self, session_id: u64) {
        if let Some(engine) = self.rime.lock().unwrap().as_mut() {
            engine.destroy_session(session_id);
        }
    }

    fn hide_candidates(&self) {
        if let Ok(mut vm) = self.candidate_vm.lock() {
            vm.visible = false;
            vm.preedit.clear();
            vm.candidates.clear();
        }
        self.notify_ui_update();
    }

    fn sync_candidate_vm_from_response(&self, resp: &IpcResponse) {
        if let IpcResponse::KeyResult {
            preedit,
            candidates,
            highlighted_index,
            page_no,
            is_last_page,
            ascii_mode,
            is_composing,
            schema_name,
            ..
        } = resp
        {
            if let Ok(mut vm) = self.candidate_vm.lock() {
                vm.visible = *is_composing && (!preedit.is_empty() || !candidates.is_empty());
                vm.preedit = preedit.clone();
                vm.candidates = candidates.clone();
                vm.highlighted_index = *highlighted_index;
                vm.page_no = *page_no;
                vm.is_last_page = *is_last_page;
                vm.ascii_mode = *ascii_mode;
                vm.schema_name = schema_name.clone();
            }
            self.notify_ui_update();
        }
    }

    fn set_voice_banner(&self, banner: Option<String>) {
        if let Ok(mut vm) = self.candidate_vm.lock() {
            vm.voice_banner = banner;
            if vm.voice_banner.is_some() && vm.caret.is_none() {
                vm.caret = Some(CaretRect {
                    left: 640,
                    top: 680,
                    right: 642,
                    bottom: 700,
                });
            }
        }
        self.notify_ui_update();
    }

    pub fn toggle_voice_dictation(self: &Arc<Self>) {
        let existing = self.active_recorder.lock().unwrap().take();
        if let Some(rec) = existing {
            self.set_voice_banner(Some("Silan 语音 · 正在转写…".into()));
            let st = self.clone();
            std::thread::spawn(move || {
                let pcm = rec.stop();
                let (cfg, secrets, signer) = st.snapshot_ai_context();
                match transcribe_audio(&cfg, &secrets, signer.as_ref(), &pcm) {
                    Ok(raw_text) => {
                        let final_text = if cfg.voice_auto_polish {
                            st.set_voice_banner(Some("Silan 语音 · 正在润色成文…".into()));
                            run_assist(
                                &cfg,
                                &secrets,
                                signer.as_ref(),
                                AssistTask::VoicePolish,
                                true,
                                "将以下语音口述整理成自然通顺、标点准确的书面文字，去除口头禅和重复，不要改变原意，只输出最终结果。",
                                &raw_text,
                                None,
                                None,
                                &[],
                                |_| {},
                            )
                            .map(|r| r.full_text)
                            .unwrap_or(raw_text)
                        } else {
                            raw_text
                        };
                        st.set_voice_banner(None);
                        clipboard::send_unicode_text(final_text.trim());
                    }
                    Err(err) => {
                        st.set_voice_banner(Some(format!("语音失败: {err}")));
                        std::thread::sleep(std::time::Duration::from_secs(3));
                        st.set_voice_banner(None);
                    }
                }
            });
        } else {
            match audio::AudioRecorder::start() {
                Ok(rec) => {
                    *self.active_recorder.lock().unwrap() = Some(rec);
                    self.set_voice_banner(Some("正在聆听… 再按 Alt+V 结束并上屏".into()));
                }
                Err(err) => {
                    self.set_voice_banner(Some(err));
                    let st = self.clone();
                    std::thread::spawn(move || {
                        std::thread::sleep(std::time::Duration::from_secs(3));
                        st.set_voice_banner(None);
                    });
                }
            }
        }
    }
}

#[cfg(windows)]
struct UiContext {
    state: Arc<ServerState>,
    cand_wnd: candidate_wnd::CandidateWindow,
    tray: tray::TrayIcon,
}

#[cfg(windows)]
thread_local! {
    static UI_CTX: RefCell<Option<UiContext>> = const { RefCell::new(None) };
}

#[cfg(windows)]
fn app_data_dir() -> PathBuf {
    let base = std::env::var_os("APPDATA")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("."));
    base.join("SilanIME")
}

#[cfg(windows)]
fn exe_dir() -> PathBuf {
    std::env::current_exe()
        .ok()
        .and_then(|p| p.parent().map(PathBuf::from))
        .unwrap_or_else(|| PathBuf::from("."))
}

#[cfg(windows)]
fn main() {
    unsafe {
        let _ = SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    }

    let open_settings_on_start = std::env::args().any(|a| a == "--settings" || a == "/settings");

    // Single-instance guard per Windows user session.
    // Launching a second instance (e.g. clicking "Silan IME Settings" or Start Menu icon)
    // wakes the running server and brings up the Settings Hub immediately.
    let _mutex = unsafe { CreateMutexW(None, true, w!("Local\\SilanImeServerSingleInstance")) };
    if unsafe { GetLastError() } == ERROR_ALREADY_EXISTS {
        unsafe {
            if let Ok(existing) = FindWindowW(w!("SilanImeServerHiddenWnd"), w!("Silan IME Server")) {
                if !existing.0.is_null() {
                    let _ = PostMessageW(existing, WM_OPEN_SETTINGS, WPARAM(0), LPARAM(0));
                }
            }
        }
        return;
    }

    let data_dir = app_data_dir();
    let config_path = data_dir.join("config.json");
    let secrets_path = data_dir.join("secrets.bin");
    let cfg = SilanConfig::load_or_default(&config_path);
    let secrets = dpapi::load_secrets(&secrets_path);

    let bin_dir = exe_dir();
    let rime_dll = bin_dir.join("rime.dll");
    let shared_rime_dir = bin_dir.join("rime_data");
    let user_rime_dir = data_dir.join("rime_user");
    let log_dir = data_dir.join("logs");

    let rime_engine = match rime::RimeEngine::start(
        &rime_dll,
        &shared_rime_dir,
        &user_rime_dir,
        &log_dir,
        &cfg.schema_id,
    ) {
        Ok(eng) => Some(eng),
        Err(err) => {
            let _ = std::fs::create_dir_all(&log_dir);
            let _ = std::fs::write(log_dir.join("startup_error.log"), format!("{err}\n"));
            None
        }
    };

    let mut initial_vm = candidate_wnd::CandidateViewModel::default();
    initial_vm.skin = cfg.skin;
    initial_vm.horizontal = cfg.horizontal_candidates;

    let state = Arc::new(ServerState {
        rime: Mutex::new(rime_engine),
        config: Mutex::new(cfg),
        secrets: Mutex::new(secrets),
        dpop: Mutex::new(None),
        candidate_vm: Mutex::new(initial_vm),
        ask_session: Mutex::new(AskSilanSession::default()),
        active_recorder: Mutex::new(None),
        config_path,
        secrets_path,
        msg_hwnd: AtomicIsize::new(0),
        shutting_down: AtomicBool::new(false),
    });

    let hinst = unsafe { GetModuleHandleW(None).unwrap_or_default() };
    let cls = w!("SilanImeServerHiddenWnd");
    let wc = WNDCLASSW {
        lpfnWndProc: Some(server_wnd_proc),
        hInstance: hinst.into(),
        lpszClassName: cls,
        ..Default::default()
    };
    unsafe {
        RegisterClassW(&wc);
    }
    let msg_hwnd = unsafe {
        CreateWindowExW(
            Default::default(),
            cls,
            w!("Silan IME Server"),
            Default::default(),
            0,
            0,
            0,
            0,
            HWND::default(),
            None,
            hinst,
            None,
        )
        .expect("create hidden server window")
    };
    state.msg_hwnd.store(msg_hwnd.0 as isize, Ordering::Release);

    // Register global hotkeys:
    //   Ctrl+Shift+Space -> Ask Silan multi-turn dialog
    //   Ctrl+Shift+R     -> Capture selection & open Rewrite panel
    //   Alt+V            -> Toggle global voice dictation
    unsafe {
        let _ = RegisterHotKey(msg_hwnd, HOTKEY_ASK_SILAN, MOD_CONTROL | MOD_SHIFT, 0x20);
        let _ = RegisterHotKey(msg_hwnd, HOTKEY_REWRITE, MOD_CONTROL | MOD_SHIFT, 0x52);
        let _ = RegisterHotKey(msg_hwnd, HOTKEY_VOICE, MOD_ALT, 0x56);
    }

    let cand_wnd = candidate_wnd::CandidateWindow::create().expect("create candidate window");
    let ico_path = bin_dir.join("silan.ico");
    let tray = tray::TrayIcon::add(
        msg_hwnd,
        if ico_path.is_file() {
            Some(ico_path.as_path())
        } else {
            None
        },
    );

    UI_CTX.with(|cell| {
        *cell.borrow_mut() = Some(UiContext {
            state: state.clone(),
            cand_wnd,
            tray,
        });
    });

    pipe_server::spawn_pipe_server(state.clone());

    if open_settings_on_start {
        unsafe {
            let _ = PostMessageW(msg_hwnd, WM_OPEN_SETTINGS, WPARAM(0), LPARAM(0));
        }
    }

    let mut msg = MSG::default();
    unsafe {
        while GetMessageW(&mut msg, HWND::default(), 0, 0).as_bool() {
            let _ = TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
        let _ = UnregisterHotKey(msg_hwnd, HOTKEY_ASK_SILAN);
        let _ = UnregisterHotKey(msg_hwnd, HOTKEY_REWRITE);
        let _ = UnregisterHotKey(msg_hwnd, HOTKEY_VOICE);
    }

    state.shutting_down.store(true, Ordering::Release);
    if let Some(engine) = state.rime.lock().unwrap().as_mut() {
        engine.sync_user_data();
    }
    UI_CTX.with(|cell| {
        *cell.borrow_mut() = None;
    });
}

#[cfg(windows)]
unsafe extern "system" fn server_wnd_proc(
    hwnd: HWND,
    msg: u32,
    wparam: WPARAM,
    lparam: LPARAM,
) -> LRESULT {
    match msg {
        WM_UPDATE_CANDIDATES => {
            UI_CTX.with(|cell| {
                if let Some(ctx) = cell.borrow().as_ref() {
                    let vm = ctx.state.candidate_vm.lock().unwrap().clone();
                    ctx.cand_wnd.update(vm);
                }
            });
            LRESULT(0)
        }
        WM_HOTKEY => {
            let id = wparam.0 as i32;
            UI_CTX.with(|cell| {
                let binding = cell.borrow();
                let Some(ctx) = binding.as_ref() else {
                    return;
                };
                match id {
                    HOTKEY_ASK_SILAN => panel_wnd::open_ask_panel(ctx.state.clone(), None),
                    HOTKEY_REWRITE => {
                        let sel = clipboard::capture_selection_via_copy();
                        panel_wnd::open_ask_panel(ctx.state.clone(), sel);
                    }
                    HOTKEY_VOICE => ctx.state.toggle_voice_dictation(),
                    _ => {}
                }
            });
            LRESULT(0)
        }
        WM_OPEN_SETTINGS => {
            UI_CTX.with(|cell| {
                if let Some(ctx) = cell.borrow().as_ref() {
                    panel_wnd::open_settings_panel(ctx.state.clone());
                }
            });
            LRESULT(0)
        }
        tray::WM_TRAY_ICON => {
            let ev = (lparam.0 & 0xFFFF) as u32;
            if ev == WM_RBUTTONUP || ev == WM_LBUTTONUP {
                UI_CTX.with(|cell| {
                    if let Some(ctx) = cell.borrow().as_ref() {
                        let cfg = ctx.state.config.lock().unwrap().clone();
                        let recording = ctx.state.active_recorder.lock().unwrap().is_some();
                        ctx.tray.show_menu(
                            &cfg.schema_id,
                            cfg.skin,
                            cfg.horizontal_candidates,
                            recording,
                        );
                    }
                });
            } else if ev == WM_LBUTTONDBLCLK {
                UI_CTX.with(|cell| {
                    if let Some(ctx) = cell.borrow().as_ref() {
                        panel_wnd::open_settings_panel(ctx.state.clone());
                    }
                });
            }
            LRESULT(0)
        }
        WM_COMMAND => {
            let id = (wparam.0 & 0xFFFF) as usize;
            UI_CTX.with(|cell| {
                let binding = cell.borrow();
                let Some(ctx) = binding.as_ref() else {
                    return;
                };
                match id {
                    tray::IDM_ASK_SILAN => panel_wnd::open_ask_panel(ctx.state.clone(), None),
                    tray::IDM_REWRITE_SEL => {
                        let sel = clipboard::capture_selection_via_copy();
                        panel_wnd::open_ask_panel(ctx.state.clone(), sel);
                    }
                    tray::IDM_VOICE_TOGGLE => ctx.state.toggle_voice_dictation(),
                    tray::IDM_SCHEMA_PINYIN | tray::IDM_SCHEMA_FUZZY | tray::IDM_SCHEMA_XIAOHE => {
                        let schema = match id {
                            tray::IDM_SCHEMA_FUZZY => SCHEMA_PINYIN_FUZZY,
                            tray::IDM_SCHEMA_XIAOHE => SCHEMA_SHUANGPIN_XIAOHE,
                            _ => SCHEMA_PINYIN,
                        };
                        ctx.state.update_config_and_secrets(|cfg, _| {
                            cfg.schema_id = schema.to_string();
                        });
                        if let Some(engine) = ctx.state.rime.lock().unwrap().as_mut() {
                            engine.set_active_schema(schema);
                        }
                    }
                    tray::IDM_SKIN_GLASS | tray::IDM_SKIN_PAPER => {
                        let skin = if id == tray::IDM_SKIN_GLASS {
                            SkinId::LiquidGlass
                        } else {
                            SkinId::PaperElevated
                        };
                        ctx.state.update_config_and_secrets(|cfg, _| {
                            cfg.skin = skin;
                        });
                    }
                    tray::IDM_LAYOUT_HORIZ | tray::IDM_LAYOUT_VERT => {
                        let horiz = id == tray::IDM_LAYOUT_HORIZ;
                        ctx.state.update_config_and_secrets(|cfg, _| {
                            cfg.horizontal_candidates = horiz;
                        });
                    }
                    tray::IDM_SETTINGS => panel_wnd::open_settings_panel(ctx.state.clone()),
                    tray::IDM_REDEPLOY => {
                        if let Some(engine) = ctx.state.rime.lock().unwrap().as_mut() {
                            engine.redeploy();
                        }
                    }
                    tray::IDM_EXIT => {
                        ctx.cand_wnd.hide();
                        PostQuitMessage(0);
                    }
                    _ => {}
                }
            });
            LRESULT(0)
        }
        _ => DefWindowProcW(hwnd, msg, wparam, lparam),
    }
}
