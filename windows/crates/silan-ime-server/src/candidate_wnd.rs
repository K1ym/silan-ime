#![cfg(windows)]

//! Native Direct2D + DirectWrite + Windows 11 Acrylic (`DWMSBT_TRANSIENTWINDOW`) Liquid Glass
//! floating candidate & voice status window.
//!
//! - Zero focus steal (`WS_EX_NOACTIVATE | WS_EX_TOPMOST | WS_EX_TOOLWINDOW`)
//! - Hardware Windows 11 Transient Acrylic backdrop + `DWMWCP_ROUND` rounded corners
//! - Follows the active TSF caret across multi-monitor DPI configurations with edge clamping

use silan_ime_core::ipc::{CandidateItem, CaretRect};
use silan_ime_core::palette::{Palette, Rgba, SkinId};
use std::cell::RefCell;
use windows::core::w;
use windows::Win32::Foundation::{BOOL, HWND, LPARAM, LRESULT, POINT, RECT, WPARAM};
use windows::Win32::Graphics::Direct2D::Common::{
    D2D1_ALPHA_MODE_PREMULTIPLIED, D2D1_COLOR_F, D2D1_PIXEL_FORMAT, D2D_POINT_2F, D2D_RECT_F,
    D2D_SIZE_U,
};
use windows::Win32::Graphics::Direct2D::{
    D2D1CreateFactory, ID2D1Factory, ID2D1HwndRenderTarget, D2D1_FACTORY_TYPE_SINGLE_THREADED,
    D2D1_HWND_RENDER_TARGET_PROPERTIES, D2D1_PRESENT_OPTIONS_NONE, D2D1_RENDER_TARGET_PROPERTIES,
    D2D1_ROUNDED_RECT,
};
use windows::Win32::Graphics::DirectWrite::{
    DWriteCreateFactory, IDWriteFactory, IDWriteTextFormat, DWRITE_FACTORY_TYPE_SHARED,
    DWRITE_FONT_STRETCH_NORMAL, DWRITE_FONT_STYLE_NORMAL, DWRITE_FONT_WEIGHT_MEDIUM,
    DWRITE_FONT_WEIGHT_REGULAR, DWRITE_PARAGRAPH_ALIGNMENT_CENTER, DWRITE_TEXT_ALIGNMENT_LEADING,
    DWRITE_WORD_WRAPPING_NO_WRAP,
};
use windows::Win32::Graphics::Dwm::{
    DwmExtendFrameIntoClientArea, DwmSetWindowAttribute, DWMWCP_ROUND, DWMWA_SYSTEMBACKDROP_TYPE,
    DWMWA_USE_IMMERSIVE_DARK_MODE, DWMWA_WINDOW_CORNER_PREFERENCE,
};
use windows::Win32::Graphics::Dxgi::Common::DXGI_FORMAT_B8G8R8A8_UNORM;
use windows::Win32::Graphics::Gdi::{
    BeginPaint, EndPaint, GetMonitorInfoW, InvalidateRect, MonitorFromPoint, MONITORINFO,
    MONITOR_DEFAULTTONEAREST, PAINTSTRUCT,
};
use windows::Win32::System::LibraryLoader::GetModuleHandleW;
use windows::Win32::System::Registry::{RegGetValueW, HKEY_CURRENT_USER, RRF_RT_REG_DWORD};
use windows::Win32::UI::Controls::MARGINS;
use windows::Win32::UI::HiDpi::GetDpiForWindow;
use windows::Win32::UI::WindowsAndMessaging::{
    CreateWindowExW, DefWindowProcW, RegisterClassW, SetWindowPos, ShowWindow, HWND_TOPMOST,
    MA_NOACTIVATE, SWP_NOACTIVATE, SWP_SHOWWINDOW, SW_HIDE, WM_ACTIVATE, WM_MOUSEACTIVATE,
    WM_NCACTIVATE, WM_PAINT, WM_SIZE, WNDCLASSW, WS_EX_NOACTIVATE, WS_EX_TOOLWINDOW,
    WS_EX_TOPMOST, WS_POPUP,
};

const DWMSBT_NONE: u32 = 1;
const DWMSBT_TRANSIENTWINDOW: u32 = 3; // Windows 11 Acrylic Liquid Glass

#[derive(Debug, Clone, Default)]
pub struct CandidateViewModel {
    pub visible: bool,
    pub preedit: String,
    pub candidates: Vec<CandidateItem>,
    pub highlighted_index: usize,
    pub page_no: i32,
    pub is_last_page: bool,
    pub ascii_mode: bool,
    pub schema_name: String,
    pub voice_banner: Option<String>,
    pub caret: Option<CaretRect>,
    pub skin: SkinId,
    pub horizontal: bool,
}

thread_local! {
    static WND_INSTANCE: RefCell<Option<CandidateWindowInner>> = const { RefCell::new(None) };
}

struct CandidateWindowInner {
    hwnd: HWND,
    d2d: ID2D1Factory,
    _dwrite: IDWriteFactory,
    rt: Option<ID2D1HwndRenderTarget>,
    preedit_fmt: IDWriteTextFormat,
    cand_fmt: IDWriteTextFormat,
    cand_active_fmt: IDWriteTextFormat,
    label_fmt: IDWriteTextFormat,
    vm: CandidateViewModel,
    last_dark: bool,
    last_skin: SkinId,
}

fn d2d_color(c: Rgba) -> D2D1_COLOR_F {
    let (r, g, b, a) = c.to_d2d_f32();
    D2D1_COLOR_F { r, g, b, a }
}

pub fn is_system_dark_mode() -> bool {
    let mut val = 1u32;
    let mut size = std::mem::size_of::<u32>() as u32;
    let ok = unsafe {
        RegGetValueW(
            HKEY_CURRENT_USER,
            w!(r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize"),
            w!("AppsUseLightTheme"),
            RRF_RT_REG_DWORD,
            None,
            Some(&mut val as *mut u32 as *mut _),
            Some(&mut size),
        )
    };
    ok.is_ok() && val == 0
}

fn apply_dwm_glass(hwnd: HWND, skin: SkinId, is_dark: bool) {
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
        let backdrop = if skin == SkinId::LiquidGlass {
            DWMSBT_TRANSIENTWINDOW
        } else {
            DWMSBT_NONE
        };
        let _ = DwmSetWindowAttribute(
            hwnd,
            DWMWA_SYSTEMBACKDROP_TYPE,
            &backdrop as *const _ as *const _,
            std::mem::size_of::<u32>() as u32,
        );
        let margins = MARGINS {
            cxLeftWidth: -1,
            cxRightWidth: -1,
            cyTopHeight: -1,
            cyBottomHeight: -1,
        };
        let _ = DwmExtendFrameIntoClientArea(hwnd, &margins);
    }
}

pub struct CandidateWindow {
    hwnd: HWND,
}

impl CandidateWindow {
    pub fn create() -> windows::core::Result<Self> {
        let hinst = unsafe { GetModuleHandleW(None)? };
        let class_name = w!("SilanImeLiquidGlassCandidateWnd");
        let wc = WNDCLASSW {
            lpfnWndProc: Some(wnd_proc),
            hInstance: hinst.into(),
            lpszClassName: class_name,
            ..Default::default()
        };
        unsafe {
            RegisterClassW(&wc);
        }

        let hwnd = unsafe {
            CreateWindowExW(
                WS_EX_NOACTIVATE | WS_EX_TOPMOST | WS_EX_TOOLWINDOW,
                class_name,
                w!("Silan IME Candidates"),
                WS_POPUP,
                0,
                0,
                320,
                84,
                HWND::default(),
                None,
                hinst,
                None,
            )?
        };

        let d2d: ID2D1Factory = unsafe { D2D1CreateFactory(D2D1_FACTORY_TYPE_SINGLE_THREADED, None)? };
        let dwrite: IDWriteFactory = unsafe { DWriteCreateFactory(DWRITE_FACTORY_TYPE_SHARED)? };

        let make_fmt = |size: f32, weight| -> windows::core::Result<IDWriteTextFormat> {
            unsafe {
                let fmt = dwrite.CreateTextFormat(
                    w!("Microsoft YaHei UI"),
                    None,
                    weight,
                    DWRITE_FONT_STYLE_NORMAL,
                    DWRITE_FONT_STRETCH_NORMAL,
                    size,
                    w!("zh-CN"),
                )?;
                fmt.SetTextAlignment(DWRITE_TEXT_ALIGNMENT_LEADING)?;
                fmt.SetParagraphAlignment(DWRITE_PARAGRAPH_ALIGNMENT_CENTER)?;
                fmt.SetWordWrapping(DWRITE_WORD_WRAPPING_NO_WRAP)?;
                Ok(fmt)
            }
        };

        let preedit_fmt = make_fmt(13.5, DWRITE_FONT_WEIGHT_REGULAR)?;
        let cand_fmt = make_fmt(15.5, DWRITE_FONT_WEIGHT_REGULAR)?;
        let cand_active_fmt = make_fmt(15.5, DWRITE_FONT_WEIGHT_MEDIUM)?;
        let label_fmt = make_fmt(11.5, DWRITE_FONT_WEIGHT_MEDIUM)?;

        let is_dark = is_system_dark_mode();
        apply_dwm_glass(hwnd, SkinId::LiquidGlass, is_dark);

        let inner = CandidateWindowInner {
            hwnd,
            d2d,
            _dwrite: dwrite,
            rt: None,
            preedit_fmt,
            cand_fmt,
            cand_active_fmt,
            label_fmt,
            vm: CandidateViewModel::default(),
            last_dark: is_dark,
            last_skin: SkinId::LiquidGlass,
        };
        WND_INSTANCE.with(|cell| {
            *cell.borrow_mut() = Some(inner);
        });

        Ok(Self { hwnd })
    }

    pub fn update(&self, vm: CandidateViewModel) {
        WND_INSTANCE.with(|cell| {
            let mut opt = cell.borrow_mut();
            let Some(inner) = opt.as_mut() else {
                return;
            };
            let is_dark = is_system_dark_mode();
            if is_dark != inner.last_dark || vm.skin != inner.last_skin {
                apply_dwm_glass(inner.hwnd, vm.skin, is_dark);
                inner.last_dark = is_dark;
                inner.last_skin = vm.skin;
            }
            inner.vm = vm;
            inner.reposition_and_show();
        });
    }

    pub fn hide(&self) {
        unsafe {
            let _ = ShowWindow(self.hwnd, SW_HIDE);
        }
    }
}

impl CandidateWindowInner {
    fn dpi_scale(&self) -> f32 {
        let dpi = unsafe { GetDpiForWindow(self.hwnd) };
        if dpi == 0 { 1.0 } else { dpi as f32 / 96.0 }
    }

    fn measure_dip(&self) -> (f32, f32) {
        if let Some(ref banner) = self.vm.voice_banner {
            let est_w = (banner.chars().count() as f32 * 13.5 + 64.0).clamp(210.0, 520.0);
            return (est_w, 46.0);
        }
        let preedit_w = self.vm.preedit.chars().count() as f32 * 8.5 + 88.0;
        if self.vm.horizontal {
            let mut cands_w = 24.0;
            for c in &self.vm.candidates {
                let text_w = c.text.chars().count() as f32 * 15.5 + 34.0;
                cands_w += text_w.max(46.0);
            }
            if !self.vm.is_last_page || self.vm.page_no > 0 {
                cands_w += 34.0;
            }
            let w = preedit_w.max(cands_w).clamp(220.0, 760.0);
            let h = if self.vm.candidates.is_empty() { 42.0 } else { 78.0 };
            (w, h)
        } else {
            let mut max_w = preedit_w;
            for c in &self.vm.candidates {
                let row_w = c.text.chars().count() as f32 * 15.5 + 56.0;
                if row_w > max_w {
                    max_w = row_w;
                }
            }
            let w = max_w.clamp(200.0, 380.0);
            let h = 36.0 + (self.vm.candidates.len() as f32 * 30.0) + 10.0;
            (w, h)
        }
    }

    fn reposition_and_show(&mut self) {
        let should_show = self.vm.voice_banner.is_some()
            || (self.vm.visible && (!self.vm.preedit.is_empty() || !self.vm.candidates.is_empty()));
        if !should_show {
            unsafe {
                let _ = ShowWindow(self.hwnd, SW_HIDE);
            }
            return;
        }

        let scale = self.dpi_scale();
        let (dip_w, dip_h) = self.measure_dip();
        let px_w = (dip_w * scale).ceil() as i32;
        let px_h = (dip_h * scale).ceil() as i32;

        let anchor = self.vm.caret.clone().unwrap_or(CaretRect {
            left: 120,
            top: 120,
            right: 122,
            bottom: 142,
        });

        let mon = unsafe {
            MonitorFromPoint(
                POINT {
                    x: anchor.left,
                    y: anchor.bottom,
                },
                MONITOR_DEFAULTTONEAREST,
            )
        };
        let mut mi = MONITORINFO {
            cbSize: std::mem::size_of::<MONITORINFO>() as u32,
            ..Default::default()
        };
        let work = if unsafe { GetMonitorInfoW(mon, &mut mi).as_bool() } {
            mi.rcWork
        } else {
            RECT {
                left: 0,
                top: 0,
                right: 1920,
                bottom: 1040,
            }
        };

        let gap = (8.0 * scale) as i32;
        let mut x = anchor.left;
        let mut y = anchor.bottom + gap;
        if x + px_w > work.right - 8 {
            x = (work.right - px_w - 8).max(work.left + 8);
        }
        if x < work.left + 8 {
            x = work.left + 8;
        }
        if y + px_h > work.bottom - 8 {
            y = (anchor.top - px_h - gap).max(work.top + 8);
        }

        unsafe {
            let _ = SetWindowPos(
                self.hwnd,
                HWND_TOPMOST,
                x,
                y,
                px_w,
                px_h,
                SWP_NOACTIVATE | SWP_SHOWWINDOW,
            );
            let _ = InvalidateRect(self.hwnd, None, false);
        }
    }

    fn ensure_rt(&mut self, width: u32, height: u32) -> windows::core::Result<ID2D1HwndRenderTarget> {
        if let Some(ref rt) = self.rt {
            let _ = unsafe { rt.Resize(&D2D_SIZE_U { width, height }) };
            return Ok(rt.clone());
        }
        let props = D2D1_RENDER_TARGET_PROPERTIES {
            pixelFormat: D2D1_PIXEL_FORMAT {
                format: DXGI_FORMAT_B8G8R8A8_UNORM,
                alphaMode: D2D1_ALPHA_MODE_PREMULTIPLIED,
            },
            ..Default::default()
        };
        let hwnd_props = D2D1_HWND_RENDER_TARGET_PROPERTIES {
            hwnd: self.hwnd,
            pixelSize: D2D_SIZE_U { width, height },
            presentOptions: D2D1_PRESENT_OPTIONS_NONE,
        };
        let rt = unsafe { self.d2d.CreateHwndRenderTarget(&props, &hwnd_props)? };
        self.rt = Some(rt.clone());
        Ok(rt)
    }

    fn paint(&mut self) {
        let mut rc = RECT::default();
        unsafe {
            let _ = windows::Win32::UI::WindowsAndMessaging::GetClientRect(self.hwnd, &mut rc);
        }
        let w = (rc.right - rc.left).max(1) as u32;
        let h = (rc.bottom - rc.top).max(1) as u32;
        let Ok(rt) = self.ensure_rt(w, h) else {
            return;
        };

        let is_dark = is_system_dark_mode();
        let pal = Palette::resolve(self.vm.skin, is_dark);
        let scale = self.dpi_scale();
        let dip_w = w as f32 / scale;
        let dip_h = h as f32 / scale;

        unsafe {
            rt.BeginDraw();
            // Clear transparent so Windows 11 DWM Acrylic glass shines cleanly underneath!
            let clear = if pal.is_liquid_glass {
                d2d_color(pal.sheet_top)
            } else {
                d2d_color(pal.sheet_top)
            };
            rt.Clear(Some(&clear));

            let Ok(ink_brush) = rt.CreateSolidColorBrush(&d2d_color(pal.ink), None) else {
                let _ = rt.EndDraw(None, None);
                return;
            };
            let Ok(ink2_brush) = rt.CreateSolidColorBrush(&d2d_color(pal.ink_secondary), None) else {
                let _ = rt.EndDraw(None, None);
                return;
            };
            let Ok(accent_brush) = rt.CreateSolidColorBrush(&d2d_color(pal.accent), None) else {
                let _ = rt.EndDraw(None, None);
                return;
            };
            let Ok(hi_brush) = rt.CreateSolidColorBrush(&d2d_color(pal.highlight_fill), None) else {
                let _ = rt.EndDraw(None, None);
                return;
            };
            let Ok(border_brush) = rt.CreateSolidColorBrush(&d2d_color(pal.sheet_border), None) else {
                let _ = rt.EndDraw(None, None);
                return;
            };

            // Subtle optical glass inner border
            let frame_rr = D2D1_ROUNDED_RECT {
                rect: D2D_RECT_F {
                    left: 0.5,
                    top: 0.5,
                    right: dip_w - 0.5,
                    bottom: dip_h - 0.5,
                },
                radiusX: pal.corner_radius_px.0 as f32,
                radiusY: pal.corner_radius_px.0 as f32,
            };
            rt.DrawRoundedRectangle(&frame_rr, &border_brush, 1.0, None);

            // Voice floating pill mode
            if let Some(ref banner) = self.vm.voice_banner {
                let dot = D2D1_ROUNDED_RECT {
                    rect: D2D_RECT_F {
                        left: 14.0,
                        top: dip_h * 0.5 - 5.0,
                        right: 24.0,
                        bottom: dip_h * 0.5 + 5.0,
                    },
                    radiusX: 5.0,
                    radiusY: 5.0,
                };
                rt.FillRoundedRectangle(&dot, &accent_brush);
                let text_u16: Vec<u16> = banner.encode_utf16().collect();
                let text_rc = D2D_RECT_F {
                    left: 32.0,
                    top: 0.0,
                    right: dip_w - 14.0,
                    bottom: dip_h,
                };
                rt.DrawText(
                    &text_u16,
                    &self.cand_active_fmt,
                    &text_rc,
                    &ink_brush,
                    windows::Win32::Graphics::Direct2D::D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT,
                    windows::Win32::Graphics::DirectWrite::DWRITE_MEASURING_MODE_NATURAL,
                );
                let _ = rt.EndDraw(None, None);
                return;
            }

            // Silan Canon C-B minimalist cobalt accent dot on top-left
            let mark_rr = D2D1_ROUNDED_RECT {
                rect: D2D_RECT_F {
                    left: 12.0,
                    top: 12.0,
                    right: 20.0,
                    bottom: 20.0,
                },
                radiusX: 3.0,
                radiusY: 3.0,
            };
            rt.FillRoundedRectangle(&mark_rr, &accent_brush);

            // Preedit row
            let preedit_u16: Vec<u16> = self.vm.preedit.encode_utf16().collect();
            let preedit_rc = D2D_RECT_F {
                left: 28.0,
                top: 4.0,
                right: dip_w - 52.0,
                bottom: 28.0,
            };
            rt.DrawText(
                &preedit_u16,
                &self.preedit_fmt,
                &preedit_rc,
                &ink2_brush,
                windows::Win32::Graphics::Direct2D::D2D1_DRAW_TEXT_OPTIONS_NONE,
                windows::Win32::Graphics::DirectWrite::DWRITE_MEASURING_MODE_NATURAL,
            );

            // Mode badge (中 / 英)
            let badge = if self.vm.ascii_mode { "英" } else { "中" };
            let badge_u16: Vec<u16> = badge.encode_utf16().collect();
            let badge_rc = D2D_RECT_F {
                left: dip_w - 30.0,
                top: 4.0,
                right: dip_w - 10.0,
                bottom: 28.0,
            };
            rt.DrawText(
                &badge_u16,
                &self.label_fmt,
                &badge_rc,
                &accent_brush,
                windows::Win32::Graphics::Direct2D::D2D1_DRAW_TEXT_OPTIONS_NONE,
                windows::Win32::Graphics::DirectWrite::DWRITE_MEASURING_MODE_NATURAL,
            );

            // Candidates row (horizontal default) or vertical column
            if self.vm.horizontal {
                let mut x = 10.0f32;
                let row_top = 34.0f32;
                let row_bot = dip_h - 8.0;
                for (i, cand) in self.vm.candidates.iter().enumerate() {
                    let item_str = format!("{} {}", i + 1, cand.text);
                    let item_w = (cand.text.chars().count() as f32 * 15.5 + 32.0).max(46.0);
                    let is_active = i == self.vm.highlighted_index;
                    if is_active {
                        let pill = D2D1_ROUNDED_RECT {
                            rect: D2D_RECT_F {
                                left: x,
                                top: row_top,
                                right: (x + item_w).min(dip_w - 10.0),
                                bottom: row_bot,
                            },
                            radiusX: 7.0,
                            radiusY: 7.0,
                        };
                        rt.FillRoundedRectangle(&pill, &hi_brush);
                        // Silan signature 16x2 cobalt underline indicator
                        let cx = x + item_w * 0.5;
                        rt.DrawLine(
                            D2D_POINT_2F {
                                x: cx - 8.0,
                                y: row_bot - 2.0,
                            },
                            D2D_POINT_2F {
                                x: cx + 8.0,
                                y: row_bot - 2.0,
                            },
                            &accent_brush,
                            2.0,
                            None,
                        );
                    }
                    let u16_text: Vec<u16> = item_str.encode_utf16().collect();
                    let text_rc = D2D_RECT_F {
                        left: x + 8.0,
                        top: row_top,
                        right: (x + item_w).min(dip_w - 8.0),
                        bottom: row_bot - 2.0,
                    };
                    rt.DrawText(
                        &u16_text,
                        if is_active {
                            &self.cand_active_fmt
                        } else {
                            &self.cand_fmt
                        },
                        &text_rc,
                        if is_active { &ink_brush } else { &ink2_brush },
                        windows::Win32::Graphics::Direct2D::D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT,
                        windows::Win32::Graphics::DirectWrite::DWRITE_MEASURING_MODE_NATURAL,
                    );
                    x += item_w + 2.0;
                    if x >= dip_w - 24.0 {
                        break;
                    }
                }
            } else {
                let mut y = 34.0f32;
                for (i, cand) in self.vm.candidates.iter().enumerate() {
                    let is_active = i == self.vm.highlighted_index;
                    if is_active {
                        let pill = D2D1_ROUNDED_RECT {
                            rect: D2D_RECT_F {
                                left: 8.0,
                                top: y,
                                right: dip_w - 8.0,
                                bottom: y + 28.0,
                            },
                            radiusX: 7.0,
                            radiusY: 7.0,
                        };
                        rt.FillRoundedRectangle(&pill, &hi_brush);
                    }
                    let item_str = format!("{}  {}", i + 1, cand.text);
                    let u16_text: Vec<u16> = item_str.encode_utf16().collect();
                    let text_rc = D2D_RECT_F {
                        left: 16.0,
                        top: y,
                        right: dip_w - 14.0,
                        bottom: y + 28.0,
                    };
                    rt.DrawText(
                        &u16_text,
                        if is_active {
                            &self.cand_active_fmt
                        } else {
                            &self.cand_fmt
                        },
                        &text_rc,
                        if is_active { &ink_brush } else { &ink2_brush },
                        windows::Win32::Graphics::Direct2D::D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT,
                        windows::Win32::Graphics::DirectWrite::DWRITE_MEASURING_MODE_NATURAL,
                    );
                    y += 30.0;
                }
            }

            if rt.EndDraw(None, None).is_err() {
                self.rt = None;
            }
        }
    }
}

unsafe extern "system" fn wnd_proc(
    hwnd: HWND,
    msg: u32,
    wparam: WPARAM,
    lparam: LPARAM,
) -> LRESULT {
    match msg {
        WM_PAINT => {
            let mut ps = PAINTSTRUCT::default();
            BeginPaint(hwnd, &mut ps);
            WND_INSTANCE.with(|cell| {
                if let Some(inner) = cell.borrow_mut().as_mut() {
                    inner.paint();
                }
            });
            let _ = EndPaint(hwnd, &ps);
            LRESULT(0)
        }
        WM_MOUSEACTIVATE => LRESULT(MA_NOACTIVATE as isize),
        WM_NCACTIVATE | WM_ACTIVATE => LRESULT(0),
        WM_SIZE => {
            let _ = InvalidateRect(hwnd, None, false);
            LRESULT(0)
        }
        _ => DefWindowProcW(hwnd, msg, wparam, lparam),
    }
}
