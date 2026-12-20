#![cfg(windows)]

//! Native Windows 11 Liquid Glass floating candidate window (`CandidateWindow`)
//! rendered via Direct2D + DirectWrite + DWM Acrylic (`DWMSBT_TRANSIENTWINDOW`).
//!
//! Aligned with Silan v0.4 `materials.css` & `BRAND_GUIDELINES.md`:
//! - Exact DirectWrite `IDWriteTextLayout` metrics (zero truncated CJK/EN candidates)
//! - Optical 1px top specular highlight rim + cobalt-tinted hairline glass border
//! - Silan Canon C-B Forget-Me-Not Cobalt emblem + preedit + CN/EN badge + page arrows
//! - Zero-focus-steal mouse hover, click-to-commit (`1`..`9`), and wheel paging

use silan_ime_core::ipc::{CandidateItem, CaretRect};
use silan_ime_core::palette::{Palette, Rgba, SkinId};
use std::cell::RefCell;
use std::ffi::c_void;
use windows::core::w;
use windows::Win32::Foundation::{HWND, LPARAM, LRESULT, POINT, RECT, WPARAM};
use windows::Win32::Graphics::Direct2D::Common::{
    D2D1_ALPHA_MODE_PREMULTIPLIED, D2D1_COLOR_F, D2D1_GRADIENT_STOP, D2D1_PIXEL_FORMAT,
    D2D_POINT_2F, D2D_RECT_F, D2D_SIZE_U,
};
use windows::Win32::Graphics::Direct2D::{
    D2D1CreateFactory, ID2D1Factory, ID2D1HwndRenderTarget,
    D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT, D2D1_EXTEND_MODE_CLAMP,
    D2D1_FACTORY_TYPE_SINGLE_THREADED, D2D1_GAMMA_2_2, D2D1_HWND_RENDER_TARGET_PROPERTIES,
    D2D1_LINEAR_GRADIENT_BRUSH_PROPERTIES, D2D1_PRESENT_OPTIONS_NONE,
    D2D1_RENDER_TARGET_PROPERTIES, D2D1_ROUNDED_RECT,
};
use windows::Win32::Graphics::DirectWrite::{
    DWriteCreateFactory, IDWriteFactory, IDWriteTextFormat, DWRITE_FACTORY_TYPE_SHARED,
    DWRITE_FONT_STRETCH_NORMAL, DWRITE_FONT_STYLE_NORMAL, DWRITE_FONT_WEIGHT_MEDIUM,
    DWRITE_FONT_WEIGHT_REGULAR, DWRITE_FONT_WEIGHT_SEMI_BOLD, DWRITE_MEASURING_MODE_NATURAL,
    DWRITE_PARAGRAPH_ALIGNMENT_CENTER, DWRITE_TEXT_ALIGNMENT_CENTER, DWRITE_TEXT_ALIGNMENT_LEADING,
    DWRITE_TEXT_METRICS, DWRITE_WORD_WRAPPING_NO_WRAP,
};
use windows::Win32::Graphics::Dwm::{
    DwmExtendFrameIntoClientArea, DwmSetWindowAttribute, DWMWA_SYSTEMBACKDROP_TYPE,
    DWMWA_USE_IMMERSIVE_DARK_MODE, DWMWA_WINDOW_CORNER_PREFERENCE, DWMWCP_ROUND,
    DWM_SYSTEMBACKDROP_TYPE,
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
use windows::Win32::UI::Input::KeyboardAndMouse::{
    TrackMouseEvent, TME_LEAVE, TRACKMOUSEEVENT, VK_NEXT, VK_PRIOR,
};
use windows::Win32::UI::WindowsAndMessaging::{
    CreateWindowExW, DefWindowProcW, GetClientRect, LoadCursorW, RegisterClassW, SetWindowPos,
    ShowWindow, HWND_TOPMOST, IDC_ARROW, MA_NOACTIVATE, SWP_NOACTIVATE, SWP_SHOWWINDOW, SW_HIDE,
    WM_ACTIVATE, WM_LBUTTONDOWN, WM_MOUSEACTIVATE, WM_MOUSEMOVE, WM_MOUSEWHEEL,
    WM_NCACTIVATE, WM_PAINT, WM_SIZE, WNDCLASSW, WS_EX_NOACTIVATE, WS_EX_TOOLWINDOW,
    WS_EX_TOPMOST, WS_POPUP,
};

const WM_MOUSELEAVE: u32 = 0x02A3;

#[derive(Debug, Clone)]
pub struct CandidateViewModel {
    pub visible: bool,
    pub preedit: String,
    pub candidates: Vec<CandidateItem>,
    pub highlighted_index: usize,
    pub page_no: i32,
    pub is_last_page: bool,
    pub ascii_mode: bool,
    pub schema_name: String,
    pub caret: Option<CaretRect>,
    pub voice_banner: Option<String>,
    pub skin: SkinId,
    pub horizontal: bool,
}

impl Default for CandidateViewModel {
    fn default() -> Self {
        Self {
            visible: false,
            preedit: String::new(),
            candidates: Vec::new(),
            highlighted_index: 0,
            page_no: 0,
            is_last_page: true,
            ascii_mode: false,
            schema_name: "Silan 拼音".into(),
            caret: None,
            voice_banner: None,
            skin: SkinId::LiquidGlass,
            horizontal: true,
        }
    }
}

#[derive(Debug, Clone, Copy)]
struct DipRect {
    left: f32,
    top: f32,
    right: f32,
    bottom: f32,
}

impl DipRect {
    fn contains(self, x: f32, y: f32) -> bool {
        x >= self.left && x <= self.right && y >= self.top && y <= self.bottom
    }

    fn to_d2d(self) -> D2D_RECT_F {
        D2D_RECT_F {
            left: self.left,
            top: self.top,
            right: self.right,
            bottom: self.bottom,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum HitAction {
    Candidate(usize),
    PrevPage,
    NextPage,
}

thread_local! {
    static WND_INSTANCE: RefCell<Option<CandidateWindowInner>> = const { RefCell::new(None) };
}

struct CandidateWindowInner {
    hwnd: HWND,
    d2d: ID2D1Factory,
    dwrite: IDWriteFactory,
    rt: Option<ID2D1HwndRenderTarget>,
    preedit_fmt: IDWriteTextFormat,
    cand_fmt: IDWriteTextFormat,
    cand_active_fmt: IDWriteTextFormat,
    index_fmt: IDWriteTextFormat,
    badge_fmt: IDWriteTextFormat,
    vm: CandidateViewModel,
    last_dark: bool,
    last_skin: SkinId,
    hit_targets: Vec<(DipRect, HitAction)>,
    hovered: Option<HitAction>,
    tracking_mouse: bool,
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
            Some(&mut val as *mut u32 as *mut c_void),
            Some(&mut size),
        )
    };
    ok.is_ok() && val == 0
}

fn apply_dwm_glass(hwnd: HWND, skin: SkinId, is_dark: bool) {
    unsafe {
        let dark_val: i32 = if is_dark { 1 } else { 0 };
        let _ = DwmSetWindowAttribute(
            hwnd,
            DWMWA_USE_IMMERSIVE_DARK_MODE,
            &dark_val as *const i32 as *const c_void,
            std::mem::size_of::<i32>() as u32,
        );

        let corner = DWMWCP_ROUND;
        let _ = DwmSetWindowAttribute(
            hwnd,
            DWMWA_WINDOW_CORNER_PREFERENCE,
            &corner as *const _ as *const c_void,
            std::mem::size_of_val(&corner) as u32,
        );

        // Windows 11 22H2+ native Acrylic transient glass (DWMSBT_TRANSIENTWINDOW = 3).
        let backdrop = if skin == SkinId::LiquidGlass {
            DWM_SYSTEMBACKDROP_TYPE(3)
        } else {
            DWM_SYSTEMBACKDROP_TYPE(1)
        };
        let _ = DwmSetWindowAttribute(
            hwnd,
            DWMWA_SYSTEMBACKDROP_TYPE,
            &backdrop as *const _ as *const c_void,
            std::mem::size_of_val(&backdrop) as u32,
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
        let cursor = unsafe { LoadCursorW(None, IDC_ARROW).unwrap_or_default() };
        let wc = WNDCLASSW {
            lpfnWndProc: Some(wnd_proc),
            hInstance: hinst.into(),
            hCursor: cursor,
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

        let make_fmt = |size: f32, weight, align| -> windows::core::Result<IDWriteTextFormat> {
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
                fmt.SetTextAlignment(align)?;
                fmt.SetParagraphAlignment(DWRITE_PARAGRAPH_ALIGNMENT_CENTER)?;
                fmt.SetWordWrapping(DWRITE_WORD_WRAPPING_NO_WRAP)?;
                Ok(fmt)
            }
        };

        let preedit_fmt = make_fmt(13.0, DWRITE_FONT_WEIGHT_MEDIUM, DWRITE_TEXT_ALIGNMENT_LEADING)?;
        let cand_fmt = make_fmt(15.0, DWRITE_FONT_WEIGHT_REGULAR, DWRITE_TEXT_ALIGNMENT_LEADING)?;
        let cand_active_fmt =
            make_fmt(15.0, DWRITE_FONT_WEIGHT_SEMI_BOLD, DWRITE_TEXT_ALIGNMENT_LEADING)?;
        let index_fmt = make_fmt(11.5, DWRITE_FONT_WEIGHT_MEDIUM, DWRITE_TEXT_ALIGNMENT_CENTER)?;
        let badge_fmt = make_fmt(10.5, DWRITE_FONT_WEIGHT_MEDIUM, DWRITE_TEXT_ALIGNMENT_CENTER)?;

        let is_dark = is_system_dark_mode();
        apply_dwm_glass(hwnd, SkinId::LiquidGlass, is_dark);

        let inner = CandidateWindowInner {
            hwnd,
            d2d,
            dwrite,
            rt: None,
            preedit_fmt,
            cand_fmt,
            cand_active_fmt,
            index_fmt,
            badge_fmt,
            vm: CandidateViewModel::default(),
            last_dark: is_dark,
            last_skin: SkinId::LiquidGlass,
            hit_targets: Vec::new(),
            hovered: None,
            tracking_mouse: false,
        };
        WND_INSTANCE.with(|cell| {
            *cell.borrow_mut() = Some(inner);
        });

        Ok(Self { hwnd })
    }

    pub fn update(&self, vm: CandidateViewModel) {
        let mut dwm_update: Option<(HWND, SkinId, bool)> = None;
        let mut hide_hwnd: Option<HWND> = None;
        let mut show_rect: Option<(HWND, i32, i32, i32, i32)> = None;

        WND_INSTANCE.with(|cell| {
            let Ok(mut opt) = cell.try_borrow_mut() else {
                return;
            };
            let Some(inner) = opt.as_mut() else {
                return;
            };
            let is_dark = is_system_dark_mode();
            if is_dark != inner.last_dark || vm.skin != inner.last_skin {
                dwm_update = Some((inner.hwnd, vm.skin, is_dark));
                inner.last_dark = is_dark;
                inner.last_skin = vm.skin;
            }
            inner.vm = vm;
            inner.hovered = None;
            match inner.plan_reposition() {
                Some(rect) => show_rect = Some(rect),
                None => hide_hwnd = Some(inner.hwnd),
            }
        });

        // Execute all Win32 windowing calls strictly outside RefCell borrow_mut()!
        if let Some((hwnd, skin, is_dark)) = dwm_update {
            apply_dwm_glass(hwnd, skin, is_dark);
        }
        if let Some(hwnd) = hide_hwnd {
            unsafe {
                let _ = ShowWindow(hwnd, SW_HIDE);
            }
        } else if let Some((hwnd, x, y, px_w, px_h)) = show_rect {
            unsafe {
                let _ = SetWindowPos(
                    hwnd,
                    HWND_TOPMOST,
                    x,
                    y,
                    px_w,
                    px_h,
                    SWP_NOACTIVATE | SWP_SHOWWINDOW,
                );
                let _ = InvalidateRect(hwnd, None, false);
            }
        }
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

    fn measure_text_width(&self, text: &str, fmt: &IDWriteTextFormat) -> f32 {
        if text.is_empty() {
            return 0.0;
        }
        let u16_buf: Vec<u16> = text.encode_utf16().collect();
        unsafe {
            if let Ok(layout) = self.dwrite.CreateTextLayout(&u16_buf, fmt, 1200.0, 40.0) {
                let mut metrics = DWRITE_TEXT_METRICS::default();
                if layout.GetMetrics(&mut metrics).is_ok() {
                    return metrics.widthIncludingTrailingWhitespace.ceil();
                }
            }
        }
        text.chars().count() as f32 * 14.0
    }

    fn compute_layout(&mut self) -> (f32, f32) {
        self.hit_targets.clear();

        if let Some(ref banner) = self.vm.voice_banner {
            let tw = self.measure_text_width(banner, &self.cand_active_fmt);
            let w = (tw + 58.0).clamp(210.0, 560.0);
            return (w, 46.0);
        }

        let preedit_text_w = self.measure_text_width(&self.vm.preedit, &self.preedit_fmt);
        let badge_w = 34.0;
        let has_pager = !self.vm.is_last_page || self.vm.page_no > 0;
        let pager_w = if has_pager { 52.0 } else { 0.0 };
        let header_min_w = 38.0 + preedit_text_w + 18.0 + badge_w + pager_w + 14.0;

        if self.vm.horizontal {
            let mut x = 10.0;
            let row_top = 38.0;
            let row_bottom = 70.0;
            for (i, c) in self.vm.candidates.iter().take(9).enumerate() {
                let fmt = if i == self.vm.highlighted_index {
                    &self.cand_active_fmt
                } else {
                    &self.cand_fmt
                };
                let label_w = self.measure_text_width(&c.text, fmt);
                let pill_w = (26.0 + label_w + 14.0).max(46.0);
                let rect = DipRect {
                    left: x,
                    top: row_top,
                    right: x + pill_w,
                    bottom: row_bottom,
                };
                self.hit_targets.push((rect, HitAction::Candidate(i)));
                x += pill_w + 4.0;
            }
            let cands_total_w = x + 6.0;
            let w = header_min_w.max(cands_total_w).clamp(210.0, 820.0);
            let h = if self.vm.candidates.is_empty() { 38.0 } else { 78.0 };

            if has_pager {
                let pr_right = w - 10.0;
                self.hit_targets.push((
                    DipRect {
                        left: pr_right - 46.0,
                        top: 6.0,
                        right: pr_right - 24.0,
                        bottom: 28.0,
                    },
                    HitAction::PrevPage,
                ));
                self.hit_targets.push((
                    DipRect {
                        left: pr_right - 22.0,
                        top: 6.0,
                        right: pr_right,
                        bottom: 28.0,
                    },
                    HitAction::NextPage,
                ));
            }
            (w, h)
        } else {
            let mut max_row_w = header_min_w;
            for (i, c) in self.vm.candidates.iter().take(9).enumerate() {
                let fmt = if i == self.vm.highlighted_index {
                    &self.cand_active_fmt
                } else {
                    &self.cand_fmt
                };
                let tw = self.measure_text_width(&c.text, fmt);
                let row_w = 48.0 + tw + 24.0;
                if row_w > max_row_w {
                    max_row_w = row_w;
                }
            }
            let w = max_row_w.clamp(210.0, 420.0);
            let mut y = 38.0;
            for i in 0..self.vm.candidates.len().min(9) {
                self.hit_targets.push((
                    DipRect {
                        left: 8.0,
                        top: y,
                        right: w - 8.0,
                        bottom: y + 30.0,
                    },
                    HitAction::Candidate(i),
                ));
                y += 32.0;
            }
            let h = if self.vm.candidates.is_empty() {
                38.0
            } else {
                y + 6.0
            };
            if has_pager {
                let pr_right = w - 10.0;
                self.hit_targets.push((
                    DipRect {
                        left: pr_right - 46.0,
                        top: 6.0,
                        right: pr_right - 24.0,
                        bottom: 28.0,
                    },
                    HitAction::PrevPage,
                ));
                self.hit_targets.push((
                    DipRect {
                        left: pr_right - 22.0,
                        top: 6.0,
                        right: pr_right,
                        bottom: 28.0,
                    },
                    HitAction::NextPage,
                ));
            }
            (w, h)
        }
    }

    fn plan_reposition(&mut self) -> Option<(HWND, i32, i32, i32, i32)> {
        let should_show = self.vm.voice_banner.is_some()
            || (self.vm.visible && (!self.vm.preedit.is_empty() || !self.vm.candidates.is_empty()));
        if !should_show {
            return None;
        }

        let scale = self.dpi_scale();
        let (dip_w, dip_h) = self.compute_layout();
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

        Some((self.hwnd, x, y, px_w, px_h))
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
            let _ = GetClientRect(self.hwnd, &mut rc);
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
            // Clear transparent so Win11 Acrylic shows cleanly, then layer Silan v0.4 glass wash.
            rt.Clear(Some(&D2D1_COLOR_F {
                r: 0.0,
                g: 0.0,
                b: 0.0,
                a: 0.0,
            }));

            let stops = [
                D2D1_GRADIENT_STOP {
                    position: 0.0,
                    color: d2d_color(pal.sheet_top),
                },
                D2D1_GRADIENT_STOP {
                    position: 1.0,
                    color: d2d_color(pal.sheet_bottom),
                },
            ];
            let bg_rect = D2D1_ROUNDED_RECT {
                rect: D2D_RECT_F {
                    left: 0.5,
                    top: 0.5,
                    right: dip_w - 0.5,
                    bottom: dip_h - 0.5,
                },
                radiusX: pal.corner_radius_px.0 as f32,
                radiusY: pal.corner_radius_px.0 as f32,
            };
            if let Ok(stop_col) = rt.CreateGradientStopCollection(&stops, D2D1_GAMMA_2_2, D2D1_EXTEND_MODE_CLAMP) {
                let lin_props = D2D1_LINEAR_GRADIENT_BRUSH_PROPERTIES {
                    startPoint: D2D_POINT_2F { x: 0.0, y: 0.0 },
                    endPoint: D2D_POINT_2F { x: 0.0, y: dip_h },
                };
                if let Ok(grad) = rt.CreateLinearGradientBrush(&lin_props, None, &stop_col) {
                    rt.FillRoundedRectangle(&bg_rect, &grad);
                }
            }

            let Ok(ink_brush) = rt.CreateSolidColorBrush(&d2d_color(pal.ink), None) else {
                let _ = rt.EndDraw(None, None);
                return;
            };
            let Ok(ink2_brush) = rt.CreateSolidColorBrush(&d2d_color(pal.ink_secondary), None) else {
                let _ = rt.EndDraw(None, None);
                return;
            };
            let Ok(muted_brush) = rt.CreateSolidColorBrush(&d2d_color(pal.ink_muted), None) else {
                let _ = rt.EndDraw(None, None);
                return;
            };
            let Ok(accent_brush) = rt.CreateSolidColorBrush(&d2d_color(pal.accent), None) else {
                let _ = rt.EndDraw(None, None);
                return;
            };
            let Ok(accent_soft_brush) = rt.CreateSolidColorBrush(&d2d_color(pal.accent_soft), None) else {
                let _ = rt.EndDraw(None, None);
                return;
            };
            let Ok(accent_border_brush) = rt.CreateSolidColorBrush(&d2d_color(pal.accent_border), None) else {
                let _ = rt.EndDraw(None, None);
                return;
            };
            let Ok(hi_brush) = rt.CreateSolidColorBrush(&d2d_color(pal.highlight_fill), None) else {
                let _ = rt.EndDraw(None, None);
                return;
            };
            let Ok(hover_brush) = rt.CreateSolidColorBrush(&d2d_color(pal.hover_fill), None) else {
                let _ = rt.EndDraw(None, None);
                return;
            };
            let Ok(border_brush) = rt.CreateSolidColorBrush(&d2d_color(pal.sheet_border), None) else {
                let _ = rt.EndDraw(None, None);
                return;
            };
            let Ok(rim_brush) = rt.CreateSolidColorBrush(&d2d_color(pal.sheet_rim), None) else {
                let _ = rt.EndDraw(None, None);
                return;
            };
            let Ok(div_brush) = rt.CreateSolidColorBrush(&d2d_color(pal.divider), None) else {
                let _ = rt.EndDraw(None, None);
                return;
            };

            // 1px optical specular top rim (Silan Liquid Glass signature)
            if pal.is_liquid_glass {
                rt.DrawLine(
                    D2D_POINT_2F { x: 14.0, y: 1.5 },
                    D2D_POINT_2F { x: dip_w - 14.0, y: 1.5 },
                    &rim_brush,
                    1.0,
                    None,
                );
            }
            // Cobalt-tinted hairline outer frame
            rt.DrawRoundedRectangle(&bg_rect, &border_brush, 1.0, None);

            // Voice floating pill mode
            if let Some(ref banner) = self.vm.voice_banner {
                let dot = D2D1_ROUNDED_RECT {
                    rect: D2D_RECT_F {
                        left: 16.0,
                        top: dip_h * 0.5 - 5.5,
                        right: 27.0,
                        bottom: dip_h * 0.5 + 5.5,
                    },
                    radiusX: 5.5,
                    radiusY: 5.5,
                };
                rt.FillRoundedRectangle(&dot, &accent_brush);
                let text_u16: Vec<u16> = banner.encode_utf16().collect();
                let text_rc = D2D_RECT_F {
                    left: 36.0,
                    top: 0.0,
                    right: dip_w - 16.0,
                    bottom: dip_h,
                };
                rt.DrawText(
                    &text_u16,
                    &self.cand_active_fmt,
                    &text_rc,
                    &ink_brush,
                    D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT,
                    DWRITE_MEASURING_MODE_NATURAL,
                );
                let _ = rt.EndDraw(None, None);
                return;
            }

            // Silan Canon C-B Forget-Me-Not Cobalt mini squircle emblem (top-left)
            let mark_rr = D2D1_ROUNDED_RECT {
                rect: D2D_RECT_F {
                    left: 12.0,
                    top: 10.0,
                    right: 26.0,
                    bottom: 24.0,
                },
                radiusX: 4.0,
                radiusY: 4.0,
            };
            rt.FillRoundedRectangle(&mark_rr, &accent_brush);
            // Tiny bottom-right translucent petal gleam inside the squircle (Canon C-B echo)
            let petal_dot = D2D1_ROUNDED_RECT {
                rect: D2D_RECT_F {
                    left: 19.5,
                    top: 17.5,
                    right: 24.0,
                    bottom: 22.0,
                },
                radiusX: 2.2,
                radiusY: 2.2,
            };
            rt.FillRoundedRectangle(&petal_dot, &rim_brush);

            // Preedit composition string
            let has_pager = !self.vm.is_last_page || self.vm.page_no > 0;
            let badge_right = if has_pager { dip_w - 62.0 } else { dip_w - 12.0 };
            let preedit_u16: Vec<u16> = self.vm.preedit.encode_utf16().collect();
            let preedit_rc = D2D_RECT_F {
                left: 34.0,
                top: 5.0,
                right: (badge_right - 38.0).max(60.0),
                bottom: 29.0,
            };
            rt.DrawText(
                &preedit_u16,
                &self.preedit_fmt,
                &preedit_rc,
                &ink_brush,
                D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT,
                DWRITE_MEASURING_MODE_NATURAL,
            );

            // Compact CN / EN pill badge
            let badge_rr = D2D1_ROUNDED_RECT {
                rect: D2D_RECT_F {
                    left: badge_right - 28.0,
                    top: 8.0,
                    right: badge_right,
                    bottom: 26.0,
                },
                radiusX: 5.0,
                radiusY: 5.0,
            };
            rt.FillRoundedRectangle(&badge_rr, &accent_soft_brush);
            let mode_txt: Vec<u16> = if self.vm.ascii_mode { "EN" } else { "中" }
                .encode_utf16()
                .collect();
            rt.DrawText(
                &mode_txt,
                &self.badge_fmt,
                &badge_rr.rect,
                &accent_brush,
                D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT,
                DWRITE_MEASURING_MODE_NATURAL,
            );

            // Subtle page controls (‹ ›)
            if has_pager {
                for &(rect, action) in &self.hit_targets {
                    if matches!(action, HitAction::PrevPage | HitAction::NextPage) {
                        if self.hovered == Some(action) {
                            let hrr = D2D1_ROUNDED_RECT {
                                rect: rect.to_d2d(),
                                radiusX: 5.0,
                                radiusY: 5.0,
                            };
                            rt.FillRoundedRectangle(&hrr, &hover_brush);
                        }
                        let sym: Vec<u16> = match action {
                            HitAction::PrevPage => "‹".encode_utf16().collect(),
                            HitAction::NextPage => "›".encode_utf16().collect(),
                            _ => continue,
                        };
                        let enabled = match action {
                            HitAction::PrevPage => self.vm.page_no > 0,
                            HitAction::NextPage => !self.vm.is_last_page,
                            _ => false,
                        };
                        rt.DrawText(
                            &sym,
                            &self.preedit_fmt,
                            &rect.to_d2d(),
                            if enabled { &ink2_brush } else { &muted_brush },
                            D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT,
                            DWRITE_MEASURING_MODE_NATURAL,
                        );
                    }
                }
            }

            if !self.vm.candidates.is_empty() {
                // Hairline divider between preedit strip and candidate rail
                rt.DrawLine(
                    D2D_POINT_2F { x: 10.0, y: 33.5 },
                    D2D_POINT_2F { x: dip_w - 10.0, y: 33.5 },
                    &div_brush,
                    1.0,
                    None,
                );

                for &(rect, action) in &self.hit_targets {
                    let HitAction::Candidate(i) = action else {
                        continue;
                    };
                    let Some(cand) = self.vm.candidates.get(i) else {
                        continue;
                    };
                    let is_active = i == self.vm.highlighted_index;
                    let is_hovered = self.hovered == Some(action);

                    let pill = D2D1_ROUNDED_RECT {
                        rect: rect.to_d2d(),
                        radiusX: 7.5,
                        radiusY: 7.5,
                    };
                    if is_active {
                        rt.FillRoundedRectangle(&pill, &hi_brush);
                        rt.DrawRoundedRectangle(&pill, &accent_border_brush, 0.9, None);
                    } else if is_hovered {
                        rt.FillRoundedRectangle(&pill, &hover_brush);
                    }

                    let idx_u16: Vec<u16> = format!("{}", i + 1).encode_utf16().collect();
                    let idx_rc = D2D_RECT_F {
                        left: rect.left + 6.0,
                        top: rect.top,
                        right: rect.left + 22.0,
                        bottom: rect.bottom,
                    };
                    rt.DrawText(
                        &idx_u16,
                        &self.index_fmt,
                        &idx_rc,
                        if is_active { &accent_brush } else { &muted_brush },
                        D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT,
                        DWRITE_MEASURING_MODE_NATURAL,
                    );

                    let text_u16: Vec<u16> = cand.text.encode_utf16().collect();
                    let text_rc = D2D_RECT_F {
                        left: rect.left + 24.0,
                        top: rect.top,
                        right: rect.right - 8.0,
                        bottom: rect.bottom,
                    };
                    rt.DrawText(
                        &text_u16,
                        if is_active {
                            &self.cand_active_fmt
                        } else {
                            &self.cand_fmt
                        },
                        &text_rc,
                        if is_active { &ink_brush } else { &ink2_brush },
                        D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT,
                        DWRITE_MEASURING_MODE_NATURAL,
                    );
                }
            }

            if rt.EndDraw(None, None).is_err() {
                self.rt = None;
            }
        }
    }

    fn hit_test_px(&self, x_px: i32, y_px: i32) -> Option<HitAction> {
        let scale = self.dpi_scale();
        let x = x_px as f32 / scale;
        let y = y_px as f32 / scale;
        self.hit_targets
            .iter()
            .find(|(rect, _)| rect.contains(x, y))
            .map(|(_, act)| *act)
    }
}

unsafe extern "system" fn wnd_proc(
    hwnd: HWND,
    msg: u32,
    wparam: WPARAM,
    lparam: LPARAM,
) -> LRESULT {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| match msg {
        WM_PAINT => {
            let mut ps = PAINTSTRUCT::default();
            BeginPaint(hwnd, &mut ps);
            WND_INSTANCE.with(|cell| {
                if let Ok(mut guard) = cell.try_borrow_mut() {
                    if let Some(inner) = guard.as_mut() {
                        inner.paint();
                    }
                }
            });
            let _ = EndPaint(hwnd, &ps);
            LRESULT(0)
        }
        WM_MOUSEACTIVATE => LRESULT(MA_NOACTIVATE as isize),
        WM_NCACTIVATE | WM_ACTIVATE => LRESULT(0),
        WM_MOUSEMOVE => {
            let x = (lparam.0 & 0xFFFF) as i16 as i32;
            let y = ((lparam.0 >> 16) & 0xFFFF) as i16 as i32;
            let mut need_track = false;
            let mut need_redraw = false;
            WND_INSTANCE.with(|cell| {
                if let Ok(mut guard) = cell.try_borrow_mut() {
                    if let Some(inner) = guard.as_mut() {
                        if !inner.tracking_mouse {
                            inner.tracking_mouse = true;
                            need_track = true;
                        }
                        let hit = inner.hit_test_px(x, y);
                        if hit != inner.hovered {
                            inner.hovered = hit;
                            need_redraw = true;
                        }
                    }
                }
            });
            if need_track {
                let mut tme = TRACKMOUSEEVENT {
                    cbSize: std::mem::size_of::<TRACKMOUSEEVENT>() as u32,
                    dwFlags: TME_LEAVE,
                    hwndTrack: hwnd,
                    dwHoverTime: 0,
                };
                let _ = TrackMouseEvent(&mut tme);
            }
            if need_redraw {
                let _ = InvalidateRect(hwnd, None, false);
            }
            LRESULT(0)
        }
        WM_MOUSELEAVE => {
            let mut need_redraw = false;
            WND_INSTANCE.with(|cell| {
                if let Ok(mut guard) = cell.try_borrow_mut() {
                    if let Some(inner) = guard.as_mut() {
                        inner.tracking_mouse = false;
                        if inner.hovered.is_some() {
                            inner.hovered = None;
                            need_redraw = true;
                        }
                    }
                }
            });
            if need_redraw {
                let _ = InvalidateRect(hwnd, None, false);
            }
            LRESULT(0)
        }
        WM_LBUTTONDOWN => {
            let x = (lparam.0 & 0xFFFF) as i16 as i32;
            let y = ((lparam.0 >> 16) & 0xFFFF) as i16 as i32;
            let action = WND_INSTANCE.with(|cell| {
                cell.try_borrow()
                    .ok()
                    .and_then(|g| g.as_ref().and_then(|inner| inner.hit_test_px(x, y)))
            });
            if let Some(act) = action {
                match act {
                    HitAction::Candidate(idx) if idx < 9 => {
                        crate::clipboard::send_vk_tap(0x31 + idx as u16);
                    }
                    HitAction::PrevPage => {
                        crate::clipboard::send_vk_tap(VK_PRIOR.0);
                    }
                    HitAction::NextPage => {
                        crate::clipboard::send_vk_tap(VK_NEXT.0);
                    }
                    _ => {}
                }
            }
            LRESULT(0)
        }
        WM_MOUSEWHEEL => {
            let delta = ((wparam.0 >> 16) & 0xFFFF) as i16;
            if delta > 0 {
                crate::clipboard::send_vk_tap(VK_PRIOR.0);
            } else if delta < 0 {
                crate::clipboard::send_vk_tap(VK_NEXT.0);
            }
            LRESULT(0)
        }
        WM_SIZE => {
            let _ = InvalidateRect(hwnd, None, false);
            LRESULT(0)
        }
        _ => DefWindowProcW(hwnd, msg, wparam, lparam),
    }))
    .unwrap_or_else(|_| DefWindowProcW(hwnd, msg, wparam, lparam))
}
