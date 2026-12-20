//! Silan v0.3 Typing Data Uploader (`POST /api/ime/events` single `.strict()` event +
//! `DELETE /api/ime/events?range=24h|all`) with Windows sensitive-process privacy guard.

use crate::dpop::DpopSigner;
use crate::silan_auth::{format_ureq_err, normalize_base_url, now_epoch_ms};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::time::Duration;
use uuid::Uuid;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TypingEventType {
    TypingCapture,
    CommitmentCandidate,
    VoiceMemo,
}

impl TypingEventType {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::TypingCapture => "typing_capture",
            Self::CommitmentCandidate => "commitment_candidate",
            Self::VoiceMemo => "voice_memo",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TypingEvent {
    pub client_event_id: String,
    pub event_type: TypingEventType,
    pub text: String,
    pub app_package: String,
    pub captured_at_ms: i64,
    pub space_id: Option<String>,
}

impl TypingEvent {
    pub fn new(event_type: TypingEventType, text: String, app_package: String) -> Self {
        Self {
            client_event_id: Uuid::new_v4().to_string(),
            event_type,
            text,
            app_package,
            captured_at_ms: now_epoch_ms(),
            space_id: None,
        }
    }

    pub fn with_space_id(mut self, space_id: Option<&str>) -> Self {
        self.space_id = space_id
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        self
    }

    /// Strict Silan v0.4/v0.5 `POST /api/ime/events` JSON body (zero extra fields).
    pub fn to_strict_json(&self) -> Value {
        let mut obj = serde_json::Map::new();
        obj.insert("clientEventId".into(), json!(self.client_event_id));
        obj.insert("type".into(), json!(self.event_type.as_str()));
        obj.insert("text".into(), json!(self.text));
        obj.insert("appPackage".into(), json!(self.app_package));
        obj.insert("capturedAtMs".into(), json!(self.captured_at_ms));
        if let Some(ref sid) = self.space_id {
            if !sid.trim().is_empty() {
                obj.insert("spaceId".into(), json!(sid));
            }
        }
        obj.insert("isSensitiveField".into(), json!(false));
        Value::Object(obj)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum UploadOutcome {
    Accepted,
    Deduplicated,
    BlockedByServer,
    CompartmentShredded,
}

/// Hard-blocked sensitive Windows executables (password managers, credential prompts, wallets).
const BLOCKED_PROCESS_SUBSTRINGS: &[&str] = &[
    "keepass",
    "1password",
    "bitwarden",
    "lastpass",
    "dashlane",
    "enpass",
    "credentialuibroker",
    "consent.exe",
    "logonui",
    "lockapp",
    "secureshell",
    "putty",
];

pub fn is_sensitive_process(process_name: &str) -> bool {
    let lower = process_name.trim().to_ascii_lowercase();
    if lower.is_empty() {
        return false;
    }
    BLOCKED_PROCESS_SUBSTRINGS
        .iter()
        .any(|needle| lower.contains(needle))
}

pub fn upload_single_event(
    server_url: &str,
    access_token: &str,
    signer: &DpopSigner,
    event: &TypingEvent,
) -> Result<UploadOutcome, String> {
    let url = format!("{}/api/ime/events", normalize_base_url(server_url));
    let proof = signer.create_proof("POST", &url, Some(access_token))?;
    let agent = ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(8))
        .timeout_read(Duration::from_secs(12))
        .build();
    let resp = match agent
        .post(&url)
        .set("Authorization", &format!("DPoP {access_token}"))
        .set("DPoP", &proof)
        .set("Accept", "application/json")
        .send_json(event.to_strict_json())
    {
        Ok(r) => r,
        Err(ureq::Error::Status(410, _)) => return Ok(UploadOutcome::CompartmentShredded),
        Err(e) => return Err(format_ureq_err(e)),
    };
    let val: Value = resp
        .into_json()
        .map_err(|e| format!("invalid event response JSON: {e}"))?;
    Ok(parse_event_outcome(&val))
}

pub fn parse_event_outcome(val: &Value) -> UploadOutcome {
    if val.get("deduplicated").and_then(Value::as_bool) == Some(true) {
        UploadOutcome::Deduplicated
    } else if val.get("blocked").and_then(Value::as_bool) == Some(true) {
        UploadOutcome::BlockedByServer
    } else {
        UploadOutcome::Accepted
    }
}

pub fn delete_events_by_range(
    server_url: &str,
    access_token: &str,
    signer: &DpopSigner,
    range: &str,
) -> Result<u64, String> {
    let url = format!(
        "{}/api/ime/events?range={}",
        normalize_base_url(server_url),
        range
    );
    let proof = signer.create_proof("DELETE", &url, Some(access_token))?;
    let agent = ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(8))
        .timeout_read(Duration::from_secs(12))
        .build();
    let resp = agent
        .delete(&url)
        .set("Authorization", &format!("DPoP {access_token}"))
        .set("DPoP", &proof)
        .set("Accept", "application/json")
        .call()
        .map_err(format_ureq_err)?;
    let val: Value = resp
        .into_json()
        .map_err(|e| format!("invalid delete response JSON: {e}"))?;
    parse_delete_count(&val)
}

pub fn parse_delete_count(val: &Value) -> Result<u64, String> {
    val.get("deletedCount")
        .and_then(Value::as_u64)
        .ok_or_else(|| "missing deletedCount in DELETE /api/ime/events response".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn serializes_strict_single_event_payload() {
        let ev = TypingEvent {
            client_event_id: "ev-1".into(),
            event_type: TypingEventType::TypingCapture,
            text: "明天下午三点开会".into(),
            app_package: "WeChat.exe".into(),
            captured_at_ms: 1797600000000,
            space_id: None,
        };
        let v = ev.to_strict_json();
        let obj = v.as_object().unwrap();
        assert_eq!(obj.len(), 6);
        assert_eq!(obj["clientEventId"], "ev-1");
        assert_eq!(obj["type"], "typing_capture");
        assert_eq!(obj["isSensitiveField"], false);

        let ev_space = ev.with_space_id(Some("sp-1"));
        let v2 = ev_space.to_strict_json();
        assert_eq!(v2.as_object().unwrap().len(), 7);
        assert_eq!(v2["spaceId"], "sp-1");
    }

    #[test]
    fn blocks_password_managers_and_parses_delete_count() {
        assert!(is_sensitive_process("1Password.exe"));
        assert!(is_sensitive_process("KeePassXC.exe"));
        assert!(is_sensitive_process("CredentialUIBroker.exe"));
        assert!(!is_sensitive_process("notepad.exe"));
        assert!(!is_sensitive_process("Code.exe"));

        assert_eq!(
            parse_event_outcome(&json!({"deduplicated": true})),
            UploadOutcome::Deduplicated
        );
        assert_eq!(
            parse_event_outcome(&json!({"blocked": true})),
            UploadOutcome::BlockedByServer
        );
        assert_eq!(parse_delete_count(&json!({"range": "24h", "deletedCount": 14})).unwrap(), 14);
    }
}
