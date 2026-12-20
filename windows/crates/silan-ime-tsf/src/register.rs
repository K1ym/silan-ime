#![cfg(windows)]

use crate::guids::{
    CLSID_SILAN_IME, CLSID_SILAN_IME_STR, GUID_SILAN_PROFILE_ZH_CN,
    GUID_TFCAT_DISPLAYATTRIBUTEPROVIDER, GUID_TFCAT_TIPCAP_COMLESS,
    GUID_TFCAT_TIPCAP_IMMERSIVEMODE, GUID_TFCAT_TIPCAP_INPUTMODECOMPARTMENT,
    GUID_TFCAT_TIPCAP_SECUREMODE, LANGID_ZH_CN, SILAN_IME_DISPLAY_NAME, SILAN_TIP_PROFILE_ID,
};
use std::path::PathBuf;
use windows::core::{Result, PCSTR, PCWSTR};
use windows::Win32::Foundation::{FreeLibrary, BOOL, HMODULE};
use windows::Win32::System::Com::{
    CoCreateInstance, CoInitializeEx, CoUninitialize, CLSCTX_INPROC_SERVER,
    COINIT_APARTMENTTHREADED,
};
use windows::Win32::System::LibraryLoader::{
    GetModuleFileNameW, GetProcAddress, LoadLibraryW,
};
use windows::Win32::System::Registry::{
    RegCloseKey, RegCreateKeyExW, RegDeleteTreeW, RegSetValueExW, HKEY, HKEY_LOCAL_MACHINE,
    KEY_WRITE, REG_OPTION_NON_VOLATILE, REG_SZ,
};
use windows::Win32::UI::Input::KeyboardAndMouse::HKL;
use windows::Win32::UI::TextServices::{
    CLSID_TF_CategoryMgr, CLSID_TF_InputProcessorProfiles, GUID_TFCAT_TIPCAP_SYSTRAYSUPPORT,
    GUID_TFCAT_TIPCAP_UIELEMENTENABLED, GUID_TFCAT_TIP_KEYBOARD, ITfCategoryMgr,
    ITfInputProcessorProfileMgr,
};

const ILOT_UNINSTALL: u32 = 0x0000_0001;

type InstallLayoutOrTipFn = unsafe extern "system" fn(psz: *const u16, dw_flags: u32) -> BOOL;

fn to_wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

pub fn module_dll_path(hmodule: HMODULE) -> PathBuf {
    let mut buf = vec![0u16; 1024];
    let len = unsafe { GetModuleFileNameW(hmodule, &mut buf) } as usize;
    if len == 0 {
        return PathBuf::new();
    }
    PathBuf::from(String::from_utf16_lossy(&buf[..len]))
}

fn call_install_layout_or_tip(uninstall: bool) {
    let dll_name = to_wide("input.dll");
    let Ok(hmod) = (unsafe { LoadLibraryW(PCWSTR(dll_name.as_ptr())) }) else {
        return;
    };
    if let Some(proc) = unsafe { GetProcAddress(hmod, PCSTR(b"InstallLayoutOrTip\0".as_ptr())) } {
        let func: InstallLayoutOrTipFn = unsafe { std::mem::transmute(proc) };
        let tip = to_wide(SILAN_TIP_PROFILE_ID);
        let flags = if uninstall { ILOT_UNINSTALL } else { 0 };
        unsafe {
            let _ = func(tip.as_ptr(), flags);
        }
    }
    unsafe {
        let _ = FreeLibrary(hmod);
    }
}

fn reg_set_sz(hkey: HKEY, name: Option<&str>, value: &str) -> Result<()> {
    let wide_name = name.map(to_wide);
    let name_ptr = wide_name
        .as_ref()
        .map(|w| PCWSTR(w.as_ptr()))
        .unwrap_or(PCWSTR::null());
    let wide_val = to_wide(value);
    let byte_slice = unsafe {
        std::slice::from_raw_parts(wide_val.as_ptr() as *const u8, wide_val.len() * 2)
    };
    let status = unsafe { RegSetValueExW(hkey, name_ptr, 0, REG_SZ, Some(byte_slice)) };
    status.ok()
}

fn register_com_server(dll_path: &str) -> Result<()> {
    let clsid_subkey = to_wide(&format!(r"SOFTWARE\Classes\CLSID\{CLSID_SILAN_IME_STR}"));
    let mut hkey = HKEY::default();
    unsafe {
        RegCreateKeyExW(
            HKEY_LOCAL_MACHINE,
            PCWSTR(clsid_subkey.as_ptr()),
            0,
            PCWSTR::null(),
            REG_OPTION_NON_VOLATILE,
            KEY_WRITE,
            None,
            &mut hkey,
            None,
        )
        .ok()?;
    }
    let res = reg_set_sz(hkey, None, SILAN_IME_DISPLAY_NAME);
    unsafe {
        let _ = RegCloseKey(hkey);
    }
    res?;

    let inproc_subkey = to_wide(&format!(
        r"SOFTWARE\Classes\CLSID\{CLSID_SILAN_IME_STR}\InprocServer32"
    ));
    let mut inproc_key = HKEY::default();
    unsafe {
        RegCreateKeyExW(
            HKEY_LOCAL_MACHINE,
            PCWSTR(inproc_subkey.as_ptr()),
            0,
            PCWSTR::null(),
            REG_OPTION_NON_VOLATILE,
            KEY_WRITE,
            None,
            &mut inproc_key,
            None,
        )
        .ok()?;
    }
    let r1 = reg_set_sz(inproc_key, None, dll_path);
    let r2 = reg_set_sz(inproc_key, Some("ThreadingModel"), "Apartment");
    unsafe {
        let _ = RegCloseKey(inproc_key);
    }
    r1?;
    r2
}

fn unregister_com_server() {
    let subkey = to_wide(&format!(r"SOFTWARE\Classes\CLSID\{CLSID_SILAN_IME_STR}"));
    unsafe {
        let _ = RegDeleteTreeW(HKEY_LOCAL_MACHINE, PCWSTR(subkey.as_ptr()));
    }
}

fn all_tsf_categories() -> [windows_core::GUID; 8] {
    [
        GUID_TFCAT_TIP_KEYBOARD,
        GUID_TFCAT_TIPCAP_IMMERSIVEMODE,
        GUID_TFCAT_TIPCAP_SYSTRAYSUPPORT,
        GUID_TFCAT_TIPCAP_UIELEMENTENABLED,
        GUID_TFCAT_TIPCAP_INPUTMODECOMPARTMENT,
        GUID_TFCAT_TIPCAP_COMLESS,
        GUID_TFCAT_TIPCAP_SECUREMODE,
        GUID_TFCAT_DISPLAYATTRIBUTEPROVIDER,
    ]
}

pub fn register_server(hmodule: HMODULE) -> Result<()> {
    let dll_path = module_dll_path(hmodule);
    let dll_str = dll_path.to_string_lossy().to_string();
    register_com_server(&dll_str)?;

    let icon_path = dll_path
        .parent()
        .map(|d| d.join("silan.ico"))
        .filter(|p| p.exists())
        .unwrap_or_else(|| dll_path.clone());
    let icon_wide: Vec<u16> = icon_path.to_string_lossy().encode_utf16().collect();
    let desc_wide: Vec<u16> = SILAN_IME_DISPLAY_NAME.encode_utf16().collect();

    let com_inited = unsafe { CoInitializeEx(None, COINIT_APARTMENTTHREADED).is_ok() };
    let res = (|| -> Result<()> {
        let profile_mgr: ITfInputProcessorProfileMgr =
            unsafe { CoCreateInstance(&CLSID_TF_InputProcessorProfiles, None, CLSCTX_INPROC_SERVER)? };
        unsafe {
            profile_mgr.RegisterProfile(
                &CLSID_SILAN_IME,
                LANGID_ZH_CN,
                &GUID_SILAN_PROFILE_ZH_CN,
                &desc_wide,
                &icon_wide,
                0,
                HKL::default(),
                0,
                true,
                0,
            )?;
        }

        let cat_mgr: ITfCategoryMgr =
            unsafe { CoCreateInstance(&CLSID_TF_CategoryMgr, None, CLSCTX_INPROC_SERVER)? };
        for cat in &all_tsf_categories() {
            unsafe {
                cat_mgr.RegisterCategory(&CLSID_SILAN_IME, cat, &CLSID_SILAN_IME)?;
            }
        }
        Ok(())
    })();
    if com_inited {
        unsafe { CoUninitialize() };
    }
    res?;

    // Enable the TIP in the current user's Windows 10/11 Win+Space language switcher.
    call_install_layout_or_tip(false);
    Ok(())
}

pub fn unregister_server() -> Result<()> {
    call_install_layout_or_tip(true);

    let com_inited = unsafe { CoInitializeEx(None, COINIT_APARTMENTTHREADED).is_ok() };
    let _ = (|| -> Result<()> {
        let cat_mgr: ITfCategoryMgr =
            unsafe { CoCreateInstance(&CLSID_TF_CategoryMgr, None, CLSCTX_INPROC_SERVER)? };
        for cat in &all_tsf_categories() {
            unsafe {
                let _ = cat_mgr.UnregisterCategory(&CLSID_SILAN_IME, cat, &CLSID_SILAN_IME);
            }
        }
        let profile_mgr: ITfInputProcessorProfileMgr =
            unsafe { CoCreateInstance(&CLSID_TF_InputProcessorProfiles, None, CLSCTX_INPROC_SERVER)? };
        unsafe {
            let _ = profile_mgr.UnregisterProfile(
                &CLSID_SILAN_IME,
                LANGID_ZH_CN,
                &GUID_SILAN_PROFILE_ZH_CN,
                0,
            );
        }
        Ok(())
    })();
    if com_inited {
        unsafe { CoUninitialize() };
    }
    unregister_com_server();
    Ok(())
}
