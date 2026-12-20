use crate::palette::SkinId;
use serde::{Deserialize, Serialize};
use std::fs;
use std::io;
use std::path::Path;

pub const SCHEMA_PINYIN: &str = "silan_pinyin";
pub const SCHEMA_PINYIN_FUZZY: &str = "silan_pinyin_fuzzy";
pub const SCHEMA_SHUANGPIN_XIAOHE: &str = "silan_shuangpin_xiaohe";

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default)]
pub struct SilanConfig {
    pub schema_id: String,
    pub skin: SkinId,
    pub horizontal_candidates: bool,
    pub page_size: u8,
    pub shift_toggles_ascii: bool,
    pub candidate_font_size: u16,

    // Standalone OpenAI-compatible AI settings (never requires Silan)
    pub openai_base_url: String,
    pub openai_model: String,
    pub openai_fast_model: String,
    pub openai_whisper_model: String,

    // Silan v0.4 / v0.5 paired backend settings (tokens live in DPAPI-encrypted SecretBundle!)
    pub silan_server_url: String,
    pub silan_device_id: String,
    pub silan_compartment_id: String,
    pub silan_space_id: String,
    pub silan_allowed_space_ids: Vec<String>,
    pub silan_authority_epoch: u64,
    pub silan_scopes: Vec<String>,
    pub silan_access_expires_at_ms: i64,
    pub silan_renewal_expires_at_ms: i64,
    pub silan_typing_sync_enabled: bool,
    pub silan_include_app_name: bool,
    pub silan_remote_voice_enabled: bool,
    pub voice_auto_polish: bool,
}

impl Default for SilanConfig {
    fn default() -> Self {
        Self {
            schema_id: SCHEMA_PINYIN.to_string(),
            skin: SkinId::LiquidGlass,
            horizontal_candidates: true,
            page_size: 9,
            shift_toggles_ascii: true,
            candidate_font_size: 15,
            openai_base_url: String::new(),
            openai_model: String::new(),
            openai_fast_model: String::new(),
            openai_whisper_model: "whisper-1".to_string(),
            silan_server_url: String::new(),
            silan_device_id: String::new(),
            silan_compartment_id: String::new(),
            silan_space_id: String::new(),
            silan_allowed_space_ids: Vec::new(),
            silan_authority_epoch: 0,
            silan_scopes: Vec::new(),
            silan_access_expires_at_ms: 0,
            silan_renewal_expires_at_ms: 0,
            silan_typing_sync_enabled: false,
            silan_include_app_name: true,
            silan_remote_voice_enabled: true,
            voice_auto_polish: true,
        }
    }
}

impl SilanConfig {
    pub fn is_silan_paired(&self) -> bool {
        !self.silan_server_url.trim().is_empty() && !self.silan_device_id.trim().is_empty()
    }

    pub fn active_space_id(&self) -> Option<&str> {
        let s = self.silan_space_id.trim();
        if s.is_empty() { None } else { Some(s) }
    }

    pub fn is_openai_configured(&self, secrets: &SecretBundle) -> bool {
        !self.openai_base_url.trim().is_empty()
            && !self.openai_model.trim().is_empty()
            && !secrets.openai_api_key.trim().is_empty()
    }

    pub fn effective_fast_model(&self) -> &str {
        let fast = self.openai_fast_model.trim();
        if !fast.is_empty() {
            fast
        } else {
            self.openai_model.trim()
        }
    }

    pub fn load_or_default(path: &Path) -> Self {
        match fs::read_to_string(path) {
            Ok(raw) => serde_json::from_str(&raw).unwrap_or_default(),
            Err(_) => Self::default(),
        }
    }

    pub fn save(&self, path: &Path) -> io::Result<()> {
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent)?;
        }
        let json = serde_json::to_string_pretty(self)
            .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
        let tmp = path.with_extension("json.tmp");
        fs::write(&tmp, json)?;
        fs::rename(&tmp, path)
    }
}

/// Sensitive credentials stored exclusively in Windows DPAPI-encrypted `secrets.bin`.
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default)]
pub struct SecretBundle {
    pub openai_api_key: String,
    pub silan_access_token: String,
    pub silan_refresh_token: String,
    pub dpop_private_key_pem: String,
}

impl SecretBundle {
    pub fn clear_silan_session(&mut self) {
        self.silan_access_token.clear();
        self.silan_refresh_token.clear();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fast_model_falls_back_to_main_model() {
        let mut cfg = SilanConfig::default();
        cfg.openai_model = "gpt-4o".into();
        assert_eq!(cfg.effective_fast_model(), "gpt-4o");
        cfg.openai_fast_model = "gpt-4o-mini".into();
        assert_eq!(cfg.effective_fast_model(), "gpt-4o-mini");
    }

    #[test]
    fn config_roundtrips_json() {
        let mut cfg = SilanConfig::default();
        cfg.schema_id = SCHEMA_SHUANGPIN_XIAOHE.into();
        cfg.silan_server_url = "https://silan.example.com".into();
        cfg.silan_device_id = "dev-123".into();
        let json = serde_json::to_string(&cfg).unwrap();
        let back: SilanConfig = serde_json::from_str(&json).unwrap();
        assert_eq!(cfg, back);
        assert!(back.is_silan_paired());
    }
}
