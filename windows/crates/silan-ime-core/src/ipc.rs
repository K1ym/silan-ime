use serde::{Deserialize, Serialize};
use std::io::{self, Read, Write};

/// Maximum single IPC frame size (1 MiB) to defend against corrupted pipes.
pub const MAX_FRAME_BYTES: usize = 1024 * 1024;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct CandidateItem {
    pub text: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub comment: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct CaretRect {
    pub left: i32,
    pub top: i32,
    pub right: i32,
    pub bottom: i32,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(tag = "cmd", rename_all = "snake_case")]
pub enum IpcRequest {
    Ping,
    CreateSession {
        client_pid: u32,
        process_name: String,
        #[serde(default)]
        is_password: bool,
    },
    DestroySession {
        session_id: u64,
    },
    FocusIn {
        session_id: u64,
        process_name: String,
        #[serde(default)]
        is_password: bool,
    },
    FocusOut {
        session_id: u64,
    },
    UpdateCaret {
        session_id: u64,
        rect: CaretRect,
    },
    ProcessKey {
        session_id: u64,
        vk: u32,
        scan_code: u32,
        key_up: bool,
        shift: bool,
        ctrl: bool,
        alt: bool,
        caps_lock: bool,
    },
    SelectCandidate {
        session_id: u64,
        index: usize,
    },
    ChangePage {
        session_id: u64,
        backward: bool,
    },
    CommitComposition {
        session_id: u64,
    },
    ClearComposition {
        session_id: u64,
    },
    ToggleAsciiMode {
        session_id: u64,
    },
    GetStatus {
        session_id: u64,
    },
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum IpcResponse {
    Pong {
        version: String,
    },
    Ok,
    SessionCreated {
        session_id: u64,
        ascii_mode: bool,
        schema_id: String,
    },
    KeyResult {
        handled: bool,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        commit_text: Option<String>,
        preedit: String,
        cursor_pos: usize,
        candidates: Vec<CandidateItem>,
        highlighted_index: usize,
        page_no: i32,
        is_last_page: bool,
        ascii_mode: bool,
        is_composing: bool,
        schema_name: String,
    },
    Status {
        ascii_mode: bool,
        full_shape: bool,
        schema_id: String,
        schema_name: String,
        is_composing: bool,
    },
    Error {
        message: String,
    },
}

impl IpcResponse {
    pub fn unhandled(ascii_mode: bool, schema_name: String) -> Self {
        Self::KeyResult {
            handled: false,
            commit_text: None,
            preedit: String::new(),
            cursor_pos: 0,
            candidates: Vec::new(),
            highlighted_index: 0,
            page_no: 0,
            is_last_page: true,
            ascii_mode,
            is_composing: false,
            schema_name,
        }
    }
}

/// Computes the deterministic per-user/session Windows Named Pipe path.
pub fn pipe_name_for_session(session_id: u32) -> String {
    format!(r"\\.\pipe\SilanImeService_s{}", session_id)
}

pub fn write_frame<W: Write, T: Serialize>(writer: &mut W, msg: &T) -> io::Result<()> {
    let payload = serde_json::to_vec(msg)
        .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
    if payload.len() > MAX_FRAME_BYTES {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "IPC frame exceeds limit",
        ));
    }
    let len = (payload.len() as u32).to_le_bytes();
    writer.write_all(&len)?;
    writer.write_all(&payload)?;
    writer.flush()
}

pub fn read_frame<R: Read, T: for<'de> Deserialize<'de>>(reader: &mut R) -> io::Result<T> {
    let mut len_buf = [0u8; 4];
    reader.read_exact(&mut len_buf)?;
    let len = u32::from_le_bytes(len_buf) as usize;
    if len == 0 || len > MAX_FRAME_BYTES {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            format!("invalid IPC frame length: {len}"),
        ));
    }
    let mut payload = vec![0u8; len];
    reader.read_exact(&mut payload)?;
    serde_json::from_slice(&payload).map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    #[test]
    fn roundtrips_ipc_request_and_response() {
        let req = IpcRequest::ProcessKey {
            session_id: 42,
            vk: 0x41,
            scan_code: 0x1E,
            key_up: false,
            shift: false,
            ctrl: false,
            alt: false,
            caps_lock: false,
        };
        let mut buf = Vec::new();
        write_frame(&mut buf, &req).unwrap();
        let decoded: IpcRequest = read_frame(&mut Cursor::new(buf)).unwrap();
        assert_eq!(req, decoded);

        let resp = IpcResponse::KeyResult {
            handled: true,
            commit_text: Some("你好".into()),
            preedit: "ni hao".into(),
            cursor_pos: 6,
            candidates: vec![CandidateItem {
                text: "你好".into(),
                comment: None,
            }],
            highlighted_index: 0,
            page_no: 0,
            is_last_page: false,
            ascii_mode: false,
            is_composing: true,
            schema_name: "Silan 拼音".into(),
        };
        let mut out = Vec::new();
        write_frame(&mut out, &resp).unwrap();
        let decoded_resp: IpcResponse = read_frame(&mut Cursor::new(out)).unwrap();
        assert_eq!(resp, decoded_resp);
    }

    #[test]
    fn rejects_oversized_frame() {
        let header = ((MAX_FRAME_BYTES as u32) + 1).to_le_bytes();
        let err = read_frame::<_, IpcRequest>(&mut Cursor::new(header)).unwrap_err();
        assert_eq!(err.kind(), io::ErrorKind::InvalidData);
    }
}
