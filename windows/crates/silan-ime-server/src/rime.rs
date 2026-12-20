#![cfg(windows)]

//! Dynamic `rime.dll` FFI bridge aligned byte-for-byte with official `librime` v1.19.0 `rime_api.h`.
//! Loads `rime.dll` next to `silan_ime_server.exe` at runtime, manages per-TSF-client sessions,
//! supports 全拼 (`silan_pinyin`), 模糊音 (`silan_pinyin_fuzzy`), and 小鹤双拼 (`silan_shuangpin_xiaohe`).

use silan_ime_core::ipc::{CandidateItem, IpcResponse};
use std::collections::HashMap;
use std::ffi::{c_char, c_int, c_void, CStr, CString};
use std::path::Path;
use windows::core::PCWSTR;
use windows::Win32::Foundation::HMODULE;
use windows::Win32::System::LibraryLoader::{GetProcAddress, LoadLibraryW};

type Bool = c_int;
type RimeSessionId = usize;

#[repr(C)]
struct RimeTraits {
    data_size: c_int,
    shared_data_dir: *const c_char,
    user_data_dir: *const c_char,
    distribution_name: *const c_char,
    distribution_code_name: *const c_char,
    distribution_version: *const c_char,
    app_name: *const c_char,
    modules: *const *const c_char,
    min_log_level: c_int,
    log_dir: *const c_char,
    prebuilt_data_dir: *const c_char,
    staging_dir: *const c_char,
}

#[repr(C)]
struct RimeComposition {
    length: c_int,
    cursor_pos: c_int,
    sel_start: c_int,
    sel_end: c_int,
    preedit: *mut c_char,
}

#[repr(C)]
struct RimeCandidate {
    text: *mut c_char,
    comment: *mut c_char,
    reserved: *mut c_void,
}

#[repr(C)]
struct RimeMenu {
    page_size: c_int,
    page_no: c_int,
    is_last_page: Bool,
    highlighted_candidate_index: c_int,
    num_candidates: c_int,
    candidates: *mut RimeCandidate,
    select_keys: *mut c_char,
}

#[repr(C)]
struct RimeCommit {
    data_size: c_int,
    text: *mut c_char,
}

#[repr(C)]
struct RimeContext {
    data_size: c_int,
    composition: RimeComposition,
    menu: RimeMenu,
    commit_text_preview: *mut c_char,
    select_labels: *mut *mut c_char,
}

#[repr(C)]
struct RimeStatus {
    data_size: c_int,
    schema_id: *mut c_char,
    schema_name: *mut c_char,
    is_disabled: Bool,
    is_composing: Bool,
    is_ascii_mode: Bool,
    is_full_shape: Bool,
    is_simplified: Bool,
    is_traditional: Bool,
    is_ascii_punct: Bool,
}

/// Exact prefix of `RimeApi` in `librime` v1.19.0 `src/rime_api.h`.
/// Every field order & signature MUST match `rime_api.h` verbatim.
#[repr(C)]
struct RimeApi {
    data_size: c_int,
    setup: Option<unsafe extern "C" fn(*mut RimeTraits)>,
    set_notification_handler: Option<unsafe extern "C" fn(*const c_void, *mut c_void)>,
    initialize: Option<unsafe extern "C" fn(*mut RimeTraits)>,
    finalize: Option<unsafe extern "C" fn()>,
    start_maintenance: Option<unsafe extern "C" fn(Bool) -> Bool>,
    is_maintenance_mode: Option<unsafe extern "C" fn() -> Bool>,
    join_maintenance_thread: Option<unsafe extern "C" fn()>,
    deployer_initialize: Option<unsafe extern "C" fn(*mut RimeTraits)>,
    prebuild: Option<unsafe extern "C" fn() -> Bool>,
    deploy: Option<unsafe extern "C" fn() -> Bool>,
    deploy_schema: Option<unsafe extern "C" fn(*const c_char) -> Bool>,
    deploy_config_file: Option<unsafe extern "C" fn(*const c_char, *const c_char) -> Bool>,
    sync_user_data: Option<unsafe extern "C" fn() -> Bool>,
    create_session: Option<unsafe extern "C" fn() -> RimeSessionId>,
    find_session: Option<unsafe extern "C" fn(RimeSessionId) -> Bool>,
    destroy_session: Option<unsafe extern "C" fn(RimeSessionId) -> Bool>,
    cleanup_stale_sessions: Option<unsafe extern "C" fn()>,
    cleanup_all_sessions: Option<unsafe extern "C" fn()>,
    process_key: Option<unsafe extern "C" fn(RimeSessionId, c_int, c_int) -> Bool>,
    commit_composition: Option<unsafe extern "C" fn(RimeSessionId) -> Bool>,
    clear_composition: Option<unsafe extern "C" fn(RimeSessionId)>,
    get_commit: Option<unsafe extern "C" fn(RimeSessionId, *mut RimeCommit) -> Bool>,
    free_commit: Option<unsafe extern "C" fn(*mut RimeCommit) -> Bool>,
    get_context: Option<unsafe extern "C" fn(RimeSessionId, *mut RimeContext) -> Bool>,
    free_context: Option<unsafe extern "C" fn(*mut RimeContext) -> Bool>,
    get_status: Option<unsafe extern "C" fn(RimeSessionId, *mut RimeStatus) -> Bool>,
    free_status: Option<unsafe extern "C" fn(*mut RimeStatus) -> Bool>,
    set_option: Option<unsafe extern "C" fn(RimeSessionId, *const c_char, Bool)>,
    get_option: Option<unsafe extern "C" fn(RimeSessionId, *const c_char) -> Bool>,
    set_property: Option<unsafe extern "C" fn(RimeSessionId, *const c_char, *const c_char)>,
    get_property: Option<unsafe extern "C" fn(RimeSessionId, *const c_char, *mut c_char, usize) -> Bool>,
    get_schema_list: Option<unsafe extern "C" fn(*mut c_void) -> Bool>,
    free_schema_list: Option<unsafe extern "C" fn(*mut c_void)>,
    get_current_schema: Option<unsafe extern "C" fn(RimeSessionId, *mut c_char, usize) -> Bool>,
    select_schema: Option<unsafe extern "C" fn(RimeSessionId, *const c_char) -> Bool>,
    // Config & utility pointers up to select_candidate_on_current_page & change_page:
    schema_open: *const c_void,
    config_open: *const c_void,
    config_close: *const c_void,
    config_get_bool: *const c_void,
    config_get_int: *const c_void,
    config_get_double: *const c_void,
    config_get_string: *const c_void,
    config_get_cstring: *const c_void,
    config_update_signature: *const c_void,
    config_begin_map: *const c_void,
    config_next: *const c_void,
    config_end: *const c_void,
    simulate_key_sequence: Option<unsafe extern "C" fn(RimeSessionId, *const c_char) -> Bool>,
    register_module: *const c_void,
    find_module: *const c_void,
    run_task: *const c_void,
    get_shared_data_dir: *const c_void,
    get_user_data_dir: *const c_void,
    get_sync_dir: *const c_void,
    get_user_id: *const c_void,
    get_user_data_sync_dir: *const c_void,
    config_init: *const c_void,
    config_load_string: *const c_void,
    config_set_bool: *const c_void,
    config_set_int: *const c_void,
    config_set_double: *const c_void,
    config_set_string: *const c_void,
    config_get_item: *const c_void,
    config_set_item: *const c_void,
    config_clear: *const c_void,
    config_create_list: *const c_void,
    config_create_map: *const c_void,
    config_list_size: *const c_void,
    config_begin_list: *const c_void,
    get_input: Option<unsafe extern "C" fn(RimeSessionId) -> *const c_char>,
    get_caret_pos: Option<unsafe extern "C" fn(RimeSessionId) -> usize>,
    select_candidate: Option<unsafe extern "C" fn(RimeSessionId, usize) -> Bool>,
    get_version: Option<unsafe extern "C" fn() -> *const c_char>,
    set_caret_pos: Option<unsafe extern "C" fn(RimeSessionId, usize)>,
    select_candidate_on_current_page: Option<unsafe extern "C" fn(RimeSessionId, usize) -> Bool>,
    candidate_list_begin: *const c_void,
    candidate_list_next: *const c_void,
    candidate_list_end: *const c_void,
    user_config_open: *const c_void,
    candidate_list_from_index: *const c_void,
    get_prebuilt_data_dir: *const c_void,
    get_staging_dir: *const c_void,
    commit_proto: *const c_void,
    context_proto: *const c_void,
    status_proto: *const c_void,
    get_state_label: *const c_void,
    delete_candidate: Option<unsafe extern "C" fn(RimeSessionId, usize) -> Bool>,
    delete_candidate_on_current_page: Option<unsafe extern "C" fn(RimeSessionId, usize) -> Bool>,
    get_state_label_abbreviated: *const c_void,
    set_input: *const c_void,
    get_shared_data_dir_s: *const c_void,
    get_user_data_dir_s: *const c_void,
    get_prebuilt_data_dir_s: *const c_void,
    get_staging_dir_s: *const c_void,
    get_sync_dir_s: *const c_void,
    highlight_candidate: *const c_void,
    highlight_candidate_on_current_page: *const c_void,
    change_page: Option<unsafe extern "C" fn(RimeSessionId, Bool) -> Bool>,
}

type RimeGetApiFn = unsafe extern "C" fn() -> *const RimeApi;

#[derive(Debug, Clone)]
pub struct ClientSessionMeta {
    pub rime_id: RimeSessionId,
    pub process_name: String,
    pub is_password: bool,
    pub shift_detector: silan_ime_core::keymap::ShiftTapDetector,
}

pub struct RimeEngine {
    _dll: HMODULE,
    api: *const RimeApi,
    next_external_id: u64,
    sessions: HashMap<u64, ClientSessionMeta>,
    active_schema: String,
    // Keep CStrings alive for RimeTraits lifetime if referenced.
    _shared_dir: CString,
    _user_dir: CString,
    _prebuilt_dir: Option<CString>,
    _staging_dir: CString,
    _log_dir: CString,
    _dist_name: CString,
    _dist_code: CString,
    _dist_ver: CString,
    _app_name: CString,
}

unsafe impl Send for RimeEngine {}

fn cstr_to_string(ptr: *const c_char) -> String {
    if ptr.is_null() {
        return String::new();
    }
    unsafe { CStr::from_ptr(ptr).to_string_lossy().into_owned() }
}

impl RimeEngine {
    pub fn start(
        dll_path: &Path,
        shared_data_dir: &Path,
        user_data_dir: &Path,
        log_dir: &Path,
        initial_schema: &str,
    ) -> Result<Self, String> {
        let _ = std::fs::create_dir_all(user_data_dir);
        let _ = std::fs::create_dir_all(log_dir);

        let dll_wide: Vec<u16> = dll_path
            .to_string_lossy()
            .encode_utf16()
            .chain(std::iter::once(0))
            .collect();
        let dll = unsafe { LoadLibraryW(PCWSTR(dll_wide.as_ptr())) }
            .map_err(|e| format!("failed to load {}: {e}", dll_path.display()))?;

        let proc = unsafe {
            GetProcAddress(
                dll,
                windows::core::PCSTR(b"rime_get_api\0".as_ptr()),
            )
        }
        .ok_or("rime_get_api symbol not found in rime.dll")?;

        let get_api: RimeGetApiFn = unsafe { std::mem::transmute(proc) };
        let api = unsafe { get_api() };
        if api.is_null() {
            return Err("rime_get_api returned NULL".into());
        }

        let shared_c = CString::new(shared_data_dir.to_string_lossy().as_ref())
            .map_err(|_| "invalid shared_data_dir")?;
        let user_c = CString::new(user_data_dir.to_string_lossy().as_ref())
            .map_err(|_| "invalid user_data_dir")?;
        let prebuilt_path = shared_data_dir.join("build");
        let prebuilt_c = if prebuilt_path.is_dir() {
            CString::new(prebuilt_path.to_string_lossy().as_ref()).ok()
        } else {
            None
        };
        let staging_path = user_data_dir.join("build");
        let _ = std::fs::create_dir_all(&staging_path);
        let staging_c = CString::new(staging_path.to_string_lossy().as_ref())
            .map_err(|_| "invalid staging_dir")?;
        let log_c = CString::new(log_dir.to_string_lossy().as_ref())
            .map_err(|_| "invalid log_dir")?;
        let dist_name = CString::new("Silan IME").unwrap();
        let dist_code = CString::new("SilanIME").unwrap();
        let dist_ver = CString::new(silan_ime_core::VERSION).unwrap();
        let app_name = CString::new("rime.silan_windows").unwrap();

        let mut traits = RimeTraits {
            data_size: (std::mem::size_of::<RimeTraits>() - std::mem::size_of::<c_int>()) as c_int,
            shared_data_dir: shared_c.as_ptr(),
            user_data_dir: user_c.as_ptr(),
            distribution_name: dist_name.as_ptr(),
            distribution_code_name: dist_code.as_ptr(),
            distribution_version: dist_ver.as_ptr(),
            app_name: app_name.as_ptr(),
            modules: std::ptr::null(),
            min_log_level: 1,
            log_dir: log_c.as_ptr(),
            prebuilt_data_dir: prebuilt_c
                .as_ref()
                .map(|c| c.as_ptr())
                .unwrap_or(std::ptr::null()),
            staging_dir: staging_c.as_ptr(),
        };

        unsafe {
            let api_ref = &*api;
            if let Some(setup) = api_ref.setup {
                setup(&mut traits);
            }
            if let Some(init) = api_ref.initialize {
                init(&mut traits);
            }
            let needs_full_deploy = !prebuilt_path.join("silan_pinyin.table.bin").is_file()
                && !staging_path.join("silan_pinyin.table.bin").is_file();
            if let Some(maint) = api_ref.start_maintenance {
                if maint(if needs_full_deploy { 1 } else { 0 }) != 0 {
                    if let Some(join) = api_ref.join_maintenance_thread {
                        join();
                    }
                }
            }
        }

        Ok(Self {
            _dll: dll,
            api,
            next_external_id: 1,
            sessions: HashMap::new(),
            active_schema: initial_schema.to_string(),
            _shared_dir: shared_c,
            _user_dir: user_c,
            _prebuilt_dir: prebuilt_c,
            _staging_dir: staging_c,
            _log_dir: log_c,
            _dist_name: dist_name,
            _dist_code: dist_code,
            _dist_ver: dist_ver,
            _app_name: app_name,
        })
    }

    pub fn create_session(&mut self, process_name: String, is_password: bool) -> (u64, bool, String) {
        let rime_id = unsafe {
            (&*self.api)
                .create_session
                .map(|f| f())
                .unwrap_or(0)
        };
        if rime_id != 0 {
            self.select_schema_internal(rime_id, &self.active_schema);
            if is_password {
                self.set_ascii_mode_internal(rime_id, true);
            }
        }
        let ext_id = self.next_external_id;
        self.next_external_id += 1;
        let ascii = self.get_ascii_mode_internal(rime_id);
        self.sessions.insert(
            ext_id,
            ClientSessionMeta {
                rime_id,
                process_name,
                is_password,
                shift_detector: Default::default(),
            },
        );
        (ext_id, ascii, self.active_schema.clone())
    }

    pub fn destroy_session(&mut self, session_id: u64) {
        if let Some(meta) = self.sessions.remove(&session_id) {
            if meta.rime_id != 0 {
                unsafe {
                    if let Some(f) = (&*self.api).destroy_session {
                        f(meta.rime_id);
                    }
                }
            }
        }
    }

    pub fn set_focus(&mut self, session_id: u64, process_name: String, is_password: bool) {
        if let Some(meta) = self.sessions.get_mut(&session_id) {
            meta.process_name = process_name;
            meta.is_password = is_password;
            meta.shift_detector.reset();
            let rid = meta.rime_id;
            if is_password && rid != 0 {
                self.set_ascii_mode_internal(rid, true);
            }
        }
    }

    pub fn session_process_info(&self, session_id: u64) -> Option<(&str, bool)> {
        self.sessions
            .get(&session_id)
            .map(|m| (m.process_name.as_str(), m.is_password))
    }

    pub fn set_active_schema(&mut self, schema_id: &str) {
        self.active_schema = schema_id.to_string();
        let ids: Vec<RimeSessionId> = self.sessions.values().map(|m| m.rime_id).collect();
        for rid in ids {
            if rid != 0 {
                self.select_schema_internal(rid, schema_id);
            }
        }
    }

    pub fn redeploy(&mut self) {
        unsafe {
            let api_ref = &*self.api;
            if let Some(maint) = api_ref.start_maintenance {
                maint(1);
            }
            if let Some(join) = api_ref.join_maintenance_thread {
                join();
            }
        }
    }

    pub fn sync_user_data(&mut self) {
        unsafe {
            if let Some(f) = (&*self.api).sync_user_data {
                f();
            }
        }
    }

    pub fn toggle_ascii_mode(&mut self, session_id: u64) -> IpcResponse {
        let Some(rid) = self.sessions.get(&session_id).map(|m| m.rime_id) else {
            return IpcResponse::Error {
                message: "unknown session".into(),
            };
        };
        let next = !self.get_ascii_mode_internal(rid);
        self.set_ascii_mode_internal(rid, next);
        self.snapshot_response(rid, true, None)
    }

    pub fn clear_composition(&mut self, session_id: u64) {
        if let Some(rid) = self.sessions.get(&session_id).map(|m| m.rime_id) {
            if rid != 0 {
                unsafe {
                    if let Some(f) = (&*self.api).clear_composition {
                        f(rid);
                    }
                }
            }
        }
    }

    pub fn commit_composition(&mut self, session_id: u64) -> IpcResponse {
        let Some(rid) = self.sessions.get(&session_id).map(|m| m.rime_id) else {
            return IpcResponse::Ok;
        };
        unsafe {
            if let Some(f) = (&*self.api).commit_composition {
                f(rid);
            }
        }
        let commit = self.take_commit_internal(rid);
        self.snapshot_response(rid, true, commit)
    }

    pub fn select_candidate(&mut self, session_id: u64, index: usize) -> IpcResponse {
        let Some(rid) = self.sessions.get(&session_id).map(|m| m.rime_id) else {
            return IpcResponse::Ok;
        };
        unsafe {
            if let Some(f) = (&*self.api).select_candidate_on_current_page {
                f(rid, index);
            }
        }
        let commit = self.take_commit_internal(rid);
        self.snapshot_response(rid, true, commit)
    }

    pub fn change_page(&mut self, session_id: u64, backward: bool) -> IpcResponse {
        let Some(rid) = self.sessions.get(&session_id).map(|m| m.rime_id) else {
            return IpcResponse::Ok;
        };
        unsafe {
            if let Some(f) = (&*self.api).change_page {
                f(rid, if backward { 1 } else { 0 });
            }
        }
        self.snapshot_response(rid, true, None)
    }

    pub fn process_key(
        &mut self,
        session_id: u64,
        vk: u32,
        key_up: bool,
        shift: bool,
        ctrl: bool,
        alt: bool,
        caps_lock: bool,
        shift_toggles_ascii: bool,
    ) -> IpcResponse {
        let (rid, shift_triggered) = {
            let Some(meta) = self.sessions.get_mut(&session_id) else {
                return IpcResponse::unhandled(false, String::new());
            };
            let triggered = shift_toggles_ascii && meta.shift_detector.on_key(vk, key_up, ctrl, alt);
            (meta.rime_id, triggered)
        };
        if rid == 0 {
            return IpcResponse::unhandled(false, String::new());
        }

        if shift_triggered {
            // Standard Chinese Windows IME behavior: tap Shift commits inline composition if any and toggles CN/EN.
            let was_composing = self.is_composing_internal(rid);
            let commit = if was_composing {
                unsafe {
                    if let Some(f) = (&*self.api).commit_composition {
                        f(rid);
                    }
                }
                self.take_commit_internal(rid)
            } else {
                None
            };
            let next_ascii = !self.get_ascii_mode_internal(rid);
            self.set_ascii_mode_internal(rid, next_ascii);
            return self.snapshot_response(rid, true, commit);
        }

        if key_up {
            return self.snapshot_response(rid, false, None);
        }

        let Some(rkey) = silan_ime_core::keymap::vk_to_rime_key(
            vk, key_up, shift, ctrl, alt, caps_lock,
        ) else {
            return self.snapshot_response(rid, false, None);
        };

        let handled = unsafe {
            (&*self.api)
                .process_key
                .map(|f| f(rid, rkey.keycode, rkey.mask) != 0)
                .unwrap_or(false)
        };
        let commit = self.take_commit_internal(rid);
        self.snapshot_response(rid, handled, commit)
    }

    pub fn get_status(&self, session_id: u64) -> IpcResponse {
        let Some(rid) = self.sessions.get(&session_id).map(|m| m.rime_id) else {
            return IpcResponse::Status {
                ascii_mode: false,
                full_shape: false,
                schema_id: self.active_schema.clone(),
                schema_name: "Silan 拼音".into(),
                is_composing: false,
            };
        };
        let mut st = self.empty_status();
        unsafe {
            let api_ref = &*self.api;
            if let Some(get) = api_ref.get_status {
                if get(rid, &mut st) != 0 {
                    let resp = IpcResponse::Status {
                        ascii_mode: st.is_ascii_mode != 0,
                        full_shape: st.is_full_shape != 0,
                        schema_id: cstr_to_string(st.schema_id),
                        schema_name: cstr_to_string(st.schema_name),
                        is_composing: st.is_composing != 0,
                    };
                    if let Some(free) = api_ref.free_status {
                        free(&mut st);
                    }
                    return resp;
                }
            }
        }
        IpcResponse::Status {
            ascii_mode: false,
            full_shape: false,
            schema_id: self.active_schema.clone(),
            schema_name: "Silan 拼音".into(),
            is_composing: false,
        }
    }

    fn select_schema_internal(&self, rid: RimeSessionId, schema_id: &str) {
        if let Ok(c) = CString::new(schema_id) {
            unsafe {
                if let Some(f) = (&*self.api).select_schema {
                    f(rid, c.as_ptr());
                }
            }
        }
    }

    fn set_ascii_mode_internal(&self, rid: RimeSessionId, ascii: bool) {
        unsafe {
            if let Some(f) = (&*self.api).set_option {
                f(
                    rid,
                    b"ascii_mode\0".as_ptr() as *const c_char,
                    if ascii { 1 } else { 0 },
                );
            }
        }
    }

    fn get_ascii_mode_internal(&self, rid: RimeSessionId) -> bool {
        if rid == 0 {
            return false;
        }
        unsafe {
            (&*self.api)
                .get_option
                .map(|f| f(rid, b"ascii_mode\0".as_ptr() as *const c_char) != 0)
                .unwrap_or(false)
        }
    }

    fn is_composing_internal(&self, rid: RimeSessionId) -> bool {
        let mut st = self.empty_status();
        unsafe {
            let api_ref = &*self.api;
            if let Some(get) = api_ref.get_status {
                if get(rid, &mut st) != 0 {
                    let comp = st.is_composing != 0;
                    if let Some(free) = api_ref.free_status {
                        free(&mut st);
                    }
                    return comp;
                }
            }
        }
        false
    }

    fn take_commit_internal(&self, rid: RimeSessionId) -> Option<String> {
        let mut commit = RimeCommit {
            data_size: (std::mem::size_of::<RimeCommit>() - std::mem::size_of::<c_int>()) as c_int,
            text: std::ptr::null_mut(),
        };
        unsafe {
            let api_ref = &*self.api;
            if let Some(get) = api_ref.get_commit {
                if get(rid, &mut commit) != 0 {
                    let text = cstr_to_string(commit.text);
                    if let Some(free) = api_ref.free_commit {
                        free(&mut commit);
                    }
                    if !text.is_empty() {
                        return Some(text);
                    }
                }
            }
        }
        None
    }

    fn empty_status(&self) -> RimeStatus {
        RimeStatus {
            data_size: (std::mem::size_of::<RimeStatus>() - std::mem::size_of::<c_int>()) as c_int,
            schema_id: std::ptr::null_mut(),
            schema_name: std::ptr::null_mut(),
            is_disabled: 0,
            is_composing: 0,
            is_ascii_mode: 0,
            is_full_shape: 0,
            is_simplified: 0,
            is_traditional: 0,
            is_ascii_punct: 0,
        }
    }

    fn snapshot_response(
        &self,
        rid: RimeSessionId,
        handled: bool,
        commit_text: Option<String>,
    ) -> IpcResponse {
        let mut status = self.empty_status();
        let mut ascii_mode = false;
        let mut is_composing = false;
        let mut schema_name = String::from("Silan 拼音");
        unsafe {
            let api_ref = &*self.api;
            if let Some(get_s) = api_ref.get_status {
                if get_s(rid, &mut status) != 0 {
                    ascii_mode = status.is_ascii_mode != 0;
                    is_composing = status.is_composing != 0;
                    let sn = cstr_to_string(status.schema_name);
                    if !sn.is_empty() {
                        schema_name = sn;
                    }
                    if let Some(free_s) = api_ref.free_status {
                        free_s(&mut status);
                    }
                }
            }
        }

        let mut ctx = RimeContext {
            data_size: (std::mem::size_of::<RimeContext>() - std::mem::size_of::<c_int>()) as c_int,
            composition: RimeComposition {
                length: 0,
                cursor_pos: 0,
                sel_start: 0,
                sel_end: 0,
                preedit: std::ptr::null_mut(),
            },
            menu: RimeMenu {
                page_size: 9,
                page_no: 0,
                is_last_page: 1,
                highlighted_candidate_index: 0,
                num_candidates: 0,
                candidates: std::ptr::null_mut(),
                select_keys: std::ptr::null_mut(),
            },
            commit_text_preview: std::ptr::null_mut(),
            select_labels: std::ptr::null_mut(),
        };

        let mut preedit = String::new();
        let mut cursor_pos = 0usize;
        let mut candidates = Vec::new();
        let mut highlighted_index = 0usize;
        let mut page_no = 0i32;
        let mut is_last_page = true;

        unsafe {
            let api_ref = &*self.api;
            if let Some(get_c) = api_ref.get_context {
                if get_c(rid, &mut ctx) != 0 {
                    preedit = cstr_to_string(ctx.composition.preedit);
                    cursor_pos = ctx.composition.cursor_pos.max(0) as usize;
                    highlighted_index = ctx.menu.highlighted_candidate_index.max(0) as usize;
                    page_no = ctx.menu.page_no;
                    is_last_page = ctx.menu.is_last_page != 0;
                    if !ctx.menu.candidates.is_null() && ctx.menu.num_candidates > 0 {
                        let count = ctx.menu.num_candidates.min(16) as usize;
                        let slice = std::slice::from_raw_parts(ctx.menu.candidates, count);
                        for cand in slice {
                            let text = cstr_to_string(cand.text);
                            let comment = cstr_to_string(cand.comment);
                            candidates.push(CandidateItem {
                                text,
                                comment: if comment.is_empty() { None } else { Some(comment) },
                            });
                        }
                    }
                    if let Some(free_c) = api_ref.free_context {
                        free_c(&mut ctx);
                    }
                }
            }
        }

        IpcResponse::KeyResult {
            handled,
            commit_text,
            preedit,
            cursor_pos,
            candidates,
            highlighted_index,
            page_no,
            is_last_page,
            ascii_mode,
            is_composing,
            schema_name,
        }
    }
}

impl Drop for RimeEngine {
    fn drop(&mut self) {
        unsafe {
            let api_ref = &*self.api;
            if let Some(clean) = api_ref.cleanup_all_sessions {
                clean();
            }
            if let Some(fin) = api_ref.finalize {
                fin();
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn live_rime_dll_types_pinyin_and_xiaohe_shuangpin() {
        let Ok(dll_str) = std::env::var("SILAN_RIME_TEST_DLL") else {
            return;
        };
        let Ok(data_str) = std::env::var("SILAN_RIME_TEST_DATA") else {
            return;
        };
        let tmp_root = std::env::temp_dir().join(format!(
            "silan_rime_test_{}",
            std::process::id()
        ));
        let user_dir = tmp_root.join("user");
        let log_dir = tmp_root.join("logs");

        let mut engine = RimeEngine::start(
            Path::new(&dll_str),
            Path::new(&data_str),
            &user_dir,
            &log_dir,
            "silan_pinyin",
        )
        .expect("RimeEngine::start failed");

        let (sid, ascii, schema) = engine.create_session("notepad.exe".into(), false);
        assert!(!ascii);
        assert_eq!(schema, "silan_pinyin");

        // Type "nihao" (VK_N=0x4E, VK_I=0x49, VK_H=0x48, VK_A=0x41, VK_O=0x4F)
        let mut last = IpcResponse::Ok;
        for vk in [0x4Eu32, 0x49, 0x48, 0x41, 0x4F] {
            last = engine.process_key(sid, vk, false, false, false, false, false, true);
        }
        match last {
            IpcResponse::KeyResult {
                handled,
                is_composing,
                candidates,
                ..
            } => {
                assert!(handled, "expected final key to be handled");
                assert!(is_composing, "expected active composition");
                assert!(
                    candidates.iter().any(|c| c.text == "你好"),
                    "expected '你好' in pinyin candidates, got: {candidates:?}"
                );
            }
            other => panic!("unexpected response: {other:?}"),
        }

        // Press Space (VK_SPACE = 0x20) to commit top candidate
        let committed = engine.process_key(sid, 0x20, false, false, false, false, false, true);
        match committed {
            IpcResponse::KeyResult { commit_text, .. } => {
                assert_eq!(commit_text.as_deref(), Some("你好"));
            }
            other => panic!("unexpected commit response: {other:?}"),
        }

        // Switch to Xiaohe Shuangpin and type "nihc" (ni hao -> n+i, h+c)
        engine.set_active_schema("silan_shuangpin_xiaohe");
        let mut sp_last = IpcResponse::Ok;
        for vk in [0x4Eu32, 0x49, 0x48, 0x43] {
            sp_last = engine.process_key(sid, vk, false, false, false, false, false, true);
        }
        match sp_last {
            IpcResponse::KeyResult { candidates, .. } => {
                assert!(
                    candidates.iter().any(|c| c.text == "你好"),
                    "expected '你好' in Xiaohe Shuangpin candidates, got: {candidates:?}"
                );
            }
            other => panic!("unexpected shuangpin response: {other:?}"),
        }

        engine.destroy_session(sid);
        let _ = std::fs::remove_dir_all(&tmp_root);
    }
}
