# XPAN 走 fType 60 还是 63：判定树、证据与开关建议（第 31 轮 · 离线）

> 任务书：[`xpan-60-63-decision-prompt.md`](xpan-60-63-decision-prompt.md)。本文只回答"是什么、在哪、怎么验"，
> **没有改默认行为、没有上机**。复现命令见 §10，工具 `tools/xpan_tree.py`。

## 0. 一句话

**60 和 63 不是同一条判决里的两个分支，而是两个不同节点的结果**：60 来自
`ALGO_HYBRIDRAW_MASTER_HQRAW`（`multiAlgo.algo[34]`）——它的 XPAN 入场分支成立后，plan[6] 给 QBC 计划；
63 来自 XPAN 被排除出 HQRAW 之后，一路落到兜底节点 `ALGO_HYBRIDRAW_NIGHT`（`algo[25]`，条件为 null）。
**真正决定走哪条的，不是 lux/ISO 的运行时值，而是模块 `patchXpanSkipHqraw` 那段文本编辑**——它把
`"eq2":["captureMode","APS_CAPMODE_XPAN_PARALLEL"],` 从 HQRAW 的条件里删掉，XPAN 从此进不了那个节点。

| 结果 | 判决节点（multiAlgo.algo） | 决定它成立的条件 | featureType | bracketMode | 原生 HybridRaw case |
|---|---|---|---|---|---|
| **60** | `ALGO_HYBRIDRAW_MASTER_HQRAW` `[34]` | 条件 `or` 的第 3 支 `captureMode==APS_CAPMODE_XPAN_PARALLEL`；命中后由 **plan[6]** 给结果 | **60** = `APS_FEATURE_HYBRIDRAW_QUADBAYER` | **35** = `APS_BRACKET_HR_PSL_QBC` | 68 `MainHighPixelCase68`（4 帧 8192×6144、fmt31） |
| **63** | `ALGO_HYBRIDRAW_NIGHT` `[25]` | `condition = null`（链尾兜底）；走到它之前 [19][45][33][34][30][20][21][22][23][24] 全不成立 | **63** = `APS_FEATURE_HYBRIDRAW_HDR_SR_BINNING` | **28** = `APS_BRACKET_TR_PSL_STATIC` | 95 `Main1xBinningNightCase95`（8 帧 4096×3072、fmt11） |

枚举数字不是猜的：同机 `oplus_preview_decision_params` 的 `algoResult[].valueRange` 顺序就是枚举值
（`featureType` 表里第 60 项是 `APS_FEATURE_HYBRIDRAW_QUADBAYER`、第 63 项是 `APS_FEATURE_HYBRIDRAW_HDR_SR_BINNING`；
`bracketMode` 表里第 28 项是 `APS_BRACKET_TR_PSL_STATIC`、第 35 项 `APS_BRACKET_HR_PSL_QBC`、第 0 项 `APS_BRACKET_NONE`）。

## 1. 证据从哪来

| 证据 | 位置 | 说明 |
|---|---|---|
| lafa 决策表明文（352,332 B，压紧 130,836 B） | `artifacts/x10pro/rom/config/lafa_preview_decision_config.plain.json` | 与 `OmniCam/artifacts/popframe/decrypted/lafa/oplus_camera_preview_decision_config.json.plain` **md5 相同**（`8a79dd94fd7ee8dd23ef80b3e707eb27`），即真机解密件 |
| 枚举表（同机） | `OmniCam/artifacts/popframe/decrypted/lafa/oplus_preview_decision_params.json.plain` | `featureType` 99 项、`bracketMode` 57 项、`sensorMode` 13 项；PMA110 的同类表 0–97 项逐项相同 |
| 运行期判决值（Java 侧） | `artifacts/xpan-purple/round-raw16-30/module.log` | `xpan APS sensor decision camera=0 feature=60 bracket=35`（00:15:14）与 `feature=63 bracket=28`（00:14:14） |
| 原生 case | `artifacts/xpan-purple/round-raw16-22/base60-native.log` / `ref63-native.log` | `xpan-case selected=68 input=0 sensor=3 capture=10` / `selected=95 input=15 sensor=1 capture=1` |
| case 注册名 | `docs/HANDOFF.md` 第 22 轮（`configureCaseSets`） | 68 = `MainHighPixelCase68`、95 = `Main1xBinningNightCase95` |
| 模块补丁原文 | `lafa-port/app/src/main/cpp/natural_mode.cpp` | `patchXpanSkipHqraw`；第 37 轮起门控 `xpan_limits`（旧 `xpan_keep_hqraw` 已删） |

## 2. Q1：两个 fType 由哪条节点/条件产生

### 2.1 HQRAW（60 的产房）条件长这样

```
and
├─ or
│  ├─ eq  (paramsHolder->raw_value, "hq_raw")            ← RAW MAX
│  ├─ eq1 (paramsHolder->raw_value, "jpg_max")           ← JPG MAX
│  ├─ eq2 (captureMode, "APS_CAPMODE_XPAN_PARALLEL")     ← ★ XPAN 走这支（模块补丁删的就是这一行）
│  └─ and                                                ← 哈苏超清/高像素走这支
│     ├─ or2 [ captureMode==APS_CAPMODE_AI_HIGH_PIXEL,
│     │        and(captureMode==APS_CAPMODE_AISCENERY, aiSceneryHighPixel∈{50,200}) ]
│     ├─ lt  (currentdrcGain, 4.0)
│     └─ or [ and2(logicCameraId==2, or(elt(fwkLuxIdx,300), lt(fwkDrcIso,2000))),   ← 主摄
│             and (logicCameraId==4, or(elt(fwkLuxIdx,320), lt(fwkDrcIso,3200))) ]   ← 长焦
└─ not_eq (logicCameraId, 3)                              ← 超广角永远不走
```

**关键结构**：四道 HQRAW 门（`currentdrcGain`、`fwkLuxIdx`、`fwkDrcIso`、`logicCameraId` 分支）全部长在
`or` 的第 4 支里；**XPAN 走第 3 支，四道门一道都不经过**（外层只剩 `logicCameraId != 3` 一条）。这解释了为什么 XPAN 能在 ISO 800 还出 60，
而哈苏超清必须靠"强制真 50MP"补丁把门放宽。

### 2.2 进节点只是入场券，结果由 plan 给

HQRAW 有 8 条 plan，按顺序取第一条成立的；`defaultResult` 是 RAW16/HR_PSL/HYBRIDRAW/BINNING：

| # | planCondition（摘要） | planResult 关键字段 |
|---|---|---|
| 0 | 0.999999<zoom<1.6 且 captureMode∈{AI_HIGH_PIXEL, AISCENERY(50/200)} | `HR_PSL_QBC` + **QUADBAYER(60)** + IZOOM_QBC ← 哈苏 1× 真 50MP 走这条 |
| 1 | 1.6<zoom<2.7 且 同上前提 | `4X_IZOOM_QBC_QUARTER_FOV` |
| 2 | 2<zoom<2.7 且 pipeline==1 且 hqRawLuxLimiter 且 曝光>66.7 ms | IZOOM |
| 3 | 同上 + 曝光≤66.7 ms + hqRawIsoLimiter + (nightLux 或 drcGain) | IZOOM_QUADBAYER |
| 4 | 同上但 hqRawIsoLimiter==false | HYBRIDRAW + BINNING + `BRACKET_NONE` |
| 5 | 曝光>66.7 ms | HR_PSL + HYBRIDRAW |
| **6** | **hqRawIsoLimiter && hqRawLuxLimiter && (hqRawNightLuxLimiter \|\| hqRawDrcGainLimiter)** | **`HR_PSL_QBC` + QUADBAYER(60)** ← **XPAN 1× 走这条** |
| 7 | 任一 limiter 为 false（或 night+drc 都 false） | HYBRIDRAW(51) + `BRACKET_NONE`(0) |

plan[6] 与 plan[0] 的 planResult 都是 QUADBAYER + HR_PSL_QBC，区别只在**入场条件**：哈苏从 0 号分支
（AI_HIGH_PIXEL）进来走 plan[0]，XPAN 从 3 号分支（captureMode==XPAN_PARALLEL）进来走 plan[6]。
这就是任务书里"两条路为什么都得到 60"的实际含义——**同一个节点、同一套 planResult、两个不同的入场门**。

### 2.3 63 不是 HQRAW 内部的兜底，而是链尾节点

如果 XPAN 进不了 HQRAW，按 `nextMode` 一路向下：

```
PREREQUISITES_HYBRIDRAW ─(child)→ ALGO_HYBRIDRAW_MFNR [19] · cond 不成立（turbo HDR 帧数门）
  → ALGO_HYBRIDRAW_MOON [45]                 · 要 zoom>30，否
  → ALGO_HYBRIDRAW_MASTER_HQRAW_200M [33]    · 要 logicCameraId==4 + 200M 开关，否
  → ALGO_HYBRIDRAW_MASTER_HQRAW [34]         · ★ 补丁后 XPAN 分支没了 → 否
  → ALGO_HYBRIDRAW_MASTER_MODE [30]          · 要 captureMode∈{MASTER,GRMODE}，否
  → ALGO_HYBRIDRAW_DAYTIME_4x [20]           · 要 pipeline==2 且 zoom>12，否
  → ALGO_HR_REAR_50M [21]                    · 要 captureMode==REAR_NORMAL，否
  → ALGO_HYBRIDRAW_DAYTIME_2DOL [22]         · 要 captureMode∈{REAR_NORMAL,GRMODE,REAR_NIGHT,STREET_PARALLEL}，否
  → ALGO_HYBRIDRAW_DAYTIME [23]              · 要 [pipeline∉{1,2} 且 (turboNight 或 AE补偿≠0/全局EV)] 或美食模式，否
  → ALGO_HYBRIDRAW_QBC_NIGHT [24]            · 要 pipeline==2 且 zoom>6，否
  → ALGO_HYBRIDRAW_NIGHT [25]                · condition = null → ★ 命中
       defaultResult: RAW16 / APS_BRACKET_TR_PSL_STATIC(28) / APS_FEATURE_HYBRIDRAW_HDR_SR_BINNING(63) / BINNING
```

**判据（这一条把"63 来自 HQRAW 的 plan[7]"排除掉了）**：plan[7] 给的 bracketMode 是
`APS_BRACKET_NONE`(0)，而设备上 63 那次 Java 判决日志是 `bracket=28`、原生进 `Main1xBinningNightCase95`。
28 只出现在链尾几个 `TR_*` plan 里；对 XPAN 可达、且默认就是这个值的只有 [25]。

## 3. Q2：两次拍摄的运行时输入

| 输入 | 63 那次（00:14，默认路） | 60 那次（00:15，marker 路） | 来源 |
|---|---|---|---|
| `captureMode`（APS） | `xpan_parallel` | `xpan_parallel` | Java `fillDecisionResult` 只在 `mCaptureMode=="xpan_parallel"` 时打日志，两边都打了 |
| `logicCameraId` | 2（主摄） | 2 | 1×、5.0 mm、f/1.8 |
| `zoomRatio` | ≈1.0 | ≈1.0 | XPAN 1× 主摄 |
| ISO / 快门 | 250 / 1/120 | 800 / 1/100 | 成片 EXIF |
| `featureType` 判决 | **63** | **60** | `module.log` |
| `bracketMode` 判决 | **28** | **35** | `module.log` |
| `decideCase` 输入 | `input=15 sensor=1 capture=1 camera=1 lux=302` | `input=0 sensor=3 capture=10 camera=1 lux=328` | 第 22 轮 `*-native.log` |
| `fwkLuxIdx` / `fwkDrcIso` / `currentdrcGain` 实际值 | **未记录** | **未记录** | 需要探针（§9） |
| 四个 `hqRaw*Limiter` 实际值 | 不参与（进不了 HQRAW） | 必须为真（否则 plan[7] 给 51/0） | 由 60 的结果反推 |

**结论**：两次之间真正翻转的**不是任何一列运行时值，而是决策表里那 50 个字节**（XPAN 分支被删）。
运行期数值只决定"进了 HQRAW 之后走 plan[6] 还是 plan[7]"，不决定"进不进 HQRAW"。

## 4. Q3：模块补丁 vs marker，两条路的完整树

| | 默认（补丁生效） | 旧形态：marker `xpan_keep_hqraw` 存在（第 37 轮已删） |
|---|---|---|
| HQRAW 条件 | XPAN 分支被删 → 第 3 支消失 | 原厂条件，第 3 支在 |
| XPAN 是否进 HQRAW | 否 | 是（不看四道门） |
| 后续 | 链尾 [25] `ALGO_HYBRIDRAW_NIGHT` | plan[6]（limiter 真）或 plan[7]（limiter 假） |
| 结果 | **63** / bracket 28 / Case 95 / 8 帧 4096×3072 | **60** / bracket 35 / Case 68 / 4 帧 8192×6144 |
| 成片 | 2912×7872（12.5MP 采集 + 裁切/放大） | 2912×7872（50MP 采集 + 裁切） |

补丁怎么删的（`patchXpanSkipHqraw`，lafa 分支）：

1. 找 buffer 里最后一个 `}` 作为 JSON 结尾；没有 `ALGO_HYBRIDRAW_MASTER_HQRAW` 就直接返回。
2. lafa 上如果文本不是紧凑形态，先跑 `compactDecisionJson`（去字符串外空白）；ODM 多行副本因此也能被处理。
3. 只在这一个节点的 **condition 区间**里删 `"eq2":["captureMode","APS_CAPMODE_XPAN_PARALLEL"],`。
4. 长度只许变短，尾部补空格，返回新 buffer。

离线已复核：ODM 多行副本压紧后从 130,836 B 变成 130,786 B（正好 50 B）；HQRAW 的 `or` 从
`{eq, eq1, eq2, and}` 变成 `{eq, eq1, and}`，其余节点逐条不变（`tools/xpan_tree.py patch/diff`）。

**补丁在设备上确实命中了**：如果字面量没对上（比如键被写成 `eq1`），`patchXpanSkipHqraw` 会 `return false`，
XPAN 就会一直走 HQRAW、一直出 60；而第 30 轮实测默认是 63、marker 才是 60——这本身就是"50 字节确实被删掉"的运行期反证。

**注意**：`patchXpanOfflineMfnr`（marker `xpan_offline_mfnr`，默认关）会从
`PREREQUISITES_HYBRIDRAW` 里也删掉 XPAN，并把 XPAN 塞进 `ALGO_OFFLINE_MFNR`——那条路是 MFNR(3)，
和本文的 60/63 不是同一个实验，测 60/63 时必须确认这个 marker 不在。

## 5. Q4：Case 68 / Case 95 由谁给

- 68/95 不是 APS 决策树的输出，是 **libAlgoProcess 里 `HybridRawImpl::decideCase(metadata, …)` 的返回值**，
  由 featureType + sensorMode + captureMode + lux 决定；模块的探针直接 hook 了这个函数。
- 注册名（第 22 轮从 `configureCaseSets` 读出）：68 = `MainHighPixelCase68`（Quad Bayer 多帧，
  构造 `PhotoMainQuadBayerEV0MF2XThree` + `PhotoMainQuadBayerEV12SF2X`），95 = `Main1xBinningNightCase95`（主摄 1× 分箱夜景）。
- 观测到的一致性：60 → 4 帧 8192×6144 fmt31；63 → 8 帧 4096×3072 fmt11、EV12/EV24 计数 1/1。
- **帧数/格式/bkMode 不是 case 给的，是 plan 给的**：60 的 `HR_PSL_QBC` 计划出 4 帧；63 的
  `HDR_SR_BINNING` 默认多帧（8 帧）再靠 singleAlgo 的 `aps_algo_upscale`(45) 放大到成片尺寸。
  算法 45 只是"12.5MP 采集 + 放大"的副产物，**不能当 60/63 的判据**（任务书 §已知事实 早已写明）。
- **"参考槽 3" 不区分 60/63**：第 5、22、29 轮的 TMC 探针在两条路上读到的参考帧号都是 3，
  它只是固定的合成参考帧索引。
- **未解**：`decideCase` 读到的 `sensorMode` 原生码是 3（60 路）/1（63 路），而决策表里 60 路的 plan[6]
  没写 `sensorMode`（沿用节点默认 BINNING）。两者不是同一个枚举（APS 的 `sensorMode` 表里 BINNING=0、IZOOM_QBC=5）。
  推测引擎按 featureType 反推读出模式（QUADBAYER ⇒ QBC 读出），但**没有证据，留作待验项**。

## 6. Q5：用户开关（第 37 轮形态）

第 32–36 轮曾有「真 50MP 采集（实验）」+ marker `xpan_keep_hqraw` 的单独开关；第 37 轮按 Zeku 要求删除，
现在只剩「放宽真 50MP 成片限制」一个开关（key `xpan_limits_relax`，**默认关**）：

| 件 | 内容 |
|---|---|
| 设置项 | 模块设置「拍摄 → XPAN → 放宽真 50MP 成片限制」；打开后显示 ISO / 亮度 / 夜景亮度 / 反差四滑块（第 12 节） |
| 镜像 | `XpanPort.installCamera` 把四个值写成 `files/jiege/xpan_limits`；**文件存在 = 真 50MP 路径**，不存在 = 默认 63 |
| native | `patchXpanSkipHqraw` 读该文件：有则把 XPAN 入口与 plan[6] 的 XPAN 臂改成用户数值比较；没有/不完整则删掉 XPAN 分支（63） |
| 偏紫修复 | `XpanHalOperationMode` 绑同一个 `xpan_limits` marker，真 50MP 路径会话类型 0x80AC → 0x8001 |
| 生效时机 | **重开相机**：决策表在相机进程启动时解密一次，marker 后建等于没开（第 168 轮踩过） |
| 回滚 | 关开关 → 下次启动自动删 marker；或手动 `rm files/jiege/xpan_limits` + force-stop |

旧的 `xpan_true_50mp` / `xpan_keep_hqraw`、第 33 轮的 limiter 门控与兜底 plan、以及
`tools/xpan_dark_patch_test` 都已随旧开关删除；离线验证改由 `tools/xpan_limits_test/run.sh` 承担。

**验收口径**（第 36 轮实测）：fType 60、bkMode 35、节点 `ALGO_HYBRIDRAW_MASTER_HQRAW`；
亮场 4 帧、ISO 2000 暗场 6 帧。四个值不满足时按场景退回：夜间 63/28、白天 2DOL 61/28。

## 7. 可证伪预测（上机各拍一张就能验）

| # | 预测 | 怎么验 | 如果不成立说明 |
|---|---|---|---|
| P1 | 默认路 63 的 bracket 恒为 **28**（亮场） | 拉 `module.log` 看 `feature=63 bracket=?` | 说明进的是 [23]/[24] 而不是 [25]，链上还有别的入口 |
| P2 | 夜间（`turboRawNightLimiter=1`）时 63 改从 [23] 出，**bracket 变 25**（`TR_ZSL_PSL_STATIC`），fType 仍是 63 | 同上，暗场拍一张 | bracket 不变 → turboNight 没进判决，查 limiter 实际值 |
| P3 | 关掉「放宽」+ 暗场：应为 **63/28**（白天 2DOL 场景可能是 61/28） | 拍一张 + `logcat` 的 `doProcessImages` 行 | 仍是 60/35 → marker 没删；仍是 51/0 → 补丁没命中（看 `xpan HQRAW patched` / `no room` 日志） |
| P4 | 63 与 60 的 `decideCase` 输入仍是 `15/1/1` 与 `0/3/10` | 开 `xpan_raw16_probe` 拍两张 | 数值变了 → 说明还有第三处在改元数据 |

## 8. 还没答的

1. `fwkLuxIdx` / `fwkDrcIso` / `currentdrcGain` 与四个 `hqRaw*Limiter` 的换算阈值仍未取到实际数值
   （公式在 `libAlgoInterface` 的 `ApsPreviewDecisionTree::isoRelatedParameters`，第 166 轮只在真值上验证过
   "`fwkLuxIdx<=300` / `fwkDrcIso<2000`" 这组字面量）。
2. 决策节点名（`mCaseAlgoName`）没有进现有日志，所以本文的节点归属是"静态条件 + bracket 反推"，
   不是设备直读。补一行日志即可闭环（见 §9）。
3. `sensorMode` 原生码 3/1 与 APS 枚举的对应关系（§5 末）。
4. 60 路在 0.9× / 2× / 2.7× 的行为（plan[0]/plan[1] 的 zoom 窗口），本文只覆盖 1×。

## 9. 给下一轮（要手机）的最小探针

在 `XpanRawPipeline.logSensorDecision` 里加一个字段即可（不新建 hook）：

```java
+ " algoName=" + XposedHelpers.getObjectField(result, "mCaseAlgoName")
```

一行就能把"这条判决到底是哪个节点"钉死，配合 `xpan_tree.py state/diff` 的两个 `dec_*.bin`，
Q1/Q3 就从"静态可证"变成"设备直读"。

## 10. 复现（不需要手机）

```bash
cd ~/DSHWorkspace/OmniCam-wt/xpanbisect
CFG=artifacts/x10pro/rom/config/lafa_preview_decision_config.plain.json
PAR=~/DSHWorkspace/OmniCam/artifacts/popframe/decrypted/lafa/oplus_preview_decision_params.json.plain

python3 tools/xpan_tree.py state    $CFG                 # 原厂/marker 形态，还是已被删
python3 tools/xpan_tree.py patch    $CFG                 # 按 native 原样删一次，打印改后条件
python3 tools/xpan_tree.py node     $CFG ALGO_HYBRIDRAW_MASTER_HQRAW --params $PAR
python3 tools/xpan_tree.py simulate $CFG --params $PAR   # 两条路各自的链与判决（含未知输入清单）
python3 tools/xpan_tree.py verify   $CFG --params $PAR   # 回归：stock→60/35、patched→63/28
python3 tools/xpan_tree.py diff     $CFG <设备 dump 的 dec_*.bin>
```

`verify` 的当前输出（第 37 轮实测，旧开关已删除）：

```
ok   原厂条件 + 亮场（60/35）                    ALGO_HYBRIDRAW_MASTER_HQRAW   APS_FEATURE_HYBRIDRAW_QUADBAYER      APS_BRACKET_HR_PSL_QBC
ok   模块默认（删 XPAN 分支）+ 亮场（63/28）       ALGO_HYBRIDRAW_NIGHT          APS_FEATURE_HYBRIDRAW_HDR_SR_BINNING APS_BRACKET_TR_PSL_STATIC
ok   模块默认（删 XPAN 分支）+ 暗场（63/28）       ALGO_HYBRIDRAW_NIGHT          APS_FEATURE_HYBRIDRAW_HDR_SR_BINNING APS_BRACKET_TR_PSL_STATIC
ok   对照组：原厂条件 + 暗场 limiters 不过（51/0）  ALGO_HYBRIDRAW_MASTER_HQRAW   APS_FEATURE_HYBRIDRAW                APS_BRACKET_NONE
```

## 11. 四个阈值的实测值（第 34 轮，运行时插桩）

本机 `ApsPreviewDecision24624::hqRawParameters` 打出的原始行（11:42–11:43，暗场）：

```
currentIsoWithoutDrc: 4633, fwkLuxIdx: 372, currentdrcGain: 2.156590,
hqRawIsoThr: [1550, 1650], hqRawLuxThr: [400, 420], hqRawNightLuxThr: [360, 380],
hqRawDrcGainTrrigger: 1.500000
```

| 阈值 | 值 | 判读 |
|---|---|---|
| `hqRawIsoThr` | **[1550, 1650]** | ISO（去 DRC）上限；成对出现 = 进/出两档，配 `HQRAW_ISO_DELAY_SWITCH` 做迟滞 |
| `hqRawLuxThr` | **[400, 420]** | 亮度指数下限 |
| `hqRawNightLuxThr` | **[360, 380]** | 夜景 lux 下限 |
| `hqRawDrcGainTrrigger` | **1.5** | 反差（drcGain）上限 |

对照：暗场那两帧 ISO 4633 / lux 372 / drcGain 2.16 —— 三条全不过，落 63；亮场（ISO≈1000、lux 更高）
四条全过，走 60。**这就是"多亮才出真 50MP"的准确数字**：ISO ≲1650、lux ≳420、且（lux ≥380 或 drcGain ≤1.5）。

抓取方法见 `artifacts/xpan-purple/round-raw16-34/findings.md`（hook + 把两条 `tbz` 日志守卫改成 nop）。

## 12. 用户自定义阈值：模块开关「放宽真 50MP 成片限制」（XPAN-36）

> 任务书：[xpan-limit-sliders-task.md](xpan-limit-sliders-task.md)（交接新窗口用）。本节记录实现口径与离线验证；
> 上机证据在 artifacts/xpan-purple/round-raw16-36/（findings.md + doProcessImages 日志）。

### 12.1 开关与数据通路

| 件 | 内容 |
|---|---|
| 设置项 | 模块设置 → 拍摄 → XPAN →「放宽真 50MP 成片限制」，key **xpan_limits_relax**，**默认关** |
| 滑块 | **xpan_limit_iso**（400–12800，步进 50，默认 1650）· **xpan_limit_lux**（100–1200，步进 10，默认 420）· **xpan_limit_night**（100–1200，步进 10，默认 380）· **xpan_limit_drc**（0.5–8.0，步进 0.1，默认 1.5；存十分之一，15 = 1.5） |
| 生效条件 | xpan_mode 与 xpan_limits_relax 都开；打开后文件存在 = 真 50MP 路径，关掉 = 默认 63 |
| 镜像 | XpanPort.installCamera 每次相机进程启动写 files/jiege/xpan_limits（纯文本，iso=6400 / lux=300 / night=300 / drc=2.0 四行）；关掉开关就删文件 |
| native | patchXpanSkipHqraw 在解密决策表时读该文件；文件不在/不完整 → 删掉 XPAN 分支（默认 63），不保留旧 limiter 门控 |
| 生效时机 | **重开相机**（决策表启动时解一次） |

### 12.2 单值怎么变成判定

原厂四个门是**成对阈值 + 迟滞**（hqRawIsoThr [1550,1650] 等，配 *_DELAY_SWITCH）。决策表里没有“上一帧状态”
这类变量，所以「放宽」这条路线**不再走 limiter 布尔**，而是直接把用户的一个数写成比较式：

| 滑块 | 判定式 | 默认值 | 原厂对 |
|---|---|---|---|
| ISO | currentIso < X | 1650 | [1550,1650]，取上沿 |
| 亮度 | fwkLuxIdx > X | 420 | [400,420]，取上沿 |
| 夜景亮度 | fwkLuxIdx > X | 380 | [360,380]，取上沿 |
| 反差 | currentdrcGain < X | 1.5 | 单值 1.5，不变 |

**规则：成对阈值只填一个数**——用户看到的 X 就是这一对里的“门限值”，native 用它做单次比较；不再模拟
进/出两档迟滞，所以临界亮度下相邻两张可能在 60/63 之间翻转（默认值仍按原厂上沿取）。反差不配对，直接一个数。

**ISO 为什么用 currentIso 而不是 fwkDrcIso**：currentIsoWithoutDrc 只出现在 APS 的日志/结构体里，
不是决策表变量；配置里能用的 ISO 变量是 currentIso（ALGO_HR_REAR_50M 就在用），它与 currentIsoWithoutDrc
同一口径（sensor ISO × max(1, ISP 增益)，未乘 drc_gain）。fwkDrcIso 是 drc_gain × currentIso，拿它比用户
填的 ISO 会把 DRC 增益算两遍（暗场 2.16 × 4600 ≈ 9936），6400 会误杀，故不用。

### 12.3 只改两处，哈苏保持原样

xpan_limits.h 对 ALGO_HYBRIDRAW_MASTER_HQRAW（multiAlgo.algo[34]）只做两处文本替换：

1. **XPAN 入口分支**（HQRAW condition 的 or 里）：

~~~json
"and3":{"eq":["captureMode","APS_CAPMODE_XPAN_PARALLEL"],
        "and2":{"lt":["currentIso",X],"gt":["fwkLuxIdx",L],
                "or":{"gt":["fwkLuxIdx",N],"lt":["currentdrcGain",D]}}}
~~~

2. **plan[6]**：XPAN 用上面的用户条件；**非 XPAN 仍走原厂 limiter**，所以哈苏超清等从同一条 plan 进来的
   模式结果不变：

~~~json
{"or":{
  "and":{"eq":["captureMode","APS_CAPMODE_XPAN_PARALLEL"],"and2":{用户条件}},
  "and3":{"not_eq":["captureMode","APS_CAPMODE_XPAN_PARALLEL"],
          "eq":["hqRawIsoLimiter",true],"eq1":["hqRawLuxLimiter",true],
          "or":{"eq":["hqRawNightLuxLimiter",true],"eq1":["hqRawDrcGainLimiter",true]}}}}
~~~

非 XPAN 臂用扁平写法，是因为 `and4` 在本机 lafa 决策表里从未出现（`and2` 44 次、`and3` 3 次、
`and4` 0 次）；`and2` 本身在 XPAN 臂已用过，安全。

离线验证：tools/xpan_limits_test/run.sh（编译真的 decision_cond.cpp + xpan_limits.h，跑在真 lafa 决策表上）：
HQRAW 节点之外**前后缀逐字节相等**；plan[0–5]、plan[7]、planResult、defaultResult 逐字段不变；两套阈值
（6400 与默认值）都跑一遍。判定树回归用 tools/xpan_tree.py 的三值求值器复算：

- XPAN 暗场（ISO 4600 / lux 372 / drc 2.16）+ 6400/300/300/2.0 → HQRAW plan[6] 60/35；
- 同场 + 默认值 1650/420/380/1.5 → 链尾 63/28（与现状一致）；
- ISO 7000（超过 6400）/ lux 250（低于 300）→ 63/28；
- 哈苏超清 1×（plan[0]）与 3×（plan[6]）在两份配置下节点/结果相同。

离线尺寸：压紧后 130,836 → 131,192 B（+356 B），buffer 仍是 352,332 B，不会触发“放不下”兜底。

### 12.4 风险与默认口径

- 默认值 = 原厂门槛（ISO 1650 / 亮度 420 / 夜景 380 / 反差 1.5），**不动默认行为**；开关关着时四滑块隐藏、
  marker 删除、native 删掉 XPAN 分支（默认 63）。
- 放宽后可能出现：高光更容易爆、暗部噪点多、快门变慢导致手抖糊片；极端设置（如 ISO 12800 + 亮度 100 +
  反差 8.0）可能出黑片/死白。风险由用户滑块产生，默认不放开。
- 只影响 XPAN；普通照片、哈苏超清、大师等不经过该分支。

### 12.5 上机实测（12-04 15:00，lafa）

测试设置：`xpan_mode=true`、`xpan_limits_relax=true`（当时旧开关还在）；
`xpan_limits = iso 6400 / lux 300 / night 300 / drc 2.0`。判读用 MakerNote + `doProcessImages()`。

| 场景 | EXIF | fType / bk | 节点 / 帧数 |
|---|---|---|---|
| 放宽开 + **默认阈值**，室内偏暗 | ISO 640、1/100 | **61 / 28** | `ALGO_HYBRIDRAW_DAYTIME_2DOL`，10 帧、EV −40 |
| 真 50MP 关（基线） | ISO 250、1/102 | **63 / 28** | `ALGO_HYBRIDRAW_NIGHT` |
| 亮场 + 放宽 6400 | ISO 1000、1/98 | **60 / 35** | `ALGO_HYBRIDRAW_MASTER_HQRAW`，4 帧 |
| 半挡镜头 + 放宽 6400 | **ISO 2000**、1/25 | **60 / 35** | `ALGO_HYBRIDRAW_MASTER_HQRAW`，6 帧 |
| 同一暗场 + 放宽关 | ISO 12800、0.3 s | **63 / 28** | `ALGO_HYBRIDRAW_NIGHT`，8 帧、EV −19/−38 |

- ISO 2000 已超过原厂门 1650；关掉放宽立即回 63/28，A/B 闭环。
- 亮场 4 帧、ISO 2000 6 帧：同一个 plan[6]，帧数由 `ALGO_PARAM_HYBRIDRAW_MASTER_HQRAW`
  在该 ISO/曝光下给，补丁只改 planCondition。
- **对照**：把 ISO 上限压到 400 后，ISO 640 的亮场被挡出 HQRAW，日志落到
  `ALGO_HYBRIDRAW_DAYTIME_2DOL` → fType 61 / bk 28、10 帧、EV 含 −40。说明 ① ISO 滑块生效；
  ② “被挡回去”不一定是 63：白天 2DOL 场景是 61，夜间才是 63。
- **默认阈值不等于“永远 60”**：默认值取原厂上沿（ISO 1650 / lux 420 / 夜景 380 / 反差 1.5），
  室内偏暗（lux < 420）时会被挡回去——白天落 61/28（2DOL）、夜里落 63/28。想更暗也出 60，
  就把 lux / night 调低（第 36 轮实测 300/300 即可）。第 37 轮同场景实测：默认值 61/28（ISO 640），
  改 6400/300/300/2.0 后 60/35（HQRAW、4 帧）。
- 本机专业模式 ISO 最高只能到 3200，任务书里的 ISO≈4600 场景不可达；2000 > 1650 已足以证明
  放宽 ISO 门有效，6400 是滑块允许的上限、不是必须打满。

### 12.6 一句话结论（给 Zeku）

**把 ISO 滑块放到 6400，本机实测 ISO 2000（1/25）仍出真 50MP（fType 60 / bkMode 35 /
`ALGO_HYBRIDRAW_MASTER_HQRAW`）；同场景关掉「放宽」立刻回 63/28。**
还要同时把亮度/夜景亮度降到当前场景之下、反差抬到当前光比之上，否则仍会按另外三条门退回
（白天可能是 61/28 的 2DOL 节点，夜里是 63/28）。
