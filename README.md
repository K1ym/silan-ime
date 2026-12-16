# Silan 输入法

一个全平台的 AI 输入法：打半句就懂你，说话就能出成文，越用越像你。

它可以单独使用。连上你自己的 [Silan](https://github.com/K1ym/Silan) 后会更强：补全和改写用你自己的模型，打字习惯进入 Silan 的记忆，在任何输入框里都能直接叫 Silan。

## 现状

- `prototype/web/`：可交互的网页原型（说话就成文、在输入框里叫 Silan）。
- `app/`：Android 输入法 v0，只有打字：librime 拼音（袖珍简化字词库）+ 自绘键盘。

## 构建 Android

```sh
scripts/fetch-deps.sh      # 拉取 librime 预编译静态库和 Rime 词库（都已锁定版本）
./gradlew assembleDebug    # 需要 JDK 17、Android SDK、NDK 28.0.13004108、CMake 3.31.6
```

每次推送到 main，GitHub Actions 都会编译一个 debug APK，可在 Actions 页面下载。

## 已定

| 项 | 内容 |
|---|---|
| 定位 | Silan 的衍生软件，作为独立的「Silan 输入法」上架，不装 Silan 也能用 |
| 先做什么 | 打字先行，语音第二步 |
| 语言 | 先做中文 + 英文（含中英混输） |
| 拼音引擎 | 基于 [librime](https://github.com/rime/librime)，不自己造传统输入 |
| 数据 | 打字数据只存在用户自己的设备或 Silan 上，密码框不记录 |

## 平台

Android → iOS → macOS / Windows → Linux → 鸿蒙（顺序待定）。

## 致谢与许可证

本仓库代码采用 [MIT](LICENSE) 许可证。

内置词库与引擎数据受各自上游协议约束（详见 [docs/lexicon.md](docs/lexicon.md)）：

- **引擎**：[librime](https://github.com/rime/librime)（BSD-3-Clause，含 [librime-lua](https://github.com/hchunyan/librime-lua) BSD-3-Clause 及 Lua MIT）
- **中文主词库**：[万象拼音词库（amzxyz/rime-wanxiang-data）](https://github.com/amzxyz/rime-wanxiang-data) `dicts/` 纯词库数据（[CC-BY-4.0](https://creativecommons.org/licenses/by/4.0/)），已做去声调化与移动端词频裁剪，未包含上游脚本或 Lua 代码
- **中文领域补充词表**：[THUOCL（清华大学开放中文词库）](https://github.com/thunlp/THUOCL)（MIT，Copyright (c) 2018 THUNLP）
- **中英混输英文词表**：[AOSP LatinIME `en_US_wordlist`](https://android.googlesource.com/platform/packages/inputmethods/LatinIME)（Apache-2.0，Copyright (c) 2008, The Android Open Source Project）
- **基础配置、标点预设与连打脚本**：Silan 自维护（MIT，`default.yaml`、`rime.lua`），已彻底移除 `rime-prelude` 与 `rime-essay`，全包**零 GPL / 零 LGPL**
