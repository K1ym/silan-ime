#![cfg(windows)]

//! Ultra-low-latency synchronous Named Pipe client inside `silan_tsf.dll`.
//! Always fails open cleanly if `silan_ime_server.exe` is unavailable so user input never locks.

use crate::register::module_dll_path;
use silan_ime_core::ipc::{pipe_name_for_session, read_frame, write_frame, IpcRequest, IpcResponse};
use std::io::{self, Read, Write};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;
use windows::core::{PCWSTR, PWSTR};
use windows::Win32::Foundation::{CloseHandle, HANDLE, HMODULE, INVALID_HANDLE_VALUE};
use windows::Win32::Storage::FileSystem::{
    CreateFileW, ReadFile, WriteFile, FILE_ATTRIBUTE_NORMAL, FILE_GENERIC_READ, FILE_GENERIC_WRITE,
    FILE_SHARE_NONE, OPEN_EXISTING,
};
use windows::Win32::System::Pipes::WaitNamedPipeW;
use windows::Win32::System::RemoteDesktop::ProcessIdToSessionId;
use windows::Win32::System::Threading::{
    CreateProcessW, GetCurrentProcessId, CREATE_NO_WINDOW, DETACHED_PROCESS, PROCESS_INFORMATION,
    STARTUPINFOW,
};

static LAUNCH_ATTEMPTED: AtomicBool = AtomicBool::new(false);

pub struct PipeHandle {
    handle: HANDLE,
}

impl Drop for PipeHandle {
    fn drop(&mut self) {
        if !self.handle.is_invalid() {
            unsafe {
                let _ = CloseHandle(self.handle);
            }
        }
    }
}

impl Read for PipeHandle {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let mut read_bytes = 0u32;
        unsafe {
            ReadFile(self.handle, Some(buf), Some(&mut read_bytes), None)
                .map_err(|e| io::Error::new(io::ErrorKind::BrokenPipe, e.to_string()))?;
        }
        Ok(read_bytes as usize)
    }
}

impl Write for PipeHandle {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        let mut written = 0u32;
        unsafe {
            WriteFile(self.handle, Some(buf), Some(&mut written), None)
                .map_err(|e| io::Error::new(io::ErrorKind::BrokenPipe, e.to_string()))?;
        }
        Ok(written as usize)
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

pub fn current_session_id() -> u32 {
    let mut sid = 0u32;
    unsafe {
        let pid = GetCurrentProcessId();
        let _ = ProcessIdToSessionId(pid, &mut sid);
    }
    sid
}

pub fn current_process_name() -> String {
    let mut buf = vec![0u16; 512];
    let len = unsafe {
        windows::Win32::System::LibraryLoader::GetModuleFileNameW(HMODULE::default(), &mut buf)
    } as usize;
    if len == 0 {
        return String::new();
    }
    let full = String::from_utf16_lossy(&buf[..len]);
    full.rsplit(['\\', '/']).next().unwrap_or("").to_string()
}

fn open_pipe_once(pipe_wide: &[u16], wait_ms: u32) -> io::Result<PipeHandle> {
    if wait_ms > 0 {
        let _ = unsafe { WaitNamedPipeW(PCWSTR(pipe_wide.as_ptr()), wait_ms) };
    }
    let h = unsafe {
        CreateFileW(
            PCWSTR(pipe_wide.as_ptr()),
            (FILE_GENERIC_READ | FILE_GENERIC_WRITE).0,
            FILE_SHARE_NONE,
            None,
            OPEN_EXISTING,
            FILE_ATTRIBUTE_NORMAL,
            HANDLE::default(),
        )
    }
    .map_err(|e| io::Error::new(io::ErrorKind::ConnectionRefused, e.to_string()))?;
    if h == INVALID_HANDLE_VALUE {
        return Err(io::Error::new(
            io::ErrorKind::ConnectionRefused,
            "invalid pipe handle",
        ));
    }
    Ok(PipeHandle { handle: h })
}

fn try_launch_server(hmodule: HMODULE) {
    if LAUNCH_ATTEMPTED.swap(true, Ordering::AcqRel) {
        return;
    }
    let dll_path = module_dll_path(hmodule);
    let Some(dir) = dll_path.parent() else {
        return;
    };
    let server_exe = dir.join("silan_ime_server.exe");
    if !server_exe.is_file() {
        return;
    }
    let mut cmd: Vec<u16> = format!("\"{}\"", server_exe.display())
        .encode_utf16()
        .chain(std::iter::once(0))
        .collect();
    let si = STARTUPINFOW {
        cb: std::mem::size_of::<STARTUPINFOW>() as u32,
        ..Default::default()
    };
    let mut pi = PROCESS_INFORMATION::default();
    let ok = unsafe {
        CreateProcessW(
            PCWSTR::null(),
            PWSTR(cmd.as_mut_ptr()),
            None,
            None,
            false,
            DETACHED_PROCESS | CREATE_NO_WINDOW,
            None,
            PCWSTR::null(),
            &si,
            &mut pi,
        )
    };
    if ok.is_ok() {
        unsafe {
            let _ = CloseHandle(pi.hThread);
            let _ = CloseHandle(pi.hProcess);
        }
    }
}

pub struct PipeClient {
    pipe_wide: Vec<u16>,
    hmodule: HMODULE,
    conn: Option<PipeHandle>,
}

impl PipeClient {
    pub fn new(hmodule: HMODULE) -> Self {
        let name = pipe_name_for_session(current_session_id());
        let pipe_wide: Vec<u16> = name.encode_utf16().chain(std::iter::once(0)).collect();
        Self {
            pipe_wide,
            hmodule,
            conn: None,
        }
    }

    pub fn disconnect(&mut self) {
        self.conn = None;
    }

    fn ensure_connected(&mut self) -> io::Result<&mut PipeHandle> {
        if self.conn.is_none() {
            match open_pipe_once(&self.pipe_wide, 40) {
                Ok(h) => self.conn = Some(h),
                Err(_) => {
                    try_launch_server(self.hmodule);
                    std::thread::sleep(Duration::from_millis(60));
                    let h = open_pipe_once(&self.pipe_wide, 120)?;
                    self.conn = Some(h);
                }
            }
        }
        self.conn
            .as_mut()
            .ok_or_else(|| io::Error::new(io::ErrorKind::NotConnected, "pipe unavailable"))
    }

    pub fn request(&mut self, req: &IpcRequest) -> io::Result<IpcResponse> {
        for attempt in 0..2 {
            let handle = match self.ensure_connected() {
                Ok(h) => h,
                Err(e) => return Err(e),
            };
            if write_frame(handle, req).is_ok() {
                if let Ok(resp) = read_frame::<_, IpcResponse>(handle) {
                    return Ok(resp);
                }
            }
            self.conn = None;
            if attempt == 1 {
                break;
            }
        }
        Err(io::Error::new(
            io::ErrorKind::BrokenPipe,
            "Silan IME server IPC transaction failed",
        ))
    }
}
