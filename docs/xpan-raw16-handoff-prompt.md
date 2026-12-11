# 交接给新窗口：XPAN 的 RAW16 / HQRAW 链路（fType 60）——让 50MP 采集又清又准

> 2026-12-02 12:30，由 XPAN 偏紫窗口（第 273 轮）转交。**这是给新窗口的任务书，可整段粘贴。**
> 一句话现状：XPAN 的 `fType 60`（`ALGO_HYBRIDRAW_MASTER_HQRAW` / **RAW16** / case 27）现在能打开，但成片**同时偏紫（R/B 各高约 25%）且比 fType 63 更糊 48–57%**；默认已关回 63。目标是让 60 这条采集路**又清又准**。

## 0. 环境与当前状态（先看，别重装）

- 工作区主树：`~/OmniCam`，分支 `main`，HEAD `30046da`。
- 实验工作树：`~/OmniCam-wt/xpanbisect`（分支 `wt/xpanbisect`，HEAD `34900f8`）——本轮所有探针/开关都在这里，**别在主树直接改**（主树还有别的窗口未提交的改动）。
- 手机：realme GT8 Pro（RMX5200 / lafa），root + LSPosed（模块包名 `local.zk.camera`），相机 7.006.120。
- **手机上现在装的是** `OmniCam-wt/_builds/xpanbisect-526bd49-dirty.apk`（sha256 `ed88141…`，36,266,152 B，12:06 装）。它 = 主树 + 本轮探针，**默认行为与 main 一致**。
- 设置镜像：`/data/misc/apexdata/2be53315-762d-499f-9476-10e2516088ea/prefs/local.zk.camera/module_settings.xml`
  - 当前：`xpan_mode=true`、`master_mode_unlock=false`、`unlock_25mp=false`、`palette=true`。
- 模块：Hydrogen 1.1.2，`/data/adb/modules/lafa_look`；`master_applied=off`（原厂 LMT 表）。
- 相机当前已停、租约空闲。

## 1. 已确认事实（**不要重复验证**）

### 1.1 60/63 是怎么选的（决策树原文，离线可查）
`artifacts/x10pro/rom/config/lafa_preview_decision_config.plain.json`（352 KB，解密后）里节点 `ALGO_HYBRIDRAW_MASTER_HQRAW` 的 `condition.or` **本来就包含** `eq2: ["captureMode","APS_CAPMODE_XPAN_PARALLEL"]` —— 即**原厂 XPAN 天然走 50MP remosaic（fType 60）**。

它现在没走，是因为 `lafa-port/app/src/main/cpp/natural_mode.cpp:821` 的 `patchXpanSkipHqraw()`（第 103 轮为修「XPAN 白雾」加的）把这条 `APS_CAPMODE_XPAN_PARALLEL` **改写成 `APS_CAPMODE_NONE`**，XPAN 于是掉到 `ALGO_HYBRIDRAW_DAYTIME_2DOL / NIGHT`（RAW10 分箱）→ fType 63。

另有四道数值门（`hasselblad_tags.cpp:245 patchApsHqrawForce()`，第 217 轮实现）：
`lt currentdrcGain<4.0`、`elt fwkLuxIdx<=300/320`、`lt fwkDrcIso<2000/3200`。
**这解释了「白天正常、晚上偏紫」**：白天 drcGain 大 → 60 不成立 → 63；夜里 drcGain 小 → 60 成立 → 偏紫。

### 1.2 本轮的开关（都在 `wt/xpanbisect`，默认关）
| marker | 作用 |
|---|---|
| `files/jiege/xpan_keep_hqraw` | 让 `patchXpanSkipHqraw` 直接 return，不再把 XPAN 踢出 HQRAW |
| `files/jiege/hp_force_hqraw` | 放宽上面四道门（`patchApsHqrawForce`） |
| `files/jiege/xpan_hdr_mask` | 9 处 HDR 指令补丁的**位掩码**（bit0..bit8；无文件=全开）。二分专用 |
| `files/jiege/xpan_chain_cfr` / `xpan_chain_fb` | 往 XPAN 决策链里插 `aps_algo_cfr`(45) / `aps_algo_fb_hdr_convert`(87) |

⚠️ **APS 文本补丁在「配置解密」时生效 = 每次改 marker 必须重启相机**（`am force-stop` 再 `am start`），否则改不动。

### 1.3 干净 A/B 数值（同一机位、相隔 37 s、只差 `xpan_keep_hqraw`）
| 运行 | fType | algo | R/G | G/B | gx | gy | lap |
|---|---|---|---|---|---|---|---|
| R63 | 63 | 86,69,78,**45**,16,19,84 | 1.062 | 1.065 | **2.235** | **2.041** | **3.154** |
| S60 | **60** | 86,69,78,16,19,84 | 1.313 | 0.843 | 1.514 | 1.205 | 2.001 |

- 细节：63 的边缘能量比 60 **高 48–57%**；肉眼可辨（[对照图](../artifacts/xpan-purple/round273/fType60-vs-63-detail.png)）。
- 偏色形状：按 YCbCr 归一化后 |Cr| 是正常片的 **3.26×**，Cb 符号翻正；折算成通道增益 ≈ **R×0.807 / B×0.791 / G×1.0**（红蓝各被抬约 25%，绿不变）→ 是**白平衡/色彩矩阵**层面，不是影调、不是伽马。
- 未饱和：贴顶像素 R 4.6% / G 2.2% / B 1.0%（正常片反而更高）→ **排除第 103 轮记的「RAW16 打满 255」**。
- ICC 两边完全相同（548 B Display P3，md5 `e4c8fdd6…`），容器里无 gain map → 排除色彩空间标记。
- 原始文件：`artifacts/xpan-purple/bisect/pair4/`（`R63_IMG20261202122049.heic` / `S60_IMG20261202122126.heic`）。

### 1.4 请求层没有差异（别在这上面花时间）
`HighPixelRequest` 打印的请求标签，60 与 63 **逐字段相同**：`pictureSize=7872x2912`、`highPictureSize=false`、`tenBit=false`、`ultraHdr=true`、`rawSR=false`、`evList=[0,0,0,-18,…]`、`algo 链` 只差 45。
→ 差别完全在 **APS 决策下游的 native 处理**，不在 App 请求。

## 2. 已验证无效的路线（**别再试**）

| 做法 | 结果 |
|---|---|
| 9 处 HDR 指令补丁全关（`xpan_hdr_mask=0`） | **更紫**（R/G 1.787、G/B 0.665）→ 补丁是在救，不是因 |
| 只开 HDR 变换族（`0x01f`）/ 只开 hybridRaw+BasicTone 族（`0x1e0`） | 1.723/0.701、1.369/0.835，都没正常 |
| 60 路径上加 `aps_algo_cfr`(45) | 1.312/0.843，**不变** |
| 60 路径上加 `aps_algo_fb_hdr_convert`(87) | 1.309/0.869，**不变** |
| 挂大师 LMT 表（`master_mode` → `master64_luma.lmt` 6/6） | 1.319/0.848，无解释力 |
| 关调色盘链（`config/palette_off` → 撤 X9U 的 `libAlgoInterface.so`） | 1.306/0.863，无解释力 |
| BT.2020→sRGB / P3→sRGB / AdobeRGB→sRGB / PQ→sRGB / HLG→sRGB 五种色域变换回算 | 没有一种能把 R/G、G/B 拉回 1.08/1.09 |

## 3. 下一步：查 `hybridRawProcessStageOne` 的 RAW16 输入处理 + 色彩矩阵

**要回答的问题**：为什么 `RAW16`（case 27）输入经 `hybridRawProcessStageOne` 之后，R 和 B 各被抬高约 25%、且细节损失约一半？

**建议的取证顺序（一次一个变量）**
1. **格式与位深**：`hybridRawProcessStageOne(AlgoProcessData*)` 入口处的入参结构——`fmt` / `w` / `h` / `stride` / 数据指针，确认 RAW16 是 16bit 还是 10bit-in-16bit（P010 风格），以及 stride 是否与处理器假设一致。**位深/stride 错配会同时造成「软」和「色偏」**，这是头号嫌疑。
2. **RAW16 的 CFA / Bayer 相位**：若 demoasic 用的相位与 lafa 的 sensor 相位不符，典型症状就是**绿通道被压、品红偏**。查 `hybridRawInitRemapTableInfo`（已有符号）与 `RemapTableInfo` 的初始化参数。
3. **色彩矩阵来源**：`doBasicToneProcessV1(OCamBasicToneV1*, AlgoProcessData*, …)` 里 CCM/LMT 的选择依据（capMode？featureType？masterPipeline？）——60 与 63 在这几处拿到的到底是哪一套系数。
4. **复核 1.3 的结论**：把「60 更软」在**第二组干净 A/B** 上复现一次（防止单次对焦差异）；若 60 其实只是对焦跑了，结论要改。

**现成代码位置**
- `lafa-port/app/src/main/cpp/natural_mode.cpp`
  - `:821 patchXpanSkipHqraw()`（把 XPAN 踢出 HQRAW 的那处，本轮加了 `xpan_keep_hqraw` 旁路）
  - `:963 kXpanHdrSites[]`（9 处指令补丁表）、`:996 kXpanHdrMaskMarker`、`:1009 applyXpanHdrSitesLocked()`
  - `:1048 setXpanHdrTransform()` / `XpanHdrGate`（会话内打/还原）
  - `hookedHybridRawGetMetaV3` / `hookedHybridRawStageOneRawAlign` / `hookedCropResizeTwoStep`（都是 XPAN 专属 per-call 钩子）
- `lafa-port/app/src/main/cpp/hasselblad_tags.cpp:245 patchApsHqrawForce()`（四道门）
- `lafa-port/app/src/main/java/local/jiege/hook/xpan/XpanRawPipeline.java`（`XPAN_PARALLEL_ALGOS`、`fillDecisionResult` 注入点）
- `docs/HANDOFF.md` 第 273 轮三段（8433 / 8478 / 8510 行）：全部数值与本轮结论

## 4. 约束红线（与项目 AGENTS.md 一致）

- **反编译优先 REA**（`mcp__rea__*`，先加载技能 `reverse-engineer-anything`）；`symbols_work/` 只做快速定位。**REA 一次只跑一个重任务，禁止并发**（会吃光内存整机崩）。
- 不写 `/odm`，系统改动只走 KSU 模块 bind mount。
- 不动已验收路径：1× 真 25MP、3×/2.7×、0.9× 档、调色盘、POP、相册水印、XPAN 相框/显影实况/全焦段。
- **XPAN 默认行为必须保持 = fType 63**（Zeku 2026-12-02 定）。60 只能由 marker 打开，且两个 marker 都必须默认不存在。
- 相机租约：`tools/phone.sh acquire --purpose "…"`，动完立刻 `release`；只读命令不用租约。
- 一次只改一个变量；结论要有上机证据（成片数值/日志）；**每轮写 `docs/HANDOFF.md`** 并提交。
- 收工清：设备上的 marker、`/data/local/tmp` 里自己 push 的文件、相机停掉、租约还掉。
- 改代码前先 `git status --short`（主树多窗口共用，别人的改动不要卷进来）。

## 5. 两个必须知道的坑

1. **`xpan_raw_case` marker 不能在 XPAN 会话中途删**：per-call 钩子（gamma 填充、capmode 34→0、segment 重注册、remap 表）会同时失效，下一次按快门 HAL 直接崩（`APSParamsHolder::Converter<float>::array2str` ← `hybridRawProcessStageOne+7844`，tombstone 12-02 11:49）。A/B 只能「进模式前」切。
2. **这个 HAL 的 `__android_log_print` 进不了 logcat**（`logcat -b all | grep NaturalMode` = 0 条）。要看日志必须走 `hookProbe()` → `/data/user/0/com.oplus.camera/files/jiege/native_probe.log`。本轮已经在 `hookDecryptBuff` 里加了 `decrypt#N` 探针（确认决策配置 355,421 B 确实被拿到）。

## 6. 验收标准

1. XPAN 成片 `fType 60`，且 **R/G、G/B 与同场景 fType 63 的差 ≤ 0.03**；
2. 边缘能量（gx/gy/lap）**不低于** fType 63（即 60 要真的更清楚，不能更糊）；
3. XPAN 的相框、显影实况、全焦段出片不回退；普通照片 1×/0.9×/3× 颜色不变；
4. 开关默认安全可回滚（marker），并写进 HANDOFF。
