#[cfg(target_os = "windows")]
fn main() {
    println!("cargo:rerun-if-changed=../../assets/silan.ico");
    let mut res = winres::WindowsResource::new();
    res.set_icon("../../assets/silan.ico");
    res.set("ProductName", "Silan IME");
    res.set("FileDescription", "Silan IME Background Engine & Liquid Glass UI");
    res.set("CompanyName", "Silan");
    res.set_manifest(
        r#"
<assembly xmlns="urn:schemas-microsoft-com:asm.v1" manifestVersion="1.0" xmlns:asmv3="urn:schemas-microsoft-com:asm.v3">
  <assemblyIdentity version="0.2.0.0" processorArchitecture="*" name="Silan.Ime.Server" type="win32"/>
  <description>Silan Input Method Server</description>
  <dependency>
    <dependentAssembly>
      <assemblyIdentity type="win32" name="Microsoft.Windows.Common-Controls" version="6.0.0.0" processorArchitecture="*" publicKeyToken="6595b64144ccf1df" language="*"/>
    </dependentAssembly>
  </dependency>
  <asmv3:application>
    <asmv3:windowsSettings>
      <dpiAware xmlns="http://schemas.microsoft.com/SMI/2005/WindowsSettings">true/pm</dpiAware>
      <dpiAwareness xmlns="http://schemas.microsoft.com/SMI/2016/WindowsSettings">PerMonitorV2</dpiAwareness>
    </asmv3:windowsSettings>
  </asmv3:application>
</assembly>
"#,
    );
    let _ = res.compile();
}

#[cfg(not(target_os = "windows"))]
fn main() {
    println!("cargo:rerun-if-env-changed=SILAN_WIN_RES_FILE");
    let target_os = std::env::var("CARGO_CFG_TARGET_OS").unwrap_or_default();
    if target_os == "windows" {
        if let Ok(res_path) = std::env::var("SILAN_WIN_RES_FILE") {
            if !res_path.is_empty() && std::path::Path::new(&res_path).is_file() {
                println!("cargo:rerun-if-changed={res_path}");
                println!("cargo:rustc-link-arg-bins={res_path}");
            }
        }
    }
}
