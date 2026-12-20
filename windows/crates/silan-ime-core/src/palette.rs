//! Silan Canon C-B Liquid Glass & Paper Elevated color palettes shared across
//! the Windows candidate popup, voice overlay, and Ask Silan / Settings windows.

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
    pub sheet_top: Rgba,
    pub sheet_bottom: Rgba,
    pub sheet_border: Rgba,
    pub sheet_rim: Rgba,
    pub ink: Rgba,
    pub ink_secondary: Rgba,
    pub ink_muted: Rgba,
    pub accent: Rgba,
    pub accent_soft: Rgba,
    pub accent_border: Rgba,
    pub highlight_fill: Rgba,
    pub highlight_ink: Rgba,
    pub divider: Rgba,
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
                // Translucent pearlescent frost (Win11 DWMSBT_TRANSIENTWINDOW acrylic blurs behind this!)
                sheet_top: Rgba::from_argb(0xCCF7F9FC),
                sheet_bottom: Rgba::from_argb(0xDCECEFF5),
                sheet_border: Rgba::from_argb(0x1C111113),
                sheet_rim: Rgba::from_argb(0xEBFFFFFF),
                ink: Rgba::from_argb(0xFF111113),
                ink_secondary: Rgba::from_argb(0xFF52525B),
                ink_muted: Rgba::from_argb(0x9952525B),
                accent: Rgba::from_argb(0xFF2F5FA8),
                accent_soft: Rgba::from_argb(0x1F2F5FA8),
                accent_border: Rgba::from_argb(0x452F5FA8),
                highlight_fill: Rgba::from_argb(0x1E2F5FA8),
                highlight_ink: Rgba::from_argb(0xFF111113),
                divider: Rgba::from_argb(0x14111113),
                corner_radius_px: f32_bits_free::Px(12),
            },
            (SkinId::LiquidGlass, true) => Self {
                is_dark: true,
                is_liquid_glass: true,
                sheet_top: Rgba::from_argb(0xCC18181D),
                sheet_bottom: Rgba::from_argb(0xDF101014),
                sheet_border: Rgba::from_argb(0x22FFFFFF),
                sheet_rim: Rgba::from_argb(0x38FFFFFF),
                ink: Rgba::from_argb(0xFFF4F4F5),
                ink_secondary: Rgba::from_argb(0xFFA1A1AA),
                ink_muted: Rgba::from_argb(0x99A1A1AA),
                accent: Rgba::from_argb(0xFF95B9F1),
                accent_soft: Rgba::from_argb(0x2995B9F1),
                accent_border: Rgba::from_argb(0x5295B9F1),
                highlight_fill: Rgba::from_argb(0x2E95B9F1),
                highlight_ink: Rgba::from_argb(0xFFFFFFFF),
                divider: Rgba::from_argb(0x1AFFFFFF),
                corner_radius_px: f32_bits_free::Px(12),
            },
            (SkinId::PaperElevated, false) => Self {
                is_dark: false,
                is_liquid_glass: false,
                sheet_top: Rgba::from_argb(0xFFFFFFFF),
                sheet_bottom: Rgba::from_argb(0xFFF5F5F7),
                sheet_border: Rgba::from_argb(0x1F111113),
                sheet_rim: Rgba::from_argb(0x00FFFFFF),
                ink: Rgba::from_argb(0xFF111113),
                ink_secondary: Rgba::from_argb(0xFF52525B),
                ink_muted: Rgba::from_argb(0xFF71717A),
                accent: Rgba::from_argb(0xFF2F5FA8),
                accent_soft: Rgba::from_argb(0x1A2F5FA8),
                accent_border: Rgba::from_argb(0x402F5FA8),
                highlight_fill: Rgba::from_argb(0x172F5FA8),
                highlight_ink: Rgba::from_argb(0xFF111113),
                divider: Rgba::from_argb(0x14111113),
                corner_radius_px: f32_bits_free::Px(8),
            },
            (SkinId::PaperElevated, true) => Self {
                is_dark: true,
                is_liquid_glass: false,
                sheet_top: Rgba::from_argb(0xFF1A1A1E),
                sheet_bottom: Rgba::from_argb(0xFF141417),
                sheet_border: Rgba::from_argb(0x1FFFFFFF),
                sheet_rim: Rgba::from_argb(0x00FFFFFF),
                ink: Rgba::from_argb(0xFFF4F4F5),
                ink_secondary: Rgba::from_argb(0xFFA1A1AA),
                ink_muted: Rgba::from_argb(0xFF71717A),
                accent: Rgba::from_argb(0xFF95B9F1),
                accent_soft: Rgba::from_argb(0x2695B9F1),
                accent_border: Rgba::from_argb(0x4D95B9F1),
                highlight_fill: Rgba::from_argb(0x2695B9F1),
                highlight_ink: Rgba::from_argb(0xFFFFFFFF),
                divider: Rgba::from_argb(0x18FFFFFF),
                corner_radius_px: f32_bits_free::Px(8),
            },
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn liquid_glass_uses_silan_cobalt_accents() {
        let light = Palette::resolve(SkinId::LiquidGlass, false);
        assert!(light.is_liquid_glass);
        assert_eq!(light.accent, Rgba::from_argb(0xFF2F5FA8));
        assert!(light.sheet_top.a < 255);

        let dark = Palette::resolve(SkinId::LiquidGlass, true);
        assert!(dark.is_dark);
        assert_eq!(dark.accent, Rgba::from_argb(0xFF95B9F1));
    }
}
