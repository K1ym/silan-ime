# Silan 输入法 Windows 版（TSF 系统级输入法）

Silan 输入法 Windows 版采用经典双进程 TSF 架构（类似小狼毫 Weasel），基于 Rust + 原生 Win32/Direct2D/DWM 液态玻璃 + `librime v1.19.0` 构建：

- **`silan_tsf.dll`**：64 位 TSF COM 文本输入处理器，注册在简体中文（`zh-CN / 0x0804`），支持桌面应用与 UWP / 现代应用，仅通过命名管道通信，不包含任何网络或加密依赖，服务未启动时自动静默放行按键（Fail-Open）。
- **`silan_ime_server.exe`**：独立后台引擎与 UI 进程，托管 `librime` 全拼 / 模糊音 / 小鹤双拼 / 中英混输词库，渲染 Windows 11 原生 Acrylic 液态玻璃悬浮候选窗、托盘菜单、多轮问思兰对话、AI 润色与全局语音听写。

## 安装方式

1. **推荐（安装程序）**：运行 `SilanIME-Setup-v*-win64.exe`（需要管理员权限以注册 TSF 组件）。安装完成后按 `Win + Space` 切换到 **Silan 输入法**。
2. **便携版（ZIP）**：解压到固定目录（不要放到临时目录），右键以管理员身份运行 `install-portable.bat`；卸载时运行 `uninstall-portable.bat`。

> 提示：当前测试版安装包尚未购买商业 EV 代码签名证书，首次运行可能出现 Windows SmartScreen 提示，点击「更多信息 → 仍要运行」即可。

## 常用快捷键

- `Shift`（单按松开）：中 / 英文快速切换
- `-` / `=` 或 `PageUp` / `PageDown`：候选词翻页
- `1`–`9` / `Space`：选词上屏；`Enter`：直接上屏原始拼音；`Esc`：清除编码
- `Ctrl + Shift + Space`：唤起 **问思兰** 多轮对话窗（支持 Silan v0.3 配对或自带 OpenAI 兼容模型）
- `Ctrl + Shift + R`：对当前选中文本执行 **AI 润色 / 改写**
- `Alt + V`：开始 / 结束 **语音听写**（自动润色并粘贴上屏）

## 托盘菜单与配置

右键任务栏 Silan 图标可切换：
- 输入方案：`Silan 拼音` / `Silan 拼音（模糊音）` / `Silan 小鹤双拼`
- 皮肤风格：`液态玻璃（Liquid Glass）` / `纸感极简（Paper）`
- 候选方向：横排 / 竖排
- 配置 Silan v0.3 后端配对（RFC 9449 DPoP ES256 + DPAPI 加密持久化）或独立 OpenAI 兼容 API（含轻任务快模型路由）

配置保存在 `%APPDATA%\SilanIME\config.json`，密钥经 Windows DPAPI 加密保存在 `%APPDATA%\SilanIME\secrets.bin`。
