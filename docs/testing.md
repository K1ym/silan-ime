# 测试工具使用说明

本机（aarch64）不直接执行 Android 构建；所有 Gradle 编译、单测与截图测试均通过 `scripts/colab-build.sh` 发送到 Colab x86 机器运行，不依赖 Android 模拟器。

## 1. JVM 单元测试

覆盖 `KeyHitTest`（键中心、键缝就近、顶/底/左右容差、底行防误触、宽键边缘、滑动迟滞）、`LongPressMap`（中/英映射与左右边缘展开方向）与 `KeyboardMetrics`（手机/平板 × 竖/横及 599/600dp 边界）：

```sh
bash scripts/colab-build.sh testDebugUnitTest
```

当 Gradle 任务失败时，`scripts/colab-build.sh` 会自动把 `app/build/reports/tests` 拉回本地 `build/colab/fetch/app/build/reports/tests/`。

> 注：两指滚动连打的提交顺序逻辑目前直接位于 `KeyboardView.onTouchEvent(MotionEvent)` 内，暂未拆成纯 JVM 单测。

## 2. 截图测试（Paparazzi 1.3.5）

在 JVM layoutlib 中渲染 26 张键盘快照（无须 Rime / 模拟器）：
- 手机竖屏（412×915dp）、手机横屏（915×412dp）、平板竖屏（800×1280dp）、平板横屏（1280×800dp）
- × 浅色 / 深色 × 字母页 / 符号页 / 中文输入中（CandidateBar 注入模拟候选）
- 外加按键气泡（`E`）与长按候选条（`K`）各 1 张

### 校验现有基准（CI / 日常回归）

```sh
bash scripts/colab-build.sh verifyPaparazziDebug
```

若校验失败，可把 Paparazzi 差异报告拉回本地查看：

```sh
IME_FETCH=app/build/reports/paparazzi bash scripts/colab-build.sh verifyPaparazziDebug
```

### 更新截图基准并生成总览图

UI 有意改动后，重新录制并拉回新快照：

```sh
IME_FETCH=app/src/test/snapshots/images bash scripts/colab-build.sh recordPaparazziDebug
```

确认视觉效果无误后，覆盖入库基准（`app/src/test/snapshots/images/`，总大小约 780 KB）：

```sh
cp build/colab/fetch/app/src/test/snapshots/images/*.png app/src/test/snapshots/images/
```

使用 ImageMagick 将 26 张快照拼成总览图 `build/colab/overview.png`：

```sh
bash -euo pipefail -c '
SRC=app/src/test/snapshots/images
TMP=$(mktemp -d); trap "rm -rf $TMP" EXIT
tile() { convert "$1" -resize 520x -bordercolor "#D1D5DB" -border 1 -background "#FFFFFF" -gravity North -splice 0x30 -fill "#111827" -pointsize 16 -annotate +0+7 "$2" -bordercolor "#E5E7EB" -border 1 -bordercolor "#F3F4F6" -border 6 "$3"; }
rows=(); i=0
for ff in phone_portrait phone_landscape tablet_portrait tablet_landscape; do
  for th in light dark; do
    ts=()
    for st in letters symbols zh_composing; do
      tile "$SRC/io.silan.ime_KeyboardScreenshotTest_render[${ff}_${th}_${st}].png" "$ff / $th / $st" "$TMP/t$i.png"
      ts+=("$TMP/t$i.png"); i=$((i+1))
    done
    convert "${ts[@]}" -background "#F3F4F6" +append "$TMP/r_${ff}_${th}.png"
    rows+=("$TMP/r_${ff}_${th}.png")
  done
done
tile "$SRC/io.silan.ime_KeyboardOverlayScreenshotTest_keyPreviewBubble.png" "overlay / key_preview_bubble (E)" "$TMP/o1.png"
tile "$SRC/io.silan.ime_KeyboardOverlayScreenshotTest_longPressStrip.png" "overlay / long_press_strip (K)" "$TMP/o2.png"
convert "$TMP/o1.png" "$TMP/o2.png" -background "#F3F4F6" +append "$TMP/r_ov.png"
rows+=("$TMP/r_ov.png")
mkdir -p build/colab
convert "${rows[@]}" -background "#F3F4F6" -gravity West -append -bordercolor "#F3F4F6" -border 8 build/colab/overview.png
'
```

## 3. `colab-build.sh` 拉取任意产物目录

通过环境变量 `IME_FETCH` 指定仓库内相对路径，构建结束后（无论成败）会打包下载并解压到 `build/colab/fetch/<路径>/`：

```sh
IME_FETCH=app/build/test-results/testDebugUnitTest bash scripts/colab-build.sh testDebugUnitTest
```

常规构建 debug APK 用法保持不变：

```sh
bash scripts/colab-build.sh assembleDebug   # 下载到 build/colab/app-debug.apk
```

## 4. 真机冒烟检查（`scripts/device-check.sh`）

先编出 debug APK，再通过 adb 对真机（如经 VPN 连接的平板）跑安装、切输入法、打开 debug 专用 `TestInputActivity`、输入拼音并截图与抓取 `SilanPerf` 日志：

```sh
bash scripts/colab-build.sh assembleDebug
bash scripts/device-check.sh 10.144.144.10:5555
```

- 输出目录：`build/device/`（含 `*-01-idle.png`、`*-02-typed.png`、`*-silan-perf.log`）。
- VPN 较慢时可通过环境变量调整超时：
  - `INSTALL_TIMEOUT=600`（默认 600 秒，平板经 VPN 安装约 5 分钟）
  - `ADB_TIMEOUT=120`（常规 shell / pull 命令超时）
  - `IME_WARMUP_SEC=6`（打开输入框后等待键盘与 Rime 初始化的秒数）
- `TestInputActivity` 仅位于 `app/src/debug/`，不会打进 release 包。
- 注：`PerfTracker`（tag `SilanPerf`）按每 50 次 `KeyboardView` 触控按键输出一次 p50/p95/max，若未触发满窗，日志可能为空。
