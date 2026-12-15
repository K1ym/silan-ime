# Silan 输入法词库与拼音引擎说明

本文档记录 `silan_pinyin` 方案使用的上游词库、许可证与署名文本、裁剪与转换规则、体积变化，以及 Colab 真实 `librime` 实测结果与真机验收测试清单。

> 词库构建脚本见 [`scripts/build-lexicon.py`](../scripts/build-lexicon.py)，上游版本锁定与拉取见 [`scripts/fetch-deps.sh`](../scripts/fetch-deps.sh)。运行期绝不等待网络，也不在运行时下载词库。

---

## 一、词库清单与锁定版本

| 产物文件（`assets/rime/`） | 用途 | 上游项目与锁定 Commit | 许可证 | 使用范围 |
|---|---|---|---|---|
| `silan_pinyin.zi.dict.yaml` | 单字表 | [amzxyz/rime-wanxiang-data](https://github.com/amzxyz/rime-wanxiang-data) `@f9aca0d3e2c578fc1d471454d6ff06832f124e55` | **CC-BY-4.0** | 仅取 `dicts/zi.dict.yaml` 纯词库数据（不含脚本/Lua） |
| `silan_pinyin.base.dict.yaml` | 核心中文词库 | 同上 `@f9aca0d3e2c578fc1d471454d6ff06832f124e55` | **CC-BY-4.0** | 仅取 `dicts/jichu.dict.yaml` 按词频裁剪前 40 万条 |
| `silan_pinyin.ext.dict.yaml` | 多音/错音/地名/名人/艺人 | 同上 `@f9aca0d3e2c578fc1d471454d6ff06832f124e55` | **CC-BY-4.0** | 仅取 `dicts/{duoyin,cuoyin,diming,mingren,yiren}.dict.yaml` |
| `silan_pinyin.thuocl.dict.yaml` | 领域补充词表 | [thunlp/THUOCL](https://github.com/thunlp/THUOCL) `@a30ce79d895d01ab5132a5c74c29703ff7efb4cc` | **MIT** | `IT`、`chengyu`、`caijing`、`law`、`medical`、`food` 六类 |
| `silan_en.aosp.dict.yaml` | 中英混输英文词表 | [AOSP platform/packages/inputmethods/LatinIME](https://android.googlesource.com/platform/packages/inputmethods/LatinIME) `@127336e9f29d69607eab55982324b210279ae8c5` | **Apache-2.0** | `dictionaries/en_US_wordlist.combined.gz` 前 4 万高频词 |
| `silan_en_ext.dict.yaml` | 现代科技/常用品牌英文补充 | Silan 自维护（`app/src/main/rime/silan_en_ext.dict.yaml`） | **MIT** | 63 条现代开发与产品词（如 `GitHub`、`Docker`、`Silan`、`iPhone`） |
| `default.yaml` / `key_bindings.yaml` / `punctuation.yaml` / `symbols.yaml` | Rime 基础标点与符号预设 | [rime/rime-prelude](https://github.com/rime/rime-prelude) `@cdda3e9a58eb8e980004c69daecd7692df48c02b` | **LGPL-3.0** | 暂留过渡，作为独立可替换资产打包 |
| `essay.txt` | Rime 八股文词表（当前方案 `use_preset_vocabulary: false` 未启用） | [rime/rime-essay](https://github.com/rime/rime-essay) `@aacf6d4b09294574231b56630584b62707c5aa27` | **LGPL-3.0** | 暂留过渡，后续统一移除 |

**说明**：
- 已移除旧版 `rime-pinyin-simp`（6.5 万旧词表）和 `rime-stroke`（3.4 MB 五笔画 LGPL 词表）。
- 严格遵循 `amzxyz/rime-wanxiang-data` 的 `LICENSE-SCOPE.md`：**只消费 `dicts/*.dict.yaml` 纯词库数据**，未引入任何上游脚本或 Lua 代码；英文词表未采用来源不明的 `en.dict.yaml`，改用版权链条清晰的 AOSP LatinIME。
- 本阶段未引入 `librime-octagram` 及 366 MB 的 `.gram` 语法模型（当前预编译 `librime.a` 不含 octagram 插件）。

---

## 二、转换与截取规则

全部转换由 `scripts/build-lexicon.py` 在 `scripts/fetch-deps.sh` 中自动执行，产物输出到 `app/src/main/assets/rime/`（gitignored）：

1. **去声调与规范化（万象全表通用）**：
   - 剥离可能存在的 `;辅助码` 后缀；将 Unicode 声调字母映射为无调全拼（`ü/ǖ/ǘ/ǚ/ǜ` → `v`，其余保留 `a-z`）；丢弃 `cuoyin.dict.yaml` 的第 4 列注释。
   - 去调后若同一 `(词条, 拼音)` 出现多条（如不同声调的单字），**累加权重**并去重。
   - 方案 `speller/algebra` 中先将 `^n$` 派生为 `en`（使输入 `en` 首选「嗯」），再擦除单字母 `n/m/ng/hm`，避免干扰简拼。
2. **核心词表 `jichu.dict.yaml` 裁剪**：
   - 原始 `jichu.dict.yaml` 含 **1,555,344 条**（51.2 MB），全量打包会显著增大 APK 且拖慢平板首次部署。
   - 规则：**按词频降序保留前 400,000 条**（最低保留权重 `509`），覆盖日常高频词、常用三四字词及主流现代词（如「大模型」「周四下午」「鼠标键盘」「通讯协议」等），同时将原始 YAML 从 51.2 MB 降至 **10.46 MB**（APK 内 deflate 压缩后 **4.98 MB**）。
3. **万象扩展表 `silan_pinyin.ext.dict.yaml`**：
   - `duoyin.dict.yaml`（4,428 条）与 `cuoyin.dict.yaml`（197 条）全量保留；
   - `mingren.dict.yaml`（22,267 条）与 `yiren.dict.yaml`（14,390 条）与 `base` 去重后全量保留；
   - `diming.dict.yaml`（原始 89,475 条）按 **`weight >= 15`** 裁剪保留 **17,666 条**（去除 7.18 万条默认权重 10 的偏僻村屯尾词，保留省市区县及主要城镇，减少二字词干扰并节省 ~2.2 MB）。
4. **THUOCL 领域补充 `silan_pinyin.thuocl.dict.yaml`**：
   - 从 `IT`、`chengyu`、`caijing`、`law`、`medical`、`food` 六个词表中筛选 2–8 字纯汉字词，且**未出现在 `base`/`ext` 中**。
   - 注音策略保证零多音字误注：
     - 若词条存在于万象未裁剪全量 `jichu` 中，直接取其准确词级拼音，权重限制在 `[100, 400]`（共 **26,356 条**）；
     - 否则仅在 `DF >= 50` 且每个字在 `zi.dict.yaml` 中主读音占比 `>= 85%` 时按单字主读音注音，权重保守限制在 `[50, 250]`（共 **8,493 条**），去重后合计 **34,701 条**。
5. **AOSP LatinIME 英文词表 `silan_en.aosp.dict.yaml`**：
   - 解析 `en_US_wordlist.combined.gz`，过滤纯 ASCII 字母、长度 `>= 2`、排除 `possibly_offensive` 与 `not_a_word` 标记。
   - 按 AOSP 词频 `f` 降序保留**前 40,000 条**（最低频率 `f = 72`），编码列转小写、词条列保留原始大小写（如 `iPhone`、`WiFi`、`OK`、`Python`）。
   - 作为独立 `table_translator@english` 挂载（`initial_quality: 1.0`，主中文 `script_translator` `initial_quality: 1.2`，`enable_completion: false`）：纯英文词如 `hello`/`shopping`/`github` 排首选，而与有效拼音冲突的词（如 `name`→那么、`like`→立刻、`can`→参、`long`→龙）仍保证中文首选。

---

## 三、词条数与体积统计

### 3.1 各词典 YAML 体积与词条数

| 文件 | 词条数 | 原始 YAML 体积 | APK 内压缩体积（Deflate） |
|---|---:|---:|---:|
| `silan_pinyin.zi.dict.yaml` | 49,357 | 535 KB（547,352 B） | 233 KB（238,876 B） |
| `silan_pinyin.base.dict.yaml` | 400,000 | 10.46 MB（10,972,932 B） | 4.98 MB（5,219,840 B） |
| `silan_pinyin.ext.dict.yaml` | 58,844 | 1.52 MB（1,596,417 B） | 762 KB（780,054 B） |
| `silan_pinyin.thuocl.dict.yaml` | 34,701 | 1.11 MB（1,158,808 B） | 514 KB（526,319 B） |
| `silan_en.aosp.dict.yaml` | 40,000 | 803 KB（822,382 B） | 319 KB（326,301 B） |
| `silan_en_ext.dict.yaml` | 63 | 1.2 KB（1,211 B） | 0.7 KB（704 B） |
| **合计（新增词库）** | **582,965**（中文 542,902 + 英文 40,063） | **14.40 MB** | **6.76 MB** |

### 3.2 首次部署产物与 APK 体积前后对比

| 指标 | 变更前（v0，`pinyin_simp` + `stroke`） | 变更后（`silan_pinyin` + `silan_en`） | 变化 |
|---|---:|---:|---:|
| `app-debug.apk` 总体积 | **17,287,162 B**（16.49 MiB / `du -h` 17M） | **22,493,970 B**（21.45 MiB / `du -h` 22M） | **+5,206,808 B（+4.97 MiB）** |
| 有效中文词条量 | ~65,140 | **542,902**（单字 49,357 + 词组 493,545） | **8.3×** |
| 中英混输英文词量 | 0 | **40,063** | 新增 |
| Rime 编译产物总计（`user/build/`，Colab x86 实测） | — | **18 MB**（`silan_pinyin.table.bin` 15 MB、`silan_pinyin.prism.bin` 24 KB、`silan_pinyin_fuzzy.prism.bin` 32 KB、`silan_en.table.bin` 1.1 MB、`silan_en.prism.bin` 543 KB） | — |
| 首次冷部署耗时（Colab x86 实测） | — | **~4.8 – 5.9 s**（仅首次安装/升级触发一次） | — |
| 模糊音方案切换耗时（`select_schema`） | — | **~32 – 39 ms**（共享 `table.bin` 和 `userdb`，无需重部署） | — |
| `sync_user_data()` 耗时（Colab x86 实测） | — | **~59 – 93 ms**（后台线程执行，不阻塞 UI） | — |

---

## 四、引擎特性与开关说明

- **默认方案**：`silan_pinyin`（`menu/page_size: 9`），`default.custom.yaml` 同时注册 `silan_pinyin` 与 `silan_pinyin_fuzzy`。
- **简拼**：默认开启（`abbrev/^([a-z]).+$/$1/`、`abbrev/^([zcs]h).+$/$1/`），如 `zsxw` → 周四下午、`rgzn` → 人工智能。
- **模糊音**：支持 `z/zh`、`c/ch`、`s/sh`、`n/l`、`an/ang`、`en/eng`、`in/ing` 共 7 组双向模糊音，**默认关闭**。由于 Rime `speller/algebra` 在部署阶段编译进 `.prism.bin`，运行时开关通过 `RimeEngine.setFuzzyPinyin(enabled: Boolean)` 在 `silan_pinyin` 与 `silan_pinyin_fuzzy` 之间即时切换，两套方案共享 `silan_pinyin.table.bin` 与 `silan_pinyin.userdb`，切换结果由 Rime 自动持久化至 `user/user.yaml`。
- **用户词典**：默认开启（`enable_user_dict: true`、`enable_encoder: true`、`encode_commit_history: true`），写入 Android 应用内部用户目录 `context.filesDir/rime/user/silan_pinyin.userdb/`。调用 `RimeEngine.syncUserData()` 时在后台线程执行 `RimeSyncUserData()`（导出至 `files/rime/user/sync/<uuid>/silan_pinyin.userdb.txt`），并在维护线程结束后自动恢复 Rime session 与当前方案。
- **移动端标点**：`key_binder/bindings: []` 关闭了桌面端 `,`/`.` 翻页快捷键，防止在手机端输入中按逗号/句号误触发翻页。

---

## 五、开源许可证与署名文本

以下署名与修改说明用于 App「开源许可与词库致谢」及仓库文档：

### 万象拼音词库（Wanxiang Dictionary）
- **作者**：amzxyz 及上游贡献者
- **项目地址**：<https://github.com/amzxyz/rime-wanxiang-data>（Commit `f9aca0d3e2c578fc1d471454d6ff06832f124e55`）
- **许可协议**：[Creative Commons Attribution 4.0 International (CC BY 4.0)](https://creativecommons.org/licenses/by/4.0/)
- **修改说明**：仅取用了上游 `dicts/` 目录下的纯中文词库数据（`zi`、`jichu`、`duoyin`、`cuoyin`、`diming`、`mingren`、`yiren`），未包含上游工具脚本或 Lua 代码；针对移动端输入场景进行了去声调化、去重合并权重、`jichu` 按词频保留前 40 万条以及 `diming` 保留权重 `>= 15` 的裁剪处理。本应用不对上述词库数据附加超出 CC-BY-4.0 允许范围的技术限制或专有声明。

### THUOCL（清华大学开放中文词库）
- **项目地址**：<https://github.com/thunlp/THUOCL>（Commit `a30ce79d895d01ab5132a5c74c29703ff7efb4cc`）
- **许可协议**：MIT License（Copyright (c) 2018 THUNLP）
- **修改说明**：选取 IT、成语、财经、法律、医学、饮食 6 类词表作为领域补充词条，结合全拼注音转换为 Rime 词典格式。

### AOSP LatinIME English Wordlist
- **项目地址**：<https://android.googlesource.com/platform/packages/inputmethods/LatinIME>（Commit `127336e9f29d69607eab55982324b210279ae8c5`）
- **许可协议**：[Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)（Copyright (c) 2008, The Android Open Source Project）
- **修改说明**：从 `dictionaries/en_US_wordlist.combined.gz` 提取前 40,000 条非敏感纯字母高频英文词及其词频，转换为 Rime 词典用于中英混输。

### Rime Prelude & Essay（过渡保留）
- **项目地址**：<https://github.com/rime/rime-prelude>、<https://github.com/rime/rime-essay>
- **许可协议**：GNU Lesser General Public License v3.0 (LGPL-3.0)
- **说明**：以独立未修改原始数据文件形式打包至 `assets/rime/`，运行时支持用户目录覆盖替换，后续版本计划以自建精简配置彻底替代。

---

## 六、Colab 真实 `librime` 实测结果与真机测试清单

以下 **28 条测试串**覆盖常用词、长句、简拼、模糊音（关/开对比）、中英混输、中英碰撞保护、标点与用户词典学习，其中「Colab `librime` 实测」列为真实运行 `librime`（`silan_pinyin` / `silan_pinyin_fuzzy`）得到的实际输出；真机验收时逐条核对即可。

| # | 类别 | 输入按键序列 | 预期结果 / 首选 | Colab `librime` 实测结果 | 状态 |
|---:|---|---|---|---|---|
| 1 | 常用词 | `nihao` | 首选 `你好` | `你好`（候选共 9 个） | ✅ |
| 2 | 常用词 | `jintian` | 首选 `今天` | `今天` | ✅ |
| 3 | 常用词（`en`→嗯） | `en` | 首选 `嗯` | `嗯`（次选 `恩`、`摁`） | ✅ |
| 4 | 常用词（现代词） | `shurufa` | 首选 `输入法` | `输入法` | ✅ |
| 5 | 常用词（现代词） | `damoxing` | 首选 `大模型` | `大模型` | ✅ |
| 6 | 常用词（现代词） | `xiaohongshu` | 首选 `小红书` | `小红书` | ✅ |
| 7 | 领域补充（THUOCL IT） | `gouzaohanshu` | 首选 `构造函数` | `构造函数` | ✅ |
| 8 | 领域补充（THUOCL 成语） | `yibigouxiao` | 首选 `一笔勾销` | `一笔勾销` | ✅ |
| 9 | 多音/错音容错 | `zijidade` / `maopeifang` | 首选 `自己打的` / `毛坯房` | `自己打的` / `毛坯房` | ✅ |
| 10 | 长句整句 | `jintiantianqizhenhao` | 首选 `今天天气真好` | `今天天气真好` | ✅ |
| 11 | 长句整句 | `womenmingtianqubeijing` | 首选 `我们明天去北京` | `我们明天去北京` | ✅ |
| 12 | 长句整句 | `zhegeshurufazhenhaoyong` | 首选 `这个输入法真好用` | `这个输入法真好用` | ✅ |
| 13 | 长句整句 | `xiawusandiankaihui` | 首选 `下午三点开会` | `下午三点开会` | ✅ |
| 14 | 长句整句 | `woxianghebeikafei` | 首选 `我想喝杯咖啡` | `我想喝杯咖啡` | ✅ |
| 15 | 简拼（默认开） | `rgzn` | 首选 `人工智能` | `人工智能` | ✅ |
| 16 | 简拼（默认开） | `nh` | 首选 `你好` | `你好` | ✅ |
| 17 | 简拼（默认开） | `zsxw` | 前 3 内含 `周四下午`；选 1 次后升至首选 | 首次 `[只是希望, 周三下午, 周四下午]`；点选 1 次后首选 `周四下午` | ✅ |
| 18 | 模糊音关闭（默认） | `zidao` / `lengli` / `fanjian` | **不出** `知道`/`能力`/`房间` | `字到` / `冷里` / `犯贱` | ✅ |
| 19 | 模糊音开启（平翘舌） | `zidao` / `caoshi` / `sizai` | 首选 `知道` / `超市` / `是在`（次选 `实在`） | `知道` / `超市` / `[是在, 实在]` | ✅ |
| 20 | 模糊音开启（鼻边音） | `lengli` / `nimian` | 首选 `能力` / `里面` | `能力` / `里面` | ✅ |
| 21 | 模糊音开启（前后鼻音） | `fanjian` / `renming` / `yingai` / `anjin` | 首选 `房间` / `人民` / `应该` / `安静` | `房间` / `人民` / `应该` / `安静` | ✅ |
| 22 | 中英混输（纯英文） | `hello` | 首选 `hello` | `hello` | ✅ |
| 23 | 中英混输（纯英文） | `shopping` / `coffee` / `meeting` | 首选 `shopping` / `coffee` / `meeting` | `shopping` / `coffee` / `meeting` | ✅ |
| 24 | 中英混输（科技词） | `github` / `docker` / `iphone` / `wifi` | 首选 `GitHub` / `Docker` / `iPhone` / `WiFi` | `GitHub` / `Docker` / `iPhone` / `WiFi` | ✅ |
| 25 | 中英混输（中英句） | `wo`空格`xiang`空格`qu`空格`shopping`空格（或 `woxiangqu`空格`shopping`空格） | 输出 `我想去shopping` | `我想去shopping`（另测 `wo yong github ` → `我用GitHub`） | ✅ |
| 26 | 中英碰撞保护 | `name` / `like` / `can` / `long` / `he` | 首选仍为中文 `那么` / `立刻` / `参` / `龙` / `和`（英文在后） | `[那么, name]` / `[立刻, 理科, 力克, like]` / `参` / `龙` / `和` | ✅ |
| 27 | 标点连打 | `nihao,shijie.` / `zenmele?` | 输出 `你好，世界。` / `怎么了？` | `你好，世界。` / `怎么了？` | ✅ |
| 28 | 用户词典（调频+造词+同步） | ① `silan` 选第 2 项 `斯兰` 再打 `silan`；② `silanceshi` 逐选 `丝`+`兰`+`测试` 后再打 `silanceshi`；③ 收起键盘再打开复查 | ① `斯兰` 跃升首选；② 记住新词 `丝兰测试` 为首选；③ 切模糊音及同步后仍保持首选 | ① 1 次即升首选 `斯兰`；② 记住 `丝兰测试` 首选；③ 模糊音变体与 `sync_user_data` 后均保持首选，生成 `user/sync/*/silan_pinyin.userdb.txt` | ✅ |

> **注（中英不加空格连续输入限制）**：在 Rime `abc_segmentor` 下，若中文拼音与英文词之间不加空格直接连打（如 `woxiangqushopping`），由于开启了简拼，后半段 `sh-o-p-ping` 恰好可被拆解为有效简拼组合，导致主拼音翻译器覆盖全段。手机端打字时在中文词组后点选或按空格确认再接着打英文（`woxiangqu` 空格 `shopping` 空格）即可稳定输出 `我想去shopping`。
