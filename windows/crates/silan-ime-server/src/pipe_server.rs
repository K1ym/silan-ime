#![cfg(windows)]

//! Multi-client Windows Named Pipe IPC server with Low-Integrity / AppContainer ACL
//! (`D:(A;;GRGW;;;AU)(A;;GRGW;;;AC)S:(ML;;NW;;;LW)`) so UWP, Edge, Chrome, and desktop apps
//! all connect seamlessly to `silan_ime_server.exe`.

use crate::ServerState;
use silan_ime_core::ipc::{pipe_name_for_session, read_frame, write_frame, IpcRequest};
use std::io::{self, Read, Write};
use std::sync::Arc;
use std::thread;
use windows::core::PCWSTR;
use windows::Win32::Foundation::{CloseHandle, LocalFree, ERROR_PIPE_CONNECTED, HANDLE, HLOCAL, INVALID_HANDLE_VALUE};
use windows::Win32::Security::Authorization::{
    ConvertStringSecurityDescriptorToSecurityDescriptorW, SDDL_REVISION_1,
};
use windows::Win32::Security::{PSECURITY_DESCRIPTOR, SECURITY_ATTRIBUTES};
use windows::Win32::Storage::FileSystem::{
    FlushFileBuffers, ReadFile, WriteFile, PIPE_ACCESS_DUPLEX,
};
use windows::Win32::System::Pipes::{
    ConnectNamedPipe, CreateNamedPipeW, DisconnectNamedPipe, PIPE_READMODE_BYTE, PIPE_TYPE_BYTE,
    PIPE_UNLIMITED_INSTANCES, PIPE_WAIT,
};
use windows::Win32::System::RemoteDesktop::ProcessIdToSessionId;
use windows::Win32::System::Threading::GetCurrentProcessId;

struct ServerPipe {
    handle: HANDLE,
}

unsafe impl Send for ServerPipe {}

impl Drop for ServerPipe {
    fn drop(&mut self) {
        if !self.handle.is_invalid() {
            unsafe {
                let _ = FlushFileBuffers(self.handle);
                let _ = DisconnectNamedPipe(self.handle);
                let _ = CloseHandle(self.handle);
            }
        }
    }
}

impl Read for ServerPipe {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let mut n = 0u32;
        unsafe {
            ReadFile(self.handle, Some(buf), Some(&mut n), None)
                .map_err(|e| io::Error::new(io::ErrorKind::BrokenPipe, e.to_string()))?;
        }
        if n == 0 {
            return Err(io::Error::new(io::ErrorKind::UnexpectedEof, "pipe closed"));
        }
        Ok(n as usize)
    }
}

impl Write for ServerPipe {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        let mut n = 0u32;
        unsafe {
            WriteFile(self.handle, Some(buf), Some(&mut n), None)
                .map_err(|e| io::Error::new(io::ErrorKind::BrokenPipe, e.to_string()))?;
        }
        Ok(n as usize)
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

fn current_session_id() -> u32 {
    let mut sid = 0u32;
    unsafe {
        let _ = ProcessIdToSessionId(GetCurrentProcessId(), &mut sid);
    }
    sid
}

fn create_pipe_instance(pipe_wide: &[u16]) -> io::Result<HANDLE> {
    // Allow Authenticated Users + AppContainer (UWP/Edge/Chrome) with Low Integrity access.
    let sddl: Vec<u16> = "D:(A;;GRGW;;;AU)(A;;GRGW;;;AC)S:(ML;;NW;;;LW)\0"
        .encode_utf16()
        .collect();
    let mut sd = PSECURITY_DESCRIPTOR::default();
    let has_sd = unsafe {
        ConvertStringSecurityDescriptorToSecurityDescriptorW(
            PCWSTR(sddl.as_ptr()),
            SDDL_REVISION_1,
            &mut sd,
            None,
        )
        .is_ok()
    };

    let sa = SECURITY_ATTRIBUTES {
        nLength: std::mem::size_of::<SECURITY_ATTRIBUTES>() as u32,
        lpSecurityDescriptor: if has_sd { sd.0 } else { std::ptr::null_mut() },
        bInheritHandle: false.into(),
    };

    let h = unsafe {
        CreateNamedPipeW(
            PCWSTR(pipe_wide.as_ptr()),
            PIPE_ACCESS_DUPLEX,
            PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT,
            PIPE_UNLIMITED_INSTANCES,
            64 * 1024,
            64 * 1024,
            0,
            if has_sd { Some(&sa) } else { None },
        )
    };

    if has_sd && !sd.0.is_null() {
        unsafe {
            let _ = LocalFree(HLOCAL(sd.0));
        }
    }

    if h == INVALID_HANDLE_VALUE {
        return Err(io::Error::last_os_error());
    }
    Ok(h)
}

pub fn spawn_pipe_server(state: Arc<ServerState>) {
    thread::spawn(move || {
        let name = pipe_name_for_session(current_session_id());
        let pipe_wide: Vec<u16> = name.encode_utf16().chain(std::iter::once(0)).collect();

        loop {
            if state.is_shutting_down() {
                break;
            }
            let Ok(handle) = create_pipe_instance(&pipe_wide) else {
                thread::sleep(std::time::Duration::from_millis(100));
                continue;
            };
            let connected = unsafe {
                match ConnectNamedPipe(handle, None) {
                    Ok(()) => true,
                    Err(e) => e.code() == ERROR_PIPE_CONNECTED.to_hresult(),
                }
            };
            if !connected {
                unsafe {
                    let _ = CloseHandle(handle);
                }
                continue;
            }

            let st = state.clone();
            let mut pipe = ServerPipe { handle };
            thread::spawn(move || {
                let mut owned_sessions = Vec::<u64>::new();
                while !st.is_shutting_down() {
                    let req: IpcRequest = match read_frame(&mut pipe) {
                        Ok(r) => r,
                        Err(_) => break,
                    };
                    let resp = st.handle_ipc_request(req, &mut owned_sessions);
                    if write_frame(&mut pipe, &resp).is_err() {
                        break;
                    }
                }
                for sid in owned_sessions {
                    st.cleanup_disconnected_session(sid);
                }
            });
        }
    });
}
