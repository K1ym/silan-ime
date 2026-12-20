#![cfg(windows)]

//! Native Windows TSF Text Input Processor (`SilanTextService`).
//! Runs inside host processes, delegates all Rime / AI / UI logic to `silan_ime_server.exe`
//! via Named Pipe, and performs inline composition & commit through `ITfEditSession`.

use crate::pipe::{current_process_name, PipeClient};
use silan_ime_core::ipc::{CaretRect, IpcRequest, IpcResponse};
use silan_ime_core::keymap::{is_modifier_vk, is_shift_vk, vk_to_rime_key};
use std::cell::RefCell;
use std::ffi::c_void;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::rc::Rc;
use windows::core::{implement, IUnknown, Interface, Result, Type, PCWSTR};
use windows::Win32::Foundation::{BOOL, HMODULE, LPARAM, RECT, WPARAM};
use windows::Win32::System::Threading::GetCurrentProcessId;
use windows::Win32::UI::Input::KeyboardAndMouse::{
    GetKeyState, VK_CAPITAL, VK_CONTROL, VK_MENU, VK_SHIFT,
};
use windows::Win32::UI::TextServices::{
    ITfComposition, ITfCompositionSink, ITfCompositionSink_Impl, ITfContext,
    ITfContextComposition, ITfDocumentMgr, ITfEditSession, ITfEditSession_Impl,
    ITfInsertAtSelection, ITfKeyEventSink, ITfKeyEventSink_Impl, ITfKeystrokeMgr, ITfRange,
    ITfSource, ITfTextInputProcessorEx, ITfTextInputProcessorEx_Impl, ITfTextInputProcessor_Impl,
    ITfThreadMgr, ITfThreadMgrEventSink, ITfThreadMgrEventSink_Impl,
    INSERT_TEXT_AT_SELECTION_FLAGS, TF_AE_NONE, TF_ANCHOR_END, TF_DEFAULT_SELECTION,
    TF_ES_ASYNCDONTCARE, TF_ES_READWRITE, TF_ES_SYNC, TF_IAS_QUERYONLY, TF_INVALID_COOKIE,
    TF_SELECTION, TF_SELECTIONSTYLE,
};

/// Safe COM helper: calls `ITfInsertAtSelection::InsertTextAtSelection` with literal `NULL`
/// instead of Rust's empty slice non-null dangling pointer (`0x2`), with `GetSelection` fallback.
unsafe fn query_selection_range(
    context: &ITfContext,
    insert_sel: Option<&ITfInsertAtSelection>,
    ec: u32,
) -> Option<ITfRange> {
    if let Some(ins) = insert_sel {
        let mut raw_range: *mut c_void = std::ptr::null_mut();
        let hr = (Interface::vtable(ins).InsertTextAtSelection)(
            Interface::as_raw(ins),
            ec,
            TF_IAS_QUERYONLY,
            PCWSTR::null(),
            0,
            &mut raw_range,
        );
        if hr.is_ok() && !raw_range.is_null() {
            if let Ok(r) = <ITfRange as Type<ITfRange>>::from_abi(raw_range) {
                return Some(r);
            }
        }
    }

    let mut sel = [TF_SELECTION {
        range: std::mem::ManuallyDrop::new(None),
        style: TF_SELECTIONSTYLE::default(),
    }];
    let mut fetched = 0u32;
    if context
        .GetSelection(ec, TF_DEFAULT_SELECTION, &mut sel, &mut fetched)
        .is_ok()
        && fetched > 0
    {
        return std::mem::ManuallyDrop::take(&mut sel[0].range);
    }
    None
}

/// Safe COM helper: calls `ITfRange::SetText` with literal `NULL` when text is empty so
/// `msctf.dll` never dereferences Rust's empty-slice dangling pointer (`0x2`).
unsafe fn range_set_text_safe(range: &ITfRange, ec: u32, utf16: &[u16]) {
    if utf16.is_empty() {
        let _ = (Interface::vtable(range).SetText)(
            Interface::as_raw(range),
            ec,
            0,
            PCWSTR::null(),
            0,
        );
    } else {
        let _ = range.SetText(ec, 0, utf16);
    }
}

/// Safe COM helper: collapses `range` to its end and updates context selection without leaking.
unsafe fn set_caret_at_range_end(context: &ITfContext, ec: u32, range: &ITfRange) {
    let _ = range.Collapse(ec, TF_ANCHOR_END);
    let mut sel = [TF_SELECTION {
        range: std::mem::ManuallyDrop::new(Some(range.clone())),
        style: TF_SELECTIONSTYLE {
            ase: TF_AE_NONE,
            fInterimChar: BOOL::from(false),
        },
    }];
    let _ = context.SetSelection(ec, &sel);
    std::mem::ManuallyDrop::drop(&mut sel[0].range);
}

struct TipState {
    thread_mgr: Option<ITfThreadMgr>,
    client_id: u32,
    thread_mgr_sink_cookie: u32,
    key_event_sink_installed: bool,
    composition: Option<ITfComposition>,
    pipe: PipeClient,
    session_id: u64,
    cached_ascii_mode: bool,
    cached_composing: bool,
    process_name: String,
    is_password: bool,
}

impl TipState {
    fn new(hmodule: HMODULE) -> Self {
        Self {
            thread_mgr: None,
            client_id: 0,
            thread_mgr_sink_cookie: TF_INVALID_COOKIE,
            key_event_sink_installed: false,
            composition: None,
            pipe: PipeClient::new(hmodule),
            session_id: 0,
            cached_ascii_mode: false,
            cached_composing: false,
            process_name: current_process_name(),
            is_password: false,
        }
    }

    fn ensure_session(&mut self) -> Option<u64> {
        if self.session_id != 0 {
            return Some(self.session_id);
        }
        let pid = unsafe { GetCurrentProcessId() };
        let req = IpcRequest::CreateSession {
            client_pid: pid,
            process_name: self.process_name.clone(),
            is_password: self.is_password,
        };
        if let Ok(IpcResponse::SessionCreated {
            session_id,
            ascii_mode,
            ..
        }) = self.pipe.request(&req)
        {
            self.session_id = session_id;
            self.cached_ascii_mode = ascii_mode;
            return Some(session_id);
        }
        None
    }
}

#[implement(
    ITfTextInputProcessorEx,
    ITfThreadMgrEventSink,
    ITfKeyEventSink,
    ITfCompositionSink
)]
pub struct SilanTextService {
    state: RefCell<TipState>,
}

impl Drop for SilanTextService {
    fn drop(&mut self) {
        crate::dec_object_count();
    }
}

impl SilanTextService {
    pub fn new(hmodule: HMODULE) -> Self {
        crate::inc_object_count();
        Self {
            state: RefCell::new(TipState::new(hmodule)),
        }
    }

    fn key_mods() -> (bool, bool, bool, bool) {
        unsafe {
            let shift = (GetKeyState(VK_SHIFT.0 as i32) as u16 & 0x8000) != 0;
            let ctrl = (GetKeyState(VK_CONTROL.0 as i32) as u16 & 0x8000) != 0;
            let alt = (GetKeyState(VK_MENU.0 as i32) as u16 & 0x8000) != 0;
            let caps = (GetKeyState(VK_CAPITAL.0 as i32) as u16 & 0x0001) != 0;
            (shift, ctrl, alt, caps)
        }
    }

    fn should_intercept_key(&self, vk: u32, key_up: bool) -> bool {
        let Ok(st) = self.state.try_borrow() else {
            return false;
        };
        let (shift, ctrl, alt, _) = Self::key_mods();
        if ctrl || alt {
            return false;
        }
        if is_shift_vk(vk) {
            return true;
        }
        if st.cached_composing {
            return !key_up
                && !is_modifier_vk(vk)
                && vk_to_rime_key(vk, false, shift, false, false, false).is_some();
        }
        if key_up || st.cached_ascii_mode || st.is_password {
            return false;
        }
        // In Chinese idle mode, intercept printable letters and Chinese punctuation keys.
        matches!(vk, 0x41..=0x5A | 0xBA..=0xC0 | 0xDB..=0xDE)
    }

    fn handle_key(
        &self,
        context: Option<&ITfContext>,
        sink: ITfCompositionSink,
        wparam: WPARAM,
        lparam: LPARAM,
        key_up: bool,
    ) -> bool {
        let vk = wparam.0 as u32;
        let scan_code = ((lparam.0 >> 16) & 0xFF) as u32;
        let (shift, ctrl, alt, caps_lock) = Self::key_mods();

        let is_composing_now = self
            .state
            .try_borrow()
            .map(|s| s.cached_composing)
            .unwrap_or(false);
        if (ctrl || alt) && !is_composing_now {
            return false;
        }

        let resp = {
            let Ok(mut st) = self.state.try_borrow_mut() else {
                return false;
            };
            let Some(session_id) = st.ensure_session() else {
                return false;
            };
            let req = IpcRequest::ProcessKey {
                session_id,
                vk,
                scan_code,
                key_up,
                shift,
                ctrl,
                alt,
                caps_lock,
            };
            match st.pipe.request(&req) {
                Ok(r) => r,
                Err(_) => {
                    st.session_id = 0;
                    st.cached_composing = false;
                    return false;
                }
            }
        };

        let IpcResponse::KeyResult {
            handled,
            commit_text,
            preedit,
            ascii_mode,
            is_composing,
            ..
        } = resp
        else {
            return false;
        };

        let has_existing_comp = if let Ok(mut st) = self.state.try_borrow_mut() {
            st.cached_ascii_mode = ascii_mode;
            st.cached_composing = is_composing;
            st.composition.is_some()
        } else {
            false
        };

        if let Some(ctx) = context {
            let need_edit = commit_text.is_some() || is_composing || has_existing_comp;
            if need_edit {
                self.apply_composition_edit(ctx, sink, commit_text, preedit, is_composing);
            }
        }

        handled
    }

    fn apply_composition_edit(
        &self,
        context: &ITfContext,
        sink: ITfCompositionSink,
        commit_text: Option<String>,
        preedit: String,
        is_composing: bool,
    ) {
        let (client_id, existing_comp) = {
            let Ok(st) = self.state.try_borrow() else {
                return;
            };
            (st.client_id, st.composition.clone())
        };

        let shared_out = Rc::new(RefCell::new(EditSessionOut {
            composition: existing_comp,
            caret_rect: None,
            executed: false,
        }));

        let session = CompositionEditSession {
            context: context.clone(),
            sink,
            commit_text,
            preedit,
            is_composing,
            out: shared_out.clone(),
        };
        let session_com: ITfEditSession = session.into();

        let sync_res = unsafe {
            context.RequestEditSession(client_id, &session_com, TF_ES_SYNC | TF_ES_READWRITE)
        };
        if sync_res.is_err() || !shared_out.borrow().executed {
            // Fallback to async edit session if the host holds a synchronous document lock.
            let _ = unsafe {
                context.RequestEditSession(
                    client_id,
                    &session_com,
                    TF_ES_ASYNCDONTCARE | TF_ES_READWRITE,
                )
            };
        }

        let (new_comp, caret) = {
            let out = shared_out.borrow();
            (out.composition.clone(), out.caret_rect.clone())
        };

        if let Ok(mut st) = self.state.try_borrow_mut() {
            st.composition = new_comp;
            if let Some(rect) = caret {
                let sid = st.session_id;
                if sid != 0 {
                    let _ = st.pipe.request(&IpcRequest::UpdateCaret {
                        session_id: sid,
                        rect,
                    });
                }
            }
        }
    }

    fn end_active_composition(&self, context: Option<&ITfContext>, sink: ITfCompositionSink) {
        let has_comp = self
            .state
            .try_borrow()
            .map(|s| s.composition.is_some())
            .unwrap_or(false);
        if !has_comp {
            return;
        }
        if let Some(ctx) = context {
            self.apply_composition_edit(ctx, sink, None, String::new(), false);
        } else if let Ok(mut st) = self.state.try_borrow_mut() {
            st.composition = None;
        }
    }
}

impl ITfTextInputProcessor_Impl for SilanTextService_Impl {
    fn Activate(&self, ptim: Option<&ITfThreadMgr>, tid: u32) -> Result<()> {
        self.ActivateEx(ptim, tid, 0)
    }

    fn Deactivate(&self) -> Result<()> {
        let _ = catch_unwind(AssertUnwindSafe(|| {
            let Some((thread_mgr, cookie, client_id, had_key_sink, session_id)) =
                self.state.try_borrow_mut().ok().map(|mut st| {
                    st.composition = None;
                    st.cached_composing = false;
                    (
                        st.thread_mgr.take(),
                        std::mem::replace(&mut st.thread_mgr_sink_cookie, TF_INVALID_COOKIE),
                        st.client_id,
                        std::mem::replace(&mut st.key_event_sink_installed, false),
                        std::mem::replace(&mut st.session_id, 0),
                    )
                })
            else {
                return;
            };

            if let Some(tm) = thread_mgr {
                if had_key_sink {
                    if let Ok(ksm) = tm.cast::<ITfKeystrokeMgr>() {
                        unsafe {
                            let _ = ksm.UnadviseKeyEventSink(client_id);
                        }
                    }
                }
                if cookie != TF_INVALID_COOKIE {
                    if let Ok(source) = tm.cast::<ITfSource>() {
                        unsafe {
                            let _ = source.UnadviseSink(cookie);
                        }
                    }
                }
            }

            if session_id != 0 {
                if let Ok(mut st) = self.state.try_borrow_mut() {
                    let _ = st.pipe.request(&IpcRequest::DestroySession { session_id });
                    st.pipe.disconnect();
                }
            }
        }));
        Ok(())
    }
}

impl ITfTextInputProcessorEx_Impl for SilanTextService_Impl {
    fn ActivateEx(&self, ptim: Option<&ITfThreadMgr>, tid: u32, _dwflags: u32) -> Result<()> {
        let _ = catch_unwind(AssertUnwindSafe(|| {
            let Some(tm) = ptim else {
                return;
            };
            if let Ok(mut st) = self.state.try_borrow_mut() {
                st.thread_mgr = Some(tm.clone());
                st.client_id = tid;
            }

            if let Ok(unk) = unsafe { self.cast::<IUnknown>() } {
                if let Ok(source) = tm.cast::<ITfSource>() {
                    if let Ok(cookie) =
                        unsafe { source.AdviseSink(&ITfThreadMgrEventSink::IID, &unk) }
                    {
                        if let Ok(mut st) = self.state.try_borrow_mut() {
                            st.thread_mgr_sink_cookie = cookie;
                        }
                    }
                }
            }

            if let Ok(ksm) = tm.cast::<ITfKeystrokeMgr>() {
                if let Ok(key_sink) = unsafe { self.cast::<ITfKeyEventSink>() } {
                    if unsafe { ksm.AdviseKeyEventSink(tid, &key_sink, true) }.is_ok() {
                        if let Ok(mut st) = self.state.try_borrow_mut() {
                            st.key_event_sink_installed = true;
                        }
                    }
                }
            }

            if let Ok(mut st) = self.state.try_borrow_mut() {
                let _ = st.ensure_session();
            }
        }));
        Ok(())
    }
}

impl ITfThreadMgrEventSink_Impl for SilanTextService_Impl {
    fn OnInitDocumentMgr(&self, _pdim: Option<&ITfDocumentMgr>) -> Result<()> {
        Ok(())
    }

    fn OnUninitDocumentMgr(&self, _pdim: Option<&ITfDocumentMgr>) -> Result<()> {
        Ok(())
    }

    fn OnSetFocus(
        &self,
        pdimfocus: Option<&ITfDocumentMgr>,
        pdimprevfocus: Option<&ITfDocumentMgr>,
    ) -> Result<()> {
        let _ = catch_unwind(AssertUnwindSafe(|| {
            if let Some(prev) = pdimprevfocus {
                if let Ok(ctx) = unsafe { prev.GetTop() } {
                    if let Ok(sink) = unsafe { self.cast::<ITfCompositionSink>() } {
                        self.end_active_composition(Some(&ctx), sink);
                    }
                }
            }
            if let Ok(mut st) = self.state.try_borrow_mut() {
                if pdimfocus.is_some() {
                    if let Some(sid) = st.ensure_session() {
                        let proc_name = st.process_name.clone();
                        let is_pwd = st.is_password;
                        let _ = st.pipe.request(&IpcRequest::FocusIn {
                            session_id: sid,
                            process_name: proc_name,
                            is_password: is_pwd,
                        });
                    }
                } else if st.session_id != 0 {
                    let sid = st.session_id;
                    let _ = st.pipe.request(&IpcRequest::FocusOut { session_id: sid });
                    st.cached_composing = false;
                }
            }
        }));
        Ok(())
    }

    fn OnPushContext(&self, _pic: Option<&ITfContext>) -> Result<()> {
        Ok(())
    }

    fn OnPopContext(&self, _pic: Option<&ITfContext>) -> Result<()> {
        Ok(())
    }
}

impl ITfKeyEventSink_Impl for SilanTextService_Impl {
    fn OnSetFocus(&self, fforeground: BOOL) -> Result<()> {
        let _ = catch_unwind(AssertUnwindSafe(|| {
            if !fforeground.as_bool() {
                if let Ok(mut st) = self.state.try_borrow_mut() {
                    st.cached_composing = false;
                    let sid = st.session_id;
                    if sid != 0 {
                        let _ = st.pipe.request(&IpcRequest::FocusOut { session_id: sid });
                    }
                }
            }
        }));
        Ok(())
    }

    fn OnTestKeyDown(
        &self,
        _pic: Option<&ITfContext>,
        wparam: WPARAM,
        _lparam: LPARAM,
    ) -> Result<BOOL> {
        let eaten = catch_unwind(AssertUnwindSafe(|| {
            self.should_intercept_key(wparam.0 as u32, false)
        }))
        .unwrap_or(false);
        Ok(BOOL::from(eaten))
    }

    fn OnTestKeyUp(
        &self,
        _pic: Option<&ITfContext>,
        wparam: WPARAM,
        _lparam: LPARAM,
    ) -> Result<BOOL> {
        let eaten = catch_unwind(AssertUnwindSafe(|| {
            self.should_intercept_key(wparam.0 as u32, true)
        }))
        .unwrap_or(false);
        Ok(BOOL::from(eaten))
    }

    fn OnKeyDown(&self, pic: Option<&ITfContext>, wparam: WPARAM, lparam: LPARAM) -> Result<BOOL> {
        let eaten = catch_unwind(AssertUnwindSafe(|| {
            let Ok(sink) = (unsafe { self.cast::<ITfCompositionSink>() }) else {
                return false;
            };
            self.handle_key(pic, sink, wparam, lparam, false)
        }))
        .unwrap_or(false);
        Ok(BOOL::from(eaten))
    }

    fn OnKeyUp(&self, pic: Option<&ITfContext>, wparam: WPARAM, lparam: LPARAM) -> Result<BOOL> {
        let eaten = catch_unwind(AssertUnwindSafe(|| {
            let Ok(sink) = (unsafe { self.cast::<ITfCompositionSink>() }) else {
                return false;
            };
            self.handle_key(pic, sink, wparam, lparam, true)
        }))
        .unwrap_or(false);
        Ok(BOOL::from(eaten))
    }

    fn OnPreservedKey(
        &self,
        _pic: Option<&ITfContext>,
        _rguid: *const windows_core::GUID,
    ) -> Result<BOOL> {
        Ok(BOOL::from(false))
    }
}

impl ITfCompositionSink_Impl for SilanTextService_Impl {
    fn OnCompositionTerminated(
        &self,
        _ecwrite: u32,
        _pcomposition: Option<&ITfComposition>,
    ) -> Result<()> {
        let _ = catch_unwind(AssertUnwindSafe(|| {
            if let Ok(mut st) = self.state.try_borrow_mut() {
                st.composition = None;
                st.cached_composing = false;
                let sid = st.session_id;
                if sid != 0 {
                    let _ = st
                        .pipe
                        .request(&IpcRequest::ClearComposition { session_id: sid });
                }
            }
        }));
        Ok(())
    }
}

struct EditSessionOut {
    composition: Option<ITfComposition>,
    caret_rect: Option<CaretRect>,
    executed: bool,
}

#[implement(ITfEditSession)]
struct CompositionEditSession {
    context: ITfContext,
    sink: ITfCompositionSink,
    commit_text: Option<String>,
    preedit: String,
    is_composing: bool,
    out: Rc<RefCell<EditSessionOut>>,
}

impl ITfEditSession_Impl for CompositionEditSession_Impl {
    fn DoEditSession(&self, ec: u32) -> Result<()> {
        let _ = catch_unwind(AssertUnwindSafe(|| {
            let Ok(ctx_comp) = self.context.cast::<ITfContextComposition>() else {
                return;
            };
            let insert_sel = self.context.cast::<ITfInsertAtSelection>().ok();

            if let Ok(mut out) = self.out.try_borrow_mut() {
                out.executed = true;
            }

            // 1. Commit final text if present.
            if let Some(ref commit) = self.commit_text {
                let utf16: Vec<u16> = commit.encode_utf16().collect();
                let existing = self
                    .out
                    .try_borrow_mut()
                    .ok()
                    .and_then(|mut o| o.composition.take());

                if let Some(comp) = existing {
                    if let Ok(range) = unsafe { comp.GetRange() } {
                        unsafe {
                            range_set_text_safe(&range, ec, &utf16);
                            set_caret_at_range_end(&self.context, ec, &range);
                        }
                    }
                    unsafe {
                        let _ = comp.EndComposition(ec);
                    }
                } else if !utf16.is_empty() {
                    if let Some(ref ins) = insert_sel {
                        if let Ok(range) = unsafe {
                            ins.InsertTextAtSelection(ec, INSERT_TEXT_AT_SELECTION_FLAGS(0), &utf16)
                        } {
                            unsafe {
                                set_caret_at_range_end(&self.context, ec, &range);
                            }
                        }
                    }
                }
            }

            // 2. Update or close inline composition preedit & query caret screen rect.
            if self.is_composing && !self.preedit.is_empty() {
                let utf16: Vec<u16> = self.preedit.encode_utf16().collect();
                let existing = self
                    .out
                    .try_borrow()
                    .ok()
                    .and_then(|o| o.composition.clone());

                let comp = if let Some(c) = existing {
                    Some(c)
                } else if let Some(anchor_range) =
                    unsafe { query_selection_range(&self.context, insert_sel.as_ref(), ec) }
                {
                    match unsafe { ctx_comp.StartComposition(ec, &anchor_range, &self.sink) } {
                        Ok(started) => {
                            if let Ok(mut out) = self.out.try_borrow_mut() {
                                out.composition = Some(started.clone());
                            }
                            Some(started)
                        }
                        Err(_) => None,
                    }
                } else {
                    None
                };

                if let Some(comp) = comp {
                    if let Ok(range) = unsafe { comp.GetRange() } {
                        unsafe {
                            range_set_text_safe(&range, ec, &utf16);
                            if let Ok(view) = self.context.GetActiveView() {
                                let mut rc = RECT::default();
                                let mut clipped = BOOL::default();
                                if view.GetTextExt(ec, &range, &mut rc, &mut clipped).is_ok() {
                                    if let Ok(mut out) = self.out.try_borrow_mut() {
                                        out.caret_rect = Some(CaretRect {
                                            left: rc.left,
                                            top: rc.top,
                                            right: rc.right,
                                            bottom: rc.bottom,
                                        });
                                    }
                                }
                            }
                            if let Ok(caret_range) = range.Clone() {
                                set_caret_at_range_end(&self.context, ec, &caret_range);
                            }
                        }
                    }
                }
            } else {
                let existing = self
                    .out
                    .try_borrow_mut()
                    .ok()
                    .and_then(|mut o| o.composition.take());
                if let Some(comp) = existing {
                    if let Ok(range) = unsafe { comp.GetRange() } {
                        unsafe {
                            range_set_text_safe(&range, ec, &[]);
                        }
                    }
                    unsafe {
                        let _ = comp.EndComposition(ec);
                    }
                }
            }
        }));
        Ok(())
    }
}
