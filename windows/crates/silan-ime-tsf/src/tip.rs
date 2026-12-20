#![cfg(windows)]

//! Native Windows TSF Text Input Processor (`SilanTextService`).
//! Runs inside host processes, delegates all Rime / AI / UI logic to `silan_ime_server.exe`
//! via Named Pipe, and performs inline composition & commit through synchronous `ITfEditSession`.

use crate::pipe::{current_process_name, PipeClient};
use silan_ime_core::ipc::{CaretRect, IpcRequest, IpcResponse};
use silan_ime_core::keymap::{is_modifier_vk, is_shift_vk, vk_to_rime_key};
use std::cell::RefCell;
use windows::core::{implement, AsImpl, IUnknown, Interface, Result};
use windows::Win32::Foundation::{BOOL, HMODULE, LPARAM, RECT, WPARAM};
use windows::Win32::System::Threading::GetCurrentProcessId;
use windows::Win32::UI::Input::KeyboardAndMouse::{
    GetKeyState, VK_CAPITAL, VK_CONTROL, VK_MENU, VK_SHIFT,
};
use windows::Win32::UI::TextServices::{
    ITfComposition, ITfCompositionSink, ITfCompositionSink_Impl, ITfContext,
    ITfContextComposition, ITfDocumentMgr, ITfEditSession, ITfEditSession_Impl,
    ITfInsertAtSelection, ITfKeyEventSink, ITfKeyEventSink_Impl, ITfKeystrokeMgr,
    ITfRange, ITfSource, ITfTextInputProcessorEx, ITfTextInputProcessorEx_Impl,
    ITfTextInputProcessor_Impl, ITfThreadMgr, ITfThreadMgrEventSink,
    ITfThreadMgrEventSink_Impl, INSERT_TEXT_AT_SELECTION_FLAGS, TF_AE_NONE, TF_ES_READWRITE,
    TF_ES_SYNC, TF_IAS_QUERYONLY, TF_INVALID_COOKIE, TF_SELECTION, TF_SELECTIONSTYLE,
};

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

impl SilanTextService {
    pub fn new(hmodule: HMODULE) -> Self {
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
        let st = self.state.borrow();
        let (shift, ctrl, alt, _) = Self::key_mods();
        if ctrl || alt {
            return false;
        }
        if is_shift_vk(vk) {
            return true;
        }
        if st.cached_composing {
            return !key_up && !is_modifier_vk(vk) && vk_to_rime_key(vk, false, shift, false, false, false).is_some();
        }
        if key_up || st.cached_ascii_mode || st.is_password {
            return false;
        }
        // In Chinese idle mode, intercept printable letters and Chinese punctuation keys.
        matches!(
            vk,
            0x41..=0x5A
                | 0xBA..=0xC0
                | 0xDB..=0xDE
        )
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

        if (ctrl || alt) && !self.state.borrow().cached_composing {
            return false;
        }

        let resp = {
            let mut st = self.state.borrow_mut();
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

        {
            let mut st = self.state.borrow_mut();
            st.cached_ascii_mode = ascii_mode;
            st.cached_composing = is_composing;
        }

        if let Some(ctx) = context {
            let need_edit = commit_text.is_some()
                || is_composing
                || self.state.borrow().composition.is_some();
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
        let client_id = self.state.borrow().client_id;
        let existing_comp = self.state.borrow().composition.clone();
        let session = CompositionEditSession {
            context: context.clone(),
            sink,
            commit_text,
            preedit,
            is_composing,
            composition: RefCell::new(existing_comp),
            caret_rect: RefCell::new(None),
        };
        let session_com: ITfEditSession = session.into();
        let _ = unsafe {
            context.RequestEditSession(client_id, &session_com, TF_ES_SYNC | TF_ES_READWRITE)
        };

        // Extract updated composition handle and caret screen rect from the completed edit session.
        let inner: &CompositionEditSession = unsafe { session_com.as_impl() };
        let new_comp = inner.composition.borrow().clone();
        let caret = inner.caret_rect.borrow().clone();
        let mut st = self.state.borrow_mut();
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

    fn end_active_composition(&self, context: Option<&ITfContext>, sink: ITfCompositionSink) {
        if self.state.borrow().composition.is_none() {
            return;
        }
        if let Some(ctx) = context {
            self.apply_composition_edit(ctx, sink, None, String::new(), false);
        } else {
            self.state.borrow_mut().composition = None;
        }
    }
}

impl ITfTextInputProcessor_Impl for SilanTextService_Impl {
    fn Activate(&self, ptim: Option<&ITfThreadMgr>, tid: u32) -> Result<()> {
        self.ActivateEx(ptim, tid, 0)
    }

    fn Deactivate(&self) -> Result<()> {
        let (thread_mgr, cookie, client_id, had_key_sink, session_id) = {
            let mut st = self.state.borrow_mut();
            st.composition = None;
            st.cached_composing = false;
            (
                st.thread_mgr.take(),
                std::mem::replace(&mut st.thread_mgr_sink_cookie, TF_INVALID_COOKIE),
                st.client_id,
                std::mem::replace(&mut st.key_event_sink_installed, false),
                std::mem::replace(&mut st.session_id, 0),
            )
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
            let mut st = self.state.borrow_mut();
            let _ = st.pipe.request(&IpcRequest::DestroySession { session_id });
            st.pipe.disconnect();
        }
        Ok(())
    }
}

impl ITfTextInputProcessorEx_Impl for SilanTextService_Impl {
    fn ActivateEx(&self, ptim: Option<&ITfThreadMgr>, tid: u32, _dwflags: u32) -> Result<()> {
        let Some(tm) = ptim else {
            return Ok(());
        };
        {
            let mut st = self.state.borrow_mut();
            st.thread_mgr = Some(tm.clone());
            st.client_id = tid;
        }

        let unk: IUnknown = unsafe { self.cast()? };
        if let Ok(source) = tm.cast::<ITfSource>() {
            if let Ok(cookie) = unsafe { source.AdviseSink(&ITfThreadMgrEventSink::IID, &unk) } {
                self.state.borrow_mut().thread_mgr_sink_cookie = cookie;
            }
        }

        if let Ok(ksm) = tm.cast::<ITfKeystrokeMgr>() {
            let key_sink: ITfKeyEventSink = unsafe { self.cast()? };
            if unsafe { ksm.AdviseKeyEventSink(tid, &key_sink, true) }.is_ok() {
                self.state.borrow_mut().key_event_sink_installed = true;
            }
        }

        let _ = self.state.borrow_mut().ensure_session();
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
        if let Some(prev) = pdimprevfocus {
            if let Ok(ctx) = unsafe { prev.GetTop() } {
                if let Ok(sink) = unsafe { self.cast::<ITfCompositionSink>() } {
                    self.end_active_composition(Some(&ctx), sink);
                }
            }
        }
        let mut st = self.state.borrow_mut();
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
        if !fforeground.as_bool() {
            let mut st = self.state.borrow_mut();
            st.cached_composing = false;
            let sid = st.session_id;
            if sid != 0 {
                let _ = st.pipe.request(&IpcRequest::FocusOut { session_id: sid });
            }
        }
        Ok(())
    }

    fn OnTestKeyDown(&self, _pic: Option<&ITfContext>, wparam: WPARAM, _lparam: LPARAM) -> Result<BOOL> {
        Ok(BOOL::from(self.should_intercept_key(wparam.0 as u32, false)))
    }

    fn OnTestKeyUp(&self, _pic: Option<&ITfContext>, wparam: WPARAM, _lparam: LPARAM) -> Result<BOOL> {
        Ok(BOOL::from(self.should_intercept_key(wparam.0 as u32, true)))
    }

    fn OnKeyDown(&self, pic: Option<&ITfContext>, wparam: WPARAM, lparam: LPARAM) -> Result<BOOL> {
        let sink: ITfCompositionSink = unsafe { self.cast()? };
        Ok(BOOL::from(self.handle_key(pic, sink, wparam, lparam, false)))
    }

    fn OnKeyUp(&self, pic: Option<&ITfContext>, wparam: WPARAM, lparam: LPARAM) -> Result<BOOL> {
        let sink: ITfCompositionSink = unsafe { self.cast()? };
        Ok(BOOL::from(self.handle_key(pic, sink, wparam, lparam, true)))
    }

    fn OnPreservedKey(&self, _pic: Option<&ITfContext>, _rguid: *const windows_core::GUID) -> Result<BOOL> {
        Ok(BOOL::from(false))
    }
}

impl ITfCompositionSink_Impl for SilanTextService_Impl {
    fn OnCompositionTerminated(
        &self,
        _ecwrite: u32,
        _pcomposition: Option<&ITfComposition>,
    ) -> Result<()> {
        let mut st = self.state.borrow_mut();
        st.composition = None;
        st.cached_composing = false;
        let sid = st.session_id;
        if sid != 0 {
            let _ = st.pipe.request(&IpcRequest::ClearComposition { session_id: sid });
        }
        Ok(())
    }
}

#[implement(ITfEditSession)]
struct CompositionEditSession {
    context: ITfContext,
    sink: ITfCompositionSink,
    commit_text: Option<String>,
    preedit: String,
    is_composing: bool,
    composition: RefCell<Option<ITfComposition>>,
    caret_rect: RefCell<Option<CaretRect>>,
}

impl ITfEditSession_Impl for CompositionEditSession_Impl {
    fn DoEditSession(&self, ec: u32) -> Result<()> {
        let ctx_comp: ITfContextComposition = self.context.cast()?;
        let insert_sel: ITfInsertAtSelection = self.context.cast()?;

        // 1. Commit final text if present.
        if let Some(ref commit) = self.commit_text {
            let utf16: Vec<u16> = commit.encode_utf16().collect();
            if let Some(comp) = self.composition.borrow_mut().take() {
                if let Ok(range) = unsafe { comp.GetRange() } {
                    unsafe {
                        let _ = range.SetText(ec, 0, &utf16);
                        let _ = range.Collapse(ec, windows::Win32::UI::TextServices::TF_ANCHOR_END);
                        let mut sel = [TF_SELECTION {
                            range: std::mem::ManuallyDrop::new(Some(range.clone())),
                            style: TF_SELECTIONSTYLE {
                                ase: TF_AE_NONE,
                                fInterimChar: BOOL::from(false),
                            },
                        }];
                        let _ = self.context.SetSelection(ec, &sel);
                        std::mem::ManuallyDrop::drop(&mut sel[0].range);
                    }
                }
                unsafe {
                    let _ = comp.EndComposition(ec);
                }
            } else if !utf16.is_empty() {
                if let Ok(range) = unsafe {
                    insert_sel.InsertTextAtSelection(ec, INSERT_TEXT_AT_SELECTION_FLAGS(0), &utf16)
                } {
                    unsafe {
                        let _ = range.Collapse(ec, windows::Win32::UI::TextServices::TF_ANCHOR_END);
                        let mut sel = [TF_SELECTION {
                            range: std::mem::ManuallyDrop::new(Some(range)),
                            style: TF_SELECTIONSTYLE {
                                ase: TF_AE_NONE,
                                fInterimChar: BOOL::from(false),
                            },
                        }];
                        let _ = self.context.SetSelection(ec, &sel);
                        std::mem::ManuallyDrop::drop(&mut sel[0].range);
                    }
                }
            }
        }

        // 2. Update or close inline composition preedit & query caret screen rect.
        if self.is_composing && !self.preedit.is_empty() {
            let utf16: Vec<u16> = self.preedit.encode_utf16().collect();
            let comp = if let Some(existing) = self.composition.borrow().clone() {
                existing
            } else {
                let anchor_range: ITfRange =
                    unsafe { insert_sel.InsertTextAtSelection(ec, TF_IAS_QUERYONLY, &[])? };
                let started = unsafe { ctx_comp.StartComposition(ec, &anchor_range, &self.sink)? };
                *self.composition.borrow_mut() = Some(started.clone());
                started
            };

            if let Ok(range) = unsafe { comp.GetRange() } {
                unsafe {
                    let _ = range.SetText(ec, 0, &utf16);
                    if let Ok(view) = self.context.GetActiveView() {
                        let mut rc = RECT::default();
                        let mut clipped = BOOL::default();
                        if view.GetTextExt(ec, &range, &mut rc, &mut clipped).is_ok() {
                            *self.caret_rect.borrow_mut() = Some(CaretRect {
                                left: rc.left,
                                top: rc.top,
                                right: rc.right,
                                bottom: rc.bottom,
                            });
                        }
                    }
                    let caret_range = range.Clone()?;
                    let _ = caret_range.Collapse(ec, windows::Win32::UI::TextServices::TF_ANCHOR_END);
                    let mut sel = [TF_SELECTION {
                        range: std::mem::ManuallyDrop::new(Some(caret_range)),
                        style: TF_SELECTIONSTYLE {
                            ase: TF_AE_NONE,
                            fInterimChar: BOOL::from(false),
                        },
                    }];
                    let _ = self.context.SetSelection(ec, &sel);
                    std::mem::ManuallyDrop::drop(&mut sel[0].range);
                }
            }
        } else if let Some(comp) = self.composition.borrow_mut().take() {
            if let Ok(range) = unsafe { comp.GetRange() } {
                unsafe {
                    let _ = range.SetText(ec, 0, &[]);
                }
            }
            unsafe {
                let _ = comp.EndComposition(ec);
            }
        }

        Ok(())
    }
}
