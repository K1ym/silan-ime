#[cfg(feature = "net")]
pub mod ai;
pub mod config;
#[cfg(feature = "net")]
pub mod dpop;
#[cfg(feature = "net")]
pub mod events;
pub mod ipc;
pub mod keymap;
pub mod palette;
#[cfg(feature = "net")]
pub mod silan_auth;
#[cfg(feature = "net")]
pub mod voice;

pub const VERSION: &str = env!("CARGO_PKG_VERSION");
pub const IME_PROTOCOL_VERSION: &str = "ime-m5";
pub const DEFAULT_SCOPES: &str = "ime:assist ime:memory:write ime:voice:transcribe";
