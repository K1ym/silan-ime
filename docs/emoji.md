# Silan 输入法表情数据说明

本文档记录表情面板内置表情表 `app/src/main/assets/rime/silan_emoji.tsv` 的上游数据源、锁定版本与哈希、许可证以及裁剪和渲染策略。

> 拉取与哈希校验见 [`scripts/fetch-deps.sh`](../scripts/fetch-deps.sh)，确定性构建逻辑见 [`scripts/build-lexicon.py`](../scripts/build-lexicon.py)（`build_emoji_asset`）。运行期不联网，不下载表情包。

---

## 一、上游数据源与许可证

- **数据来源**：Unicode Consortium — Emoji Keyboard/Display Test Data (`UTS #51`)
- **锁定版本**：Unicode Emoji **16.0**
- **锁定地址**：`https://www.unicode.org/Public/emoji/16.0/emoji-test.txt`
- **SHA-256**：`24f0c534e86cf142e2496953e8f0e46a3e702392911eddcd29c6cced85139697`
- **许可证**：[Unicode License v3](https://www.unicode.org/license.txt)（SPDX: `Unicode-3.0`，宽松开源许可；详见 <https://www.unicode.org/terms_of_use.html>）

---

## 二、生成与裁剪规则

由 `scripts/build-lexicon.py` 从 `emoji-test.txt` 确定性生成 UTF-8 文本表 `assets/rime/silan_emoji.tsv`（每行一个分组：`分组名\t表情1 表情2 ...`），并由 `RimeEngine.prepare` 跳过 `.tsv` 复制，不进入 Rime 目录：

1. **仅保留 `fully-qualified` 条目**：丢弃 `minimally-qualified`、`unqualified` 与 `component`。
2. **保留 9 个标准 Unicode 分组**（按 CLDR 键盘顺序，跳过 `Component`）：
   - `Smileys & Emotion`（169）
   - `People & Body`（386）
   - `Animals & Nature`（159）
   - `Food & Drink`（131）
   - `Travel & Places`（218）
   - `Activities`（85）
   - `Objects`（264）
   - `Symbols`（224）
   - `Flags`（270）
   - **合计**：**1,906** 枚表情（原始 TSV 约 **14.0 KB** / `13,985 B`，Deflate 压缩约 **5.4 KB** / `5,409 B`）。
3. **跳过肤色修饰变体**：过滤包含 Fitzpatrick 肤色修饰符（`U+1F3FB`–`U+1F3FF`）的序列，避免「人物与身体」分组被 1,875 条肤色组合淹没。
4. **运行期字体可用性过滤**：渲染使用系统表情字体；加载目录时通过 `Paint.hasGlyph`（API 23+）过滤当前设备字体无法绘制的表情，避免出现豆腐块（`□`）。
5. **最近使用**：最近选中的表情保存至纯偏好（非敏感，`silan_ime_emoji_prefs`），上限 32 枚，按最近使用倒序排列，绝不打印日志。
