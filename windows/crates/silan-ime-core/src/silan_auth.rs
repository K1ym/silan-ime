//! Silan v0.4 / v0.5 (`ime-m5`) OAuth Pairing, 30-day Refresh Token Renewal, Health Check,
//! pairUrl parser, and Disconnect client. Strictly aligned with `packages/contracts/src/ime.ts`.

use crate::dpop::DpopSigner;
use crate::DEFAULT_SCOPES;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

pub const GRANT_TYPE_PAIRING_TOKEN: &str = "urn:silan:params:oauth:grant-type:pairing-token";
pub const GRANT_TYPE_REFRESH_TOKEN: &str = "refresh_token";

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct TokenGrant {
    pub token_type: String,
    pub access_token: String,
    pub refresh_token: Option<String>,
    pub expires_in_sec: u64,
    pub access_expires_at_ms: i64,
    pub renewal_expires_at_ms: i64,
    pub scopes: Vec<String>,
    pub device_id: Option<String>,
    pub compartment_id: Option<String>,
    pub allowed_space_ids: Vec<String>,
    pub authority_epoch: u64,
    pub jkt: Option<String>,
}

/// Parses a Silan v0.4/v0.5 QR / Web pairing URL (`<origin>/pair#token=<oneTimeToken>`)
/// into `(origin, one_time_token)` without external URL parser dependencies.
pub fn parse_pair_url(raw: &str) -> Option<(String, String)> {
    let trimmed = raw.trim();
    let (scheme, rest) = if let Some(r) = trimmed.strip_prefix("https://") {
        ("https", r)
    } else if let Some(r) = trimmed.strip_prefix("http://") {
        ("http", r)
    } else {
        return None;
    };
    let (before_hash, frag) = rest.split_once('#')?;
    let (host_port, path) = before_hash.split_once('/')?;
    if host_port.is_empty() || host_port.contains(char::is_whitespace) {
        return None;
    }
    let clean_path = path.split('?').next().unwrap_or("").trim_end_matches('/');
    if clean_path != "pair" {
        return None;
    }
    let token = frag.strip_prefix("token=")?.trim();
    if token.len() < 16 || token.len() > 256 {
        return None;
    }
    if !token
        .bytes()
        .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
    {
        return None;
    }
    Some((format!("{scheme}://{host_port}"), token.to_string()))
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct HealthStatus {
    pub ok: bool,
    pub protocol_version: String,
    pub scopes: Vec<String>,
    pub authority_epoch: u64,
    pub server_time_ms: i64,
}

pub fn normalize_base_url(raw: &str) -> String {
    raw.trim().trim_end_matches('/').to_string()
}

pub fn now_epoch_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as i64
}

fn http_agent() -> ureq::Agent {
    ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(10))
        .timeout_read(Duration::from_secs(20))
        .build()
}

/// Exchanges a one-time pairing token for a DPoP-bound Silan v0.3 session.
pub fn exchange_pairing_token(
    server_url: &str,
    pairing_token: &str,
    device_label: &str,
    signer: &DpopSigner,
) -> Result<TokenGrant, String> {
    let url = format!("{}/oauth/token", normalize_base_url(server_url));
    let proof = signer.create_proof("POST", &url, None)?;
    let body = json!({
        "grant_type": GRANT_TYPE_PAIRING_TOKEN,
        "pairing_token": pairing_token.trim(),
        "scope": DEFAULT_SCOPES,
        "device_label": device_label.trim(),
    });
    let resp = http_agent()
        .post(&url)
        .set("DPoP", &proof)
        .set("Accept", "application/json")
        .send_json(body)
        .map_err(format_ureq_err)?;
    let val: Value = resp
        .into_json()
        .map_err(|e| format!("invalid token JSON: {e}"))?;
    parse_token_response(&val)
}

/// Renews an active Silan v0.3 session via `grant_type=refresh_token` + fresh DPoP proof.
pub fn refresh_session(
    server_url: &str,
    refresh_token: &str,
    signer: &DpopSigner,
) -> Result<TokenGrant, String> {
    let url = format!("{}/oauth/token", normalize_base_url(server_url));
    let proof = signer.create_proof("POST", &url, None)?;
    let body = json!({
        "grant_type": GRANT_TYPE_REFRESH_TOKEN,
        "refresh_token": refresh_token.trim(),
    });
    let resp = http_agent()
        .post(&url)
        .set("DPoP", &proof)
        .set("Accept", "application/json")
        .send_json(body)
        .map_err(format_ureq_err)?;
    let val: Value = resp
        .into_json()
        .map_err(|e| format!("invalid refresh JSON: {e}"))?;
    parse_token_response(&val)
}

pub fn check_health(
    server_url: &str,
    access_token: &str,
    signer: &DpopSigner,
) -> Result<HealthStatus, String> {
    let url = format!("{}/api/ime/health", normalize_base_url(server_url));
    let proof = signer.create_proof("GET", &url, Some(access_token))?;
    let resp = http_agent()
        .get(&url)
        .set("Authorization", &format!("DPoP {access_token}"))
        .set("DPoP", &proof)
        .set("Accept", "application/json")
        .call()
        .map_err(format_ureq_err)?;
    let val: Value = resp
        .into_json()
        .map_err(|e| format!("invalid health JSON: {e}"))?;
    parse_health_response(&val)
}

pub fn disconnect(
    server_url: &str,
    access_token: &str,
    device_id: &str,
    shred_compartment: bool,
    signer: &DpopSigner,
) -> Result<(), String> {
    let url = format!("{}/api/ime/disconnect", normalize_base_url(server_url));
    let proof = signer.create_proof("POST", &url, Some(access_token))?;
    let body = json!({
        "deviceId": device_id,
        "shredCompartment": shred_compartment,
    });
    http_agent()
        .post(&url)
        .set("Authorization", &format!("DPoP {access_token}"))
        .set("DPoP", &proof)
        .set("Accept", "application/json")
        .send_json(body)
        .map_err(format_ureq_err)?;
    Ok(())
}

/// Parses Silan v0.3 camelCase token responses with graceful fallback to OAuth snake_case.
pub fn parse_token_response(val: &Value) -> Result<TokenGrant, String> {
    let access_token = val
        .get("accessToken")
        .or_else(|| val.get("access_token"))
        .and_then(Value::as_str)
        .filter(|s| !s.is_empty())
        .ok_or("missing accessToken in /oauth/token response")?
        .to_string();

    let token_type = val
        .get("tokenType")
        .or_else(|| val.get("token_type"))
        .and_then(Value::as_str)
        .unwrap_or("DPoP")
        .to_string();

    let refresh_token = val
        .get("refreshToken")
        .or_else(|| val.get("refresh_token"))
        .and_then(Value::as_str)
        .filter(|s| !s.is_empty())
        .map(str::to_string);

    let expires_in_sec = val
        .get("expiresInSec")
        .or_else(|| val.get("expires_in"))
        .and_then(Value::as_u64)
        .unwrap_or(3600);

    let now = now_epoch_ms();
    let access_expires_at_ms = val
        .get("accessExpiresAtMs")
        .and_then(Value::as_i64)
        .unwrap_or_else(|| now + (expires_in_sec as i64) * 1000);

    let renewal_expires_at_ms = val
        .get("renewalExpiresAtMs")
        .and_then(Value::as_i64)
        .unwrap_or_else(|| now + 30_i64 * 24 * 3600 * 1000);

    let scopes: Vec<String> = if let Some(arr) = val.get("scopes").and_then(Value::as_array) {
        arr.iter()
            .filter_map(Value::as_str)
            .map(str::to_string)
            .collect()
    } else if let Some(scope_str) = val.get("scope").and_then(Value::as_str) {
        scope_str
            .split_whitespace()
            .map(str::to_string)
            .collect()
    } else {
        Vec::new()
    };

    Ok(TokenGrant {
        token_type,
        access_token,
        refresh_token,
        expires_in_sec,
        access_expires_at_ms,
        renewal_expires_at_ms,
        scopes,
        device_id: val
            .get("deviceId")
            .or_else(|| val.get("device_id"))
            .and_then(Value::as_str)
            .map(str::to_string),
        compartment_id: val
            .get("compartmentId")
            .or_else(|| val.get("compartment_id"))
            .and_then(Value::as_str)
            .map(str::to_string),
        allowed_space_ids: val
            .get("allowedSpaceIds")
            .or_else(|| val.get("allowed_space_ids"))
            .and_then(Value::as_array)
            .map(|arr| {
                arr.iter()
                    .filter_map(Value::as_str)
                    .map(str::to_string)
                    .collect()
            })
            .unwrap_or_default(),
        authority_epoch: val
            .get("authorityEpoch")
            .or_else(|| val.get("authority_epoch"))
            .and_then(Value::as_u64)
            .unwrap_or(0),
        jkt: val.get("jkt").and_then(Value::as_str).map(str::to_string),
    })
}

pub fn parse_health_response(val: &Value) -> Result<HealthStatus, String> {
    let ok = val.get("ok").and_then(Value::as_bool).unwrap_or(false);
    let protocol_version = val
        .get("protocolVersion")
        .and_then(Value::as_str)
        .unwrap_or("ime-m5")
        .to_string();
    let scopes = val
        .get("scopes")
        .and_then(Value::as_array)
        .map(|arr| {
            arr.iter()
                .filter_map(Value::as_str)
                .map(str::to_string)
                .collect()
        })
        .unwrap_or_default();
    let authority_epoch = val
        .get("authorityEpoch")
        .and_then(Value::as_u64)
        .unwrap_or(0);
    let server_time_ms = val
        .get("serverTimeMs")
        .and_then(Value::as_i64)
        .unwrap_or(0);
    Ok(HealthStatus {
        ok,
        protocol_version,
        scopes,
        authority_epoch,
        server_time_ms,
    })
}

pub fn map_silan_http_error(code: u16, body: &str) -> String {
    let lower = body.to_ascii_lowercase();
    if code == 410 && lower.contains("compartmentshredded") {
        return "该空间记忆已彻底遗忘 (HTTP 410)，请清空或更换 Space ID".into();
    }
    if code == 403 && lower.contains("space_not_authorized") {
        return "当前设备未被授权访问此空间 (HTTP 403)".into();
    }
    if code == 503 && (lower.contains("asr") || lower.contains("unconfigured")) {
        return "Silan 服务端未配置语音转写引擎 (HTTP 503)".into();
    }
    if code == 503 && lower.contains("incomplete_purge") {
        return "服务端正在清理数据，请稍后重试 (HTTP 503)".into();
    }
    if code == 429 {
        return "请求过于频繁，请稍后再试 (HTTP 429)".into();
    }
    if code == 401 {
        return "Silan 会话凭证已失效，请重新检测或重新配对 (HTTP 401)".into();
    }
    let snippet: String = body.chars().take(240).collect();
    format!("HTTP {code}: {snippet}")
}

pub fn format_ureq_err(err: ureq::Error) -> String {
    match err {
        ureq::Error::Status(code, resp) => {
            let body = resp.into_string().unwrap_or_default();
            map_silan_http_error(code, &body)
        }
        ureq::Error::Transport(t) => format!("网络请求失败: {t}"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_v03_camelcase_and_oauth_snakecase_token_responses() {
        let camel = json!({
            "tokenType": "DPoP",
            "accessToken": "acc-1",
            "refreshToken": "ref-1",
            "expiresInSec": 1800,
            "accessExpiresAtMs": 2_000_000,
            "renewalExpiresAtMs": 5_000_000,
            "scopes": ["ime:assist", "ime:memory:write"],
            "deviceId": "dev-win-1",
            "compartmentId": "cmp-1",
            "authorityEpoch": 3,
            "jkt": "thumb"
        });
        let g = parse_token_response(&camel).unwrap();
        assert_eq!(g.access_token, "acc-1");
        assert_eq!(g.refresh_token.as_deref(), Some("ref-1"));
        assert_eq!(g.device_id.as_deref(), Some("dev-win-1"));
        assert_eq!(g.authority_epoch, 3);
        assert_eq!(g.scopes, vec!["ime:assist", "ime:memory:write"]);

        let snake = json!({
            "token_type": "DPoP",
            "access_token": "acc-2",
            "refresh_token": "ref-2",
            "expires_in": 900,
            "scope": "ime:assist ime:voice:transcribe"
        });
        let g2 = parse_token_response(&snake).unwrap();
        assert_eq!(g2.access_token, "acc-2");
        assert_eq!(g2.refresh_token.as_deref(), Some("ref-2"));
        assert_eq!(g2.scopes, vec!["ime:assist", "ime:voice:transcribe"]);
    }

    #[test]
    fn parses_v03_health_response() {
        let h = parse_health_response(&json!({
            "ok": true,
            "protocolVersion": "ime-m5",
            "scopes": ["ime:assist"],
            "authorityEpoch": 7,
            "serverTimeMs": 1797600000000_i64
        }))
        .unwrap();
        assert!(h.ok);
        assert_eq!(h.protocol_version, "ime-m5");
        assert_eq!(h.authority_epoch, 7);
    }

    #[test]
    fn parses_v04_pair_url_and_maps_v04_errors() {
        let (origin, tok) =
            parse_pair_url("https://silan.example.com:8443/pair#token=pair_tok_1234567890abcdef")
                .unwrap();
        assert_eq!(origin, "https://silan.example.com:8443");
        assert_eq!(tok, "pair_tok_1234567890abcdef");
        assert!(parse_pair_url("https://silan.example.com/other#token=short").is_none());
        assert!(parse_pair_url("not-a-url").is_none());

        let e410 = map_silan_http_error(410, r#"{"error":"CompartmentShredded"}"#);
        assert!(e410.contains("彻底遗忘"));
        let e403 = map_silan_http_error(403, r#"{"error":"space_not_authorized"}"#);
        assert!(e403.contains("未被授权"));
        let e503 = map_silan_http_error(503, r#"{"error":"asr_unconfigured"}"#);
        assert!(e503.contains("语音转写"));
    }
}
