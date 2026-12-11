# 交接提示词 · 哈苏超清 2× 走 50MP QBC 采集（48mm 裁切）

> 给新窗口：开工先读 `AGENTS.md` → `git status --short` → `docs/HANDOFF.md` §0 与最近两轮 → `tools/phone.sh status`。
> 本任务只做「2× 的采集计划换成主摄 50MP QBC」，**不改** 1× / 0.9× / 2.7× / 3× 的已验收行为，**不碰** 200MP、不碰 /odm、不重建挂载。

## 0. 一句话

2× 现在是 12MP 级（`fType 63`，分箱 + SR；具体读出尺寸用 Q0 量清），目标是让它在主摄走 **50MP QBC 计划**（`fType 60`），再裁到 48mm。

**物理上限先说清**：48mm = 2.2857× 裁切（相对 21mm 满幅），50.3MP 传感器只有 **50.3 ÷ 2.2857² ≈ 9.63MP** 落在 48mm 画面里。所以「2× 采集 50MP」的准确含义是：**整幅 50MP QBC 读出，再裁出 9.6MP 真实像素**；成片可能补到 6144×9216，也可能输出原生裁切，但细节应来自 9.6MP 真像素，而不是现在的分箱 + SR。**不要承诺「48mm 有 50MP 真实像素」——物理上不可能。**

## 1. 已查实（别重做）

| 事实 | 证据 |
|---|---|
| 2× 是主摄档，请求倍率 `android.control.zoomRatio = 2.0`；EXIF 的 2.2857 是模式固定裁切换算出来的 | `.git/omnicam-zoom5/crop-check-2x.log`（`[2.00000000]`）、第 10 轮 |
| 2× 现在成片 6144×9216（也有 6144×8192 的记录），`fType 63` / `bkMode 28` / 算法链含 45 | `IMG20261129154631.jpg`（6144×9216、DZ 2.2857、ISO 1454、algo `69,45,87,16,19,84,14`） |
| `fType 63` = `APS_FEATURE_HYBRIDRAW_HDR_SR_BINNING`（SDK 枚举值 63）；`fType 60` = `APS_FEATURE_HYBRIDRAW_QUADBAYER` | `symbols_work/sdk_txt.txt` 的 ApsConstant 枚举 |
| 2× 的边缘往返保留率 67.4%（第 224 轮）；1× 假 50MP 是 60.8–73.6%；真 50MP 是 9–20% | 第 216/224 轮、`artifacts/25mp-zoom-q0/round215/50mp-real-or-fake.txt` |
| 50MP QBC 计划 = HQRAW 节点 `algoResult[0].plan[0]`：`0.999999 < zoomRatio < 1.6` 且 `captureMode=AI_HIGH_PIXEL` → `APS_BRACKET_HR_PSL_QBC` + `APS_FEATURE_HYBRIDRAW_QUADBAYER` + `APS_SENSOR_MODE_IZOOM_QBC` | `artifacts/popframe/decrypted/lafa/oplus_camera_preview_decision_config.json.plain`、`artifacts/hqraw/evidence/hqraw-node-stock.json` |
| 同一节点 `plan[1]`（1.6–2.7）是 `4X_IZOOM_QBC_QUARTER_FOV`；原厂 2× 落这里，亮场实测 HAL SIGTRAP（tombstone_18） | 第 217 轮、`artifacts/hqraw/hqraw.md` §9.3 |
| 当前补丁 `patchApsHqrawForce` **只改节点 `condition`**：主摄加 `lt6: zoom<1.6`、长焦加 `lt7: zoom<1.05`，并放宽 drcGain/lux/iso；**没有改 `algoResult.plan[0].planCondition`（仍是 1.6）** | `lafa-port/app/src/main/cpp/hasselblad_tags.cpp`、第 229 轮记录（HANDOFF-archive:10683） |
| 6× 的请求倍率也是 `2.0`；改成 1.0 时 APS 判决确实变 `60/5`，但取景变宽 2 倍、按快门静默不落盘 | 第 235/246/247/253 轮、`docs/6x-200mp-handoff-prompt.md` §2 |
| 200M 节点（`algo[33]`）的 plan 也有同样的 `0.999999/1.6` 字面量；**不要全局替换** | 决策配置 `multiAlgo.algo[33]` |

## 2. 试过什么、没试过什么

- **2× 进 QBC：没试过。** 当前 `hp_force_hqraw` 的 `lt6: zoom<1.6` 反而把 2× 挡在 QBC 外；开关关的原厂态 2× 会落进 `plan[1]` 的 4X izoom，亮场直接崩（第 217 轮）。
- **6× 进 QBC：没按这个目标试过。** 第 235/246 轮把 6× 请求倍率改成 1.0 → 判决 `60/5`，但那是「200MP 复用」路线，副作用是取景变宽 2 倍 + 按快门不落盘（第 247/253 轮）。不是 50MP QBC 裁切。
- **200M 节点（16384×12288）：2026-12-01 已叫停**，别再碰。6× 的 40.9MP 路线也停着；本任务只做 50MP QBC。
- **第 229 轮的坑**：只放节点 `condition` 不够，必须同时改 `plan[0].planCondition`；否则 2× 仍会掉进 `plan[1]`（会崩）。
- **第 229 轮的怀疑**：`ALGO_REMOSAIC`（节点 9）没有 zoom 条件，`hp_force_hqraw` 放宽 lux/drc 后可能在 HQRAW 之前先命中（6× 当时就卡在这里）。2× 是否也被它截胡，必须用**预览期判决探针**确认，别假设节点数组顺序。

## 3. 目标与验收

**G1（必做）**：2× 按下快门时，APS 判决是 HQRAW 的 `plan[0]` QBC（`fType 60`），不是 `plan[1]` 的 4X izoom，也不是 fType 63。

**G2**：成片 FOV 仍是 48mm；尺寸可以是 6144×9216 / 6144×8192（放大补到），也可以是 3584×2688 一类的原生裁切——**记录实际值，别用尺寸当结论**。

**G3（可选）**：6× 同法走 QBC（长焦 8192×6144 裁 2.2187 → 10.2MP 真实像素）；不做也不影响 G1。

**验收判据（每条都要）**：

| 判据 | 真 | 假 |
|---|---|---|
| MakerNote | `fType 60` + `bkMode 35` | `fType 63` + `bkMode 28` |
| 算法链 | 无 45 | 含 45（`aps_algo_upscale`） |
| 边缘往返保留率（6144→3072→6144） | **9–20%** | 60–74% |
| 画面 | mean 正常、无黑片、无死白、HEIF/JPEG 可解码 | 全零 / 整片 255 / 打不开 |
| 稳定性 | 无新 tombstone、相机进程活着 | HAL SIGTRAP/SIGABRT |

**同机位 A/B**：同一场景、实况关、「强制真 50MP」开，拍一张当前 2×（fType 63）和一张改后 2×（期望 60），比 1:1 细节和边缘能量；只认 fType + 保留率 + 细节，不认尺寸。

## 4. 必须先回答的问题（按顺序）

- **Q0（只读，最优先）**：当前 2× 到底采集多少？开 marker `files/jiege/hp_request_log` → 重启相机 → 拍一张 2× → 读 LSPosed 日志里的 `HighPixelRequest: ... pictureSize=... sensorSizes=...`。是 4096×3072 还是 8192×6144？这决定后面「QBC 能多拿多少真实像素」。
- **Q1**：2× 的 APS 判决输入 `zoomRatio` 到底是 2.0 还是 2.2857？请求是 2.0（已实测），确认 plan 读的是同一个值。
- **Q2**：预览期 `mApsDecisionFeatureType` 在 2× 是多少？改 plan 后有没有变 60？用预览期探针（参考 `wt/6x` 分支的 `HighPixel200mFieldDiff`，未合入 main）先看，不拍摄。
- **Q3**：如果 QBC plan 命中，FOV 还是 48mm 吗？会不会只按请求 2.0 裁成 42mm？用 EXIF 35mm 等效 + 与当前 2× 同机位配准确认。
- **Q4**：QBC 2× 会不会黑片/死白/崩？先看 mean、peak、tombstone，再谈画质。
- **Q5**：`ALGO_REMOSAIC`（节点 9）有没有在 2× 先命中？如果命中，需要给它加排除项（参考第 229 轮对 6× 的思路），否则改 HQRAW plan 也不会生效。

## 5. 路线（一次只改一个变量）

### Phase 0：只读测量（不改代码）

1. 读 `artifacts/hqraw/hqraw.md` §2/§9、`docs/hasselblad-50mp-task.md` §1、`docs/6x-200mp-handoff-prompt.md` §2。
2. 开 `hp_request_log`，拍 2×，记录 `pictureSize` / `sensorSizes` / `fType` / EXIF；关 marker。
3. 用 `files/jiege/natural/dump` 探针 dump 当前 served 决策配置，确认 `lt6` / plan[0] 的真实字面量（设备上是紧凑 JSON，`1.6` 不是 `1.600000`）。

### Phase 1：离线补丁 + 宿主测试

1. 在独立工作树 `tools/wt.sh add qbc2x` 里改，不动共享主树。
2. 新函数 `patchApsHqrawWideZoom`（名字可换），挂在 `patchApsHqrawForce` 之后（`natural_mode.cpp` 的 hook 顺序：live → force → 新补丁）。
3. marker 建议 `files/jiege/hp_qbc_2x`（2×）和 `files/jiege/hp_qbc_6x`（6×），默认都不存在；只在 `hp_force_hqraw` 也在时生效。
4. 用 `tools/hqraw_patch_test/run.sh` 的同一套真代码 + 真配置跑宿主测试：只改 HQRAW 节点、长度不变、幂等、200M 节点不动、其它节点逐节点不变。

### Phase 2：上机 2×

1. 装包、force-stop 重开相机；开「哈苏超清」+「强制真 50MP」+ `hp_qbc_2x`；实况关。
2. 亮场拍 2×（同一机位），等 1–4 分钟最终片（`hdrStat=2`），判 fType / 保留率 / FOV / mean / 崩溃。
3. 通过后再拍暗场、换场景；不通过按 §8 停止。

### Phase 3：6×（可选，G3）

1. 同一个 plan[0] 上界已抬到 2.4；再把长焦 `lt7` 从 1.05 抬到 2.4（只开 `hp_qbc_6x`）。
2. 6× 请求倍率 2.0 应命中 plan[0]；预期长焦 8192×6144 裁 2.2187 → 10.2MP 真实像素（不是 200MP 的 40.9MP）。
3. 如果不稳，保持 6× 原样（63），只交付 2×。

### Phase 4：回归与收尾

- 回归 0.9× / 1× / 2.7× / 3× 仍 fType 60；0.6× 仍 63 不崩。
- 关掉新 marker 后 2× 回到 fType 63（默认行为不变）。
- 清 marker、探针、临时文件；写 HANDOFF 新一轮；提交只 add 本任务文件。

## 6. 代码落点与补丁写法

**现有补丁**：`lafa-port/app/src/main/cpp/hasselblad_tags.cpp`

- `patchApsHqrawForce`：marker `hp_force_hqraw`；把节点 `condition` 的 drcGain 改 999.0、主摄 `lt6 zoom<1.6`、长焦 `lt7 zoom<1.05`、lux/iso 改 99999/999999。
- `patchApsHqrawLive`：marker `hp_aps_nohqraw`；给节点加 `eq1115: livephoto_enable=false`。**这个门不能拆**。

**新补丁要改三处（都在 HQRAW 节点内）**：

1. 节点 `condition` 主摄分支：`"lt6":["zoomRatio",1.6]` → `2.4`
2. 节点 `condition` 长焦分支：`"lt7":["zoomRatio",1.05]` → `2.4`（仅 `hp_qbc_6x` 时）
3. `algoResult[0].plan[0].planCondition`：`"gt":["zoomRatio",0.999999],"lt":["zoomRatio",1.6]` → 只把后面的 `1.6` 改成 `2.4`

**关键**：`decision_cond.cpp` 现有的 `replaceInModeCondition` **只扫到 `,"algoResult"` 就停**，改不到 planCondition。需要新增一个「按整个节点对象收口」的 helper：从 `"mode":"ALGO_HYBRIDRAW_MASTER_HQRAW"` 到下一个 `"mode":"` 之间做替换；先用 `0.999999` 定位 plan[0]，再改它后面的 `1.6`，避免误改 plan[1] 的 `1.6/2.7`。

**不要碰**：`ALGO_HYBRIDRAW_MASTER_HQRAW_200M`（`algo[33]`）有同样的 `0.999999/1.6` 字面量；全局替换会改到 200M。

**长度**：1.6→2.4 长度不变；1.05→2.4 缩短 1 字节；served 配置是 App 重序列化的紧凑副本（约 130KB + 4KB 空格余量），补丁后按现有做法压紧 + 补空格到原长度。

**视图/请求层**（如果 FOV 不对再看）：`Wide21Stop` 负责 2×/6× 的点档与 `DisableZoomCrop`；`Wide21HiRes` 管满画幅请求。先只改 APS plan，不要一上来动请求层。

## 7. 判据与工具

- 判定：`python3 tools/hp_verdict.py <file>`（fType / bkMode / 算法链 / 保留率 / mean / peak）。
- 手动：`artifacts/25mp-zoom-q0/round215/{makernote.py,ftype_scan.py,edge_retention.py}`。
- 配置 dump：`files/jiege/natural/dump` marker → 重启相机 → pull `files/jiege/natural/scan/dec_*.bin`；`tools/patch_hqraw_decision.py --check <plain.json>` 可离线复核。
- 采集尺寸：`files/jiege/hp_request_log` marker → `HighPixelDiagnostics` 打印 `pictureSize` / `sensorSizes` / `algorithms`。
- 预览期判决：`wt/6x` 分支的 `HighPixel200mFieldDiff` 探针（未合入 main），或自写只读 hook；不要 hook `__android_log_print`（第 219 轮崩过）。
- 崩溃：`/data/tombstones/` 最新文件 + `logcat` 搜 `Fatal signal`。

## 8. 停止条件与回滚

命中任一条就停，删 marker、回装基线、写结论：

- HAL `SIGTRAP` / `SIGABRT`，或相机进程起不来；
- 成片全零（mean < 1）、整片死白、HEIF/JPEG 打不开；
- 2× 的 FOV 不是 48mm（例如变成 42mm 或 21mm），且无法用请求层修正；
- 改后 1× / 0.9× / 2.7× / 3× 的真 50MP 回归失败；
- 预览期判决始终 63，且确认是 `ALGO_REMOSAIC` 先命中、加排除项也不生效。

回滚：删 `hp_qbc_2x` / `hp_qbc_6x` → force-stop 重开相机 → 回到当前 2×（6144×9216 / fType 63）；必要时重装基线 APK。

## 9. 红线 / 设备 / 租约

- **不改默认行为**：新 marker 默认不存在；不动 `hasselblad_hp_force_hqraw` 的默认值。
- **不碰 200MP**：200M 节点、会话尺寸、16K 读出都不要动。
- **不写 /odm、不重建挂载、不重建 palette 三件套**；只走 APS 解密缓冲区的内存补丁。
- **不动已验收的 1× / 0.9× / 2.7× / 3× 真 50MP**；2× 的 48mm 取景是 Zeku 已拍板的，改 FOV 要先问。
- **手机是共享的**：开工 `tools/phone.sh status`；装包/点屏/开相机先 `acquire --purpose`，干完立刻 `release`；只读 adb 免租约。现在可能有别的窗口占着相机（抓 APS 日志），别抢。
- **REA 一次只跑一个重任务**；本任务以配置/日志为主，不需要大库反编译。
- 收工按 `omnicam-wrapup`：清 marker/探针/临时文件、还租约、写 HANDOFF、单窗口存档。

## 10. 证据路径

| 内容 | 路径 |
|---|---|
| HQRAW 节点原文 + plan 表 | `artifacts/hqraw/evidence/hqraw-node-stock.json`、`artifacts/hqraw/hqraw.md` §2 |
| 当前 served 配置（已打 force 补丁） | `artifacts/hp50-check-1202/dec_2.bin` |
| 决策配置明文（ODM） | `artifacts/popframe/decrypted/lafa/oplus_camera_preview_decision_config.json.plain` |
| 2× 样张 | `.trash/20261203-130350/artifacts/zoom5/round10/IMG20261129154631.jpg`（6144×9216、fType 63） |
| 2× 请求倍率日志 | `.git/omnicam-zoom5/crop-check-2x.log`（zoomRatio 2.0） |
| 6× 请求/判决 dump | `artifacts/6x-200mp/tmp/dump6x.txt`（`surface_key_picture 4096x3072`、sensorMode 0、featureType 63） |
| 6× 请求倍率 1.0 实验 | `docs/6x-200mp-handoff-prompt.md` §2、`artifacts/6x-200mp/evidence/full-frame-test-246.txt` |
| 判真假工具 | `tools/hp_verdict.py`、`artifacts/25mp-zoom-q0/round215/` |

## 附：给新窗口的开场白（可直接粘贴）

```
接手 OmniCam 的「哈苏超清 2× 走 50MP QBC」专项。先读 docs/hp-2x-50mp-qbc-task.md，按里面的 Phase 0→4 做。
目标：2× 按下快门时 APS 判决走 HQRAW 的 plan[0] QBC（fType 60），成片仍是 48mm；物理上限 9.6MP 真实像素，别承诺 50MP 真实像素。
红线：不改默认行为、不碰 200MP、不写 /odm、不动 1×/0.9×/2.7×/3×。
开工先 git status --short、tools/phone.sh status，用独立工作树 tools/wt.sh add qbc2x。
```
