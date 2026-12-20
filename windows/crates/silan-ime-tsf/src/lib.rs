//! Silan IME Windows Text Services Framework (TSF) in-process COM DLL (`silan_tsf.dll`).

#[cfg(windows)]
mod guids;
#[cfg(windows)]
mod pipe;
#[cfg(windows)]
mod register;
#[cfg(windows)]
mod tip;

#[cfg(windows)]
pub(crate) use win_entry::{dec_object_count, inc_object_count};

#[cfg(windows)]
mod win_entry {
    use crate::guids::CLSID_SILAN_IME;
    use crate::register::{register_server, unregister_server};
    use crate::tip::SilanTextService;
    use std::ffi::c_void;
    use std::sync::atomic::{AtomicIsize, AtomicUsize, Ordering};
    use windows::core::{implement, IUnknown, Interface, Result, GUID, HRESULT};
    use windows::Win32::Foundation::{
        BOOL, CLASS_E_CLASSNOTAVAILABLE, CLASS_E_NOAGGREGATION, E_INVALIDARG, HINSTANCE, HMODULE,
        S_FALSE, S_OK,
    };
    use windows::Win32::System::Com::{IClassFactory, IClassFactory_Impl};
    use windows::Win32::System::LibraryLoader::DisableThreadLibraryCalls;
    use windows::Win32::System::SystemServices::DLL_PROCESS_ATTACH;

    static MODULE_HANDLE: AtomicIsize = AtomicIsize::new(0);
    static LOCK_COUNT: AtomicUsize = AtomicUsize::new(0);
    static OBJECT_COUNT: AtomicUsize = AtomicUsize::new(0);

    pub fn inc_object_count() {
        OBJECT_COUNT.fetch_add(1, Ordering::AcqRel);
    }

    pub fn dec_object_count() {
        OBJECT_COUNT.fetch_sub(1, Ordering::AcqRel);
    }

    fn current_hmodule() -> HMODULE {
        HMODULE(MODULE_HANDLE.load(Ordering::Acquire) as *mut c_void)
    }

    #[implement(IClassFactory)]
    struct SilanClassFactory;

    impl IClassFactory_Impl for SilanClassFactory_Impl {
        fn CreateInstance(
            &self,
            punkouter: Option<&IUnknown>,
            riid: *const GUID,
            ppvobject: *mut *mut c_void,
        ) -> Result<()> {
            if ppvobject.is_null() || riid.is_null() {
                return Err(E_INVALIDARG.into());
            }
            unsafe {
                *ppvobject = std::ptr::null_mut();
            }
            if punkouter.is_some() {
                return Err(CLASS_E_NOAGGREGATION.into());
            }
            let tip: IUnknown = SilanTextService::new(current_hmodule()).into();
            unsafe { tip.query(riid, ppvobject).ok() }
        }

        fn LockServer(&self, flock: BOOL) -> Result<()> {
            if flock.as_bool() {
                LOCK_COUNT.fetch_add(1, Ordering::AcqRel);
            } else {
                LOCK_COUNT.fetch_sub(1, Ordering::AcqRel);
            }
            Ok(())
        }
    }

    #[no_mangle]
    pub extern "system" fn DllMain(
        hinst: HINSTANCE,
        reason: u32,
        _reserved: *mut c_void,
    ) -> BOOL {
        if reason == DLL_PROCESS_ATTACH {
            MODULE_HANDLE.store(hinst.0 as isize, Ordering::Release);
            unsafe {
                let _ = DisableThreadLibraryCalls(HMODULE(hinst.0));
            }
        }
        BOOL::from(true)
    }

    #[no_mangle]
    pub extern "system" fn DllGetClassObject(
        rclsid: *const GUID,
        riid: *const GUID,
        ppv: *mut *mut c_void,
    ) -> HRESULT {
        if rclsid.is_null() || riid.is_null() || ppv.is_null() {
            return E_INVALIDARG;
        }
        unsafe {
            *ppv = std::ptr::null_mut();
            if *rclsid != CLSID_SILAN_IME {
                return CLASS_E_CLASSNOTAVAILABLE;
            }
            let factory: IClassFactory = SilanClassFactory.into();
            factory.query(riid, ppv)
        }
    }

    #[no_mangle]
    pub extern "system" fn DllCanUnloadNow() -> HRESULT {
        if LOCK_COUNT.load(Ordering::Acquire) == 0 && OBJECT_COUNT.load(Ordering::Acquire) == 0 {
            S_OK
        } else {
            S_FALSE
        }
    }

    #[no_mangle]
    pub extern "system" fn DllRegisterServer() -> HRESULT {
        match register_server(current_hmodule()) {
            Ok(()) => S_OK,
            Err(e) => e.code(),
        }
    }

    #[no_mangle]
    pub extern "system" fn DllUnregisterServer() -> HRESULT {
        match unregister_server() {
            Ok(()) => S_OK,
            Err(e) => e.code(),
        }
    }
}
