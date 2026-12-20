//! Win32 Virtual-Key (VK_*) to X11/Rime keysym + modifier mask translation,
//! plus clean Shift tap-to-toggle CN/EN state tracking.

/// Rime modifier mask bits (X11-compatible, matching librime key_event.h).
pub const MASK_SHIFT: i32 = 1 << 0;
pub const MASK_LOCK: i32 = 1 << 1;
pub const MASK_CONTROL: i32 = 1 << 2;
pub const MASK_ALT: i32 = 1 << 3;
pub const MASK_RELEASE: i32 = 1 << 30;

// Common Win32 virtual key codes (platform-independent constants for cross-platform tests).
pub const VK_BACK: u32 = 0x08;
pub const VK_TAB: u32 = 0x09;
pub const VK_RETURN: u32 = 0x0D;
pub const VK_SHIFT: u32 = 0x10;
pub const VK_CONTROL: u32 = 0x11;
pub const VK_MENU: u32 = 0x12;
pub const VK_CAPITAL: u32 = 0x14;
pub const VK_ESCAPE: u32 = 0x1B;
pub const VK_SPACE: u32 = 0x20;
pub const VK_PRIOR: u32 = 0x21; // Page Up
pub const VK_NEXT: u32 = 0x22;  // Page Down
pub const VK_END: u32 = 0x23;
pub const VK_HOME: u32 = 0x24;
pub const VK_LEFT: u32 = 0x25;
pub const VK_UP: u32 = 0x26;
pub const VK_RIGHT: u32 = 0x27;
pub const VK_DOWN: u32 = 0x28;
pub const VK_DELETE: u32 = 0x2E;
pub const VK_LSHIFT: u32 = 0xA0;
pub const VK_RSHIFT: u32 = 0xA1;
pub const VK_LCONTROL: u32 = 0xA2;
pub const VK_RCONTROL: u32 = 0xA3;
pub const VK_LMENU: u32 = 0xA4;
pub const VK_RMENU: u32 = 0xA5;
pub const VK_OEM_1: u32 = 0xBA;      // ;:
pub const VK_OEM_PLUS: u32 = 0xBB;   // =+
pub const VK_OEM_COMMA: u32 = 0xBC;  // ,<
pub const VK_OEM_MINUS: u32 = 0xBD;  // -_
pub const VK_OEM_PERIOD: u32 = 0xBE; // .>
pub const VK_OEM_2: u32 = 0xBF;      // /?
pub const VK_OEM_3: u32 = 0xC0;      // `~
pub const VK_OEM_4: u32 = 0xDB;      // [{
pub const VK_OEM_5: u32 = 0xDC;      // \|
pub const VK_OEM_6: u32 = 0xDD;      // ]}
pub const VK_OEM_7: u32 = 0xDE;      // '"

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RimeKey {
    pub keycode: i32,
    pub mask: i32,
}

pub fn is_shift_vk(vk: u32) -> bool {
    matches!(vk, VK_SHIFT | VK_LSHIFT | VK_RSHIFT)
}

pub fn is_modifier_vk(vk: u32) -> bool {
    matches!(
        vk,
        VK_SHIFT | VK_LSHIFT | VK_RSHIFT | VK_CONTROL | VK_LCONTROL | VK_RCONTROL | VK_MENU | VK_LMENU | VK_RMENU | VK_CAPITAL
    )
}

/// Converts a Win32 VK + modifiers into a Rime X11 keysym and mask.
pub fn vk_to_rime_key(
    vk: u32,
    key_up: bool,
    shift: bool,
    ctrl: bool,
    alt: bool,
    caps_lock: bool,
) -> Option<RimeKey> {
    let mut mask = 0;
    if shift {
        mask |= MASK_SHIFT;
    }
    if caps_lock {
        mask |= MASK_LOCK;
    }
    if ctrl {
        mask |= MASK_CONTROL;
    }
    if alt {
        mask |= MASK_ALT;
    }
    if key_up {
        mask |= MASK_RELEASE;
    }

    let keycode: i32 = match vk {
        VK_BACK => 0xFF08,
        VK_TAB => 0xFF09,
        VK_RETURN => 0xFF0D,
        VK_ESCAPE => 0xFF1B,
        VK_SPACE => 0x0020,
        VK_HOME => 0xFF50,
        VK_LEFT => 0xFF51,
        VK_UP => 0xFF52,
        VK_RIGHT => 0xFF53,
        VK_DOWN => 0xFF54,
        VK_PRIOR => 0xFF55,
        VK_NEXT => 0xFF56,
        VK_END => 0xFF57,
        VK_DELETE => 0xFFFF,
        VK_SHIFT | VK_LSHIFT => 0xFFE1,
        VK_RSHIFT => 0xFFE2,
        VK_CONTROL | VK_LCONTROL => 0xFFE3,
        VK_RCONTROL => 0xFFE4,
        VK_CAPITAL => 0xFFE5,
        VK_MENU | VK_LMENU => 0xFFE9,
        VK_RMENU => 0xFFEA,
        0x30..=0x39 => {
            if shift {
                const SHIFTED_DIGITS: [u8; 10] = *b")!@#$%^&*(";
                SHIFTED_DIGITS[(vk - 0x30) as usize] as i32
            } else {
                vk as i32
            }
        }
        0x41..=0x5A => {
            let upper = shift ^ caps_lock;
            if upper {
                vk as i32
            } else {
                (vk + 32) as i32
            }
        }
        VK_OEM_1 => (if shift { b':' } else { b';' }) as i32,
        VK_OEM_PLUS => (if shift { b'+' } else { b'=' }) as i32,
        VK_OEM_COMMA => (if shift { b'<' } else { b',' }) as i32,
        VK_OEM_MINUS => (if shift { b'_' } else { b'-' }) as i32,
        VK_OEM_PERIOD => (if shift { b'>' } else { b'.' }) as i32,
        VK_OEM_2 => (if shift { b'?' } else { b'/' }) as i32,
        VK_OEM_3 => (if shift { b'~' } else { b'`' }) as i32,
        VK_OEM_4 => (if shift { b'{' } else { b'[' }) as i32,
        VK_OEM_5 => (if shift { b'|' } else { b'\\' }) as i32,
        VK_OEM_6 => (if shift { b'}' } else { b']' }) as i32,
        VK_OEM_7 => (if shift { b'"' } else { b'\'' }) as i32,
        _ => return None,
    };

    Some(RimeKey { keycode, mask })
}

/// Tracks standalone Shift key taps (standard Chinese Windows IME CN/EN toggle).
#[derive(Debug, Default, Clone)]
pub struct ShiftTapDetector {
    shift_down_alone: bool,
}

impl ShiftTapDetector {
    /// Feeds a key event and returns `true` when Shift was pressed and released cleanly alone.
    pub fn on_key(&mut self, vk: u32, key_up: bool, ctrl: bool, alt: bool) -> bool {
        if ctrl || alt {
            self.shift_down_alone = false;
            return false;
        }
        if is_shift_vk(vk) {
            if !key_up {
                self.shift_down_alone = true;
                false
            } else {
                let triggered = self.shift_down_alone;
                self.shift_down_alone = false;
                triggered
            }
        } else {
            self.shift_down_alone = false;
            false
        }
    }

    pub fn reset(&mut self) {
        self.shift_down_alone = false;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn maps_letters_digits_and_punctuation() {
        let a = vk_to_rime_key(0x41, false, false, false, false, false).unwrap();
        assert_eq!(a.keycode, 'a' as i32);
        assert_eq!(a.mask, 0);

        let cap_a = vk_to_rime_key(0x41, false, true, false, false, false).unwrap();
        assert_eq!(cap_a.keycode, 'A' as i32);
        assert_eq!(cap_a.mask, MASK_SHIFT);

        let bang = vk_to_rime_key(0x31, false, true, false, false, false).unwrap();
        assert_eq!(bang.keycode, '!' as i32);

        let comma = vk_to_rime_key(VK_OEM_COMMA, false, false, false, false, false).unwrap();
        assert_eq!(comma.keycode, ',' as i32);

        let enter_up = vk_to_rime_key(VK_RETURN, true, false, false, false, false).unwrap();
        assert_eq!(enter_up.keycode, 0xFF0D);
        assert_eq!(enter_up.mask, MASK_RELEASE);
    }

    #[test]
    fn shift_tap_detector_only_triggers_when_released_alone() {
        let mut d = ShiftTapDetector::default();
        assert!(!d.on_key(VK_LSHIFT, false, false, false));
        assert!(d.on_key(VK_LSHIFT, true, false, false));

        // Shift + A must NOT toggle CN/EN.
        assert!(!d.on_key(VK_LSHIFT, false, false, false));
        assert!(!d.on_key(0x41, false, false, false));
        assert!(!d.on_key(0x41, true, false, false));
        assert!(!d.on_key(VK_LSHIFT, true, false, false));
    }
}
