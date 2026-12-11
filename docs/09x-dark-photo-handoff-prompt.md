# 任务书：普通照片 0.9×（主摄满画幅 21mm）偶发暗片——提亮/HDR 融合没跑

> 交给新窗口执行。开工三步：读 `AGENTS.md` → `git status --short` → `docs/HANDOFF.md` §0 与第 262 / 263 / 265 轮。
> 标「已确认」的是当轮用真机成片、MakerNote 或 tombstone 验过的，直接引用，不要重做；标「假设」的必须自己验。

## 0. 一句话

普通照片打开「主摄满画幅」后，轮盘多出 **0.9×**（主摄原生 21mm，相机内部 ratio **0.875**）。这一档**偶发**成片特别暗：
同一亮场、与 1× 完全相同的曝光，成片平均亮度 **5.8**（1× 是 106.7），MakerNote 是 `hdrStat 1 / lightUp 0 / cvtm -1`。
**不是测光、不是 HAL 崩溃**，是**采集/处理链没走「提亮 / HDR 融合」那一步**，落的是未提亮的暗帧。

本任务只修**这一档的暗片**。真 25MP 是后续任务（见 §2 最后一条），不要混在一起做。

## 1. 已确认事实（不要重复验证）

### 1.1 档位本身

- 0.9× 档 = 主摄满画幅：请求 `zoomRatio = 0.875`、EXIF `FocalLength 5.0 mm / 等效 21 mm / DigitalZoomRatio 1.0`、`FNumber 1.8`。
- 第 265 轮探针（临时，已删）在 `PhotoMode.updatePreviewRequestTag` 读到：0.9× 时 `mCameraType=rear_sat`、`mZoomRatio=0.875`、`mZoomDisplayRatio=0.875`，APS 预览判决 **61**；1× 时 `mZoomRatio=1.0`，判决 **60 / 77 交替**。
- 0.9× 的 UI/轮盘由 `Wide21Stop`（开关 `wide_21mm_stop=true`）实现；HAL 换镜头表由模块脚本 `module/lafa_look/bin/wide21.sh` bind mount 到 `/odm`。

### 1.2 暗片证据（2026-12-01 16:40，同场景同灯）

| 项 | 0.9× 暗片 `IMG20261201164045.heic` | 1× 正常 `IMG20261201164053.heic` |
|---|---|---|
| 尺寸 | 3072×4096 | 4416×5888（fType 77 放大图） |
| EXIF 曝光 | ISO 800 / 1/100 s / f1.8 | **完全相同** |
| 焦距 | 5.0 mm / 21 mm / DZ 1.0 | 5.0 mm / 24 mm / DZ 1.1429 |
| 平均亮度 | **5.8**（p50=2） | **106.7** |
| MakerNote | **fType 61, bkMode 28, hdrStat 1, lightUp 0, cvtm -1**, iso 15252 | fType 77, bkMode 28, hdrStat 2, lightUp 1, cvtm 240, iso 15729 |
| 算法链 | `69,86,78,10,45,87,16,19,108,84` | 同（含 45） |

- 两张都**不是**「拍完立刻拉到的临时 12MP」：临时件特征是多 `22,37,84,89` 且 `hdrStat -1`（第 264 轮铁律）。
- **与第 263 轮那两张暗/亮片是同一签名**：暗片 `hdrStat 1 / lightUp 0 / cvtm -1`（mean 17.5），亮片 `hdrStat 2 / lightUp 1 / cvtm 176`（mean 122.8），两张曝光也完全相同。所以不是新问题，是同一个未收口问题的又一次偶发。

### 1.3 已经排除的

- **不是测光**：ISO/快门/光圈与 1× 完全一致。
- **不是 HAL SAT 崩溃**：`/data/tombstones` 最后一条是 `tombstone_31`（15:49）；16:40 的暗片没有新增 tombstone。
- **不是「HAL 换镜头表没挂」**（第 262 轮根因）：模块脚本已在新包名下重刷，设备当前 `wide21.sh status` 应为 `mount: bind`、`CameraSwitchRatio 0.875; 2.7`。
- **第 263 轮修的是另一层**：当时 HAL 表只改了 `[SATSwitchRatio]`，`[UltraWide/WideStrategy] subStrategyRatioRangeList*`、`[SensorAggregationsFor2SAT/3SATPhotoMode] zoomRange`、`[sensorAggregationsFor3SATNightMode]` 仍是 0.9186，0.875–0.9186 自相矛盾 → `SATLPMPolicy::GetCameraId` SIGABRT（tombstone_25..31）。补齐这 5 处到 0.875 后，16:07–16:08 连拍 4 张正常（亮度 105.3–107.6）。**但 16:40 又出现暗片** → 说明还有别的触发条件。

### 1.4 判读铁律（不遵守会误判）

- **拍完等 10–15 秒再 `adb pull`**：相机先落一个临时 12MP 件（algo 带 `22,37,84,89`、`hdrStat -1`），稍后才替换成最终件。
- **HEIC 没有 Exif MakerNote 标签**：直接搜字节 `b'"fType"'`，取前后约 900/500 字节解 JSON。
- **判镜头看 `FocalLength`/`FNumber`**（5.0/1.8=主摄，15.38/2.6=长焦）；`FocalLengthIn35mmFilm` 会被 `Wide21HiRes` 改写，不可靠。
- **A/B 必须同一亮场**：暗房间（ISO 10000+）整体退化会混淆结论；拍前确认微距已关。

## 2. 下一步（按顺序做，一次一个变量）

**E1. 先量偶发率（不改代码）**
- 同一亮场、0.9× 连拍 10 张（每张间隔 ≥2 s，拍完等 15 s 再拉）。统计 `mean / hdrStat / lightUp / cvtm`。
- 目的：区分「切档后第一张必暗」还是「随机暗」。若只有第一张暗 → 是切档/会话重建的时序问题；若随机 → 是决策/处理链按帧竞争。

**E2. 用 HDR 开关做单变量**
- 相机 HDR 开 / 关各连拍 3 张 0.9×，对比 `hdrStat / lightUp`。目的：确认「提亮」是否就是 HDR 融合，以及 0.875 时它为什么被跳过。

**E3. 重建探针，看 0.875 的判决输入（marker 门控、只读）**
- 参考 HANDOFF 第 260 / 265 轮的 `Main25Probe` / `Z09Probe` 写法：hook `PhotoMode.updatePreviewRequestTag` 与 `PreviewResult.get(KEY_PREVIEW_FEATURE_TYPE)`，在 0.875 与 1.0 下打印 `mCameraType / mMasterPipeline / mZoomRatio / mApsDecisionFeatureType / aps.mPictureSize`，以及预览判决。
- 重点看：0.875 的 `currentPipeline` 是 1（主摄）还是 0（超广角）；判决 61 的那条计划是否天生不带 HDR 提亮；`mbHighPictureSizeEnable` 是否与 1× 不同。
- 若需要看 APS 侧（`ApsPreviewDecisionParam` / SAT 区间），照第 232 轮的探针位置加，注意 APS 判决可能不在 app 进程。

**E4. 静态追 `lightUp` / `hdrStat` 的来源**
- MakerNote 的 `lightUp`、`hdrStat` 是处理链写回的值；用 REA / `symbols_work/cam_txt` 找 `light_up_coeff`、`hdrStat`、`hdrFusion` 的写入点（`APSParamsHolder`、`libAlgoProcess`、`libOPAlgoCamHybridRaw` 等）。
- 目标：确定「0.875 时是谁把提亮关掉」——是 APS 计划分支、HAL 元数据（`hdr_detected` / `lightUp` 参数）、还是 SAT 换镜头后 AWB/AE 元数据不一致。

**验收标准**
- 同一亮场 0.9× 连拍 **10 张**，平均亮度全部 ≥ 80（与同场 1× 的 ±20% 内），无 `hdrStat 1/lightUp 0`；
- EXIF 仍为 5.0 mm / 21 mm / DZ 1.0（不许退回 1× 或超广角）；
- `/data/tombstones` 无新增；
- 1× 真 25MP、3×/2.7× 真 25MP、2× 12.5MP 全部回归通过。

**后续（本任务不做）**：暗片修好后，再做 0.9× 真 25MP——第 265 轮已确认 0.9× 的 APS zoomRatio=0.875，在 25M 节点窗口 `0.9999–1.05` 之外，需要在 `Unlock25mp.widenZoom` 的 `or` 里加一条 0.875 分支（marker 门控），落盘复用 `Main25Mp`（pipeline 1）。

## 3. 约束红线

- **不写 `/odm`**：HAL 表只走模块脚本 `wide21.sh` 的 bind mount；不动 palette 挂载。
- **不动已验收**：1× 真 25MP（`Main25Mp`）、3×/2.7×（`Tele25Mp`）、第 214 轮决策放宽与 1×/3× 窗口、0.9× 档本身（`Wide21Stop`）的实现方式。
- **相机 UI 归 Zeku**；租约走 `tools/phone.sh`（只读 adb 免租约）；装包前先 `tools/phone.sh status`。
- **探针一律 marker 化、默认关**，收工删源码 + 设备 marker；写 HANDOFF 新一轮并提交。
- **拿不到就停**：如果根因落在需要改 vendor 表/so 且无法用模块层解决，写清证据和排除项，不要硬凑。
- **重刷模块会清空 `config/` 现场开关**（`xpan` / `palette_on` / `hp`），重刷后按 app prefs 恢复。

## 4. 环境与入口

| 内容 | 位置/状态 |
|---|---|
| 工作区 | `~/OmniCam`，HEAD `991a2a0` |
| 0.9× 档实现 | `lafa-port/app/src/main/java/local/jiege/hook/wide/Wide21Stop.java` |
| APS SAT 重定向 | `lafa-port/app/src/main/java/local/jiege/hook/wide/Wide21mm.java`（marker `files/jiege/wide21`，旧设置 `wide_21mm` 默认关） |
| HAL 换镜头表脚本 | `module/lafa_look/bin/wide21.sh`（设备 `/data/adb/modules/lafa_look/bin/wide21.sh`） |
| 判真假/读 MakerNote | `tools/hp_verdict.py`（JPEG）、HEIC 用字节搜；`artifacts/25mp-zoom-q0/round215/ftype_scan.py` |
| 第 263 轮证据 | `artifacts/dark-photo/tmp/`（暗/亮两张） |
| 第 265 轮证据 | `artifacts/25mp-1x/tmp/z09probe/`（`IMG20261201164045.heic` 暗、`IMG20261201164053.heic` 正常） |
| tombstone | `/data/tombstones/`（最后应是 `_31`，15:49） |
| 设备 | APK `0e2863f6…`（16:43 装）；模块 Hydrogen 1.1.2 / 已重打 zip `4749d865…` 待重启覆盖；相机停、租约空闲 |
| markers | `files/jiege/unlock25mp/`：`enabled`（25MP）、`main25`、`tele25`；`live_mode=common` |
| 相机设置 | 25MP 开、超清优先开、主摄满画幅（`wide_21mm_stop=true`）、实况关、HEIF 开 |

## 5. 已验证无效 / 别重走

- 「HAL 表只改 `[SATSwitchRatio]`」→ 会留下 0.875–0.9186 自相矛盾，SAT SIGABRT（第 263 轮）。
- 「配置层补 `com.oplus.down.scale.custom.imagesizes`」→ 本机 SDK 不读表，无效（第 261 轮）。
- 「删焦段窗口」→ 2× 会被卷进来（第 214 轮）。
- 「拍完立刻拉文件判读」→ 会读到临时 12MP，误判（第 264 轮）。
- 「暗场做 A/B」→ 整体退化，结论会被场景污染（第 264 轮）。
