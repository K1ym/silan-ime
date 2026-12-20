#![cfg(windows)]

//! Windows DPAPI (`CryptProtectData` / `CryptUnprotectData`) encrypted secret persistence.
//! Secrets are bound to the current Windows user account (`CRYPTPROTECT_UI_FORBIDDEN`)
//! and never stored in plaintext on disk.

use silan_ime_core::config::SecretBundle;
use std::fs;
use std::path::Path;
use windows::Win32::Foundation::{LocalFree, HLOCAL};
use windows::Win32::Security::Cryptography::{
    CryptProtectData, CryptUnprotectData, CRYPTPROTECT_UI_FORBIDDEN, CRYPT_INTEGER_BLOB,
};

fn dpapi_protect(plaintext: &[u8]) -> Result<Vec<u8>, String> {
    let mut input = CRYPT_INTEGER_BLOB {
        cbData: plaintext.len() as u32,
        pbData: plaintext.as_ptr() as *mut u8,
    };
    let mut output = CRYPT_INTEGER_BLOB::default();
    unsafe {
        CryptProtectData(
            &mut input,
            None,
            None,
            None,
            None,
            CRYPTPROTECT_UI_FORBIDDEN,
            &mut output,
        )
        .map_err(|e| format!("CryptProtectData failed: {e}"))?;
        let slice = std::slice::from_raw_parts(output.pbData, output.cbData as usize).to_vec();
        let _ = LocalFree(HLOCAL(output.pbData as _));
        Ok(slice)
    }
}

fn dpapi_unprotect(ciphertext: &[u8]) -> Result<Vec<u8>, String> {
    let mut input = CRYPT_INTEGER_BLOB {
        cbData: ciphertext.len() as u32,
        pbData: ciphertext.as_ptr() as *mut u8,
    };
    let mut output = CRYPT_INTEGER_BLOB::default();
    unsafe {
        CryptUnprotectData(
            &mut input,
            None,
            None,
            None,
            None,
            CRYPTPROTECT_UI_FORBIDDEN,
            &mut output,
        )
        .map_err(|e| format!("CryptUnprotectData failed: {e}"))?;
        let slice = std::slice::from_raw_parts(output.pbData, output.cbData as usize).to_vec();
        let _ = LocalFree(HLOCAL(output.pbData as _));
        Ok(slice)
    }
}

pub fn load_secrets(path: &Path) -> SecretBundle {
    let Ok(bytes) = fs::read(path) else {
        return SecretBundle::default();
    };
    let Ok(plain) = dpapi_unprotect(&bytes) else {
        return SecretBundle::default();
    };
    serde_json::from_slice(&plain).unwrap_or_default()
}

pub fn save_secrets(path: &Path, secrets: &SecretBundle) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("mkdir secrets dir: {e}"))?;
    }
    let plain = serde_json::to_vec(secrets).map_err(|e| format!("serialize secrets: {e}"))?;
    let cipher = dpapi_protect(&plain)?;
    let tmp = path.with_extension("bin.tmp");
    fs::write(&tmp, cipher).map_err(|e| format!("write secrets tmp: {e}"))?;
    fs::rename(&tmp, path).map_err(|e| format!("rename secrets: {e}"))?;
    Ok(())
}
