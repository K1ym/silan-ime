//! Silan v0.3 flat SSE `/api/ime/assist` client, OpenAI-compatible dual-tier client
//! (`model` vs `fast_model`), and rolling multi-turn `AskSilanSession`.

use crate::config::{SecretBundle, SilanConfig};
use crate::dpop::DpopSigner;
use crate::silan_auth::{format_ureq_err, normalize_base_url};
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use std::io::{BufRead, BufReader};
use std::time::Duration;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AssistTask {
    Rewrite,
    Complete,
    AskSilan,
    VoicePolish,
}

impl AssistTask {
    pub fn as_v03_str(self) -> &'static str {
        match self {
            Self::Rewrite => "rewrite",
            Self::Complete => "complete",
            Self::AskSilan => "ask_silan",
            Self::VoicePolish => "voice_polish",
        }
    }

    pub fn prefers_fast_model(self) -> bool {
        matches!(self, Self::Complete | Self::VoicePolish)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RewriteAction {
    Polish,
    TranslateEn,
    TranslateZh,
    Shorten,
    Formal,
    Casual,
}

impl RewriteAction {
    pub fn label(self) -> &'static str {
        match self {
            Self::Polish => "润色",
            Self::TranslateEn => "译成英文",
            Self::TranslateZh => "译成中文",
            Self::Shorten => "精简",
            Self::Formal => "更正式",
            Self::Casual => "更口语",
        }
    }

    pub fn prefers_fast_model(self) -> bool {
        matches!(self, Self::TranslateEn | Self::TranslateZh | Self::Shorten)
    }

    pub fn instruction(self) -> &'static str {
        match self {
            Self::Polish => "润色下面的文字，使其自然通顺、保持原意，只输出改写结果。",
            Self::TranslateEn => "将下面的文字翻译为自然地道的英文，只输出译文。",
            Self::TranslateZh => "将下面的文字翻译为自然地道的简体中文，只输出译文。",
            Self::Shorten => "在保留核心意思的前提下将下面的文字改得更简短，只输出改写结果。",
            Self::Formal => "将下面的文字改写为正式得体的职场/邮件语气，只输出改写结果。",
            Self::Casual => "将下面的文字改写为自然轻松的口语聊天语气，只输出改写结果。",
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct MemoryCitation {
    pub memory_id: String,
    pub scope: String,
    pub excerpt: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AssistResult {
    pub full_text: String,
    pub citations: Vec<MemoryCitation>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ChatRole {
    User,
    Assistant,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ChatMessage {
    pub role: ChatRole,
    pub text: String,
    pub citations: Vec<MemoryCitation>,
}

/// Rolling multi-turn conversation buffer (keeps latest 6 turns / 12 messages).
#[derive(Debug, Default, Clone)]
pub struct AskSilanSession {
    pub messages: Vec<ChatMessage>,
}

impl AskSilanSession {
    pub const MAX_MESSAGES: usize = 12;

    pub fn clear(&mut self) {
        self.messages.clear();
    }

    pub fn push_user(&mut self, text: String) {
        self.messages.push(ChatMessage {
            role: ChatRole::User,
            text,
            citations: Vec::new(),
        });
        self.trim();
    }

    pub fn push_assistant(&mut self, text: String, citations: Vec<MemoryCitation>) {
        self.messages.push(ChatMessage {
            role: ChatRole::Assistant,
            text,
            citations,
        });
        self.trim();
    }

    pub fn turn_count(&self) -> usize {
        self.messages
            .iter()
            .filter(|m| m.role == ChatRole::User)
            .count()
    }

    /// Formats rolling multi-turn history + latest user prompt for Silan v0.3 flat `inputText`.
    pub fn build_flat_input(&self, new_user_prompt: &str) -> String {
        if self.messages.is_empty() {
            return new_user_prompt.trim().to_string();
        }
        let mut out = String::from("对话上下文：\n");
        for m in &self.messages {
            let prefix = match m.role {
                ChatRole::User => "用户：",
                ChatRole::Assistant => "Silan：",
            };
            out.push_str(prefix);
            out.push_str(m.text.trim());
            out.push('\n');
        }
        out.push_str("用户：");
        out.push_str(new_user_prompt.trim());
        out
    }

    fn trim(&mut self) {
        if self.messages.len() > Self::MAX_MESSAGES {
            let drop_n = self.messages.len() - Self::MAX_MESSAGES;
            self.messages.drain(0..drop_n);
        }
    }
}

/// Builds a strict flat Silan v0.4/v0.5 `/api/ime/assist` request payload (no unknown fields!).
pub fn build_silan_assist_payload(
    task: AssistTask,
    input_text: &str,
    selected_text: Option<&str>,
    app_package: Option<&str>,
    locale: Option<&str>,
    space_id: Option<&str>,
    max_output_tokens: Option<u32>,
) -> Value {
    let mut obj = Map::new();
    obj.insert("task".into(), json!(task.as_v03_str()));
    obj.insert("inputText".into(), json!(input_text));
    if let Some(sel) = selected_text.filter(|s| !s.trim().is_empty()) {
        obj.insert("selectedText".into(), json!(sel));
    }
    if let Some(app) = app_package.filter(|s| !s.trim().is_empty()) {
        obj.insert("appPackage".into(), json!(app));
    }
    if let Some(loc) = locale.filter(|s| !s.trim().is_empty()) {
        obj.insert("locale".into(), json!(loc));
    }
    if let Some(sid) = space_id.filter(|s| !s.trim().is_empty()) {
        obj.insert("spaceId".into(), json!(sid));
    }
    if let Some(toks) = max_output_tokens {
        obj.insert("maxOutputTokens".into(), json!(toks));
    }
    Value::Object(obj)
}

/// Streams `POST /api/ime/assist` from Silan v0.3 backend (`event: delta | done | error`).
pub fn stream_silan_assist<F>(
    server_url: &str,
    access_token: &str,
    signer: &DpopSigner,
    payload: Value,
    mut on_delta: F,
) -> Result<AssistResult, String>
where
    F: FnMut(&str),
{
    let url = format!("{}/api/ime/assist", normalize_base_url(server_url));
    let proof = signer.create_proof("POST", &url, Some(access_token))?;
    let agent = ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(10))
        .timeout_read(Duration::from_secs(30))
        .build();
    let resp = agent
        .post(&url)
        .set("Authorization", &format!("DPoP {access_token}"))
        .set("DPoP", &proof)
        .set("Accept", "text/event-stream")
        .send_json(payload)
        .map_err(format_ureq_err)?;
    parse_silan_sse(BufReader::new(resp.into_reader()), &mut on_delta)
}

pub fn parse_silan_sse<R: BufRead, F: FnMut(&str)>(
    reader: R,
    on_delta: &mut F,
) -> Result<AssistResult, String> {
    let mut accumulated = String::new();
    let mut citations = Vec::new();
    let mut current_event = String::new();

    for line_res in reader.lines() {
        let line = line_res.map_err(|e| format!("SSE read error: {e}"))?;
        let trimmed = line.trim();
        if trimmed.is_empty() {
            current_event.clear();
            continue;
        }
        if let Some(ev) = trimmed.strip_prefix("event:") {
            current_event = ev.trim().to_string();
            continue;
        }
        if let Some(raw_data) = trimmed.strip_prefix("data:") {
            let data = raw_data.trim();
            if data == "[DONE]" {
                break;
            }
            let val: Value = serde_json::from_str(data)
                .map_err(|e| format!("invalid SSE JSON payload: {e}"))?;
            let ev_kind = val
                .get("event")
                .and_then(Value::as_str)
                .unwrap_or(current_event.as_str());
            match ev_kind {
                "delta" => {
                    if let Some(t) = val.get("text").and_then(Value::as_str) {
                        accumulated.push_str(t);
                        on_delta(t);
                    }
                }
                "done" => {
                    if let Some(full) = val.get("fullText").and_then(Value::as_str) {
                        accumulated = full.to_string();
                    }
                    if let Some(arr) = val.get("citations").and_then(Value::as_array) {
                        citations = arr
                            .iter()
                            .filter_map(|c| {
                                Some(MemoryCitation {
                                    memory_id: c
                                        .get("memoryId")
                                        .and_then(Value::as_str)
                                        .unwrap_or_default()
                                        .to_string(),
                                    scope: c
                                        .get("scope")
                                        .and_then(Value::as_str)
                                        .unwrap_or_default()
                                        .to_string(),
                                    excerpt: c
                                        .get("excerpt")
                                        .and_then(Value::as_str)?
                                        .to_string(),
                                })
                            })
                            .collect();
                    }
                }
                "error" => {
                    let msg = val
                        .get("message")
                        .and_then(Value::as_str)
                        .unwrap_or("Silan assist error");
                    let code = val.get("code").and_then(Value::as_str).unwrap_or("error");
                    return Err(format!("{code}: {msg}"));
                }
                _ => {}
            }
        }
    }

    Ok(AssistResult {
        full_text: accumulated,
        citations,
    })
}

/// Calls an OpenAI-compatible `/chat/completions` endpoint with SSE streaming and dual-tier model routing.
pub fn stream_openai_chat<F>(
    cfg: &SilanConfig,
    secrets: &SecretBundle,
    use_fast_model: bool,
    messages: Vec<Value>,
    max_tokens: u32,
    mut on_delta: F,
) -> Result<AssistResult, String>
where
    F: FnMut(&str),
{
    let base = normalize_base_url(&cfg.openai_base_url);
    if base.is_empty() {
        return Err("AI 接口地址未配置".into());
    }
    let model = if use_fast_model {
        cfg.effective_fast_model()
    } else {
        cfg.openai_model.trim()
    };
    if model.is_empty() {
        return Err("AI 模型名称未配置".into());
    }
    let url = if base.ends_with("/chat/completions") {
        base
    } else {
        format!("{base}/chat/completions")
    };
    let body = json!({
        "model": model,
        "messages": messages,
        "max_tokens": max_tokens,
        "stream": true
    });
    let agent = ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(10))
        .timeout_read(Duration::from_secs(30))
        .build();
    let resp = agent
        .post(&url)
        .set(
            "Authorization",
            &format!("Bearer {}", secrets.openai_api_key.trim()),
        )
        .set("Accept", "text/event-stream")
        .send_json(body)
        .map_err(format_ureq_err)?;

    let mut full = String::new();
    for line_res in BufReader::new(resp.into_reader()).lines() {
        let line = line_res.map_err(|e| format!("stream error: {e}"))?;
        let trimmed = line.trim();
        let Some(data) = trimmed.strip_prefix("data:") else {
            continue;
        };
        let data = data.trim();
        if data == "[DONE]" {
            break;
        }
        if let Ok(val) = serde_json::from_str::<Value>(data) {
            if let Some(delta) = val
                .pointer("/choices/0/delta/content")
                .and_then(Value::as_str)
            {
                full.push_str(delta);
                on_delta(delta);
            }
        }
    }
    Ok(AssistResult {
        full_text: full,
        citations: Vec::new(),
    })
}

/// High-level entry: routes automatically to Silan v0.3 paired backend when paired,
/// otherwise falls back to standalone OpenAI-compatible backend.
pub fn run_assist<F>(
    cfg: &SilanConfig,
    secrets: &SecretBundle,
    signer: Option<&DpopSigner>,
    task: AssistTask,
    prefer_fast_override: bool,
    system_prompt: &str,
    input_text: &str,
    selected_text: Option<&str>,
    app_name: Option<&str>,
    history: &[ChatMessage],
    on_delta: F,
) -> Result<AssistResult, String>
where
    F: FnMut(&str),
{
    if cfg.is_silan_paired() && !secrets.silan_access_token.is_empty() {
        let signer = signer.ok_or("DPoP key not initialized")?;
        let payload = build_silan_assist_payload(
            task,
            input_text,
            selected_text,
            app_name,
            Some("zh-CN"),
            cfg.active_space_id(),
            Some(512),
        );
        return stream_silan_assist(
            &cfg.silan_server_url,
            &secrets.silan_access_token,
            signer,
            payload,
            on_delta,
        );
    }

    if !cfg.is_openai_configured(secrets) {
        return Err("请先在设置中配对 Silan 或填写 OpenAI 兼容接口".into());
    }

    let mut messages = vec![json!({ "role": "system", "content": system_prompt })];
    for m in history {
        let role = match m.role {
            ChatRole::User => "user",
            ChatRole::Assistant => "assistant",
        };
        messages.push(json!({ "role": role, "content": m.text }));
    }
    let user_msg = match selected_text {
        Some(sel) if !sel.trim().is_empty() => format!("{input_text}\n\n{sel}"),
        _ => input_text.to_string(),
    };
    messages.push(json!({ "role": "user", "content": user_msg }));
    let use_fast = task.prefers_fast_model() || prefer_fast_override;
    stream_openai_chat(cfg, secrets, use_fast, messages, 512, on_delta)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    #[test]
    fn builds_strict_flat_silan_v04_assist_payload_with_optional_space() {
        let p = build_silan_assist_payload(
            AssistTask::AskSilan,
            "帮我回他周四可以",
            Some("原消息"),
            Some("WeChat"),
            Some("zh-CN"),
            Some("space-personal"),
            Some(256),
        );
        let obj = p.as_object().unwrap();
        assert_eq!(obj.len(), 7);
        assert_eq!(obj["task"], "ask_silan");
        assert_eq!(obj["inputText"], "帮我回他周四可以");
        assert_eq!(obj["selectedText"], "原消息");
        assert_eq!(obj["appPackage"], "WeChat");
        assert_eq!(obj["locale"], "zh-CN");
        assert_eq!(obj["spaceId"], "space-personal");
        assert_eq!(obj["maxOutputTokens"], 256);

        let p2 = build_silan_assist_payload(
            AssistTask::Rewrite,
            "润色",
            None,
            None,
            None,
            None,
            None,
        );
        assert_eq!(p2.as_object().unwrap().len(), 2);
    }

    #[test]
    fn parses_silan_v03_sse_delta_and_done_with_citations() {
        let sse = concat!(
            "event: delta\n",
            "data: {\"event\":\"delta\",\"text\":\"周四可以的，\"}\n\n",
            "event: delta\n",
            "data: {\"event\":\"delta\",\"text\":\"四点半后方便。\"}\n\n",
            "event: done\n",
            "data: {\"event\":\"done\",\"fullText\":\"周四可以的，四点半后方便。\",\"citations\":[{\"memoryId\":\"m1\",\"scope\":\"schedule\",\"excerpt\":\"周四 14:00-15:30 产品周会\"}]}\n\n",
        );
        let mut chunks = Vec::new();
        let res = parse_silan_sse(Cursor::new(sse), &mut |d| chunks.push(d.to_string())).unwrap();
        assert_eq!(chunks, vec!["周四可以的，", "四点半后方便。"]);
        assert_eq!(res.full_text, "周四可以的，四点半后方便。");
        assert_eq!(res.citations.len(), 1);
        assert_eq!(res.citations[0].memory_id, "m1");
    }

    #[test]
    fn multi_turn_session_rolls_and_builds_context() {
        let mut s = AskSilanSession::default();
        s.push_user("周四几点有空".into());
        s.push_assistant("四点半以后有空。".into(), vec![]);
        let flat = s.build_flat_input("帮我回复他");
        assert!(flat.contains("用户：周四几点有空"));
        assert!(flat.contains("Silan：四点半以后有空。"));
        assert!(flat.ends_with("用户：帮我回复他"));
    }
}
