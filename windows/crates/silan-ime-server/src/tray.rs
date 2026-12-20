#![cfg(windows)]

//! Windows System Tray (`Shell_NotifyIconW`) with Silan Canon C-B icon and rich context menu.

use silan_ime_core::config::{SCHEMA_PINYIN, SCHEMA_PINYIN_FUZZY, SCHEMA_SHUANGPIN_XIAOHE};
use silan_ime_core::palette::SkinId;
use windows::core::{PCWSTR, w};
use windows::Win32::Foundation::{HWND, POINT};
use windows::Win32::UI::Shell::{
    Shell_NotifyIconW, NIF_ICON, NIF_MESSAGE, NIF_TIP, NIM_ADD, NIM_DELETE, NOTIFYICONDATAW,
};
use windows::Win32::UI::WindowsAndMessaging::{
    AppendMenuW, CreatePopupMenu, DestroyMenu, GetCursorPos, LoadImageW, SetForegroundWindow,
    TrackPopupMenu, HICON, IMAGE_ICON, LR_DEFAULTSIZE, LR_LOADFROMFILE, MF_CHECKED, MF_SEPARATOR,
    MF_STRING, TPM_BOTTOMALIGN, TPM_LEFTALIGN, WM_APP,
};

pub const WM_TRAY_ICON: u32 = WM_APP + 10;

pub const IDM_ASK_SILAN: usize = 1001;
pub const IDM_REWRITE_SEL: usize = 1002;
pub const IDM_VOICE_TOGGLE: usize = 1003;
pub const IDM_SCHEMA_PINYIN: usize = 1010;
pub const IDM_SCHEMA_FUZZY: usize = 1011;
pub const IDM_SCHEMA_XIAOHE: usize = 1012;
pub const IDM_SKIN_GLASS: usize = 1020;
pub const IDM_SKIN_PAPER: usize = 1021;
pub const IDM_LAYOUT_HORIZ: usize = 1022;
pub const IDM_LAYOUT_VERT: usize = 1023;
pub const IDM_SETTINGS: usize = 1030;
pub const IDM_REDEPLOY: usize = 1031;
pub const IDM_EXIT: usize = 1099;

pub struct TrayIcon {
    hwnd: HWND,
    nid: NOTIFYICONDATAW,
}

impl TrayIcon {
    pub fn add(hwnd: HWND, ico_path: Option<&std::path::Path>) -> Self {
        let mut nid = NOTIFYICONDATAW {
            cbSize: std::mem::size_of::<NOTIFYICONDATAW>() as u32,
            hWnd: hwnd,
            uID: 1,
            uFlags: NIF_MESSAGE | NIF_ICON | NIF_TIP,
            uCallbackMessage: WM_TRAY_ICON,
            ..Default::default()
        };

        let tip: Vec<u16> = "Silan 输入法 · 单击打开菜单 / 双击打开设置"
            .encode_utf16()
            .collect();
        let n = tip.len().min(nid.szTip.len() - 1);
        nid.szTip[..n].copy_from_slice(&tip[..n]);

        if let Some(p) = ico_path {
            let wide: Vec<u16> = p
                .to_string_lossy()
                .encode_utf16()
                .chain(std::iter::once(0))
                .collect();
            if let Ok(h) = unsafe {
                LoadImageW(
                    None,
                    PCWSTR(wide.as_ptr()),
                    IMAGE_ICON,
                    0,
                    0,
                    LR_LOADFROMFILE | LR_DEFAULTSIZE,
                )
            } {
                nid.hIcon = HICON(h.0);
            }
        }

        unsafe {
            let _ = Shell_NotifyIconW(NIM_ADD, &nid);
        }
        Self { hwnd, nid }
    }

    pub fn show_menu(
        &self,
        active_schema: &str,
        active_skin: SkinId,
        horizontal: bool,
        voice_recording: bool,
    ) {
        unsafe {
            let Ok(menu) = CreatePopupMenu() else {
                return;
            };
            let _ = AppendMenuW(
                menu,
                MF_STRING,
                IDM_ASK_SILAN,
                w!("叫 Silan 多轮对话  (Ctrl+Shift+Space)"),
            );
            let _ = AppendMenuW(
                menu,
                MF_STRING,
                IDM_REWRITE_SEL,
                w!("改写选中文本  (Ctrl+Shift+R)"),
            );
            let voice_label = if voice_recording {
                w!("结束语音成文  (Alt+V)")
            } else {
                w!("开始语音成文  (Alt+V)")
            };
            let _ = AppendMenuW(menu, MF_STRING, IDM_VOICE_TOGGLE, voice_label);
            let _ = AppendMenuW(menu, MF_SEPARATOR, 0, PCWSTR::null());

            let chk = |cond: bool| if cond { MF_STRING | MF_CHECKED } else { MF_STRING };
            let _ = AppendMenuW(
                menu,
                chk(active_schema == SCHEMA_PINYIN),
                IDM_SCHEMA_PINYIN,
                w!("全拼 (Silan 拼音)"),
            );
            let _ = AppendMenuW(
                menu,
                chk(active_schema == SCHEMA_PINYIN_FUZZY),
                IDM_SCHEMA_FUZZY,
                w!("全拼 · 模糊音"),
            );
            let _ = AppendMenuW(
                menu,
                chk(active_schema == SCHEMA_SHUANGPIN_XIAOHE),
                IDM_SCHEMA_XIAOHE,
                w!("小鹤双拼"),
            );
            let _ = AppendMenuW(menu, MF_SEPARATOR, 0, PCWSTR::null());

            let _ = AppendMenuW(
                menu,
                chk(active_skin == SkinId::LiquidGlass),
                IDM_SKIN_GLASS,
                w!("外观：液态玻璃"),
            );
            let _ = AppendMenuW(
                menu,
                chk(active_skin == SkinId::PaperElevated),
                IDM_SKIN_PAPER,
                w!("外观：素笺浮键"),
            );
            let _ = AppendMenuW(
                menu,
                chk(horizontal),
                IDM_LAYOUT_HORIZ,
                w!("候选栏：横排"),
            );
            let _ = AppendMenuW(
                menu,
                chk(!horizontal),
                IDM_LAYOUT_VERT,
                w!("候选栏：竖排"),
            );
            let _ = AppendMenuW(menu, MF_SEPARATOR, 0, PCWSTR::null());

            let _ = AppendMenuW(menu, MF_STRING, IDM_SETTINGS, w!("打开设置中心与 Silan 配对..."));
            let _ = AppendMenuW(menu, MF_STRING, IDM_REDEPLOY, w!("重新部署 Rime 词库"));
            let _ = AppendMenuW(menu, MF_SEPARATOR, 0, PCWSTR::null());
            let _ = AppendMenuW(menu, MF_STRING, IDM_EXIT, w!("退出 Silan 输入法"));

            let mut pt = POINT::default();
            let _ = GetCursorPos(&mut pt);
            let _ = SetForegroundWindow(self.hwnd);
            let _ = TrackPopupMenu(
                menu,
                TPM_LEFTALIGN | TPM_BOTTOMALIGN,
                pt.x,
                pt.y,
                0,
                self.hwnd,
                None,
            );
            let _ = DestroyMenu(menu);
        }
    }
}

impl Drop for TrayIcon {
    fn drop(&mut self) {
        unsafe {
            let _ = Shell_NotifyIconW(NIM_DELETE, &self.nid);
        }
    }
}
