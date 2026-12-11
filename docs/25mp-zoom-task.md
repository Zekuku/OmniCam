# 任务书：普通照片 0.6×–6× 全焦段 25MP（第 214 轮后续）

> **状态：已叫停（Zeku 2026-11-30）。** Q0 已证伪（三颗后摄都没有 ~26MP 读出面），且 Zeku 决定「真 25MP 必须在普通照片模式里做，当前看来太困难，先不做」。
> 现有 1×/3× 的放大 25MP 保持不动。以下内容只作历史记录，不要再按它开工。
> 后续方向转为「哈苏超清里强制真 50MP（fType 60）」，见 HANDOFF 第 216 轮。

> 交给新窗口执行。开工前先按 AGENTS.md 走：读 AGENTS.md → `git status --short` → `docs/HANDOFF.md` §0 与最后两轮（第 214、215 轮）。
> 本任务书里的"已查实"部分是**当轮用配置和真机证据核过的**，可以直接引用；"未知"部分必须自己验，别靠推断下结论。

> **⚠️ 2026-11-30 更新：Q0 已经由第 215 轮做完并判死。**
> `dumpsys media.camera` 的 `SensorModeTable` / `availableRawSizes` 显示三颗后摄**都没有 ~26MP 读出面**
> （主摄最大 8192×6144、超广 4096×3072、长焦 16384×12288）。
> 按下面 §4 的停止条件表，**本任务到此为止，不再往下做**：真 25M 读出在本机不成立，
> 保留现状（1×/3× 的放大 25MP）。这份文档保留作依据，不要再据此开新工。

## 0. 一句话

lafa（realme GT8 Pro / RMX5200）现在只有「普通照片 + 超清优先」在 **1×/3×** 出 25MP，而且是 **12.5MP 读出 + APS 放大**。
本任务只做一件事：**把 0.6×–6× 的"真 25M 读出"（FULL_QBC）接起来**。

**Zeku 2026-11-30 定的口径（硬性，写死）：**
- **不做**「50MP 真读出 → 缩到 25MP」冒充 25M。缩图产物不算成果。
- **不做**「任意焦段都出 5888×4416 尺寸的放大图」——那是现成放大链的延伸，画质不涨，不是这次要的东西。
- **如果 Q0 证明这颗传感器没有 ~26MP 的读出面 → 直接停，保留现状**（只有 1×/3× 的放大 25MP），
  把结论写进 HANDOFF，不要继续试别的凑法。
- **先用最小实验证伪，再动手移植**——不要一上来就抄 8 个节点。

## 1. 已查实（第 214 轮，已上机验收，不要重做）

- 25MP 不是模式：相机设置开「超清优先」→ App 把 `KEY_CAPTURE_RESOLUTION_FORMAT` 置 `"high"` → `full_bining_qbc_open` 为 true →
  决策配置 `/odm/etc/camera/config/oplus_camera_preview_decision_config.json` 里 `mode == "ALGO_HR_REAR_50M"` 的节点逐条判定 →
  全过走 `APS_BRACKET_HR_PSL_QBC` / `APS_FEATURE_HYBRIDRAW_QUADBAYER` / `APS_SENSOR_MODE_2DOL`，输出尺寸取
  `com.oplus.main.full.qbc.output.sizes`（4:3 = 5888×4416）。
- 该文件在 /odm 上是**密文**（`01 01` 头，AES-ECB，key 在 `libOplusSecurity.so` 0x7AB）；调色盘开着时被 palette.sh 换成明文。
- 第 214 轮做的通道（**本任务直接复用，不要另造**）：
  - `lafa-port/.../hook/unlock25mp/Unlock25mp.java`：开关打开时按用户滑块（ISO / 快门）生成放宽版决策配置副本到
    `files/jiege/unlock25mp/oplus_camera_preview_decision_config.json`，带 json 解析 + 写盘自检 + md5 日志；
    读 ODM 前会先删 marker，避免读到自己的副本（第 214 轮踩过的自引用坑）。
  - `lafa-port/app/src/main/cpp/unlock25mp.cpp`：marker `enabled` 存在时把 ODM 路径的 open() 重定向到副本；命中后往
    `files/jiege/native_probe.log` 打一行 "25MP decision config served"。
  - `tools/patch_25mp_decision.py`：离线同一套规则的对照表/产物，review 用。
- 已验收的放宽边界（**红线，别动**）：保留 `captureMode==APS_CAPMODE_REAR_NORMAL`、`full_bining_qbc_open==true`、`sizeMode==0`、
  `currentPipeline!=0`、`mLimitedQBC==0`、`under_water_status==false`；焦段窗口只放宽不删：
  **1× = 0.9999–1.05，3× = 2.95–3.05，2× 故意不命中**（第 214 轮实测：2× 命中会出 8192×6144 的 50MP 放大且取景错位）。
- 真机数据（同一位置、同一场景）：开关开 ISO 12800/快门 1000ms → 4416×5888；开关开 ISO 2000/70ms → 3072×4096；开关关 → 3072×4096。

## 2. 本轮查到的对照（**关键新证据**）

### 2.1 Muse（PMA110 / Find X9 Ultra）确实做了全焦段 25M

`artifacts/pma110/rom/oplus_camera_preview_decision_config.plain.json` 的 `multiAlgo` 共 216 个节点，其中 **8 个带 "25M"**：

| 节点 | 焦段/镜头 | featureType | sensorMode |
|---|---|---|---|
| ALGO_HR_REAR_W1X-2X_25M_DCG_3EXP | main 1×–2×（`egt zoomRatio 1.0 / lt 2.0`，`currentPipeline==1`） | APS_FEATURE_HYBRIDRAW_3EXP_FULL_QBC | APS_SENSOR_MODE_3EXP_DCG_VL |
| ALGO_HR_REAR_W1X-2X_25M_DCG | main 1×–2× | APS_FEATURE_HYBRIDRAW_2EXP_DCG_FULL_QBC | APS_SENSOR_MODE_DCG |
| ALGO_HR_REAR_UW0P6X-1X_25M_2DOL | UW 0.6×–1×（`currentPipeline==0`） | APS_FEATURE_HYBRIDRAW_2EXP_DCG_FULL_QBC（plan 可切 2EXP_FULL_QBC/2DOL） | APS_SENSOR_MODE_DCG |
| ALGO_HR_REAR_T3X-6X_25M_2DOL | tele 3×–6×（`currentPipeline==2`，`egt 3.0 / lt 6.0`） | APS_FEATURE_HYBRIDRAW_2EXP_FULL_QBC | APS_SENSOR_MODE_2DOL |
| ALGO_HR_HP_W1XF_DCG_VL_25M / HP_W1XF_DCG_25M / HP_UW0P6XF_25M / HP_T3XF_25M | 哈苏超清 HP 的 25M 变体（`isHighPixel25MScene` 门控） | 各种 FULL_QBC | 各种 DCG/2DOL |

- 这些节点的 `bracketMode` 统一是 **`APS_BRACKET_TR_ZSL_PSL_STATIC`**（lafa 用的是 `APS_BRACKET_HR_PSL_QBC`）。
- 全部要求 `isHighPixel25MScene == true`、`isSupportHR2Dol/sensorSupportDcg(VL)`、`isLimitedQBC == 0`、`captureNumsOf25M < N`、
  `quickShotNumWithFullQBC < N`、`thermalLevel < 9`、`paramsHolder->defer_job_amount < 200` 等。
- Muse 的尺寸表是**每颗镜头一张**：
  `com.oplus.main.full.qbc.output.sizes = 6120x4596…`、`ultra.wide / tele / ultra.tele = 5888x4416…`。

### 2.2 lafa 现在完全没有这一层

- `multiAlgo` 只有 46 个节点，**"25M" 命中 0 个**；唯一相关的是 `ALGO_HR_REAR_50M`（就是第 214 轮放宽的那个）。
- 尺寸表**只有 main 一张**：`com.oplus.main.full.qbc.output.sizes = 5888x4416x5888x3312x5888x2716x5888x2176x4416x4416`；
  **没有** `tele.full.qbc.output.sizes`、`ultra.wide.full.qbc.output.sizes`、`ultra.tele.full.qbc.output.sizes`。
  `com.oplus.high.picturesize = 8192x6144`（就是 50MP 放大那条的尺寸）。

### 2.3 实现层的正反证据（**决定成败**）

- 正向：lafa 的 `libAlgoInterface.so` 里能找到 25M 专用参数名 `isHighPixel25MScene` / `captureNumsOf25M` /
  `quickShotNumWithFullQBC` / `isLimitedQBC` → 参数提供者存在，说明代码分支不是完全没有。
- 正向：lafa 的决策词表（`oplus_preview_decision_params.json`，解密后）里已有
  `APS_SENSOR_MODE_FULL_QBC` / `APS_SENSOR_MODE_DCG` / `APS_SENSOR_MODE_3EXP_DCG_VL` / `APS_FEATURE_HYBRIDRAW_3EXP_FULL_QBC`。
- 反向：lafa 的 lib 里**搜不到** `APS_FEATURE_HYBRIDRAW_*` / `APS_BRACKET_*` / `APS_SENSOR_MODE_*` 这些枚举字符串（Muse 的也得去 lib 外找）；
  词表里**缺** `APS_FEATURE_HYBRIDRAW_2EXP_FULL_QBC`、`APS_FEATURE_HYBRIDRAW_2EXP_DCG_FULL_QBC`、`APS_BRACKET_TR_ZSL_PSL_STATIC`
  （Muse 三个 REAR 节点都用到）。所以"照抄节点"很可能卡在解析/枚举这一层。

## 3. 必须先回答的三个问题（按顺序，先用最小实验）

**Q0（最硬的前提）：这颗传感器到底有没有 ~26MP 的读出面？**
如果传感器只有 200M / 50M / 12.5M 三档（lafa 的配置里正好是 `200m.supported.picturesize=16384x12288`、
`raw10.high.picture.size=8192x6144`、默认流 4096x3072 这三档），那"真 25M 读出"在硬件层就不存在，
路线 A 直接判死，只能走"50M 真读出 → 缩到 25M"或路线 B。
查法（都是只读）：
1. `dumpsys media.camera` 里 `org.quic.camera2.sensormode.info.SensorModeTable`（主摄 int32[128]）——按 Qualcomm 的
   sensor mode 表解析出宽/高/bpp/类型，看有没有 5888×4416 或 5792×4344 这一档；
2. `android.scaler.availableRawSizes` / `availableStreamConfigurationsMaximumResolution` 看最大读出面；
3. `oplus_camera_aps_config`（AES 解密后）里是否列出 QBC 的 sensor mode 名。
**这一条不过，Q1/Q2 不用做。**

**Q1：决策树怎么解析 featureType / bracketMode / sensorMode？**
枚举是字符串→ID 的映射表（在哪张表/哪个函数）？如果是"词表外直接拒绝"，那 Q2 之前就得先确认能不能扩表。
方法：REA 打开 `/odm/lib64/libAlgoInterface.so`（79 MB），找解析 `multiAlgo/algo/algoResult/defaultResult` 的函数；
对照 lafa 与 Muse 的 `oplus_preview_decision_params.json` 词表差异。

**Q2：lafa 的 APS 到底有没有 FULL_QBC 25M 采集实现？**
有参数字符串 ≠ 有采集路径。判据：把 Muse 的 `ALGO_HR_REAR_T3X-6X_25M_2DOL` 按 lafa 参数名改写后只加这一条，
看 ①解析器是否接受（相机是否还能正常拍）、②3× 成片是否从 12.5MP 变成 25MP（尺寸 + 频谱）、③是否崩。
- 若"节点被忽略/成片仍 12.5MP" → 实现层缺失，转路线 B 或考虑投 Muse 的 libAlgoInterface（重量级，先报 Zeku）。
- 若"崩/黑片" → 记录 tombstone，说明管道缺节点依赖，同样别硬上。

**Q3：输出尺寸从哪来？**
Muse 每个镜头一张 qbc 尺寸表，lafa 只有 main。若 Q2 通过，还必须确认 tele/UW 的 25M 尺寸从哪读：
补 `oplus_camera_config` 的 `tele.full.qbc.output.sizes` 等键？还是 App 侧 `CommonCapMode.p9` 有别的分支？
注意 `oplus_camera_config` 也被 palette.sh 挂载（我们第 214 轮只重定向了决策配置），补键要么扩展 staging，要么走白名单。

## 4. 唯一路线 + 停止条件

**唯一路线：移植 Muse 的 25M 节点（真 FULL_QBC 采集）**
1. 只挑普通照片的三条 REAR 节点，从 tele 3×–6× 开始（一条）。
2. 参数名按 lafa 的节点体系改写（lafa 用 `paramsHolder->...` / `oplusMeta->...` 与 `mLimitedQBC` 等；Muse 用 `isLimitedQBC`）。
3. 复用第 214 轮 staging 通道投放（**不要写 /odm**）：扩 `tools/patch_25mp_decision.py` 生成节点，Java 侧同步同一套规则。
4. 每次只加一条节点、只开一个焦段，force-stop 相机后验。

**停止条件（按顺序判，命中任一条就停并写 HANDOFF）：**

| 判据 | 结论 |
|---|---|
| Q0：HAL 的 `SensorModeTable` / `availableRawSizes` 里没有 ~26MP 读出面 | **停。** 硬件没有这一档，保留现状（1×/3× 放大 25MP）。不做 50M 缩图、不做全焦段放大图。 |
| Q1：决策解析器拒绝 `FULL_QBC` 相关枚举，且无法在不换库的前提下扩表 | **停。** 保留现状；把"是否投 Muse 的 `libAlgoInterface`"作为选项报 Zeku 决定，不自行开工。 |
| Q2：节点被接受但成片仍是 12.5MP / 崩 / 黑片 | **停。** 记录尺寸、tombstone、频谱证据；保留现状。 |
| 全部通过，且成片是"真 25M"（频谱判据） | 按 §6 逐档验收。 |

> 换句话说：**这个任务的成功标准是"真 25M"，失败时默认动作是"什么都不改"。**
> 任何"看起来像 25MP"的替代品（放大图、50M 缩图）都不算通过。

## 5. 工程约束与已知坑

- 相机进程的 logcat 看不到（第 214 轮实证），诊断一律走 `hookProbe` → `files/jiege/native_probe.log`。
- Java 侧 staging 读 ODM 前必须先删 marker，否则读到自己的副本（`missing eq111`）。
- 决策配置节点**按 mode 名找，不写死下标**；删/改条件只动整个键值对，不重新编号。
- `oplus_camera_preview_decision_config.json` 是 palette 三件套之一；palette 开/关时 ODM 上是明文/密文两种形态，两条都要覆盖（第 214 轮已验证）。
- 相机 UI 导航（切模式、点快门、改「超清优先」）交给 Zeku；租约走 `tools/phone.sh`（`acquire`/`run`/`release`）。
- 另一个窗口可能同时在用这台机器：装包前先 `tools/phone.sh status`。

## 6. 验收（**只有 §4 全部通过才做**；否则做完 Q0 就停）

| 焦段 | 期望 | 记录项 |
|---|---|---|
| 0.6×（UW） | 25MP 尺寸 且取景一致 | 尺寸、是否崩溃、画面是否正常 |
| 1× | 保持现在的 5888×4416（回归） | 同上 |
| 2× | 保持 12.5MP（第 214 轮的红线） | 同上 |
| 3×（tele） | 25MP 尺寸 且取景一致 | 尺寸、是否崩溃 |
| 4.5× / 6×（tele 数码） | 25MP 尺寸 且取景一致 | 尺寸、取景是否与取景框吻合 |
| 真/假 25M | 频谱判据 | 高频段（0.6–0.9 Nyquist）是否仍平（平=放大），见 §7 |

**"真 25MP"判据**（第 214 轮用的方法，可复用）：取成片中心 1024×1024，算径向功率谱；
真读出会一路衰减（12.5MP 参考：0.6/0.8/0.9 Nyquist = −6.4/−17.2/−20.3 dB），放大图会平（−4.0/−6.7/−7.9 dB）。

## 7. 证据与工具位置

| 内容 | 路径 |
|---|---|
| Muse 决策配置（明文，216 节点，8 个 25M） | `artifacts/pma110/rom/oplus_camera_preview_decision_config.plain.json` |
| Muse 尺寸表 | `artifacts/pma110/rom/oplus_camera_config.plain.json` |
| Muse 决策词表 | `artifacts/pma110/rom/oplus_preview_decision_params.plain.json` |
| lafa 决策明文 | `artifacts/popframe/decrypted/lafa/oplus_camera_preview_decision_config.json.plain` |
| lafa 尺寸/词表（解密后） | `artifacts/25mp-decision/tmp/params.dec`（由 `lafa-decision-params.json` 解密） |
| 第 214 轮产物与脚本 | `artifacts/25mp-decision/tmp/`（`muse_nodes.py` / `muse_modes.py` / `jsize.py`） |
| 离线规则 | `tools/patch_25mp_decision.py` |
| 官方解密器 | `tools/rom/oplus_decrypt.py`（或本任务书同款 AES-ECB，key 取 `libOplusSecurity.so` 0x7AB） |

## 8. 红线

- 不动第 214 轮已验收的 25MP：1×/3× 的放宽、2× 的回退窗口（0.9999–1.05 / 2.95–3.05）、滑块语义。
- 不写 /odm，不重建 palette 三件套挂载。
- 不把"能出 5888×4416"当成"真 25MP"。
- **不许**用「50MP 缩到 25MP」代替 25M 读出（Zeku 2026-11-30 明确否掉）。
- **不许**把"任意焦段出 25MP 尺寸放大图"当成果；拿不到真读出就保留现状，只写结论不改代码。
- 收工必须写 `docs/HANDOFF.md` 新的一轮（时间/现象/根因/改法/验证数据/设备状态）。
