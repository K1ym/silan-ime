param(
  [ValidateSet("enable", "disable")]
  [string]$Action = "enable"
)

$ErrorActionPreference = "SilentlyContinue"
$TipId = "0804:{7C4E91A2-8B3F-4D62-A91E-52F0C8D41E01}{7C4E91A2-8B3F-4D62-A91E-52F0C8D41E02}"

# 1. Invoke Windows input.dll InstallLayoutOrTip for immediate Win+Space registration.
Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
public static class SilanInputDll {
    [DllImport("input.dll", CharSet = CharSet.Unicode)]
    [return: MarshalAs(UnmanagedType.Bool)]
    public static extern bool InstallLayoutOrTip(string psz, uint dwFlags);
}
"@

if ($Action -eq "enable") {
  [void][SilanInputDll]::InstallLayoutOrTip($TipId, 0)
} else {
  [void][SilanInputDll]::InstallLayoutOrTip($TipId, 1)
}

# 2. Persist in the user's Windows 10/11 Language List (zh-Hans-CN InputMethodTips).
try {
  $list = Get-WinUserLanguageList
  if ($Action -eq "enable") {
    $zh = $list | Where-Object { $_.LanguageTag -ieq "zh-Hans-CN" -or $_.LanguageTag -ilike "zh-CN*" } | Select-Object -First 1
    if ($null -eq $zh) {
      $zh = New-WinUserLanguageList -Language "zh-Hans-CN" | Select-Object -First 1
      $list.Add($zh)
    }
    if (-not ($zh.InputMethodTips -contains $TipId)) {
      $zh.InputMethodTips.Add($TipId)
      Set-WinUserLanguageList -LanguageList $list -Force
    }
  } else {
    $changed = $false
    foreach ($lang in $list) {
      if ($lang.InputMethodTips -contains $TipId) {
        [void]$lang.InputMethodTips.Remove($TipId)
        $changed = $true
      }
    }
    if ($changed) {
      Set-WinUserLanguageList -LanguageList $list -Force
    }
  }
} catch {
  # Best-effort fallback; InstallLayoutOrTip already updated the active layout list.
}
