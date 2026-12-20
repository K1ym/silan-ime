//! 16kHz 16-bit mono PCM WAV encoder + Silan `/api/ime/voice/transcribe` & OpenAI Whisper client.

use crate::config::{SecretBundle, SilanConfig};
use crate::dpop::DpopSigner;
use crate::silan_auth::{format_ureq_err, normalize_base_url};
use serde_json::Value;
use std::time::Duration;

pub const SAMPLE_RATE_HZ: u32 = 16_000;

/// Encodes mono 16-bit PCM samples at 16kHz into a standard RIFF WAV byte buffer.
pub fn encode_wav_16k_mono(samples: &[i16]) -> Vec<u8> {
    let data_bytes = (samples.len() * 2) as u32;
    let riff_size = 36 + data_bytes;
    let byte_rate = SAMPLE_RATE_HZ * 2;
    let mut out = Vec::with_capacity(44 + data_bytes as usize);
    out.extend_from_slice(b"RIFF");
    out.extend_from_slice(&riff_size.to_le_bytes());
    out.extend_from_slice(b"WAVE");
    out.extend_from_slice(b"fmt ");
    out.extend_from_slice(&16u32.to_le_bytes()); // PCM fmt chunk size
    out.extend_from_slice(&1u16.to_le_bytes()); // PCM format
    out.extend_from_slice(&1u16.to_le_bytes()); // mono
    out.extend_from_slice(&SAMPLE_RATE_HZ.to_le_bytes());
    out.extend_from_slice(&byte_rate.to_le_bytes());
    out.extend_from_slice(&2u16.to_le_bytes()); // block align
    out.extend_from_slice(&16u16.to_le_bytes()); // bits per sample
    out.extend_from_slice(b"data");
    out.extend_from_slice(&data_bytes.to_le_bytes());
    for &s in samples {
        out.extend_from_slice(&s.to_le_bytes());
    }
    out
}

fn build_multipart_wav(boundary: &str, fields: &[(&str, &str)], wav: &[u8]) -> Vec<u8> {
    let mut body = Vec::with_capacity(wav.len() + 512);
    for (k, v) in fields {
        body.extend_from_slice(format!("--{boundary}\r\n").as_bytes());
        body.extend_from_slice(
            format!("Content-Disposition: form-data; name=\"{k}\"\r\n\r\n{v}\r\n").as_bytes(),
        );
    }
    body.extend_from_slice(format!("--{boundary}\r\n").as_bytes());
    body.extend_from_slice(
        b"Content-Disposition: form-data; name=\"file\"; filename=\"voice.wav\"\r\nContent-Type: audio/wav\r\n\r\n",
    );
    body.extend_from_slice(wav);
    body.extend_from_slice(format!("\r\n--{boundary}--\r\n").as_bytes());
    body
}

/// Transcribes recorded 16kHz PCM audio via Silan `/api/ime/voice/transcribe` (when paired)
/// or OpenAI-compatible `/audio/transcriptions`.
pub fn transcribe_audio(
    cfg: &SilanConfig,
    secrets: &SecretBundle,
    signer: Option<&DpopSigner>,
    samples: &[i16],
) -> Result<String, String> {
    if samples.len() < (SAMPLE_RATE_HZ as usize / 5) {
        return Err("录音太短，请按住或点击说久一点".into());
    }
    let wav = encode_wav_16k_mono(samples);
    let boundary = "----SilanImeVoiceBoundary7e4c";
    let agent = ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(10))
        .timeout_read(Duration::from_secs(35))
        .build();

    if cfg.is_silan_paired()
        && cfg.silan_remote_voice_enabled
        && !secrets.silan_access_token.is_empty()
    {
        let signer = signer.ok_or("DPoP key not initialized")?;
        let url = format!(
            "{}/api/ime/voice/transcribe",
            normalize_base_url(&cfg.silan_server_url)
        );
        let proof = signer.create_proof("POST", &url, Some(&secrets.silan_access_token))?;
        let body = build_multipart_wav(boundary, &[("locale", "zh-CN")], &wav);
        let resp = agent
            .post(&url)
            .set(
                "Authorization",
                &format!("DPoP {}", secrets.silan_access_token),
            )
            .set("DPoP", &proof)
            .set(
                "Content-Type",
                &format!("multipart/form-data; boundary={boundary}"),
            )
            .send_bytes(&body)
            .map_err(format_ureq_err)?;
        let val: Value = resp
            .into_json()
            .map_err(|e| format!("invalid transcribe JSON: {e}"))?;
        let text = val
            .get("text")
            .or_else(|| val.get("transcript"))
            .and_then(Value::as_str)
            .unwrap_or("")
            .trim()
            .to_string();
        if text.is_empty() {
            return Err("未识别到语音内容".into());
        }
        return Ok(text);
    }

    if !cfg.is_openai_configured(secrets) {
        return Err("请先配对 Silan 或在设置中配置语音转写/AI 接口".into());
    }

    let base = normalize_base_url(&cfg.openai_base_url);
    let url = format!("{base}/audio/transcriptions");
    let model = if cfg.openai_whisper_model.trim().is_empty() {
        "whisper-1"
    } else {
        cfg.openai_whisper_model.trim()
    };
    let body = build_multipart_wav(boundary, &[("model", model), ("language", "zh")], &wav);
    let resp = agent
        .post(&url)
        .set(
            "Authorization",
            &format!("Bearer {}", secrets.openai_api_key.trim()),
        )
        .set(
            "Content-Type",
            &format!("multipart/form-data; boundary={boundary}"),
        )
        .send_bytes(&body)
        .map_err(format_ureq_err)?;
    let val: Value = resp
        .into_json()
        .map_err(|e| format!("invalid whisper JSON: {e}"))?;
    let text = val
        .get("text")
        .and_then(Value::as_str)
        .unwrap_or("")
        .trim()
        .to_string();
    if text.is_empty() {
        return Err("未识别到语音内容".into());
    }
    Ok(text)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn encodes_valid_16k_mono_wav_header() {
        let samples = vec![0i16, 1000, -1000, 32767];
        let wav = encode_wav_16k_mono(&samples);
        assert_eq!(wav.len(), 44 + 8);
        assert_eq!(&wav[0..4], b"RIFF");
        assert_eq!(&wav[8..12], b"WAVE");
        assert_eq!(&wav[36..40], b"data");
        assert_eq!(u32::from_le_bytes(wav[40..44].try_into().unwrap()), 8);
    }
}
