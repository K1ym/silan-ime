#![cfg(windows)]

//! Native Windows 11 Silan v0.4 / v0.5 Dual-Sheet Settings Hub & Liquid Glass Ask Silan Panel.
//!
//! Craftsmanship highlights:
//! - Per-Monitor DPI-scaled `Microsoft YaHei UI` ClearType fonts (never `DEFAULT_GUI_FONT`)
//! - Native Windows 11 Mica/Acrylic backdrops + rounded corners + live Dark/Light awareness
//! - Custom `BS_OWNERDRAW` Forget-Me-Not Cobalt / Liquid Glass pills, sidebar tabs, and toggle
//!   switches (zero Win95 gray controls, crisp contrast in both Light & Dark modes)
//! - Silan v0.4 / v0.5 (`ime-m5`) pairing with full `pairUrl` auto-parse, optional `spaceId`,
//!   async health check / disconnect, and `DELETE /api/ime/events?range=24h|all`

use crate::ServerState;
use silan_ime_core::ai::{run_assist, AssistTask, ChatRole, RewriteAction};
use silan_ime_core::config::{
    SCHEMA_PINYIN, SCHEMA_PINYIN_FUZZY, SCHEMA_SHUANGPIN_XIAOHE,
};
use silan_ime_core::events::delete_events_by_range;
use silan_ime_core::palette::{Palette, Rgba, SkinId};
use silan_ime_core::silan_auth::{
    check_health, disconnect, exchange_pairing_token, parse_pair_url,
};
use std::cell::RefCell;
use std::sync::{Arc, Mutex};
use windows::core::{w, PCWSTR};
use windows::Win32::Foundation::{BOOL, COLORREF, HWND, LPARAM, LRESULT, POINT, RECT, WPARAM};
use windows::Win32::Graphics::Dwm::{
    DwmSetWindowAttribute, DWMWCP_ROUND, DWMWA_SYSTEMBACKDROP_TYPE, DWMWA_USE_IMMERSIVE_DARK_MODE,
    DWMWA_WINDOW_CORNER_PREFERENCE,
};
use windows::Win32::Graphics::Gdi::{
    BeginPaint, CreateFontW, CreatePen, CreateSolidBrush, DeleteObject, DrawTextW, Ellipse,
    EndPaint, FillRect, GetMonitorInfoW, GetStockObject, InvalidateRect, LineTo, MonitorFromPoint,
    MoveToEx, RoundRect, SelectObject, SetBkColor, SetBkMode, SetTextColor, CLEARTYPE_QUALITY,
    CLIP_DEFAULT_PRECIS, DEFAULT_CHARSET, DEFAULT_PITCH, DT_CENTER, DT_END_ELLIPSIS, DT_LEFT,
    DT_SINGLELINE, DT_VCENTER, FF_DONTCARE, HBRUSH, HDC, HFONT, HGDIOBJ, MONITORINFO,
    MONITOR_DEFAULTTONEAREST, NULL_PEN, OUT_DEFAULT_PRECIS, PAINTSTRUCT, PS_SOLID, TRANSPARENT,
};
use windows::Win32::System::LibraryLoader::GetModuleHandleW;
use windows::Win32::UI::Controls::{DRAWITEMSTRUCT, ODS_SELECTED};
use windows::Win32::UI::HiDpi::{AdjustWindowRectExForDpi, GetDpiForWindow};
use windows::Win32::UI::Input::KeyboardAndMouse::{SetFocus, VK_RETURN};
use windows::Win32::UI::Shell::ShellExecuteW;
use windows::Win32::UI::WindowsAndMessaging::{
    CallWindowProcW, CreateWindowExW, DefWindowProcW, GetClientRect, GetForegroundWindow,
    GetWindowTextLengthW, GetWindowTextW, LoadCursorW, LoadImageW, MessageBoxW, PostMessageW,
    RegisterClassW, SendMessageW, SetForegroundWindow, SetWindowLongPtrW, SetWindowPos,
    SetWindowTextW, ShowWindow, GWLP_WNDPROC, HICON, HMENU, HWND_TOP, ICON_BIG, ICON_SMALL,
    IDC_ARROW, IDYES, IMAGE_ICON, LR_DEFAULTSIZE, LR_LOADFROMFILE, MB_ICONWARNING, MB_YESNO,
    SWP_NOZORDER, SW_HIDE, SW_RESTORE, SW_SHOW, WM_APP, WM_CLOSE, WM_COMMAND, WM_CTLCOLORBTN,
    WM_CTLCOLOREDIT, WM_CTLCOLORSTATIC, WM_DRAWITEM, WM_ERASEBKGND, WM_KEYDOWN, WM_PAINT,
    WM_SETFONT, WM_SETICON, WNDCLASSW, WNDPROC, WS_CAPTION, WS_CHILD, WS_CLIPCHILDREN,
    WS_EX_TOPMOST, WS_MINIMIZEBOX, WS_OVERLAPPED, WS_SYSMENU, WS_TABSTOP, WS_VISIBLE, WS_VSCROLL,
};

const DWMSBT_MAINWINDOW: u32 = 2; // Windows 11 Mica
const DWMSBT_TRANSIENTWINDOW: u32 = 3; // Windows 11 Acrylic

const ES_MULTILINE: u32 = 0x0004;
const ES_AUTOVSCROLL: u32 = 0x0040;
const ES_AUTOHSCROLL: u32 = 0x0080;
const ES_READONLY: u32 = 0x0800;
const ES_PASSWORD: u32 = 0x0020;
const BS_OWNERDRAW: u32 = 0x000B;
const EM_SETSEL: u32 = 0x00B1;
const EM_SCROLLCARET: u32 = 0x00B7;

const WM_PANEL_RENDER: u32 = WM_APP + 50;
const WM_SETTINGS_ASYNC_DONE: u32 = WM_APP + 51;

// Ask Silan control IDs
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

// Settings Hub sidebar tabs
const IDC_TAB_GENERAL: usize = 3001;
const IDC_TAB_APPEARANCE: usize = 3002;
const IDC_TAB_SILAN_AI: usize = 3003;
const IDC_TAB_PRIVACY: usize = 3004;

// Tab 0: General & Input
const IDC_SET_SCHEMA_PINYIN: usize = 3101;
const IDC_SET_SCHEMA_FUZZY: usize = 3102;
const IDC_SET_SCHEMA_XIAOHE: usize = 3103;
const IDC_SET_LAYOUT_HORIZ: usize = 3104;
const IDC_SET_LAYOUT_VERT: usize = 3105;
const IDC_SET_SHIFT_TOGGLE: usize = 3106;
const IDC_SET_REDEPLOY_BTN: usize = 3107;
const IDC_SET_SYNC_DICT_BTN: usize = 3108;

// Tab 1: Appearance & Hotkeys
const IDC_SET_SKIN_GLASS: usize = 3201;
const IDC_SET_SKIN_PAPER: usize = 3202;
const IDC_SET_OPEN_ASK_BTN: usize = 3203;

// Tab 2: Silan v0.4/v0.5 Pairing & Standalone AI
const IDC_SET_SILAN_URL: usize = 3301;
const IDC_SET_PAIR_TOKEN: usize = 3302;
const IDC_SET_SPACE_ID: usize = 3303;
const IDC_SET_PAIR_BTN: usize = 3304;
const IDC_SET_HEALTH_BTN: usize = 3305;
const IDC_SET_DISCONNECT_BTN: usize = 3306;
const IDC_SET_PAIR_SUMMARY: usize = 3307;
const IDC_SET_OAI_URL: usize = 3310;
const IDC_SET_OAI_KEY: usize = 3311;
const IDC_SET_OAI_MODEL: usize = 3312;
const IDC_SET_OAI_FAST_MODEL: usize = 3313;
const IDC_SET_POLISH_TOGGLE: usize = 3314;

// Tab 3: Privacy & Memory
const IDC_SET_SYNC_TOGGLE: usize = 3401;
const IDC_SET_APPNAME_TOGGLE: usize = 3402;
const IDC_SET_DEL_24H_BTN: usize = 3403;
const IDC_SET_DEL_ALL_BTN: usize = 3404;
const IDC_SET_OPEN_DIR_BTN: usize = 3405;

// Persistent bottom bar
const IDC_SET_SAVE_BTN: usize = 3501;
const IDC_SET_STATUS: usize = 3502;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum StatusTone {
    Neutral,
    Ok,
    Err,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ButtonKind {
    PrimaryCobalt,
    GlassSecondary,
    Destructive,
    SidebarTab { tab_idx: usize },
    ChoicePill { active: bool },
    ToggleSwitch { checked: bool },
}

struct ThemeResources {
    is_dark: bool,
    pal: Palette,
    window_brush: HBRUSH,
    sidebar_brush: HBRUSH,
    card_brush: HBRUSH,
    field_brush: HBRUSH,
    font_title: HFONT,
    font_heading: HFONT,
    font_body: HFONT,
    font_small: HFONT,
}

impl ThemeResources {
    fn new(is_dark: bool, dpi: u32) -> Self {
        let pal = Palette::resolve(SkinId::LiquidGlass, is_dark);
        unsafe {
            Self {
                is_dark,
                pal,
                window_brush: CreateSolidBrush(colorref(pal.window_bg)),
                sidebar_brush: CreateSolidBrush(colorref(pal.sidebar_bg)),
                card_brush: CreateSolidBrush(colorref(pal.card_bg)),
                field_brush: CreateSolidBrush(colorref(pal.field_bg)),
                font_title: create_ui_font(17, 600, dpi),
                font_heading: create_ui_font(13, 600, dpi),
                font_body: create_ui_font(13, 400, dpi),
                font_small: create_ui_font(11, 400, dpi),
            }
        }
    }
}

impl Drop for ThemeResources {
    fn drop(&mut self) {
        unsafe {
            let _ = DeleteObject(HGDIOBJ(self.window_brush.0));
            let _ = DeleteObject(HGDIOBJ(self.sidebar_brush.0));
            let _ = DeleteObject(HGDIOBJ(self.card_brush.0));
            let _ = DeleteObject(HGDIOBJ(self.field_brush.0));
            let _ = DeleteObject(HGDIOBJ(self.font_title.0));
            let _ = DeleteObject(HGDIOBJ(self.font_heading.0));
            let _ = DeleteObject(HGDIOBJ(self.font_body.0));
            let _ = DeleteObject(HGDIOBJ(self.font_small.0));
        }
    }
}

struct AskPanelState {
    hwnd: HWND,
    dpi: u32,
    theme: ThemeResources,
    history_edit: HWND,
    input_edit: HWND,
    prev_foreground: HWND,
    selected_text: Option<String>,
    thinking: bool,
    state: Arc<ServerState>,
}

struct SettingsPanelState {
    hwnd: HWND,
    dpi: u32,
    theme: ThemeResources,
    active_tab: usize,
    // Tab control groups for fast visibility switching
    tab_controls: [Vec<HWND>; 4],
    // Tab 0 controls
    schema_btns: [HWND; 3],
    layout_btns: [HWND; 2],
    shift_toggle: HWND,
    // Tab 1 controls
    skin_btns: [HWND; 2],
    // Tab 2 controls
    silan_url: HWND,
    pair_token: HWND,
    space_id: HWND,
    pair_summary: HWND,
    oai_url: HWND,
    oai_key: HWND,
    oai_model: HWND,
    oai_fast: HWND,
    polish_toggle: HWND,
    // Tab 3 controls
    sync_toggle: HWND,
    appname_toggle: HWND,
    // Persistent bar
    status_lbl: HWND,
    status_tone: StatusTone,
    // Sidebar tab buttons
    tab_btns: [HWND; 4],
    // Async status handoff
    pending_async: Arc<Mutex<Option<(String, StatusTone, bool)>>>,
    state: Arc<ServerState>,
}

thread_local! {
    static ASK_PANEL: RefCell<Option<AskPanelState>> = const { RefCell::new(None) };
    static SETTINGS_PANEL: RefCell<Option<SettingsPanelState>> = const { RefCell::new(None) };
    static ORIG_INPUT_WNDPROC: RefCell<WNDPROC> = const { RefCell::new(None) };
}

fn colorref(c: Rgba) -> COLORREF {
    COLORREF(c.to_colorref())
}

fn blend_rgba(fg: Rgba, bg: Rgba) -> Rgba {
    let a = fg.a as u32;
    let inv = 255 - a;
    Rgba::new(
        ((fg.r as u32 * a + bg.r as u32 * inv) / 255) as u8,
        ((fg.g as u32 * a + bg.g as u32 * inv) / 255) as u8,
        ((fg.b as u32 * a + bg.b as u32 * inv) / 255) as u8,
        255,
    )
}

fn scale(dip: i32, dpi: u32) -> i32 {
    ((dip as i64 * dpi as i64 + 48) / 96) as i32
}

fn to_wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

unsafe fn create_ui_font(px_96dpi: i32, weight: i32, dpi: u32) -> HFONT {
    let h = -scale(px_96dpi, dpi).max(11);
    CreateFontW(
        h,
        0,
        0,
        0,
        weight,
        0,
        0,
        0,
        DEFAULT_CHARSET.0 as u32,
        OUT_DEFAULT_PRECIS.0 as u32,
        CLIP_DEFAULT_PRECIS.0 as u32,
        CLEARTYPE_QUALITY.0 as u32,
        (DEFAULT_PITCH.0 | FF_DONTCARE.0) as u32,
        w!("Microsoft YaHei UI"),
    )
}

fn apply_window_icon(hwnd: HWND) {
    let Some(ico_path) = std::env::current_exe()
        .ok()
        .and_then(|p| p.parent().map(|d| d.join("silan.ico")))
        .filter(|p| p.is_file())
    else {
        return;
    };
    let wide = to_wide(&ico_path.to_string_lossy());
    unsafe {
        if let Ok(h) = LoadImageW(
            None,
            PCWSTR(wide.as_ptr()),
            IMAGE_ICON,
            0,
            0,
            LR_LOADFROMFILE | LR_DEFAULTSIZE,
        ) {
            let icon = HICON(h.0);
            SendMessageW(hwnd, WM_SETICON, WPARAM(ICON_BIG as usize), LPARAM(icon.0 as isize));
            SendMessageW(hwnd, WM_SETICON, WPARAM(ICON_SMALL as usize), LPARAM(icon.0 as isize));
        }
    }
}

fn center_client_on_primary_monitor(
    hwnd: HWND,
    client_w_dip: i32,
    client_h_dip: i32,
    dpi: u32,
    style: windows::Win32::UI::WindowsAndMessaging::WINDOW_STYLE,
    ex_style: windows::Win32::UI::WindowsAndMessaging::WINDOW_EX_STYLE,
) {
    let mut rc = RECT {
        left: 0,
        top: 0,
        right: scale(client_w_dip, dpi),
        bottom: scale(client_h_dip, dpi),
    };
    unsafe {
        let _ = AdjustWindowRectExForDpi(&mut rc, style, false, ex_style, dpi);
        let width_px = rc.right - rc.left;
        let height_px = rc.bottom - rc.top;
        let mon = MonitorFromPoint(POINT { x: 0, y: 0 }, MONITOR_DEFAULTTONEAREST);
        let mut mi = MONITORINFO {
            cbSize: std::mem::size_of::<MONITORINFO>() as u32,
            ..Default::default()
        };
        let (x, y) = if GetMonitorInfoW(mon, &mut mi).as_bool() {
            let wrc = mi.rcWork;
            let cx = wrc.left + ((wrc.right - wrc.left) - width_px) / 2;
            let cy = wrc.top + ((wrc.bottom - wrc.top) - height_px) / 2;
            (cx.max(wrc.left), cy.max(wrc.top))
        } else {
            (220, 140)
        };
        let _ = SetWindowPos(hwnd, HWND_TOP, x, y, width_px, height_px, SWP_NOZORDER);
    }
}

fn apply_win11_backdrop(hwnd: HWND, is_dark: bool, backdrop: u32) {
    unsafe {
        let dark_val = BOOL::from(is_dark);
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
        let _ = DwmSetWindowAttribute(
            hwnd,
            DWMWA_SYSTEMBACKDROP_TYPE,
            &backdrop as *const _ as *const _,
            std::mem::size_of::<u32>() as u32,
        );
    }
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

fn set_font(hwnd: HWND, font: HFONT) {
    unsafe {
        SendMessageW(hwnd, WM_SETFONT, WPARAM(font.0 as usize), LPARAM(1));
    }
}

#[allow(clippy::too_many_arguments)]
fn create_ctrl(
    parent: HWND,
    class: PCWSTR,
    text: &str,
    style: u32,
    x_dip: i32,
    y_dip: i32,
    w_dip: i32,
    h_dip: i32,
    id: usize,
    dpi: u32,
    font: HFONT,
) -> HWND {
    let tw = to_wide(text);
    let hinst = unsafe { GetModuleHandleW(None).unwrap_or_default() };
    let hwnd = unsafe {
        CreateWindowExW(
            Default::default(),
            class,
            PCWSTR(tw.as_ptr()),
            windows::Win32::UI::WindowsAndMessaging::WINDOW_STYLE(style),
            scale(x_dip, dpi),
            scale(y_dip, dpi),
            scale(w_dip, dpi),
            scale(h_dip, dpi),
            parent,
            HMENU(id as *mut _),
            hinst,
            None,
        )
        .unwrap_or_default()
    };
    set_font(hwnd, font);
    hwnd
}

unsafe fn draw_round_box(
    hdc: HDC,
    rc: RECT,
    radius: i32,
    fill: Rgba,
    border: Option<Rgba>,
) {
    let brush = CreateSolidBrush(colorref(fill));
    let old_brush = SelectObject(hdc, HGDIOBJ(brush.0));
    let (pen, old_pen) = if let Some(b) = border {
        let p = CreatePen(PS_SOLID, 1, colorref(b));
        let op = SelectObject(hdc, HGDIOBJ(p.0));
        (Some(p), op)
    } else {
        let op = SelectObject(hdc, GetStockObject(NULL_PEN));
        (None, op)
    };
    let _ = RoundRect(hdc, rc.left, rc.top, rc.right, rc.bottom, radius * 2, radius * 2);
    SelectObject(hdc, old_brush);
    SelectObject(hdc, old_pen);
    let _ = DeleteObject(HGDIOBJ(brush.0));
    if let Some(p) = pen {
        let _ = DeleteObject(HGDIOBJ(p.0));
    }
}

unsafe fn draw_cobalt_emblem(hdc: HDC, x: i32, y: i32, size: i32, pal: &Palette) {
    let r = (size / 3).max(4);
    draw_round_box(
        hdc,
        RECT {
            left: x,
            top: y,
            right: x + size,
            bottom: y + size,
        },
        r,
        pal.accent,
        None,
    );
    // Signature Canon C-B translucent bottom-right petal gleam
    let dot_sz = (size / 3).max(4);
    let pad = (size / 6).max(2);
    let gleam = if pal.is_dark {
        Rgba::from_argb(0xFFE8F0FF)
    } else {
        Rgba::from_argb(0xFFDCE8FA)
    };
    let brush = CreateSolidBrush(colorref(gleam));
    let old_b = SelectObject(hdc, HGDIOBJ(brush.0));
    let old_p = SelectObject(hdc, GetStockObject(NULL_PEN));
    let _ = Ellipse(
        hdc,
        x + size - dot_sz - pad,
        y + size - dot_sz - pad,
        x + size - pad,
        y + size - pad,
    );
    SelectObject(hdc, old_b);
    SelectObject(hdc, old_p);
    let _ = DeleteObject(HGDIOBJ(brush.0));
}

unsafe fn draw_text_line(
    hdc: HDC,
    text: &str,
    mut rc: RECT,
    font: HFONT,
    color: Rgba,
    flags: u32,
) {
    let old_font = SelectObject(hdc, HGDIOBJ(font.0));
    SetBkMode(hdc, TRANSPARENT);
    SetTextColor(hdc, colorref(color));
    let mut wide: Vec<u16> = text.encode_utf16().collect();
    DrawTextW(
        hdc,
        &mut wide,
        &mut rc,
        windows::Win32::Graphics::Gdi::DRAW_TEXT_FORMAT(flags),
    );
    SelectObject(hdc, old_font);
}

unsafe fn draw_owner_button(
    dis: &DRAWITEMSTRUCT,
    kind: ButtonKind,
    active_tab: usize,
    parent_bg: HBRUSH,
    theme: &ThemeResources,
    dpi: u32,
) {
    let hdc = dis.hDC;
    let rc = dis.rcItem;
    let pal = &theme.pal;
    let pressed = (dis.itemState.0 & ODS_SELECTED.0) != 0;
    let label = get_control_text(dis.hwndItem);

    // Paint exact parent surface behind rounded corners (zero dark-mode corner artifacts)
    let _ = FillRect(hdc, &rc, parent_bg);

    match kind {
        ButtonKind::PrimaryCobalt => {
            let fill = if pressed {
                if pal.is_dark {
                    Rgba::from_argb(0xFF6696E0)
                } else {
                    Rgba::from_argb(0xFF244C8A)
                }
            } else {
                pal.accent
            };
            let ink = if pal.is_dark {
                Rgba::from_argb(0xFF0E0E0F)
            } else {
                Rgba::from_argb(0xFFFFFFFF)
            };
            draw_round_box(hdc, rc, scale(7, dpi), fill, None);
            draw_text_line(
                hdc,
                &label,
                rc,
                theme.font_heading,
                ink,
                DT_CENTER.0 | DT_VCENTER.0 | DT_SINGLELINE.0,
            );
        }
        ButtonKind::GlassSecondary => {
            let fill = if pressed {
                blend_rgba(pal.accent_soft, pal.field_bg)
            } else {
                pal.field_bg
            };
            let border = if pressed {
                blend_rgba(pal.accent_border, pal.card_bg)
            } else {
                pal.card_border
            };
            draw_round_box(hdc, rc, scale(7, dpi), fill, Some(border));
            draw_text_line(
                hdc,
                &label,
                rc,
                theme.font_body,
                pal.ink,
                DT_CENTER.0 | DT_VCENTER.0 | DT_SINGLELINE.0,
            );
        }
        ButtonKind::Destructive => {
            let soft_err = Rgba::new(pal.status_err.r, pal.status_err.g, pal.status_err.b, if pressed { 52 } else { 26 });
            let fill = blend_rgba(soft_err, pal.card_bg);
            let border_err = Rgba::new(pal.status_err.r, pal.status_err.g, pal.status_err.b, 110);
            let border = blend_rgba(border_err, pal.card_bg);
            draw_round_box(hdc, rc, scale(7, dpi), fill, Some(border));
            draw_text_line(
                hdc,
                &label,
                rc,
                theme.font_body,
                pal.status_err,
                DT_CENTER.0 | DT_VCENTER.0 | DT_SINGLELINE.0,
            );
        }
        ButtonKind::SidebarTab { tab_idx } => {
            let selected = tab_idx == active_tab;
            if selected {
                let fill = blend_rgba(pal.accent_soft, pal.sidebar_bg);
                let border = blend_rgba(pal.accent_border, pal.sidebar_bg);
                draw_round_box(hdc, rc, scale(8, dpi), fill, Some(border));
                // 3px Cobalt indicator bar on left edge
                let ind = RECT {
                    left: rc.left + scale(4, dpi),
                    top: rc.top + scale(8, dpi),
                    right: rc.left + scale(7, dpi),
                    bottom: rc.bottom - scale(8, dpi),
                };
                draw_round_box(hdc, ind, scale(2, dpi), pal.accent, None);
            } else if pressed {
                let fill = blend_rgba(pal.hover_fill, pal.sidebar_bg);
                draw_round_box(hdc, rc, scale(8, dpi), fill, None);
            }
            let text_rc = RECT {
                left: rc.left + scale(16, dpi),
                top: rc.top,
                right: rc.right - scale(8, dpi),
                bottom: rc.bottom,
            };
            draw_text_line(
                hdc,
                &label,
                text_rc,
                if selected {
                    theme.font_heading
                } else {
                    theme.font_body
                },
                if selected {
                    pal.accent
                } else {
                    pal.ink_secondary
                },
                DT_LEFT.0 | DT_VCENTER.0 | DT_SINGLELINE.0,
            );
        }
        ButtonKind::ChoicePill { active } => {
            let (fill, border, ink, font) = if active {
                (
                    blend_rgba(pal.accent_soft, pal.card_bg),
                    blend_rgba(pal.accent_border, pal.card_bg),
                    pal.accent,
                    theme.font_heading,
                )
            } else if pressed {
                (
                    blend_rgba(pal.hover_fill, pal.field_bg),
                    pal.card_border,
                    pal.ink,
                    theme.font_body,
                )
            } else {
                (pal.field_bg, pal.card_border, pal.ink_secondary, theme.font_body)
            };
            draw_round_box(hdc, rc, scale(7, dpi), fill, Some(border));
            draw_text_line(
                hdc,
                &label,
                rc,
                font,
                ink,
                DT_CENTER.0 | DT_VCENTER.0 | DT_SINGLELINE.0,
            );
        }
        ButtonKind::ToggleSwitch { checked } => {
            let track_w = scale(36, dpi);
            let track_h = scale(20, dpi);
            let track_top = rc.top + (rc.bottom - rc.top - track_h) / 2;
            let track_rc = RECT {
                left: rc.left + scale(2, dpi),
                top: track_top,
                right: rc.left + scale(2, dpi) + track_w,
                bottom: track_top + track_h,
            };
            let track_fill = if checked { pal.accent } else { pal.field_bg };
            let track_border = if checked { None } else { Some(pal.card_border) };
            draw_round_box(hdc, track_rc, track_h / 2, track_fill, track_border);

            let knob_pad = scale(3, dpi);
            let knob_d = (track_h - knob_pad * 2).max(8);
            let knob_x = if checked {
                track_rc.right - knob_pad - knob_d
            } else {
                track_rc.left + knob_pad
            };
            let knob_y = track_rc.top + knob_pad;
            let knob_color = if checked {
                if pal.is_dark {
                    Rgba::from_argb(0xFF0E0E0F)
                } else {
                    Rgba::from_argb(0xFFFFFFFF)
                }
            } else {
                pal.ink_muted
            };
            let kb = CreateSolidBrush(colorref(knob_color));
            let ob = SelectObject(hdc, HGDIOBJ(kb.0));
            let op = SelectObject(hdc, GetStockObject(NULL_PEN));
            let _ = Ellipse(hdc, knob_x, knob_y, knob_x + knob_d, knob_y + knob_d);
            SelectObject(hdc, ob);
            SelectObject(hdc, op);
            let _ = DeleteObject(HGDIOBJ(kb.0));

            let text_rc = RECT {
                left: track_rc.right + scale(10, dpi),
                top: rc.top,
                right: rc.right,
                bottom: rc.bottom,
            };
            draw_text_line(
                hdc,
                &label,
                text_rc,
                theme.font_body,
                pal.ink,
                DT_LEFT.0 | DT_VCENTER.0 | DT_SINGLELINE.0 | DT_END_ELLIPSIS.0,
            );
        }
    }
}

// ============================================================================
// 1. Ask Silan Liquid Glass Multi-Turn Sheet (`Ctrl+Shift+Space` / `Ctrl+Shift+R`)
// ============================================================================

pub fn open_ask_panel(state: Arc<ServerState>, initial_selection: Option<String>) {
    let prev_fg = unsafe { GetForegroundWindow() };
    let created = ASK_PANEL.with(|cell| cell.borrow().is_some());
    if !created {
        let hinst = unsafe { GetModuleHandleW(None).unwrap_or_default() };
        let cls = w!("SilanAskPanelWnd");
        let wc = WNDCLASSW {
            lpfnWndProc: Some(ask_wnd_proc),
            hInstance: hinst.into(),
            hCursor: unsafe { LoadCursorW(None, IDC_ARROW).unwrap_or_default() },
            lpszClassName: cls,
            ..Default::default()
        };
        unsafe {
            RegisterClassW(&wc);
        }
        let style = WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX | WS_CLIPCHILDREN;
        let hwnd = unsafe {
            CreateWindowExW(
                WS_EX_TOPMOST,
                cls,
                w!("问思兰 · 多轮对话与改写"),
                style,
                220,
                160,
                610,
                510,
                HWND::default(),
                None,
                hinst,
                None,
            )
            .unwrap_or_default()
        };
        let dpi = unsafe { GetDpiForWindow(hwnd).max(96) };
        let is_dark = crate::candidate_wnd::is_system_dark_mode();
        apply_window_icon(hwnd);
        apply_win11_backdrop(hwnd, is_dark, DWMSBT_TRANSIENTWINDOW);
        center_client_on_primary_monitor(hwnd, 600, 488, dpi, style, WS_EX_TOPMOST);

        let theme = ThemeResources::new(is_dark, dpi);
        let btn = WS_CHILD.0 | WS_VISIBLE.0 | WS_TABSTOP.0 | BS_OWNERDRAW;

        // Top right New Chat button (header row painted in WM_PAINT)
        let _ = create_ctrl(hwnd, w!("BUTTON"), "新对话", btn, 506, 15, 76, 28, IDC_ASK_NEW, dpi, theme.font_body);

        // Quick Rewrite Pill Bar
        let _ = create_ctrl(hwnd, w!("BUTTON"), "润色", btn, 18, 56, 72, 28, IDC_REWRITE_POLISH, dpi, theme.font_body);
        let _ = create_ctrl(hwnd, w!("BUTTON"), "译成英文", btn, 98, 56, 86, 28, IDC_REWRITE_EN, dpi, theme.font_body);
        let _ = create_ctrl(hwnd, w!("BUTTON"), "译成中文", btn, 192, 56, 86, 28, IDC_REWRITE_ZH, dpi, theme.font_body);
        let _ = create_ctrl(hwnd, w!("BUTTON"), "精简", btn, 286, 56, 72, 28, IDC_REWRITE_SHORT, dpi, theme.font_body);
        let _ = create_ctrl(hwnd, w!("BUTTON"), "更正式", btn, 366, 56, 80, 28, IDC_REWRITE_FORMAL, dpi, theme.font_body);

        // Multi-turn transcript inside rounded card frame painted in WM_PAINT
        let history_edit = create_ctrl(
            hwnd,
            w!("EDIT"),
            "",
            WS_CHILD.0 | WS_VISIBLE.0 | WS_VSCROLL.0 | ES_MULTILINE | ES_AUTOVSCROLL | ES_READONLY,
            26,
            102,
            548,
            274,
            IDC_ASK_HISTORY,
            dpi,
            theme.font_body,
        );

        // Input box (subclass Enter key to send directly!)
        let input_edit = create_ctrl(
            hwnd,
            w!("EDIT"),
            "",
            WS_CHILD.0 | WS_VISIBLE.0 | WS_TABSTOP.0 | ES_AUTOHSCROLL,
            26,
            396,
            458,
            24,
            IDC_ASK_INPUT,
            dpi,
            theme.font_body,
        );
        unsafe {
            let prev = SetWindowLongPtrW(
                input_edit,
                GWLP_WNDPROC,
                ask_input_subclass_proc as *const () as isize,
            );
            ORIG_INPUT_WNDPROC.with(|c| {
                *c.borrow_mut() = std::mem::transmute::<isize, WNDPROC>(prev);
            });
        }

        let _ = create_ctrl(hwnd, w!("BUTTON"), "发送", btn, 502, 391, 80, 34, IDC_ASK_SEND, dpi, theme.font_heading);
        let _ = create_ctrl(hwnd, w!("BUTTON"), "放进输入框", btn, 18, 438, 128, 34, IDC_ASK_INSERT, dpi, theme.font_heading);
        let _ = create_ctrl(hwnd, w!("BUTTON"), "复制最新回复", btn, 156, 438, 128, 34, IDC_ASK_COPY, dpi, theme.font_body);

        ASK_PANEL.with(|cell| {
            *cell.borrow_mut() = Some(AskPanelState {
                hwnd,
                dpi,
                theme,
                history_edit,
                input_edit,
                prev_foreground: prev_fg,
                selected_text: initial_selection.clone(),
                thinking: false,
                state: state.clone(),
            });
        });
    }

    ASK_PANEL.with(|cell| {
        if let Some(p) = cell.borrow_mut().as_mut() {
            let is_dark = crate::candidate_wnd::is_system_dark_mode();
            if p.theme.is_dark != is_dark {
                p.theme = ThemeResources::new(is_dark, p.dpi);
                apply_win11_backdrop(p.hwnd, is_dark, DWMSBT_TRANSIENTWINDOW);
            }
            if prev_fg != p.hwnd {
                p.prev_foreground = prev_fg;
            }
            p.selected_text = initial_selection;
            render_ask_transcript(p);
            unsafe {
                let _ = ShowWindow(p.hwnd, SW_RESTORE);
                let _ = ShowWindow(p.hwnd, SW_SHOW);
                let _ = SetForegroundWindow(p.hwnd);
                let _ = SetFocus(p.input_edit);
                let _ = InvalidateRect(p.hwnd, None, true);
            }
        }
    });
}

unsafe extern "system" fn ask_input_subclass_proc(
    hwnd: HWND,
    msg: u32,
    wparam: WPARAM,
    lparam: LPARAM,
) -> LRESULT {
    if msg == WM_KEYDOWN && wparam.0 == VK_RETURN.0 as usize {
        ASK_PANEL.with(|cell| {
            if let Some(p) = cell.borrow().as_ref() {
                let _ = PostMessageW(p.hwnd, WM_COMMAND, WPARAM(IDC_ASK_SEND), LPARAM(0));
            }
        });
        return LRESULT(0);
    }
    let orig = ORIG_INPUT_WNDPROC.with(|c| *c.borrow());
    if orig.is_some() {
        CallWindowProcW(orig, hwnd, msg, wparam, lparam)
    } else {
        DefWindowProcW(hwnd, msg, wparam, lparam)
    }
}

fn render_ask_transcript(p: &AskPanelState) {
    let mut out = String::new();
    if let Some(ref sel) = p.selected_text {
        let preview: String = sel.chars().take(120).collect();
        out.push_str(&format!("[已选中原文] {preview}\r\n\r\n"));
    }
    let session = p.state.ask_session.lock().unwrap();
    if session.messages.is_empty() && out.is_empty() && !p.thinking {
        out.push_str(
            "输入任意问题直接与 Silan 多轮对话，按 Enter 发送。\r\n\
             或选中任意文本按 Ctrl+Shift+R 快速润色、翻译、精简。",
        );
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
                out.push_str("  [记忆引用] ");
                let joined: Vec<&str> = m.citations.iter().map(|c| c.excerpt.as_str()).collect();
                out.push_str(&joined.join(" · "));
                out.push_str("\r\n");
            }
            out.push_str("\r\n");
        }
        if p.thinking {
            out.push_str("Silan：思考中…\r\n");
        }
    }
    set_control_text(p.history_edit, &out);
    unsafe {
        let len = GetWindowTextLengthW(p.history_edit) as usize;
        SendMessageW(p.history_edit, EM_SETSEL, WPARAM(len), LPARAM(len as isize));
        SendMessageW(p.history_edit, EM_SCROLLCARET, WPARAM(0), LPARAM(0));
    }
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
        let _ = PostMessageW(hwnd, WM_PANEL_RENDER, WPARAM(1), LPARAM(0));
    }
    let hwnd_raw = hwnd.0 as isize;
    std::thread::spawn(move || {
        let sys = match task {
            AssistTask::Rewrite => {
                "你是 Silan 输入法内置文本改写助手，只输出改写后的最终文本，不要解释。"
            }
            _ => {
                "你是 Silan，一个克制、精准、熟悉用户上下文的个人智能助手。回复简洁可直接粘贴使用。"
            }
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
                Err(err) => sess.push_assistant(format!("[未完成] {err}"), vec![]),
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
        WM_ERASEBKGND => LRESULT(1),
        WM_PAINT => {
            let mut ps = PAINTSTRUCT::default();
            let hdc = BeginPaint(hwnd, &mut ps);
            ASK_PANEL.with(|cell| {
                if let Some(p) = cell.borrow().as_ref() {
                    let dpi = p.dpi;
                    let pal = &p.theme.pal;
                    let mut rc = RECT::default();
                    let _ = GetClientRect(hwnd, &mut rc);
                    let _ = FillRect(hdc, &rc, p.theme.window_brush);

                    // Top header emblem & title
                    draw_cobalt_emblem(hdc, scale(18, dpi), scale(17, dpi), scale(22, dpi), pal);
                    draw_text_line(
                        hdc,
                        "问思兰",
                        RECT {
                            left: scale(48, dpi),
                            top: scale(13, dpi),
                            right: scale(160, dpi),
                            bottom: scale(42, dpi),
                        },
                        p.theme.font_title,
                        pal.ink,
                        DT_LEFT.0 | DT_VCENTER.0 | DT_SINGLELINE.0,
                    );

                    // Route status badge pill
                    let cfg = p.state.config.lock().unwrap();
                    let sec = p.state.secrets.lock().unwrap();
                    let (badge_txt, badge_color) = if cfg.is_silan_paired() {
                        ("Silan 后端已连接 · ime-m5", pal.status_ok)
                    } else if cfg.is_openai_configured(&sec) {
                        ("独立模型模式", pal.accent)
                    } else {
                        ("未配置 AI（前往设置）", pal.status_warn)
                    };
                    drop(sec);
                    drop(cfg);
                    let badge_rc = RECT {
                        left: scale(132, dpi),
                        top: scale(17, dpi),
                        right: scale(350, dpi),
                        bottom: scale(39, dpi),
                    };
                    draw_text_line(
                        hdc,
                        badge_txt,
                        badge_rc,
                        p.theme.font_small,
                        badge_color,
                        DT_LEFT.0 | DT_VCENTER.0 | DT_SINGLELINE.0,
                    );

                    // Rounded card container behind transcript EDIT
                    draw_round_box(
                        hdc,
                        RECT {
                            left: scale(18, dpi),
                            top: scale(94, dpi),
                            right: scale(582, dpi),
                            bottom: scale(382, dpi),
                        },
                        scale(10, dpi),
                        pal.card_bg,
                        Some(pal.card_border),
                    );

                    // Rounded field frame behind input EDIT
                    draw_round_box(
                        hdc,
                        RECT {
                            left: scale(18, dpi),
                            top: scale(391, dpi),
                            right: scale(492, dpi),
                            bottom: scale(425, dpi),
                        },
                        scale(8, dpi),
                        pal.field_bg,
                        Some(pal.card_border),
                    );

                    // Bottom hint
                    draw_text_line(
                        hdc,
                        "Enter 发送 · 保留多轮上下文记忆",
                        RECT {
                            left: scale(300, dpi),
                            top: scale(438, dpi),
                            right: scale(582, dpi),
                            bottom: scale(472, dpi),
                        },
                        p.theme.font_small,
                        pal.ink_muted,
                        DT_LEFT.0 | DT_VCENTER.0 | DT_SINGLELINE.0,
                    );
                }
            });
            let _ = EndPaint(hwnd, &ps);
            LRESULT(0)
        }
        WM_CTLCOLOREDIT => {
            let hdc = HDC(wparam.0 as *mut _);
            ASK_PANEL.with(|cell| {
                if let Some(p) = cell.borrow().as_ref() {
                    SetTextColor(hdc, colorref(p.theme.pal.ink));
                    SetBkColor(hdc, colorref(p.theme.pal.field_bg));
                    return LRESULT(p.theme.field_brush.0 as isize);
                }
                DefWindowProcW(hwnd, msg, wparam, lparam)
            })
        }
        WM_CTLCOLORSTATIC => {
            let hdc = HDC(wparam.0 as *mut _);
            let ctrl = HWND(lparam.0 as *mut _);
            ASK_PANEL.with(|cell| {
                if let Some(p) = cell.borrow().as_ref() {
                    SetTextColor(hdc, colorref(p.theme.pal.ink));
                    if ctrl == p.history_edit {
                        SetBkColor(hdc, colorref(p.theme.pal.card_bg));
                        return LRESULT(p.theme.card_brush.0 as isize);
                    }
                    SetBkColor(hdc, colorref(p.theme.pal.window_bg));
                    return LRESULT(p.theme.window_brush.0 as isize);
                }
                DefWindowProcW(hwnd, msg, wparam, lparam)
            })
        }
        WM_DRAWITEM => {
            let dis = &*(lparam.0 as *const DRAWITEMSTRUCT);
            ASK_PANEL.with(|cell| {
                if let Some(p) = cell.borrow().as_ref() {
                    let kind = match dis.CtlID as usize {
                        IDC_ASK_SEND | IDC_ASK_INSERT => ButtonKind::PrimaryCobalt,
                        _ => ButtonKind::GlassSecondary,
                    };
                    draw_owner_button(dis, kind, 0, p.theme.window_brush, &p.theme, p.dpi);
                }
            });
            LRESULT(1)
        }
        WM_PANEL_RENDER => {
            ASK_PANEL.with(|cell| {
                if let Some(p) = cell.borrow_mut().as_mut() {
                    p.thinking = wparam.0 != 0;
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

// ============================================================================
// 2. Silan v0.4 / v0.5 Dual-Sheet Settings Hub (`720 × 560` DIP)
// ============================================================================

pub fn open_settings_panel(state: Arc<ServerState>) {
    let created = SETTINGS_PANEL.with(|cell| cell.borrow().is_some());
    if !created {
        let hinst = unsafe { GetModuleHandleW(None).unwrap_or_default() };
        let cls = w!("SilanSettingsPanelWnd");
        let wc = WNDCLASSW {
            lpfnWndProc: Some(settings_wnd_proc),
            hInstance: hinst.into(),
            hCursor: unsafe { LoadCursorW(None, IDC_ARROW).unwrap_or_default() },
            lpszClassName: cls,
            ..Default::default()
        };
        unsafe {
            RegisterClassW(&wc);
        }
        let style = WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX | WS_CLIPCHILDREN;
        let hwnd = unsafe {
            CreateWindowExW(
                Default::default(),
                cls,
                w!("Silan 输入法 · 设置中心"),
                style,
                220,
                120,
                736,
                596,
                HWND::default(),
                None,
                hinst,
                None,
            )
            .unwrap_or_default()
        };
        let dpi = unsafe { GetDpiForWindow(hwnd).max(96) };
        let is_dark = crate::candidate_wnd::is_system_dark_mode();
        apply_window_icon(hwnd);
        apply_win11_backdrop(hwnd, is_dark, DWMSBT_MAINWINDOW);
        center_client_on_primary_monitor(hwnd, 716, 556, dpi, style, Default::default());

        let theme = ThemeResources::new(is_dark, dpi);
        let btn = WS_CHILD.0 | WS_VISIBLE.0 | WS_TABSTOP.0 | BS_OWNERDRAW;
        let btn_hidden = WS_CHILD.0 | WS_TABSTOP.0 | BS_OWNERDRAW;
        let lbl_hidden = WS_CHILD.0;
        let edt_hidden = WS_CHILD.0 | WS_TABSTOP.0 | ES_AUTOHSCROLL;

        // Left Sidebar Tab Buttons (always visible)
        let tab0 = create_ctrl(hwnd, w!("BUTTON"), "常规与输入", btn, 14, 96, 156, 36, IDC_TAB_GENERAL, dpi, theme.font_body);
        let tab1 = create_ctrl(hwnd, w!("BUTTON"), "外观与快捷键", btn, 14, 138, 156, 36, IDC_TAB_APPEARANCE, dpi, theme.font_body);
        let tab2 = create_ctrl(hwnd, w!("BUTTON"), "Silan 配对与 AI", btn, 14, 180, 156, 36, IDC_TAB_SILAN_AI, dpi, theme.font_body);
        let tab3 = create_ctrl(hwnd, w!("BUTTON"), "隐私与记忆", btn, 14, 222, 156, 36, IDC_TAB_PRIVACY, dpi, theme.font_body);

        // --- Tab 0: General & Input ---
        let sc_py = create_ctrl(hwnd, w!("BUTTON"), "全拼 (推荐)", btn_hidden, 220, 108, 132, 32, IDC_SET_SCHEMA_PINYIN, dpi, theme.font_body);
        let sc_fz = create_ctrl(hwnd, w!("BUTTON"), "全拼 · 模糊音", btn_hidden, 362, 108, 138, 32, IDC_SET_SCHEMA_FUZZY, dpi, theme.font_body);
        let sc_xh = create_ctrl(hwnd, w!("BUTTON"), "小鹤双拼", btn_hidden, 510, 108, 132, 32, IDC_SET_SCHEMA_XIAOHE, dpi, theme.font_body);

        let ly_hz = create_ctrl(hwnd, w!("BUTTON"), "横排候选栏", btn_hidden, 220, 178, 140, 32, IDC_SET_LAYOUT_HORIZ, dpi, theme.font_body);
        let ly_vt = create_ctrl(hwnd, w!("BUTTON"), "竖排候选栏", btn_hidden, 370, 178, 140, 32, IDC_SET_LAYOUT_VERT, dpi, theme.font_body);

        let shift_toggle = create_ctrl(hwnd, w!("BUTTON"), "单按 Shift 键快速切换中 / 英文", btn_hidden, 220, 226, 420, 30, IDC_SET_SHIFT_TOGGLE, dpi, theme.font_body);

        let redeploy_btn = create_ctrl(hwnd, w!("BUTTON"), "重新部署 Rime 词库", btn_hidden, 220, 344, 168, 34, IDC_SET_REDEPLOY_BTN, dpi, theme.font_body);
        let sync_dict_btn = create_ctrl(hwnd, w!("BUTTON"), "同步用户词典", btn_hidden, 400, 344, 148, 34, IDC_SET_SYNC_DICT_BTN, dpi, theme.font_body);

        let tab0_ctrls = vec![
            sc_py, sc_fz, sc_xh, ly_hz, ly_vt, shift_toggle, redeploy_btn, sync_dict_btn,
        ];

        // --- Tab 1: Appearance & Hotkeys ---
        let sk_glass = create_ctrl(hwnd, w!("BUTTON"), "液态玻璃 · Win11 Acrylic", btn_hidden, 220, 108, 210, 34, IDC_SET_SKIN_GLASS, dpi, theme.font_body);
        let sk_paper = create_ctrl(hwnd, w!("BUTTON"), "素笺浮键 · 瓷白 / 黑曜", btn_hidden, 442, 108, 210, 34, IDC_SET_SKIN_PAPER, dpi, theme.font_body);
        let open_ask_btn = create_ctrl(hwnd, w!("BUTTON"), "立即打开「问思兰」对话窗", btn_hidden, 220, 412, 210, 34, IDC_SET_OPEN_ASK_BTN, dpi, theme.font_heading);

        let tab1_ctrls = vec![sk_glass, sk_paper, open_ask_btn];

        // --- Tab 2: Silan v0.4/v0.5 Pairing & Standalone AI ---
        let silan_url = create_ctrl(hwnd, w!("EDIT"), "", edt_hidden, 326, 98, 348, 22, IDC_SET_SILAN_URL, dpi, theme.font_body);
        let pair_token = create_ctrl(hwnd, w!("EDIT"), "", edt_hidden, 326, 134, 348, 22, IDC_SET_PAIR_TOKEN, dpi, theme.font_body);
        let space_id = create_ctrl(hwnd, w!("EDIT"), "", edt_hidden, 326, 170, 212, 22, IDC_SET_SPACE_ID, dpi, theme.font_body);

        let pair_btn = create_ctrl(hwnd, w!("BUTTON"), "立即配对", btn_hidden, 220, 206, 104, 30, IDC_SET_PAIR_BTN, dpi, theme.font_heading);
        let health_btn = create_ctrl(hwnd, w!("BUTTON"), "健康检测", btn_hidden, 334, 206, 96, 30, IDC_SET_HEALTH_BTN, dpi, theme.font_body);
        let disconnect_btn = create_ctrl(hwnd, w!("BUTTON"), "断开连接", btn_hidden, 440, 206, 96, 30, IDC_SET_DISCONNECT_BTN, dpi, theme.font_body);
        let pair_summary = create_ctrl(hwnd, w!("STATIC"), "", lbl_hidden, 220, 244, 456, 20, IDC_SET_PAIR_SUMMARY, dpi, theme.font_small);

        let oai_url = create_ctrl(hwnd, w!("EDIT"), "", edt_hidden, 326, 324, 348, 22, IDC_SET_OAI_URL, dpi, theme.font_body);
        let oai_key = create_ctrl(hwnd, w!("EDIT"), "", edt_hidden | ES_PASSWORD, 326, 360, 348, 22, IDC_SET_OAI_KEY, dpi, theme.font_body);
        let oai_model = create_ctrl(hwnd, w!("EDIT"), "", edt_hidden, 326, 396, 152, 22, IDC_SET_OAI_MODEL, dpi, theme.font_body);
        let oai_fast = create_ctrl(hwnd, w!("EDIT"), "", edt_hidden, 522, 396, 152, 22, IDC_SET_OAI_FAST_MODEL, dpi, theme.font_body);
        let polish_toggle = create_ctrl(hwnd, w!("BUTTON"), "语音成文后自动 AI 润色 (Alt+V 全局语音)", btn_hidden, 220, 434, 450, 28, IDC_SET_POLISH_TOGGLE, dpi, theme.font_body);

        let tab2_ctrls = vec![
            silan_url,
            pair_token,
            space_id,
            pair_btn,
            health_btn,
            disconnect_btn,
            pair_summary,
            oai_url,
            oai_key,
            oai_model,
            oai_fast,
            polish_toggle,
        ];

        // --- Tab 3: Privacy & Memory ---
        let sync_toggle = create_ctrl(hwnd, w!("BUTTON"), "同步非敏感打字句子到已配对的 Silan 记忆", btn_hidden, 220, 98, 450, 28, IDC_SET_SYNC_TOGGLE, dpi, theme.font_body);
        let appname_toggle = create_ctrl(hwnd, w!("BUTTON"), "同步事件时附带当前应用进程名（便于上下文理解）", btn_hidden, 220, 134, 450, 28, IDC_SET_APPNAME_TOGGLE, dpi, theme.font_body);

        let del_24h_btn = create_ctrl(hwnd, w!("BUTTON"), "清理近 24 小时云端记录", btn_hidden, 220, 258, 186, 34, IDC_SET_DEL_24H_BTN, dpi, theme.font_body);
        let del_all_btn = create_ctrl(hwnd, w!("BUTTON"), "彻底遗忘全部云端记录", btn_hidden, 420, 258, 186, 34, IDC_SET_DEL_ALL_BTN, dpi, theme.font_body);

        let open_dir_btn = create_ctrl(hwnd, w!("BUTTON"), "打开本地配置与日志目录", btn_hidden, 220, 384, 196, 34, IDC_SET_OPEN_DIR_BTN, dpi, theme.font_body);

        let tab3_ctrls = vec![
            sync_toggle,
            appname_toggle,
            del_24h_btn,
            del_all_btn,
            open_dir_btn,
        ];

        // Persistent Footer Bar
        let status_lbl = create_ctrl(
            hwnd,
            w!("STATIC"),
            "就绪",
            WS_CHILD.0 | WS_VISIBLE.0,
            208,
            512,
            356,
            22,
            IDC_SET_STATUS,
            dpi,
            theme.font_small,
        );
        let _ = create_ctrl(hwnd, w!("BUTTON"), "保存设置", btn, 580, 504, 114, 36, IDC_SET_SAVE_BTN, dpi, theme.font_heading);

        SETTINGS_PANEL.with(|cell| {
            *cell.borrow_mut() = Some(SettingsPanelState {
                hwnd,
                dpi,
                theme,
                active_tab: 0,
                tab_controls: [tab0_ctrls, tab1_ctrls, tab2_ctrls, tab3_ctrls],
                schema_btns: [sc_py, sc_fz, sc_xh],
                layout_btns: [ly_hz, ly_vt],
                shift_toggle,
                skin_btns: [sk_glass, sk_paper],
                silan_url,
                pair_token,
                space_id,
                pair_summary,
                oai_url,
                oai_key,
                oai_model,
                oai_fast,
                polish_toggle,
                sync_toggle,
                appname_toggle,
                status_lbl,
                status_tone: StatusTone::Neutral,
                tab_btns: [tab0, tab1, tab2, tab3],
                pending_async: Arc::new(Mutex::new(None)),
                state: state.clone(),
            });
        });
    }

    SETTINGS_PANEL.with(|cell| {
        if let Some(p) = cell.borrow_mut().as_mut() {
            let is_dark = crate::candidate_wnd::is_system_dark_mode();
            if p.theme.is_dark != is_dark {
                p.theme = ThemeResources::new(is_dark, p.dpi);
                apply_win11_backdrop(p.hwnd, is_dark, DWMSBT_MAINWINDOW);
            }
            populate_settings_fields(p);
            switch_settings_tab(p, p.active_tab);
            unsafe {
                let _ = ShowWindow(p.hwnd, SW_RESTORE);
                let _ = ShowWindow(p.hwnd, SW_SHOW);
                let _ = SetForegroundWindow(p.hwnd);
                let _ = InvalidateRect(p.hwnd, None, true);
            }
        }
    });
}

fn populate_settings_fields(p: &mut SettingsPanelState) {
    let cfg = p.state.config.lock().unwrap().clone();
    let secrets = p.state.secrets.lock().unwrap().clone();
    set_control_text(p.silan_url, &cfg.silan_server_url);
    set_control_text(p.space_id, &cfg.silan_space_id);
    set_control_text(p.oai_url, &cfg.openai_base_url);
    set_control_text(p.oai_key, &secrets.openai_api_key);
    set_control_text(p.oai_model, &cfg.openai_model);
    set_control_text(p.oai_fast, &cfg.openai_fast_model);
    refresh_pairing_summary(p);
}

fn refresh_pairing_summary(p: &mut SettingsPanelState) {
    let cfg = p.state.config.lock().unwrap().clone();
    let summary = if cfg.is_silan_paired() {
        let space_note = if !cfg.silan_allowed_space_ids.is_empty() {
            format!(" · spaces={}", cfg.silan_allowed_space_ids.join(","))
        } else {
            String::new()
        };
        format!(
            "已配对 · device={} · epoch={} · ime-m5{}",
            cfg.silan_device_id, cfg.silan_authority_epoch, space_note
        )
    } else {
        "未配对 Silan 后端（可纯离线打字，或在下方配置独立模型）".to_string()
    };
    set_control_text(p.pair_summary, &summary);
    if cfg.is_silan_paired() {
        set_settings_status(
            p,
            &format!("已连接 Silan ({})", cfg.silan_server_url),
            StatusTone::Ok,
        );
    } else {
        set_settings_status(p, "就绪 · 独立离线输入模式", StatusTone::Neutral);
    }
}

fn set_settings_status(p: &mut SettingsPanelState, text: &str, tone: StatusTone) {
    p.status_tone = tone;
    set_control_text(p.status_lbl, text);
    unsafe {
        let _ = InvalidateRect(p.status_lbl, None, true);
    }
}

fn switch_settings_tab(p: &mut SettingsPanelState, tab: usize) {
    p.active_tab = tab.min(3);
    unsafe {
        for (idx, group) in p.tab_controls.iter().enumerate() {
            let cmd = if idx == p.active_tab { SW_SHOW } else { SW_HIDE };
            for &h in group {
                let _ = ShowWindow(h, cmd);
            }
        }
        for &tb in &p.tab_btns {
            let _ = InvalidateRect(tb, None, true);
        }
        let _ = InvalidateRect(p.hwnd, None, true);
    }
}

fn post_async_settings_result(
    hwnd_raw: isize,
    slot: &Arc<Mutex<Option<(String, StatusTone, bool)>>>,
    msg: String,
    tone: StatusTone,
    refresh_fields: bool,
) {
    *slot.lock().unwrap() = Some((msg, tone, refresh_fields));
    unsafe {
        let _ = PostMessageW(
            HWND(hwnd_raw as *mut _),
            WM_SETTINGS_ASYNC_DONE,
            WPARAM(0),
            LPARAM(0),
        );
    }
}

unsafe fn paint_settings_hub(hdc: HDC, p: &SettingsPanelState) {
    let dpi = p.dpi;
    let pal = &p.theme.pal;
    let mut rc = RECT::default();
    let _ = GetClientRect(p.hwnd, &mut rc);

    // 1. Right main sheet background
    let _ = FillRect(hdc, &rc, p.theme.window_brush);

    // 2. Left sidebar sheet (`184` DIP wide)
    let sidebar_w = scale(184, dpi);
    let sidebar_rc = RECT {
        left: 0,
        top: 0,
        right: sidebar_w,
        bottom: rc.bottom,
    };
    let _ = FillRect(hdc, &sidebar_rc, p.theme.sidebar_brush);

    // Crisp 1px vertical divider between sidebar & content sheet
    let div_pen = CreatePen(PS_SOLID, 1, colorref(blend_rgba(pal.divider, pal.window_bg)));
    let old_pen = SelectObject(hdc, HGDIOBJ(div_pen.0));
    let _ = MoveToEx(hdc, sidebar_w, 0, None);
    let _ = LineTo(hdc, sidebar_w, rc.bottom);

    // Persistent footer top divider on content side
    let footer_y = scale(492, dpi);
    let _ = MoveToEx(hdc, sidebar_w, footer_y, None);
    let _ = LineTo(hdc, rc.right, footer_y);
    SelectObject(hdc, old_pen);
    let _ = DeleteObject(HGDIOBJ(div_pen.0));

    // Sidebar brand header: Silan Canon C-B cobalt squircle + title + version pill
    draw_cobalt_emblem(hdc, scale(20, dpi), scale(24, dpi), scale(28, dpi), pal);
    draw_text_line(
        hdc,
        "Silan 输入法",
        RECT {
            left: scale(58, dpi),
            top: scale(20, dpi),
            right: scale(176, dpi),
            bottom: scale(42, dpi),
        },
        p.theme.font_heading,
        pal.ink,
        DT_LEFT.0 | DT_VCENTER.0 | DT_SINGLELINE.0,
    );
    draw_text_line(
        hdc,
        &format!("v{} · ime-m5", silan_ime_core::VERSION),
        RECT {
            left: scale(58, dpi),
            top: scale(41, dpi),
            right: scale(176, dpi),
            bottom: scale(58, dpi),
        },
        p.theme.font_small,
        pal.ink_muted,
        DT_LEFT.0 | DT_VCENTER.0 | DT_SINGLELINE.0,
    );

    // Sidebar bottom sovereignty badge
    draw_text_line(
        hdc,
        "Silan v0.4 / v0.5",
        RECT {
            left: scale(20, dpi),
            top: scale(504, dpi),
            right: scale(172, dpi),
            bottom: scale(522, dpi),
        },
        p.theme.font_small,
        pal.ink_muted,
        DT_LEFT.0 | DT_VCENTER.0 | DT_SINGLELINE.0,
    );
    draw_text_line(
        hdc,
        "DPoP + DPAPI 加密",
        RECT {
            left: scale(20, dpi),
            top: scale(522, dpi),
            right: scale(172, dpi),
            bottom: scale(540, dpi),
        },
        p.theme.font_small,
        pal.ink_muted,
        DT_LEFT.0 | DT_VCENTER.0 | DT_SINGLELINE.0,
    );

    // Helper closures for right content sheet cards & field frames
    let draw_card = |x: i32, y: i32, w: i32, h: i32, title: &str| {
        draw_round_box(
            hdc,
            RECT {
                left: scale(x, dpi),
                top: scale(y, dpi),
                right: scale(x + w, dpi),
                bottom: scale(y + h, dpi),
            },
            scale(10, dpi),
            pal.card_bg,
            Some(pal.card_border),
        );
        draw_text_line(
            hdc,
            title,
            RECT {
                left: scale(x + 16, dpi),
                top: scale(y + 12, dpi),
                right: scale(x + w - 16, dpi),
                bottom: scale(y + 34, dpi),
            },
            p.theme.font_heading,
            pal.ink,
            DT_LEFT.0 | DT_VCENTER.0 | DT_SINGLELINE.0,
        );
    };

    let draw_field_frame = |x: i32, y: i32, w: i32, h: i32| {
        draw_round_box(
            hdc,
            RECT {
                left: scale(x, dpi),
                top: scale(y, dpi),
                right: scale(x + w, dpi),
                bottom: scale(y + h, dpi),
            },
            scale(6, dpi),
            pal.field_bg,
            Some(pal.card_border),
        );
    };

    let draw_label = |x: i32, y: i32, w: i32, h: i32, text: &str, muted: bool| {
        draw_text_line(
            hdc,
            text,
            RECT {
                left: scale(x, dpi),
                top: scale(y, dpi),
                right: scale(x + w, dpi),
                bottom: scale(y + h, dpi),
            },
            if muted { p.theme.font_small } else { p.theme.font_body },
            if muted { pal.ink_muted } else { pal.ink_secondary },
            DT_LEFT.0 | DT_VCENTER.0 | DT_SINGLELINE.0,
        );
    };

    let header_title = match p.active_tab {
        0 => "常规与输入",
        1 => "外观与快捷键",
        2 => "Silan 配对与 AI",
        _ => "隐私与记忆",
    };
    draw_text_line(
        hdc,
        header_title,
        RECT {
            left: scale(206, dpi),
            top: scale(20, dpi),
            right: scale(690, dpi),
            bottom: scale(48, dpi),
        },
        p.theme.font_title,
        pal.ink,
        DT_LEFT.0 | DT_VCENTER.0 | DT_SINGLELINE.0,
    );

    match p.active_tab {
        0 => {
            draw_card(204, 58, 492, 214, "输入方案与候选栏");
            draw_label(220, 86, 200, 20, "拼音 / 双拼方案", true);
            draw_label(220, 154, 200, 20, "候选窗排版方向", true);

            draw_card(204, 286, 492, 114, "Rime 本地词库维护");
            draw_label(
                220,
                318,
                460,
                20,
                "内置 librime v1.19.0 + 雾凇词库，零网络等待、毫秒级本地出词",
                true,
            );
        }
        1 => {
            draw_card(204, 58, 492, 128, "界面材质与配色");
            draw_label(220, 86, 300, 20, "候选窗与面板皮肤", true);
            draw_label(
                220,
                152,
                460,
                20,
                "自动跟随 Windows 11 深色 / 浅色模式 · 勿忘我钴蓝点缀",
                true,
            );

            draw_card(204, 200, 492, 264, "全局快捷键");
            let rows = [
                ("Win + Space", "切换至 Silan 输入法"),
                ("Shift（单按）", "快速切换中文 / 英文模式"),
                ("Ctrl + Shift + Space", "唤起「问思兰」多轮对话窗"),
                ("Ctrl + Shift + R", "改写当前选中文本（润色 / 翻译 / 精简）"),
                ("Alt + V", "开始 / 结束全局语音成文"),
            ];
            for (i, (key, desc)) in rows.iter().enumerate() {
                let y = 240 + (i as i32) * 32;
                draw_round_box(
                    hdc,
                    RECT {
                        left: scale(220, dpi),
                        top: scale(y, dpi),
                        right: scale(372, dpi),
                        bottom: scale(y + 24, dpi),
                    },
                    scale(5, dpi),
                    pal.field_bg,
                    Some(pal.card_border),
                );
                draw_text_line(
                    hdc,
                    key,
                    RECT {
                        left: scale(228, dpi),
                        top: scale(y, dpi),
                        right: scale(366, dpi),
                        bottom: scale(y + 24, dpi),
                    },
                    p.theme.font_small,
                    pal.accent,
                    DT_LEFT.0 | DT_VCENTER.0 | DT_SINGLELINE.0,
                );
                draw_label(384, y, 296, 24, desc, false);
            }
        }
        2 => {
            draw_card(204, 58, 492, 218, "配对自己的 Silan 后端 (v0.4 / v0.5 · DPoP)");
            draw_label(220, 96, 98, 26, "地址 / 配对链接", false);
            draw_field_frame(320, 94, 360, 28);
            draw_label(220, 132, 98, 26, "一次性配对码", false);
            draw_field_frame(320, 130, 360, 28);
            draw_label(220, 168, 98, 26, "Space ID (可选)", false);
            draw_field_frame(320, 166, 224, 28);
            draw_label(552, 168, 130, 26, "粘贴 pairUrl 自动拆分", true);

            draw_card(204, 288, 492, 188, "独立模型 · OpenAI 兼容接口（未配对 Silan 时使用）");
            draw_label(220, 322, 98, 26, "Base URL", false);
            draw_field_frame(320, 320, 360, 28);
            draw_label(220, 358, 98, 26, "API Key", false);
            draw_field_frame(320, 356, 360, 28);
            draw_label(220, 394, 98, 26, "主模型", false);
            draw_field_frame(320, 392, 164, 28);
            draw_label(490, 394, 32, 26, "快模", false);
            draw_field_frame(516, 392, 164, 28);
        }
        _ => {
            draw_card(204, 58, 492, 140, "隐私与打字数据边界");
            draw_label(
                220,
                168,
                460,
                22,
                "密码输入框与 1Password / KeePass / Bitwarden 等应用自动硬屏蔽，永不记录",
                true,
            );

            draw_card(204, 212, 492, 102, "云端记忆清理 (彻底遗忘)");
            draw_label(
                220,
                238,
                460,
                18,
                "直接调用 DELETE /api/ime/events?range=24h|all 撤销或清除已同步事件",
                true,
            );

            draw_card(204, 328, 492, 114, "本地数据与版本信息");
            draw_label(
                220,
                358,
                460,
                20,
                &format!(
                    "Silan IME v{} · 协议 ime-m5 (兼容 Silan v0.4 / v0.5) · 凭据由 DPAPI 加密",
                    silan_ime_core::VERSION
                ),
                true,
            );
        }
    }
}

unsafe extern "system" fn settings_wnd_proc(
    hwnd: HWND,
    msg: u32,
    wparam: WPARAM,
    lparam: LPARAM,
) -> LRESULT {
    match msg {
        WM_ERASEBKGND => LRESULT(1),
        WM_PAINT => {
            let mut ps = PAINTSTRUCT::default();
            let hdc = BeginPaint(hwnd, &mut ps);
            SETTINGS_PANEL.with(|cell| {
                if let Some(p) = cell.borrow().as_ref() {
                    paint_settings_hub(hdc, p);
                }
            });
            let _ = EndPaint(hwnd, &ps);
            LRESULT(0)
        }
        WM_CTLCOLOREDIT => {
            let hdc = HDC(wparam.0 as *mut _);
            SETTINGS_PANEL.with(|cell| {
                if let Some(p) = cell.borrow().as_ref() {
                    SetTextColor(hdc, colorref(p.theme.pal.ink));
                    SetBkColor(hdc, colorref(p.theme.pal.field_bg));
                    return LRESULT(p.theme.field_brush.0 as isize);
                }
                DefWindowProcW(hwnd, msg, wparam, lparam)
            })
        }
        WM_CTLCOLORSTATIC | WM_CTLCOLORBTN => {
            let hdc = HDC(wparam.0 as *mut _);
            let ctrl = HWND(lparam.0 as *mut _);
            SETTINGS_PANEL.with(|cell| {
                if let Some(p) = cell.borrow().as_ref() {
                    if ctrl == p.status_lbl {
                        let col = match p.status_tone {
                            StatusTone::Ok => p.theme.pal.status_ok,
                            StatusTone::Err => p.theme.pal.status_err,
                            StatusTone::Neutral => p.theme.pal.ink_secondary,
                        };
                        SetTextColor(hdc, colorref(col));
                        SetBkColor(hdc, colorref(p.theme.pal.window_bg));
                        return LRESULT(p.theme.window_brush.0 as isize);
                    }
                    if ctrl == p.pair_summary {
                        let paired = p.state.config.lock().unwrap().is_silan_paired();
                        let col = if paired {
                            p.theme.pal.status_ok
                        } else {
                            p.theme.pal.ink_muted
                        };
                        SetTextColor(hdc, colorref(col));
                        SetBkColor(hdc, colorref(p.theme.pal.card_bg));
                        return LRESULT(p.theme.card_brush.0 as isize);
                    }
                    SetTextColor(hdc, colorref(p.theme.pal.ink_secondary));
                    SetBkColor(hdc, colorref(p.theme.pal.card_bg));
                    return LRESULT(p.theme.card_brush.0 as isize);
                }
                DefWindowProcW(hwnd, msg, wparam, lparam)
            })
        }
        WM_DRAWITEM => {
            let dis = &*(lparam.0 as *const DRAWITEMSTRUCT);
            SETTINGS_PANEL.with(|cell| {
                if let Some(p) = cell.borrow().as_ref() {
                    let cfg = p.state.config.lock().unwrap();
                    let kind = match dis.CtlID as usize {
                        IDC_TAB_GENERAL => ButtonKind::SidebarTab { tab_idx: 0 },
                        IDC_TAB_APPEARANCE => ButtonKind::SidebarTab { tab_idx: 1 },
                        IDC_TAB_SILAN_AI => ButtonKind::SidebarTab { tab_idx: 2 },
                        IDC_TAB_PRIVACY => ButtonKind::SidebarTab { tab_idx: 3 },
                        IDC_SET_SCHEMA_PINYIN => ButtonKind::ChoicePill {
                            active: cfg.schema_id == SCHEMA_PINYIN,
                        },
                        IDC_SET_SCHEMA_FUZZY => ButtonKind::ChoicePill {
                            active: cfg.schema_id == SCHEMA_PINYIN_FUZZY,
                        },
                        IDC_SET_SCHEMA_XIAOHE => ButtonKind::ChoicePill {
                            active: cfg.schema_id == SCHEMA_SHUANGPIN_XIAOHE,
                        },
                        IDC_SET_LAYOUT_HORIZ => ButtonKind::ChoicePill {
                            active: cfg.horizontal_candidates,
                        },
                        IDC_SET_LAYOUT_VERT => ButtonKind::ChoicePill {
                            active: !cfg.horizontal_candidates,
                        },
                        IDC_SET_SKIN_GLASS => ButtonKind::ChoicePill {
                            active: cfg.skin == SkinId::LiquidGlass,
                        },
                        IDC_SET_SKIN_PAPER => ButtonKind::ChoicePill {
                            active: cfg.skin == SkinId::PaperElevated,
                        },
                        IDC_SET_SHIFT_TOGGLE => ButtonKind::ToggleSwitch {
                            checked: cfg.shift_toggles_ascii,
                        },
                        IDC_SET_POLISH_TOGGLE => ButtonKind::ToggleSwitch {
                            checked: cfg.voice_auto_polish,
                        },
                        IDC_SET_SYNC_TOGGLE => ButtonKind::ToggleSwitch {
                            checked: cfg.silan_typing_sync_enabled,
                        },
                        IDC_SET_APPNAME_TOGGLE => ButtonKind::ToggleSwitch {
                            checked: cfg.silan_include_app_name,
                        },
                        IDC_SET_SAVE_BTN | IDC_SET_PAIR_BTN | IDC_SET_OPEN_ASK_BTN => {
                            ButtonKind::PrimaryCobalt
                        }
                        IDC_SET_DISCONNECT_BTN | IDC_SET_DEL_ALL_BTN => ButtonKind::Destructive,
                        _ => ButtonKind::GlassSecondary,
                    };
                    drop(cfg);
                    let bg_brush = match dis.CtlID as usize {
                        IDC_TAB_GENERAL | IDC_TAB_APPEARANCE | IDC_TAB_SILAN_AI | IDC_TAB_PRIVACY => {
                            p.theme.sidebar_brush
                        }
                        IDC_SET_SAVE_BTN => p.theme.window_brush,
                        _ => p.theme.card_brush,
                    };
                    draw_owner_button(dis, kind, p.active_tab, bg_brush, &p.theme, p.dpi);
                }
            });
            LRESULT(1)
        }
        WM_SETTINGS_ASYNC_DONE => {
            SETTINGS_PANEL.with(|cell| {
                if let Some(p) = cell.borrow_mut().as_mut() {
                    let result = p.pending_async.lock().unwrap().take();
                    if let Some((msg_text, tone, refresh)) = result {
                        if refresh {
                            populate_settings_fields(p);
                            set_control_text(p.pair_token, "");
                        }
                        set_settings_status(p, &msg_text, tone);
                        let _ = InvalidateRect(p.hwnd, None, true);
                    }
                }
            });
            LRESULT(0)
        }
        WM_COMMAND => {
            let id = (wparam.0 & 0xFFFF) as usize;
            let mut open_ask_after: Option<Arc<ServerState>> = None;
            SETTINGS_PANEL.with(|cell| {
                let mut binding = cell.borrow_mut();
                let Some(p) = binding.as_mut() else {
                    return;
                };
                match id {
                    IDC_TAB_GENERAL => switch_settings_tab(p, 0),
                    IDC_TAB_APPEARANCE => switch_settings_tab(p, 1),
                    IDC_TAB_SILAN_AI => switch_settings_tab(p, 2),
                    IDC_TAB_PRIVACY => switch_settings_tab(p, 3),

                    IDC_SET_SCHEMA_PINYIN | IDC_SET_SCHEMA_FUZZY | IDC_SET_SCHEMA_XIAOHE => {
                        let schema = match id {
                            IDC_SET_SCHEMA_FUZZY => SCHEMA_PINYIN_FUZZY,
                            IDC_SET_SCHEMA_XIAOHE => SCHEMA_SHUANGPIN_XIAOHE,
                            _ => SCHEMA_PINYIN,
                        };
                        p.state.update_config_and_secrets(|cfg, _| {
                            cfg.schema_id = schema.to_string();
                        });
                        if let Some(engine) = p.state.rime.lock().unwrap().as_mut() {
                            engine.set_active_schema(schema);
                        }
                        for &b in &p.schema_btns {
                            let _ = InvalidateRect(b, None, true);
                        }
                        set_settings_status(p, &format!("已切换输入方案：{schema}"), StatusTone::Ok);
                    }
                    IDC_SET_LAYOUT_HORIZ | IDC_SET_LAYOUT_VERT => {
                        let horiz = id == IDC_SET_LAYOUT_HORIZ;
                        p.state.update_config_and_secrets(|cfg, _| {
                            cfg.horizontal_candidates = horiz;
                        });
                        for &b in &p.layout_btns {
                            let _ = InvalidateRect(b, None, true);
                        }
                        set_settings_status(
                            p,
                            if horiz { "已切换为横排候选栏" } else { "已切换为竖排候选栏" },
                            StatusTone::Ok,
                        );
                    }
                    IDC_SET_SHIFT_TOGGLE => {
                        let mut new_val = false;
                        p.state.update_config_and_secrets(|cfg, _| {
                            cfg.shift_toggles_ascii = !cfg.shift_toggles_ascii;
                            new_val = cfg.shift_toggles_ascii;
                        });
                        let _ = InvalidateRect(p.shift_toggle, None, true);
                        set_settings_status(
                            p,
                            if new_val {
                                "已开启：单按 Shift 切换中/英文"
                            } else {
                                "已关闭：单按 Shift 切换中/英文"
                            },
                            StatusTone::Ok,
                        );
                    }
                    IDC_SET_REDEPLOY_BTN => {
                        let ok = if let Some(engine) = p.state.rime.lock().unwrap().as_mut() {
                            engine.redeploy();
                            true
                        } else {
                            false
                        };
                        if ok {
                            set_settings_status(p, "Rime 词库已重新部署", StatusTone::Ok);
                        } else {
                            set_settings_status(p, "Rime 引擎尚未就绪", StatusTone::Err);
                        }
                    }
                    IDC_SET_SYNC_DICT_BTN => {
                        let ok = if let Some(engine) = p.state.rime.lock().unwrap().as_mut() {
                            engine.sync_user_data();
                            true
                        } else {
                            false
                        };
                        if ok {
                            set_settings_status(p, "Rime 用户词典已同步保存", StatusTone::Ok);
                        } else {
                            set_settings_status(p, "Rime 引擎尚未就绪", StatusTone::Err);
                        }
                    }
                    IDC_SET_SKIN_GLASS | IDC_SET_SKIN_PAPER => {
                        let skin = if id == IDC_SET_SKIN_GLASS {
                            SkinId::LiquidGlass
                        } else {
                            SkinId::PaperElevated
                        };
                        p.state.update_config_and_secrets(|cfg, _| {
                            cfg.skin = skin;
                        });
                        for &b in &p.skin_btns {
                            let _ = InvalidateRect(b, None, true);
                        }
                        set_settings_status(
                            p,
                            if skin == SkinId::LiquidGlass {
                                "外观已切换为液态玻璃 (Win11 Acrylic)"
                            } else {
                                "外观已切换为素笺浮键"
                            },
                            StatusTone::Ok,
                        );
                    }
                    IDC_SET_OPEN_ASK_BTN => {
                        open_ask_after = Some(p.state.clone());
                    }
                    IDC_SET_POLISH_TOGGLE => {
                        let mut v = false;
                        p.state.update_config_and_secrets(|cfg, _| {
                            cfg.voice_auto_polish = !cfg.voice_auto_polish;
                            v = cfg.voice_auto_polish;
                        });
                        let _ = InvalidateRect(p.polish_toggle, None, true);
                        set_settings_status(
                            p,
                            if v { "语音成文自动 AI 润色已开启" } else { "语音成文自动 AI 润色已关闭" },
                            StatusTone::Ok,
                        );
                    }
                    IDC_SET_SYNC_TOGGLE => {
                        let mut v = false;
                        p.state.update_config_and_secrets(|cfg, _| {
                            cfg.silan_typing_sync_enabled = !cfg.silan_typing_sync_enabled;
                            v = cfg.silan_typing_sync_enabled;
                        });
                        let _ = InvalidateRect(p.sync_toggle, None, true);
                        set_settings_status(
                            p,
                            if v { "已开启非敏感打字数据同步" } else { "已关闭打字数据同步" },
                            StatusTone::Ok,
                        );
                    }
                    IDC_SET_APPNAME_TOGGLE => {
                        let mut v = false;
                        p.state.update_config_and_secrets(|cfg, _| {
                            cfg.silan_include_app_name = !cfg.silan_include_app_name;
                            v = cfg.silan_include_app_name;
                        });
                        let _ = InvalidateRect(p.appname_toggle, None, true);
                        set_settings_status(
                            p,
                            if v { "已开启：同步事件附带应用名" } else { "已关闭：同步事件不附带应用名" },
                            StatusTone::Ok,
                        );
                    }
                    IDC_SET_SAVE_BTN => {
                        let raw_silan = get_control_text(p.silan_url).trim().to_string();
                        let silan_url = parse_pair_url(&raw_silan)
                            .map(|(origin, _)| origin)
                            .unwrap_or(raw_silan);
                        let space_id = get_control_text(p.space_id).trim().to_string();
                        let oai_url = get_control_text(p.oai_url).trim().to_string();
                        let oai_key = get_control_text(p.oai_key).trim().to_string();
                        let oai_model = get_control_text(p.oai_model).trim().to_string();
                        let oai_fast = get_control_text(p.oai_fast).trim().to_string();
                        p.state.update_config_and_secrets(|cfg, secrets| {
                            cfg.silan_server_url = silan_url.clone();
                            cfg.silan_space_id = space_id;
                            cfg.openai_base_url = oai_url;
                            cfg.openai_model = oai_model;
                            cfg.openai_fast_model = oai_fast;
                            secrets.openai_api_key = oai_key;
                        });
                        set_control_text(p.silan_url, &silan_url);
                        set_settings_status(p, "所有设置已保存（凭据经 Windows DPAPI 加密）", StatusTone::Ok);
                    }
                    IDC_SET_PAIR_BTN => {
                        let raw_url = get_control_text(p.silan_url).trim().to_string();
                        let raw_tok = get_control_text(p.pair_token).trim().to_string();
                        let space_id = get_control_text(p.space_id).trim().to_string();

                        // Support pasting full Silan v0.4/v0.5 pairUrl into either input box
                        let (server, tok) = if let Some((origin, parsed_tok)) =
                            parse_pair_url(&raw_url).or_else(|| parse_pair_url(&raw_tok))
                        {
                            (origin, parsed_tok)
                        } else {
                            (raw_url, raw_tok)
                        };

                        if server.is_empty() || tok.is_empty() {
                            set_settings_status(
                                p,
                                "请填写 Silan 地址与配对码，或直接粘贴完整 pairUrl",
                                StatusTone::Err,
                            );
                            return;
                        }
                        set_settings_status(p, "正在与 Silan 后端完成 DPoP 配对…", StatusTone::Neutral);
                        let state = p.state.clone();
                        let slot = p.pending_async.clone();
                        let hwnd_raw = p.hwnd.0 as isize;
                        std::thread::spawn(move || {
                            let signer = state.ensure_dpop_signer();
                            let label = format!(
                                "Silan Windows IME ({})",
                                std::env::var("COMPUTERNAME").unwrap_or_else(|_| "PC".into())
                            );
                            match exchange_pairing_token(&server, &tok, &label, &signer) {
                                Ok(grant) => {
                                    let dev = grant.device_id.clone().unwrap_or_default();
                                    let default_space = if space_id.is_empty()
                                        && grant.allowed_space_ids.len() == 1
                                    {
                                        grant.allowed_space_ids[0].clone()
                                    } else {
                                        space_id
                                    };
                                    state.update_config_and_secrets(|cfg, secrets| {
                                        cfg.silan_server_url = server.clone();
                                        cfg.silan_device_id = grant.device_id.unwrap_or_default();
                                        cfg.silan_compartment_id =
                                            grant.compartment_id.unwrap_or_default();
                                        cfg.silan_allowed_space_ids = grant.allowed_space_ids;
                                        cfg.silan_space_id = default_space;
                                        cfg.silan_authority_epoch = grant.authority_epoch;
                                        cfg.silan_scopes = grant.scopes;
                                        cfg.silan_access_expires_at_ms = grant.access_expires_at_ms;
                                        cfg.silan_renewal_expires_at_ms =
                                            grant.renewal_expires_at_ms;
                                        secrets.silan_access_token = grant.access_token;
                                        if let Some(rt) = grant.refresh_token {
                                            secrets.silan_refresh_token = rt;
                                        }
                                    });
                                    post_async_settings_result(
                                        hwnd_raw,
                                        &slot,
                                        format!("配对成功 · device={dev}"),
                                        StatusTone::Ok,
                                        true,
                                    );
                                }
                                Err(e) => {
                                    post_async_settings_result(
                                        hwnd_raw,
                                        &slot,
                                        format!("配对失败：{e}"),
                                        StatusTone::Err,
                                        false,
                                    );
                                }
                            }
                        });
                    }
                    IDC_SET_HEALTH_BTN => {
                        set_settings_status(p, "正在检测 Silan 后端连接状态…", StatusTone::Neutral);
                        let state = p.state.clone();
                        let slot = p.pending_async.clone();
                        let hwnd_raw = p.hwnd.0 as isize;
                        std::thread::spawn(move || {
                            let (cfg, secrets, signer) = state.snapshot_ai_context();
                            let Some(s) = signer else {
                                post_async_settings_result(
                                    hwnd_raw,
                                    &slot,
                                    "尚未配对 Silan 后端".into(),
                                    StatusTone::Err,
                                    false,
                                );
                                return;
                            };
                            match check_health(&cfg.silan_server_url, &secrets.silan_access_token, &s) {
                                Ok(h) => {
                                    state.update_config_and_secrets(|c, _| {
                                        c.silan_authority_epoch = h.authority_epoch;
                                        if !h.scopes.is_empty() {
                                            c.silan_scopes = h.scopes.clone();
                                        }
                                    });
                                    post_async_settings_result(
                                        hwnd_raw,
                                        &slot,
                                        format!(
                                            "连接正常 · {} · epoch={} · scopes={}",
                                            h.protocol_version,
                                            h.authority_epoch,
                                            h.scopes.join(" ")
                                        ),
                                        StatusTone::Ok,
                                        true,
                                    );
                                }
                                Err(e) => {
                                    post_async_settings_result(
                                        hwnd_raw,
                                        &slot,
                                        format!("健康检测失败：{e}"),
                                        StatusTone::Err,
                                        false,
                                    );
                                }
                            }
                        });
                    }
                    IDC_SET_DISCONNECT_BTN => {
                        let is_paired = p.state.config.lock().unwrap().is_silan_paired();
                        if !is_paired {
                            set_settings_status(p, "当前未配对 Silan 后端", StatusTone::Neutral);
                            return;
                        }
                        let prompt = to_wide("确定断开与当前 Silan 后端的配对吗？\n本地离线输入不受影响。");
                        let title = to_wide("断开 Silan 连接");
                        if MessageBoxW(
                            p.hwnd,
                            PCWSTR(prompt.as_ptr()),
                            PCWSTR(title.as_ptr()),
                            MB_YESNO | MB_ICONWARNING,
                        ) != IDYES
                        {
                            return;
                        }
                        set_settings_status(p, "正在安全断开 Silan 配对…", StatusTone::Neutral);
                        let state = p.state.clone();
                        let slot = p.pending_async.clone();
                        let hwnd_raw = p.hwnd.0 as isize;
                        std::thread::spawn(move || {
                            let (cfg, secrets, signer) = state.snapshot_ai_context();
                            if let Some(s) = signer {
                                let _ = disconnect(
                                    &cfg.silan_server_url,
                                    &secrets.silan_access_token,
                                    &cfg.silan_device_id,
                                    false,
                                    &s,
                                );
                            }
                            state.update_config_and_secrets(|c, sec| {
                                c.silan_device_id.clear();
                                c.silan_compartment_id.clear();
                                c.silan_allowed_space_ids.clear();
                                c.silan_space_id.clear();
                                c.silan_scopes.clear();
                                c.silan_authority_epoch = 0;
                                c.silan_typing_sync_enabled = false;
                                sec.clear_silan_session();
                            });
                            post_async_settings_result(
                                hwnd_raw,
                                &slot,
                                "已安全断开 Silan 配对".into(),
                                StatusTone::Ok,
                                true,
                            );
                        });
                    }
                    IDC_SET_DEL_24H_BTN | IDC_SET_DEL_ALL_BTN => {
                        let range = if id == IDC_SET_DEL_24H_BTN { "24h" } else { "all" };
                        if range == "all" {
                            let prompt = to_wide(
                                "确定彻底遗忘云端所有由本输入法同步的打字事件记录吗？此操作不可撤销。",
                            );
                            let title = to_wide("彻底遗忘云端记录");
                            if MessageBoxW(
                                p.hwnd,
                                PCWSTR(prompt.as_ptr()),
                                PCWSTR(title.as_ptr()),
                                MB_YESNO | MB_ICONWARNING,
                            ) != IDYES
                            {
                                return;
                            }
                        }
                        set_settings_status(
                            p,
                            if range == "24h" {
                                "正在清理近 24 小时云端记录…"
                            } else {
                                "正在彻底遗忘全部云端记录…"
                            },
                            StatusTone::Neutral,
                        );
                        let state = p.state.clone();
                        let slot = p.pending_async.clone();
                        let hwnd_raw = p.hwnd.0 as isize;
                        std::thread::spawn(move || {
                            let (cfg, secrets, signer) = state.snapshot_ai_context();
                            let Some(s) = signer else {
                                post_async_settings_result(
                                    hwnd_raw,
                                    &slot,
                                    "尚未配对 Silan 后端，无需清理云端记录".into(),
                                    StatusTone::Err,
                                    false,
                                );
                                return;
                            };
                            match delete_events_by_range(
                                &cfg.silan_server_url,
                                &secrets.silan_access_token,
                                &s,
                                range,
                            ) {
                                Ok(count) => {
                                    post_async_settings_result(
                                        hwnd_raw,
                                        &slot,
                                        format!("已完成：共清理 {count} 条云端打字事件（range={range}）"),
                                        StatusTone::Ok,
                                        false,
                                    );
                                }
                                Err(e) => {
                                    post_async_settings_result(
                                        hwnd_raw,
                                        &slot,
                                        format!("清理失败：{e}"),
                                        StatusTone::Err,
                                        false,
                                    );
                                }
                            }
                        });
                    }
                    IDC_SET_OPEN_DIR_BTN => {
                        if let Some(dir) = p.state.config_path.parent() {
                            let _ = std::fs::create_dir_all(dir);
                            let wide = to_wide(&dir.to_string_lossy());
                            let _ = ShellExecuteW(
                                p.hwnd,
                                w!("open"),
                                PCWSTR(wide.as_ptr()),
                                PCWSTR::null(),
                                PCWSTR::null(),
                                SW_SHOW,
                            );
                        }
                    }
                    _ => {}
                }
            });
            if let Some(st) = open_ask_after {
                open_ask_panel(st, None);
            }
            LRESULT(0)
        }
        WM_CLOSE => {
            let _ = ShowWindow(hwnd, SW_HIDE);
            LRESULT(0)
        }
        _ => DefWindowProcW(hwnd, msg, wparam, lparam),
    }
}
