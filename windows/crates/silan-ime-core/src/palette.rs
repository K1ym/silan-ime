//! Silan Canon C-B v0.4 Liquid Glass & Paper Elevated color palettes shared across
//! the Windows candidate popup, voice overlay, Ask Silan sheet, and Settings hub.
//!
//! Aligned strictly to Silan v0.4 `foundation.css` & `materials.css`:
//! 95% pure achromatic porcelain/obsidian neutral + single signature Forget-Me-Not Cobalt (`#2F5FA8`).

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum SkinId {
    #[default]
    LiquidGlass,
    PaperElevated,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Rgba {
    pub r: u8,
    pub g: u8,
    pub b: u8,
    pub a: u8,
}

impl Rgba {
    pub const fn new(r: u8, g: u8, b: u8, a: u8) -> Self {
        Self { r, g, b, a }
    }

    pub const fn from_argb(argb: u32) -> Self {
        Self {
            a: ((argb >> 24) & 0xFF) as u8,
            r: ((argb >> 16) & 0xFF) as u8,
            g: ((argb >> 8) & 0xFF) as u8,
            b: (argb & 0xFF) as u8,
        }
    }

    /// Win32 `COLORREF` (`0x00BBGGRR`).
    pub const fn to_colorref(self) -> u32 {
        (self.r as u32) | ((self.g as u32) << 8) | ((self.b as u32) << 16)
    }

    pub fn to_d2d_f32(self) -> (f32, f32, f32, f32) {
        (
            self.r as f32 / 255.0,
            self.g as f32 / 255.0,
            self.b as f32 / 255.0,
            self.a as f32 / 255.0,
        )
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Palette {
    pub is_dark: bool,
    pub is_liquid_glass: bool,
    // Candidate / floating glass surface tokens
    pub sheet_top: Rgba,
    pub sheet_bottom: Rgba,
    pub sheet_border: Rgba,
    pub sheet_rim: Rgba,
    pub hover_fill: Rgba,
    // Typography & neutral hierarchy
    pub ink: Rgba,
    pub ink_secondary: Rgba,
    pub ink_muted: Rgba,
    // Signature Forget-Me-Not Cobalt + mineral status hues
    pub accent: Rgba,
    pub accent_soft: Rgba,
    pub accent_border: Rgba,
    pub highlight_fill: Rgba,
    pub highlight_ink: Rgba,
    pub divider: Rgba,
    pub status_ok: Rgba,
    pub status_warn: Rgba,
    pub status_err: Rgba,
    // Desktop Settings / Ask Silan dual-sheet tokens
    pub window_bg: Rgba,
    pub sidebar_bg: Rgba,
    pub card_bg: Rgba,
    pub card_border: Rgba,
    pub field_bg: Rgba,
    pub corner_radius_px: f32_bits_free::Px,
}

mod f32_bits_free {
    #[derive(Debug, Clone, Copy, PartialEq, Eq)]
    pub struct Px(pub u16);
}

impl Palette {
    pub fn resolve(skin: SkinId, is_dark: bool) -> Self {
        match (skin, is_dark) {
            (SkinId::LiquidGlass, false) => Self {
                is_dark: false,
                is_liquid_glass: true,
                // Silan v0.4 --glass-alpha-chrome: 88% crisp porcelain frost over Win11 Acrylic
                sheet_top: Rgba::from_argb(0xDDFDFEFF),
                sheet_bottom: Rgba::from_argb(0xE8F3F5F9),
                sheet_border: Rgba::from_argb(0x242F5FA8),
                sheet_rim: Rgba::from_argb(0xF5FFFFFF),
                hover_fill: Rgba::from_argb(0x0D111113),
                ink: Rgba::from_argb(0xFF111113),
                ink_secondary: Rgba::from_argb(0xFF4A4A50),
                ink_muted: Rgba::from_argb(0xFF65656D),
                accent: Rgba::from_argb(0xFF2F5FA8),
                accent_soft: Rgba::from_argb(0x1C2F5FA8),
                accent_border: Rgba::from_argb(0x4A2F5FA8),
                highlight_fill: Rgba::from_argb(0x222F5FA8),
                highlight_ink: Rgba::from_argb(0xFF111113),
                divider: Rgba::from_argb(0x14111113),
                status_ok: Rgba::from_argb(0xFF376139),
                status_warn: Rgba::from_argb(0xFF85633A),
                status_err: Rgba::from_argb(0xFFA34743),
                window_bg: Rgba::from_argb(0xFFFFFFFF),
                sidebar_bg: Rgba::from_argb(0xFFFBFBFB),
                card_bg: Rgba::from_argb(0xFFFFFFFF),
                card_border: Rgba::from_argb(0xFFE9E9EE),
                field_bg: Rgba::from_argb(0xFFF5F5F6),
                corner_radius_px: f32_bits_free::Px(12),
            },
            (SkinId::LiquidGlass, true) => Self {
                is_dark: true,
                is_liquid_glass: true,
                // Silan v0.4 Obsidian Liquid Glass (#0E0E0F / #141418 translucent over Win11 Acrylic)
                sheet_top: Rgba::from_argb(0xD618181D),
                sheet_bottom: Rgba::from_argb(0xE60F0F13),
                sheet_border: Rgba::from_argb(0x2E7AA7EE),
                sheet_rim: Rgba::from_argb(0x2EFFFFFF),
                hover_fill: Rgba::from_argb(0x12FFFFFF),
                ink: Rgba::from_argb(0xFFF4F4F5),
                ink_secondary: Rgba::from_argb(0xFFA1A1AA),
                ink_muted: Rgba::from_argb(0xFF7D7D87),
                accent: Rgba::from_argb(0xFF7AA7EE),
                accent_soft: Rgba::from_argb(0x287AA7EE),
                accent_border: Rgba::from_argb(0x557AA7EE),
                highlight_fill: Rgba::from_argb(0x307AA7EE),
                highlight_ink: Rgba::from_argb(0xFFFFFFFF),
                divider: Rgba::from_argb(0x18FFFFFF),
                status_ok: Rgba::from_argb(0xFF79B87D),
                status_warn: Rgba::from_argb(0xFFE2B66D),
                status_err: Rgba::from_argb(0xFFDF7E79),
                window_bg: Rgba::from_argb(0xFF0E0E0F),
                sidebar_bg: Rgba::from_argb(0xFF121214),
                card_bg: Rgba::from_argb(0xFF16161A),
                card_border: Rgba::from_argb(0xFF27272E),
                field_bg: Rgba::from_argb(0xFF1E1E24),
                corner_radius_px: f32_bits_free::Px(12),
            },
            (SkinId::PaperElevated, false) => Self {
                is_dark: false,
                is_liquid_glass: false,
                sheet_top: Rgba::from_argb(0xFFFFFFFF),
                sheet_bottom: Rgba::from_argb(0xFFFBFBFB),
                sheet_border: Rgba::from_argb(0xFFE2E2E8),
                sheet_rim: Rgba::from_argb(0x00FFFFFF),
                hover_fill: Rgba::from_argb(0x0B111113),
                ink: Rgba::from_argb(0xFF111113),
                ink_secondary: Rgba::from_argb(0xFF4A4A50),
                ink_muted: Rgba::from_argb(0xFF65656D),
                accent: Rgba::from_argb(0xFF2F5FA8),
                accent_soft: Rgba::from_argb(0x182F5FA8),
                accent_border: Rgba::from_argb(0x402F5FA8),
                highlight_fill: Rgba::from_argb(0x172F5FA8),
                highlight_ink: Rgba::from_argb(0xFF111113),
                divider: Rgba::from_argb(0xFFE9E9EE),
                status_ok: Rgba::from_argb(0xFF376139),
                status_warn: Rgba::from_argb(0xFF85633A),
                status_err: Rgba::from_argb(0xFFA34743),
                window_bg: Rgba::from_argb(0xFFFFFFFF),
                sidebar_bg: Rgba::from_argb(0xFFFBFBFB),
                card_bg: Rgba::from_argb(0xFFFFFFFF),
                card_border: Rgba::from_argb(0xFFE9E9EE),
                field_bg: Rgba::from_argb(0xFFF5F5F6),
                corner_radius_px: f32_bits_free::Px(10),
            },
            (SkinId::PaperElevated, true) => Self {
                is_dark: true,
                is_liquid_glass: false,
                sheet_top: Rgba::from_argb(0xFF16161A),
                sheet_bottom: Rgba::from_argb(0xFF111114),
                sheet_border: Rgba::from_argb(0xFF2A2A32),
                sheet_rim: Rgba::from_argb(0x00FFFFFF),
                hover_fill: Rgba::from_argb(0x12FFFFFF),
                ink: Rgba::from_argb(0xFFF4F4F5),
                ink_secondary: Rgba::from_argb(0xFFA1A1AA),
                ink_muted: Rgba::from_argb(0xFF7D7D87),
                accent: Rgba::from_argb(0xFF7AA7EE),
                accent_soft: Rgba::from_argb(0x267AA7EE),
                accent_border: Rgba::from_argb(0x4D7AA7EE),
                highlight_fill: Rgba::from_argb(0x267AA7EE),
                highlight_ink: Rgba::from_argb(0xFFFFFFFF),
                divider: Rgba::from_argb(0xFF27272E),
                status_ok: Rgba::from_argb(0xFF79B87D),
                status_warn: Rgba::from_argb(0xFFE2B66D),
                status_err: Rgba::from_argb(0xFFDF7E79),
                window_bg: Rgba::from_argb(0xFF0E0E0F),
                sidebar_bg: Rgba::from_argb(0xFF121214),
                card_bg: Rgba::from_argb(0xFF16161A),
                card_border: Rgba::from_argb(0xFF27272E),
                field_bg: Rgba::from_argb(0xFF1E1E24),
                corner_radius_px: f32_bits_free::Px(10),
            },
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn liquid_glass_uses_silan_v04_cobalt_and_neutral_tokens() {
        let light = Palette::resolve(SkinId::LiquidGlass, false);
        assert!(light.is_liquid_glass);
        assert_eq!(light.accent, Rgba::from_argb(0xFF2F5FA8));
        assert_eq!(light.window_bg, Rgba::from_argb(0xFFFFFFFF));
        assert!(light.sheet_top.a < 255);

        let dark = Palette::resolve(SkinId::LiquidGlass, true);
        assert!(dark.is_dark);
        assert_eq!(dark.accent, Rgba::from_argb(0xFF7AA7EE));
        assert_eq!(dark.window_bg, Rgba::from_argb(0xFF0E0E0F));
    }
}
