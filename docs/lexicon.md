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
| `default.yaml` / `default.custom.yaml` | 方案注册、分页大小与中文标点预设 | Silan 自维护（`app/src/main/rime/default.yaml`） | **MIT** | 精简原创移动端配置，替代原 `rime-prelude` |
| `rime.lua` | 中英不加空格连打过滤器（`mixed_en_filter`） | Silan 自维护（`app/src/main/rime/rime.lua`） | **MIT** | 基于 `librime-lua` 在拼音后追加英文词组合候选，不抢中文首选 |
| `silan_predict_seed.tsv` | 上屏后联想词种子表 | [amzxyz/rime-wanxiang-data](https://github.com/amzxyz/rime-wanxiang-data) `@f9aca0d3e2c578fc1d471454d6ff06832f124e55` | **CC-BY-4.0** | 由 `dicts/{jichu,zi}.dict.yaml` 前 30 万词按最大联合词频切分生成的 12,000 前缀 × 最多 8 后续词（55,608 对，零手写） |

**说明**：
- 已彻底移除 `rime-essay`（5.6 MB，LGPL-3.0）、`rime-prelude`（LGPL-3.0）、旧版 `rime-pinyin-simp`（6.5 万旧词表）和 `rime-stroke`（3.4 MB 五笔画 LGPL 词表），当前 APK 资产做到 **零 GPL / 零 LGPL**。
- 严格遵循 `amzxyz/rime-wanxiang-data` 的 `LICENSE-SCOPE.md`：**只消费 `dicts/*.dict.yaml` 纯词库数据**，未引入任何上游脚本或 Lua 代码；英文词表未采用来源不明的 `en.dict.yaml`，改用版权链条清晰的 AOSP LatinIME。
- 本阶段未引入 366 MB 的 `.gram` 语法模型（预编译 `librime.a` 已内置 `lua` / `octagram` 插件，语法模型留待后续按需下载）。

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
| `silan_predict_seed.tsv` | 12,000 前缀 / 55,608 对 | 381 KB（389,901 B） | 204 KB（209,205 B） |
| **合计（新增词库）** | **582,965**（中文 542,902 + 英文 40,063） | **14.40 MB** | **6.76 MB** |

### 3.2 首次部署产物与 APK 体积前后对比

| 指标 | M1 基线（含 `essay.txt` + `rime-prelude`，`main@624a039`） | M2 变更后（零 LGPL + `rime.lua` 中英连打） | 变化 |
|---|---:|---:|---:|
| `app-debug.apk` 总体积 | **22,576,769 B**（21.53 MiB / `du -h` 22M） | **19,705,949 B**（18.79 MiB / `du -h` 19M） | **-2,870,820 B（-2.74 MiB / -12.7%）** |
| LGPL 资产体积（APK 内 Deflate） | **2,874,054 B**（`essay.txt` 2.72 MiB + `prelude` 4 文件 16.6 KB） | **0 B**（全部替换为自写 `default.yaml` 710 B + `rime.lua` 3,065 B） | **清零 LGPL** |
| 有效中文词条量 | **542,902**（单字 49,357 + 词组 493,545） | **542,902**（不变） | — |
| 中英混输英文词量 | **40,063** | **40,063**（新增不加空格连打） | 能力增强 |
| Rime 编译产物总计（`user/build/`，Colab x86 实测） | **18 MB** | **18 MB**（`silan_pinyin.table.bin` 15 MB、`silan_pinyin.prism.bin` 24 KB、`silan_pinyin_fuzzy.prism.bin` 32 KB、`silan_en.table.bin` 1.1 MB、`silan_en.prism.bin` 543 KB） | 不变 |
| 首次冷部署耗时（Colab x86 实测） | ~4.8 – 5.9 s | **~4.1 – 4.5 s**（仅首次安装/升级触发一次） | 略快 |
| 模糊音方案切换耗时（`select_schema`） | ~32 – 39 ms | ~32 – 39 ms（共享 `table.bin` 和 `userdb`，无需重部署） | 不变 |
| `sync_user_data()` 耗时（Colab x86 实测） | ~59 – 93 ms | 正常同步（`mixed_zh` 只读不占 `userdb` 锁） | 无回归 |

---

## 四、引擎特性与开关说明

- **默认方案与基础配置**：`silan_pinyin`（`menu/page_size: 9`），基础配置与标点映射全部定义在自写 `default.yaml` 中（`default.custom.yaml` 保持相同方案列表与分页大小），不依赖 `rime-prelude` 或 `symbols.yaml`。
- **简拼**：默认开启（`abbrev/^([a-z]).+$/$1/`、`abbrev/^([zcs]h).+$/$1/`），如 `zsxw` → 周四下午、`rgzn` → 人工智能。
- **模糊音**：支持 `z/zh`、`c/ch`、`s/sh`、`n/l`、`an/ang`、`en/eng`、`in/ing` 共 7 组双向模糊音，**默认关闭**。由于 Rime `speller/algebra` 在部署阶段编译进 `.prism.bin`，运行时开关通过 `RimeEngine.setFuzzyPinyin(enabled: Boolean)` 在 `silan_pinyin` 与 `silan_pinyin_fuzzy` 之间即时切换，两套方案共享 `silan_pinyin.table.bin` 与 `silan_pinyin.userdb`，切换结果由 Rime 自动持久化至 `user/user.yaml`。
- **中英不加空格连打**：由 `app/src/main/rime/rime.lua` 中的 `lua_filter@mixed_en_filter` 实现（预编译 Android `librime.a` 已内置 `librime-lua` 插件并由默认模块表自动加载）。策略如下：
  - 若上游拼音已用纯完整全拼音节覆盖整段（如 `nihao`、`dagong`、`zijidade`、`womenmingtianqubeijing`），直接零查找透传，绝不引入噪音或额外延迟；
  - 若上游未能覆盖整段（如 `wozaiyonggithub`、`woyongiphone`）或被迫动用简拼硬凑（如 `woxiangqushopping`、`woyongdocker`、`xiazaiapp`），从长到短枚举合法英文后缀（精确查 `silan_en` 词表并排除单音节拼音，3 字母词限定高频权重 `>= -13.9`），前半段通过只读 `mixed_zh`（`enable_user_dict: false`，不占用 `userdb` 锁）翻译为中文；
  - 排序保底：上游未覆盖整段时组合候选置顶（第 1 位）；上游已覆盖整段时**始终保留原第 1 位不动**，将组合候选置于第 2 位，从机制上保证普通中文首选绝不回归。
- **用户词典**：默认开启（`enable_user_dict: true`、`enable_encoder: true`、`encode_commit_history: true`），写入 Android 应用内部用户目录 `context.filesDir/rime/user/silan_pinyin.userdb/`。调用 `RimeEngine.syncUserData()` 时在后台线程执行 `RimeSyncUserData()`（导出至 `files/rime/user/sync/<uuid>/silan_pinyin.userdb.txt`），并在维护线程结束后自动恢复 Rime session 与当前方案。
- **移动端标点**：`default.yaml` 与方案内 `key_binder/bindings: []` 均禁用桌面端 `,`/`.` 翻页快捷键，避免输入中按逗号/句号误翻页，直接输出中文标点（`，`、`。`、`？`、`！`、`：`、`；` 等）。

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

### 基础配置与脚本（零 LGPL）
- `default.yaml`、`default.custom.yaml`、`silan_pinyin*.schema.yaml`、`silan_en.schema.yaml`、`silan_en_ext.dict.yaml`、`rime.lua` 均为 Silan 自维护（MIT），已彻底移除原 `rime-prelude` 与 `rime-essay`（LGPL-3.0）。

---

## 六、Colab 真实 `librime` 实测结果与真机测试清单

以下 **32 条测试串**在 Colab 真实 `librime` + `librime-plugin-lua`（零 `rime-prelude` / 零 `rime-essay` 环境）下逐条实测，覆盖「不能变差」核心词、常用词、长句、简拼、模糊音（关/开）、纯英文、中英不加空格连打、中英碰撞保护、自写标点映射与用户词典同步；真机验收时逐条核对即可。

| # | 类别 | 输入按键序列 | 预期结果 / 首选 | Colab 真实 `librime` + Lua 实测结果 | 状态 |
|---:|---|---|---|---|---|
| 1 | 常用词（不能变差） | `nihao` | 首选 `你好` | `[你好, 你, 泥, 拟, 腻, 逆]` | ✅ |
| 2 | 常用词（不能变差） | `zhongguo` / `shangwu` / `xiexie` / `dagong` | 首选 `中国` / `上午` / `谢谢` / `打工` | `中国` / `上午` / `谢谢` / `打工`（均无多余英文噪声） | ✅ |
| 3 | 常用词 | `jintian` | 首选 `今天` | `[今天, 金田, 进, 金, 近, 尽]` | ✅ |
| 4 | 常用词（`en`→嗯） | `en` | 首选 `嗯` | `[嗯, 恩, 摁, 蒽, 奀, 煾]` | ✅ |
| 5 | 常用词（现代词） | `shurufa` / `damoxing` / `xiaohongshu` | 首选 `输入法` / `大模型` / `小红书` | `输入法` / `大模型` / `[小红书, 小红薯, Xiaohongshu, ...]` | ✅ |
| 6 | 领域补充（THUOCL IT） | `gouzaohanshu` | 首选 `构造函数` | `构造函数` | ✅ |
| 7 | 领域补充（THUOCL 成语） | `yibigouxiao` | 首选 `一笔勾销` | `一笔勾销` | ✅ |
| 8 | 多音/错音容错 | `zijidade` / `maopeifang` | 首选 `自己打的` / `毛坯房` | `[自己打的, 自己打, 自己, ...]` / `毛坯房` | ✅ |
| 9 | 长句整句 | `jintiantianqizhenhao` | 首选 `今天天气真好` | `今天天气真好` | ✅ |
| 10 | 长句整句 | `womenmingtianqubeijing` | 首选 `我们明天去北京` | `[我们明天去北京, 我们, 我, ...]` | ✅ |
| 11 | 长句整句 | `zhegeshurufazhenhaoyong` | 首选 `这个输入法真好用` | `这个输入法真好用` | ✅ |
| 12 | 长句整句 | `xiawusandiankaihui` | 首选 `下午三点开会` | `下午三点开会` | ✅ |
| 13 | 长句整句 | `woxianghebeikafei` | 首选 `我想喝杯咖啡` | `我想喝杯咖啡` | ✅ |
| 14 | 简拼（不能变差） | `rgzn` | 首选 `人工智能` | `[人工智能, 如果在, 如果做, ...]` | ✅ |
| 15 | 简拼（默认开） | `nh` | 首选 `你好` | `[你好, 你会, 年后, ...]` | ✅ |
| 16 | 简拼（默认开） | `zsxw` | 前 3 内含 `周四下午` | `[只是希望, 周三下午, 周四下午, 真实新闻, ...]` | ✅ |
| 17 | 模糊音关闭（默认） | `zidao` / `lengli` / `fanjian` | **不出** `知道`/`能力`/`房间` | `字到` / `冷里` / `犯贱` | ✅ |
| 18 | 模糊音开启（平翘舌） | `zidao` / `caoshi` / `sizai` | 首选 `知道` / `超市` / `是在`（次选 `实在`） | `知道` / `超市` / `[是在, 实在]` | ✅ |
| 19 | 模糊音开启（鼻边音） | `lengli` / `nimian` | 首选 `能力` / `里面` | `能力` / `里面` | ✅ |
| 20 | 模糊音开启（前后鼻音） | `fanjian` / `renming` / `yingai` / `anjin` | 首选 `房间` / `人民` / `应该` / `安静` | `房间` / `人民` / `应该` / `安静` | ✅ |
| 21 | 中英混输（纯英文） | `hello` | 首选 `hello` | `hello` | ✅ |
| 22 | 中英混输（纯英文） | `shopping` / `coffee` / `meeting` | 首选 `shopping` / `coffee` / `meeting` | `shopping` / `coffee` / `meeting` | ✅ |
| 23 | 中英混输（科技词） | `github` / `docker` / `iphone` / `wifi` | 首选 `GitHub` / `Docker` / `iPhone` / `WiFi` | `GitHub` / `Docker` / `iPhone` / `WiFi` | ✅ |
| 24 | 中英混输（空格句） | `woxiangqu shopping ` / `wo yong github ` | 输出 `我想去shopping` / `我用GitHub` | `我想去shopping` / `我用GitHub` | ✅ |
| 25 | 中英不加空格连打 | `woxiangqushopping` | 前 3 含 `我想去shopping`，点选完整提交 | `[我想去谁哦批评, 我想去shopping, 我想去, ...]`（第 2 位；选中提交 `我想去shopping`） | ✅ |
| 26 | 中英不加空格连打 | `wozaiyonggithub` / `wozaiyonggithub.` | 前 3 含 `我在用GitHub`；接句号直接上屏 | `[我在用GitHub, 我在用过, 我在用, ...]`（第 1 位；接 `.` 直接提交 `我在用GitHub。`） | ✅ |
| 27 | 中英不加空格连打（更多） | `woyongdocker` / `wozaixiepython` / `woxianghecoffee` | 前 3 含 `我用Docker` / `我在写Python` / `我想和coffee` | 均在第 2 位准确出现 | ✅ |
| 28 | 中英不加空格连打（品牌/3 字母） | `woyongiphone` / `lianjiewifi` / `xiazaiapp` / `dakaipdf` | 前 3 含对应中英组合 | `我用iPhone`（#1）/ `链接WiFi`（#1）/ `下载App`（#2）/ `打开PDF`（#2） | ✅ |
| 29 | 模糊音 + 中英连打 | 模糊音开：`wozidaogithub` | 首选 `我知道GitHub` | `[我知道GitHub, 我知道更, 我知道, ...]`（第 1 位） | ✅ |
| 30 | 中英碰撞保护（不能变差） | `make` / `name` / `like` / `can` / `long` / `he` | 首选仍为中文 `马克` / `那么` / `立刻` / `参` / `龙` / `和` | `[马克, 马可, make]` / `[那么, name]` / `[立刻, 理科, 力克, like]` / `参` / `龙` / `和` | ✅ |
| 31 | 标点连打（自写 `default.yaml`） | `nihao,shijie.` / `zenmele?` / `nihao!` / `nihao:shijie;` | 输出 `你好，世界。` / `怎么了？` / `你好！` / `你好：世界；`（`,`/`.` 不翻页） | `你好，世界。` / `怎么了？` / `你好！` / `你好：世界；` | ✅ |
| 32 | 用户词典（调频+同步） | `silan` 选第 2 项 `斯兰` 再打 `silan` 并执行 `sync_user_data()` | `斯兰` 升至首选；成功导出 `silan_pinyin.userdb.txt` 且无英文污染 | `[撕烂, 斯兰, Silan]` → 选后 `[斯兰, 撕烂, Silan]`；`sync_user_data=1`，导出表无英文污染 | ✅ |

> **注（中英不加空格连打策略）**：`mixed_en_filter` 仅在上游拼音无法用纯完整全拼覆盖整段时触发（包括上游覆盖不全或被迫退化为单字母简拼），并严格保证「上游已覆盖整段时不抢第 1 位，仅插在第 2 位」。因此纯全拼中文词句既零回归也零额外查找开销；若中文后接的英文词恰好是完整双音节拼音（如 `make` = `ma ke`），输入空格分隔（`woxiangqu make`）即可。
