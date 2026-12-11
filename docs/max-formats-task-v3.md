# 大师 RAW MAX 三步任务书 v3（交接新窗口）

> **目标机**：realme GT8 Pro（RMX5200 / lafa），相机 7.006.120，Android 17
> **参考机**：OPPO Find X9 Ultra（PMA110）、Find X10 Pro Max（PMX110）
> **建立**：2026-11-26　**作者**：上一窗口（已暂停的 maxfmt 实验 + 后续取证）
> **状态**：两个 MAX 目前**关闭**（菜单隐藏）；本任务书是**重新开工**的执行书。

---

## 0. 目标与验收

| 格式 | 菜单值 | 验收标准 |
|---|---|---|
| RAW MAX | `hq_raw` | 大师「格式」出现 **RAW MAX**；按快门不崩；出 **8192×6144** DNG（TIFF SubIFD 可解析、有 ColorMatrix/AsShotNeutral、不偏粉） |
| JPG MAX | `jpg_max` | 出现 **JPG MAX**；出约 8192×6144 JPG；颜色正常 |

**硬性回归（不许破坏）**：大师普通 RAW（12MP DNG）、大师 JPG 的 0.9×/2.7× 切镜、GR 模式原样可用。

---

## 1. 先读这一节：之前为什么失败（结论已订正）

**旧结论（作废）**：「lafa 固件不支持 50MP RAW，这条路物理不通。」
**现结论**：**本机明确支持 50MP**，证据：

1. GR 模式 RAW MAX 实测出 **8192×6144 DNG**（`/sdcard/DCIM/Camera` 里现有 4 张 62–76 MB 的 DNG，TIFF SubIFD = 8192×6144、16bit CFA、WhiteLevel 65535）。
2. 硬件配置里写着 50MP：`CameraHWConfiguration.config` 的 `[OemSupportedCustomRAWFullSizes]`（8192;6144）、`[SupportedQCFAImageSizeslafamain]`（8192;6144 full size）、`[UHPRawSize]`、`com.zeku.camera2tool[8..11] = 0x9003 # quad(50M) 8192x6144`。
3. 参考机与 GR 的用例写法一致，只有 lafa 的 `professional_hqraw_case` 写错（见 §2.1）。

**已证实的失败点（仍然成立，别重复踩）**：

| 轮次 | 做法 | 结果 |
|---|---|---|
| 第 82 轮 | 三摄 × 8192 RAW16（`raw16_output`） | OEM `ForwardDeterminConfigInfo` 无 deterministic config → SIGABRT |
| 第 142 轮 | 换单摄三条流（仍是 `raw16_output`） | 仍在 `GetFreeHolder` SIGABRT |
| 第 154–156 轮 | 探针实测 JPG MAX 的 APS `featureType` | = **3**，不是 60/64 → 8192 流被 `needAddToTarget` 门控挡掉，请求里没有 picture 流 |
| 第 156 轮 | 给用例补一条 YUV `capture` 流 | 不崩了，但只出 3072×4096（12.6MP） |
| 第 157 轮 | 强制 8192 RAW16 进**预览**请求 | 预览阶段就崩 |
| 第 158 轮 | 只在**拍摄阶段**放行 8192 RAW16 | 不崩但 `metadata arrived: false`，底层不产帧 |

**最关键的一条新证据（2026-11-26 取证）**：GR 的 RAW MAX **不是永远 50MP**，它按进光量自动降档——

| GR 样本 | ISO | 输出 |
|---|---|---|
| 11-26 17:48 / 18:16:33、11-25 20:08 / 20:56 | 640 / 640 / 800 / 800 | **8192×6144**（内部 fType=60） |
| 11-26 18:11 / 18:16:43 | 1000 / 1000 | 4096×3072（内部 fType=51） |

⇒ **验收 50MP 必须在 ISO ≤ 800 的亮环境下拍**，暗处拍出来是 12MP 不代表失败。
机制：`libAlgoInterface.so` 的 `ApsPreviewDecision*::hqRawParameters` 用 `currentIsoWithoutDrc` / `fwkLuxIdx` / `currentdrcGain` + `hqRawIsoThr/hqRawLuxThr` 判，且有 `HQRAW_ISO_DELAY_SWITCH` 等迟滞。
详见 `artifacts/max-verify/gr-rawmax-50mp-vs-12mp.md`。

---

## 2. 三个必须先搞懂的事实

### 2.1 用例（usecase）的流声明差异

| 流 | GR（本机原厂） | PMX110 | PMA110 | lafa 大师 MAX（现状） |
|---|---|---|---|---|
| capture_meta | var_camera | 无 | var_camera | rear_sat |
| preview | var_camera | rear_sat | rear_sat | rear_sat |
| capture_raw10_fullsize | var_camera | 三摄各一条 | 四摄各一条 | **无** |
| raw_output | rear_main | 三摄各一条 | 四摄各一条 | **无** |
| raw16_output | **无** | **无** | **无** | **rear_main + wide + tele** |

结论：**只有 lafa 用 `raw16_output` 直接从 sensor 要 8192 成品**；GR 与两台参考机都是「RAW10 全尺寸采集 + raw_output 出厂」。

### 2.2 RAW10 采集为什么能出 RAW16 文件

SDK（`BaseMode.getSurfaceFormatBySurfaceType`，本机与 PMX110 逐字节一致）：
- `capture_raw10_fullsize / _dol / _3dol / capture_fullsize` → **37（RAW10）**
- `raw_output` → 默认 37；本机 `com.oplus.capture.surface.decision.support=1`，改走 `getRawFormat()`
- `getRawFormat()`：仅当 `com.oplus.capture.with.raw10=true` 且模式属专业/夜景/街拍等才给 37；**本机与 PMA110 都没有这个 tag（默认 false）→ 返回 32（RAW16）**
- `raw16_output / capture_raw16_cs` → 32

⇒ 补上 RAW10 采集流后，**输出格式自动就是 RAW16**，不用手工指定。

### 2.3 featureType 是从「整块结果」来的，不能单改数字

APS 决策表里每条节点给一整块 `algoResult`：`ApsRequestFormat + featureType + sensorMode + bracketMode + algoList`。
本机历史已证：**只替换整块才生效**（第 58 轮把 `ALGO_OFFLINE_MFNR` 的整块换成 2DOL 块后，`featureType` 由 3 → 61）。
观测到的实际值：`3`=普通混合 RAW、`51`=GR 12MP 档、`60`=GR 50MP 档（QUADBAYER）、`61`=双曝光、`67`=专业单帧（大师 12MP RAW）。
**不要**只把 featureType 写成 60/64——sensorMode 仍是 BINNING 会自相矛盾。

---

## 3. Stage 1：把大师 HQRAW 用例改成 GR 的写法（先做，风险最低）

**单变量**：只改用例流声明，不动代码、不动决策表、不动 capmode。

### 3.1 改什么

取**当前设备上生效的那份**（现在是 `2c6e7002…`，来自 `module/lafa_look/payload/xpan/camera_unit_config`），只替换 `usecase_info.professional_hqraw_case` 为：

```json
[
  {"capture_meta": "var_camera"},
  {"preview": "var_camera"},
  {"capture_raw10_fullsize": "var_camera"},
  {"raw_output": "rear_main"}
]
```

其余所有 key 一字不动。diff 必须只有这一个用例变化。

> 备选（若 var_camera 建流失败）：照抄 PMX110 的三摄版 `capture_raw10_fullsize ×3 + raw_output ×3`，但**先试单摄**。

### 3.2 怎么挂（不写系统分区）

```bash
tools/phone.sh status                       # 先看手机有没有被别的窗口占
tools/phone.sh acquire --purpose "MAX Stage1 用例"
tools/phone.sh adb push <新文件> /data/adb/pop/camera_unit_config_max_v3
tools/phone.sh adb shell "su -c 'mount --bind /data/adb/pop/camera_unit_config_max_v3 /odm/etc/camera/config/camera_unit_config'"
tools/phone.sh adb shell "su -c 'md5sum /proc/$(pidof vendor.qti.camera.provider-service_64)/root/odm/etc/camera/config/camera_unit_config'"
# provider 命名空间里 md5 == 新文件 → 生效
tools/phone.sh adb shell "su -c 'am force-stop com.oplus.camera'"
tools/phone.sh release
```

**回滚**：`umount /odm/etc/camera/config/camera_unit_config` → 核对回 `2c6e7002…` → 重启相机。

### 3.3 判据（先只读探针，不按快门也能测）

复用 `codex/maxfmt` 分支上的 `MasterMaxProbe`（marker `master_max_probe`，只读，记录 `mAddTargetSurfaces` 的 usage/format/尺寸 + APS featureType）。

| 看到什么 | 结论 |
|---|---|
| 进 MAX 预览不崩，探针里出现 `capture_raw10_fullsize` 对应的 surface | 用例生效，进 Stage 2 |
| 预览就崩（SIGABRT） | 该流组合本机建不出，回滚并记录栈，考虑三摄版或转 Stage 3 |
| 不崩但探针里没有全尺寸 surface | APS 没要（featureType 不是 60 族）→ 直接进 Stage 2 |

---

## 4. Stage 2：把 APS 决策结果整段换成参考机 HQRAW 那一块

**前提**：Stage 1 已生效（流已在用例里，只是 APS 不给）。

### 4.1 打哪里

`lafa-port/app/src/main/cpp/natural_mode.cpp` 已有现成机制：
- `hookDecryptBuff()`（约 863 行）是决策表解密后的钩子点；
- `patchXpanSkipHqraw()`（约 845 行）已经在改 `ALGO_HYBRIDRAW_MASTER_HQRAW` 这个节点，可照它写；
- `patchMasterHdrCase()`（约 561 行）是「整块替换 algoResult」的现成范例。

### 4.2 换成什么

把 `ALGO_HYBRIDRAW_MASTER_HQRAW` 的 `algoResult` 整块换成参考机 HQRAW 的默认结果。两个候选（一次只试一个）：

- **A（PMX110 风格）**：`RAW16 / APS_FEATURE_HYBRIDRAW_2EXP / APS_SENSOR_MODE_2DOL / APS_BRACKET_NONE / [APS_ALGO_HYBRIDRAW]`
- **B（PMA110 风格，50MP 更像这个）**：`RAW10 / APS_FEATURE_HYBRIDRAW_QUADBAYER / APS_SENSOR_MODE_2DOL（或 QBC）/ APS_BRACKET_HR_PSL_QBC / [APS_ALGO_HYBRIDRAW]`

> 注：`ALGO_HYBRIDRAW_MASTER_MODE`(algo[30]) 的所有 plan 都是 BINNING/2DOL/IZOOM，**没有 QBC 50MP 分支**，所以 50MP 只能从 HQRAW 节点出。

### 4.3 纪律

- marker 门控（如 `files/jiege/master_max_hqraw_case`），默认关；
- **整块替换，不改单字段**；
- 不碰 `BaseMode.la()` 的 `super_raw` 映射、不碰 `ApsDataConvert.getApsModeName`（已验收大师 RAW 的实现）；
- **不要**把 capmode 强改 33（历史上出过 `master pipeline null` + 常数场）。

### 4.4 判据

| 探针看到 | 结论 |
|---|---|
| featureType 落 60 族、sensorMode 变 QBC/2DOL | 决策对了 → 按快门看能不能出片 |
| featureType 仍是 3/67 | 块没生效（节点没被选中）→ 回查是不是 capmode 不是 MASTER/GRMODE，或节点索引不同 |
| 崩 | 回滚，看崩溃栈是 `ForwardDeterminConfigInfo`（HAL 建不出配置）还是 `GetFreeHolder`（元数据） |

---

## 5. Stage 3：HAL 兜底（前两步都过不去时才做）

若决策正确、用例正确、REQUEST 里也有 8192 流，但 HAL 仍建不出 deterministic config / 不产帧：
- 转去借本机**已验收的 25MP 高像素链**（`high_pixel_mode` / `ai_high_pixel_case`，配置里确有 8192），评估让 MAX 复用该链输出 50MP；
- 或接受「RAW MAX = 12MP」并明确告知用户，同时保留 JPG MAX 走 YUV 通路（第 156 轮已验证可出 12.6MP）。

---

## 6. 红线（违反会白跑一轮或变砖）

1. 不碰已验收路径：`BaseMode.la()` super_raw 映射、`ApsDataConvert.getApsModeName`、SAT 开关、`calculateFinalSize`、`PopPreviewSplit`。
2. 不换 HAL 库（`camera.oemlayer*.so` 等），不改系统分区实体文件；一律 bind mount / marker。
3. 一次只动一个变量；崩了先回滚再看日志，别连续重启。
4. 上机必须借 `tools/phone.sh` 租约，相机一停就还。
5. 调试探针默认关，验收后删干净并写进 HANDOFF。
6. 手机当前装的是**别的窗口**的 APK（`ea22daad…`，x8-m9-trial）。装包前先 `tools/phone.sh status`，别覆盖别人的实验。

---

## 7. 命令与文件索引

```bash
tools/phone.sh status | acquire --purpose "..." | release
tools/phone.sh adb shell "su -c 'dumpsys media.camera'" | grep -i raw
tools/wt.sh add maxv3 && tools/wt.sh build maxv3 && tools/wt.sh install maxv3
```

| 内容 | 路径 |
|---|---|
| 大师开关 / tagValue / 版本号 | `lafa-port/app/src/main/java/local/jiege/hook/mastermode/MasterModeUnlock.java` |
| 只读探针（分支上） | `codex/maxfmt` 的 `mastermode/MasterMaxProbe.java`、`MasterMaxForceRaw16.java` |
| 决策表补丁 | `lafa-port/app/src/main/cpp/natural_mode.cpp`（`hookDecryptBuff` / `patchMasterHdrCase` / `patchXpanSkipHqraw`） |
| 当前设备用例（md5 2c6e7002） | `module/lafa_look/payload/xpan/camera_unit_config` |
| 原厂用例（单摄基准） | `artifacts/halcompare/lafa_camera_unit_config.json` |
| 决策表（明文） | `artifacts/x10pro/rom/config/lafa_preview_decision_config.plain.json` |
| HAL 配置 | `artifacts/max-camx-settings/cfg/CameraHWConfiguration.config` |
| 参考机用例 | `artifacts/x10pro/rom/config/camera_unit_config`、`artifacts/pma110/rom/camera_unit_config` |
| 50MP vs 12MP 取证 | `artifacts/max-verify/gr-rawmax-50mp-vs-12mp.md` |
| 历史失败全记录 | `docs/HANDOFF.md` 第 82、141–159 轮；`docs/max-meta-failure-report.md` |

---

## 8. 交接第一步 checklist

1. 读 `AGENTS.md` → 本文件 → `docs/HANDOFF.md` §0 与最后两轮。
2. `git status --short` + `tools/phone.sh status`（确认手机归属）。
3. **先只读复现一个基线**：亮环境下用原厂 GR 拍一张 RAW MAX，确认本机能出 8192×6144（这就是"标准答案"）。
4. 然后做 Stage 1，判据见 §3.3。
5. 每步结论写进 HANDOFF；失败也要写（写清排除了什么）。

**如果只能做一件事**：先做 §8.3 的 GR 基线。有了标准答案，后面每一步都能对照着看，不至于又一次在暗光里拍到 12MP 就误判"没做成"。
