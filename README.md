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

## 许可证

[MIT](LICENSE)
