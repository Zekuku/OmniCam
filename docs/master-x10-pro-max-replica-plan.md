# 大师模式 1:1 复刻 Find X10 Pro Max —— L3 规格 · 定稿（A1/B1 已批准，另一窗口执行）

> 2026-12-06 · 只读调查与方案定稿 · **A1/B1 已由 Zeku 批准；本窗口仅做调查与方案，不实施、不编译、不上机、不改代码/挂载；执行交另一窗口**
> 证据等级：🟢 真机实测 / 🟡 静态反编译或配置 / 🔴 推断（未验证）
> 一句话：**大师不是新模式，是把本机「专业模式」原厂那套入口、界面、参数、格式和风格，按 X10 的规则打开；拍照链路用 GT8 Pro 自己的节点，不硬搬 X10 硬件专属节点。**

## 0. 给 Zeku 的三句话

1. **做完是什么样**：相机里出现「大师」入口，点进去是原厂大师界面（Auto/Pro、ISO/快门/EV/AF-MF/WB、影调/滤镜/预设），格式按 JPG → RAW → JPG MAX/RAW MAX 分阶段开放；关掉大师，专业模式恢复原样。
2. **最难在哪**：入口和界面本机原厂就有，难的是让本机 HAL 按 X10 的方式把「大师」这一拍走完，尤其是 RAW 和 MAX；历史已经证明硬改枚举/用例/流表会崩。
3. **已拍板 A1/B1**：纯净原厂 1:1；原生 RAW/MAX 不通即封档；本窗口只交付方案，另一窗口从 M0 继续。

---

## 1. 做完之后，你会在相机里看到什么

### 1.1 入口

- 模式条/「更多」出现 **「大师」** 文案和原厂图标，仍是同一模式（mode id 4），**不新增模式行**；设置页开关可开可关（不再置灰），关掉入口回「专业」、照片不带大师角标（第 287 轮隔离必须保持）。

### 1.2 界面与参数

- 原厂大师界面：**Auto / Pro** 两态，**ISO、快门、EV、AF-MF、WB** 参数可调。
- 原厂大师效果菜单：影调/滤镜/柔光/对比度/饱和度/锐度/暗角等；大师滤镜组带原厂铭牌；原厂预设只读，保存未确证（公开实测称不能存），不承诺；**不自己画界面、不加悬浮层**。

### 1.3 格式

- **JPG / RAW**：和参考机一样，格式菜单按门控出现；RAW 目标是能打开的 DNG（M3 验收），不是空文件或改名 JPG；当前原厂 RAW 可能 0B（见 §3.2）。
- **JPG MAX / RAW MAX**：只在门控满足时出现，且真的能拍出对应格式；不做「菜单有了就算完成」。
- 大师普通 JPG/RAW 的目标是参考机的 **HybridRAW 2EXP** 语义；MAX 走 HQRAW。具体以验证矩阵为准，不先承诺像素尺寸。

### 1.4 关掉大师

- 专业模式恢复本机原厂行为：`professional_case` 回到全 `var_camera`，不再被 SAT 配置改掉；照片不带大师角标。XPAN、GR、POP、哈苏超清、25MP、普通拍照等已验收功能不被牵连。

### 1.5 会一致 / 不承诺

- **会尽量 1:1**：入口文案/图标/模式归属、界面布局与参数项、Auto/Pro 逻辑、格式语义与门控、原厂风格/滤镜/LMT/预设、关闭后的专业行为。
- **不承诺**：像素级色彩/噪点/细节/景深、与 X10 完全相同的读出/画幅、X10 的 200MP 规格（仅参考）/专用镜头、18 款 LUMO 调色盘等同大师胶片数、视频大师/XPAN 65:24 并入大师。

---

## 2. 这次「1:1」的边界

### 2.1 定义

本项目的 1:1 = **入口、UI、参数、格式语义、风格与限制尽量一致**。传感器/ISP/镜头不同，所以**不承诺像素级色彩与细节一致**；涉及 X10 硬件专属的能力，按本机硬件映射或明确不开放，不伪造。

### 2.2 明确不做

| 不做 | 原因 |
|---|---|
| 旧自研 167 色彩/风格表 | 与 X10 大师不是一回事；旧实验见 [master-color-all-trial.md](master-color-all-trial.md) |
| Canon / Leica / LUMIX / Darktable / AgX 等自定义 look | 不是原厂大师风格；只能作为独立功能，不混进 1:1 |
| LUT 烘焙、自定义 64³ 大师表 | 1:1 用原厂 LMT；仅允许已验证的 luma 显示域修正（修 SDR 发白），不做风格创作/新表烘焙 |
| 视频大师（master_video） | 与拍照大师是两条链，另立项目 |
| 模拟本机没有的 200MP 硬件；承认长焦原厂 200M 可出；不做 6× 复用 200M | 6× 复用 200M 路径没有对应读出、已叫停，见 [HANDOFF §0](HANDOFF.md#L35) |
| 把 XPAN 的 65:24 当大师功能 | 静态证据里 65:24 属 XPAN，见 [XPAN 任务书](xpan-x10-pro-max-task.md#L14) |
| 新增 mode_data 的 master 行 | 两端都没有独立大师拍照模式行，加了就偏 |
| 只换 raw 枚举、只改用例/流表、强 capmode33、强 HDR transform、强 mbUltraHdrEnable、random MAX | 历史已证伪或会崩，见 [全史 §5.3](master-format-full-history.md#L243-L249) |

### 2.3 复用原则

- **原厂优先**：能开原厂入口/界面/参数就不自绘；本机 7.006.120 里 `CaptureParamView`、`MasterSwitchButton`、`master_*` 布局、`PresetDataRepository` 都在（静态核对）。
- **本机节点优先**：用本机 `ALGO_HYBRIDRAW_MASTER_*`，不把 X10 的 `ALGO_HR_MASTER_*` 节点名硬搬进来；缺链路补链路，不绕过原生链路凑效果。

---

## 3. 地基：哪些已经核实

### 3.1 事实表

| # | 事实 | 等级 | 证据 |
|---|---|---|---|
| F1 | 两端都**没有独立大师拍照模式行**；**大师拍照行只有 `professional`**（mode id 4，`professional_mode=8009`）；另有 `masterVideo` 等视频/其它模式行（`master_video_mode=800b`），视频大师不采用；大师 = 独立入口文案 + 专业族实现 | 🟡 | [mode_data.db](../artifacts/mode_data.db)、[本机 mode 行](../artifacts/camera_unit_config_lafa#L134)、[参考 mode 行](../artifacts/x10pro/rom/config/camera_unit_config#L124) |
| F2 | 参考 `algo_switch_config` 有 `mode=master` 的**捕获节**（约 L525）和**预览节**（约 L1584）；本机 lafa 配置没有 | 🟡 | [参考 algo 配置](../artifacts/x10pro/rom/config/oplus_camera_algo_switch_config.plain.json#L525)、[本机 lafa 配置](../artifacts/x10pro/rom/config/lafa_algo_switch_config.plain.json#L608) |
| F3 | 参考 master 捕获白名单含 `hybridraw / hdr_transform / dcg_fusion / mfll`；本机 professional 白名单含 `super_raw / raw2yuv / basic_tone / cfr / mfnr`，且本机配置里**没有** `dcg_fusion / mfll` 两个键 | 🟡 | 同上两份配置 |
| F4 | 参考 `professional_case`：`preview=rear_sat`，`raw_output/tuning_data_raw` 按主/广/长分路；本机原厂 `professional_case` 全 `var_camera`；当前模块挂的版本把 professional 改成 SAT，且大师关也仍挂 | 🟡🟢 | [参考](../artifacts/x10pro/rom/config/camera_unit_config#L191)、[本机原厂](../artifacts/camera_unit_config_lafa#L189)、[模块版](../module/lafa_look/payload/master_sat/camera_unit_config#L698) |
| F5 | 本机 ROM 原生有大师影调资产：`SimTool_Master(.ini)`、`LMTLut0..5`（6 槽）、`SC32Lut0..8`（9 槽）、`gamma_masterMode_quick_hdr_conf.json`；当前大师 LMT **stock 6/6**；lafa SDR 下 stock 可能发白，已验证的 luma 表是显示域修正、不是风格创作 | 🟢 | 2026-12-06 设备核对；[master_lmt.sh](../module/lafa_look/bin/master_lmt.sh#L98-L122) |
| F6 | 大师开关默认关（`master_mode_unlock=false`）、设置页置灰；但 `master_sat.sh` 仍常挂、`MasterStockFilters` 默认启用 → 「关闭」不彻底 | 🟢🟡 | [设置页](../lafa-port/app/src/main/kotlin/local/jiege/ui/SettingsActivity.kt#L462-L473)、[service.sh](../module/lafa_look/service.sh#L142)、[MasterStockFilters](../lafa-port/app/src/main/java/local/jiege/hook/mastermode/MasterStockFilters.java#L34-L40) |
| F7 | 设置菜单 `pref_raw_control_key` 值域 `off/on/hq_raw/jpg_max`；`BaseMode` rawValue 实际五档 `super_raw/raw/hq_raw/jpg_max/none`；`off/on` 只属菜单，不是 rawValue；本机原厂专业 `la()=raw` 且无 raw 决策（可能 0B），**三者不混**。JPG MAX 门控 = 版本**精确 2.1** 且 `com.oplus.feature.master.jpg.max.support=true`（本机代码默认 true 也要记录实际值；键名不是 `camera.master...`）；RAW MAX 看 `master.hq.raw.support` | 🟡 | [全史 §1](master-format-full-history.md#L32-L40)、[max-gates](../artifacts/x10pro/master-routing/max-gates.txt#L1) |
| F8 | 参考普通大师拍摄走 `ALGO_HR_MASTER_*`，默认结果是 `APS_FEATURE_HYBRIDRAW_2EXP`；`jpg_max` 与 `hq_raw` 都命中 `ALGO_HR_MASTER_HQRAW` | 🟡 | [参考决策](../artifacts/x10pro/rom/config/oplus_camera_preview_decision_config.plain.json#L1888)、[W_DAYTIME 节点](../artifacts/x10pro/rom/config/oplus_camera_preview_decision_config.plain.json#L5419) |
| F9 | 本机原生有 `ALGO_HYBRIDRAW_MASTER_MODE / HQRAW / HQRAW_200M`；HQRAW 只认 `hq_raw/jpg_max` 等；MASTER_MODE 认 `APS_CAPMODE_MASTER`，但条件要求 `turboRawNightLimiter` 或手动曝光/ISO | 🟡 | [本机决策](../artifacts/x10pro/rom/config/lafa_preview_decision_config.plain.json#L3692)、[HQRAW](../artifacts/x10pro/rom/config/lafa_preview_decision_config.plain.json#L4221) |
| F10 | 当前代码随大师开关装上 `installRawSuper`：把 RAW 改 `raw→super_raw`，并把 APS `master→professional`；这是非 1:1 绕路，历史只在第 82 轮出过一次 DNG，恢复 SAT 后失效；M1.2 整套禁用 | 🟢🟡 | [MasterModeUnlock](../lafa-port/app/src/main/java/local/jiege/hook/mastermode/MasterModeUnlock.java#L662-L724)、[全史 W12](master-format-full-history.md#L201-L206) |
| F11 | MAX 历史：9 条流被框架拒收，6/3 条流节点队列溢出；`NodeBase::SetupRequestData` 队列满会 `RaiseSignalAbort`，这是**封档信号** | 🟢🟡 | [全史 §2.5](master-format-full-history.md#L95-L116)、[全史 §5.1](master-format-full-history.md#L228-L233) |
| F12 | 本机 7.006.120 与参考 7.013.51 都有 `CaptureParamView`、`MasterSwitchButton`、`master_switch_button_layout`、`camera_description_capture_params_auto/pro`，`PresetDataRepository` 类也在（不代表可保存）；本机无需自绘 | 🟡 | 两份 APK 静态核对：[本机](../artifacts/OplusCamera_7.006.120.apk)、[参考](../artifacts/x10pro/camera_7.013.51.apk) |
| F13 | 参考 X10 的 `oplus_camera_config` **缺失**，不能声称其实际 tag 值已核实；PMA110 的 2.1/1/1 只能当旁证 | 🟡 | [X10 配置目录](../artifacts/x10pro/rom/config/)、[PMA110 配置](../artifacts/pma110/rom/oplus_camera_config.plain.json#L680) |

### 3.2 当前偏差（M1 要先修的）

| 偏差 | 影响 |
|---|---|
| 大师关，但 `professional_case` 仍是 SAT 版 | 专业模式不是原厂；RAW/焦段行为可能被误认为大师遗留 |
| 大师关，但 `MasterStockFilters` 仍往大师组注入 | 「关闭」不干净，A/B 不可信 |
| 大师捕获节是硬编码的 1+15 版本，缺 `hybridraw`，预览用 `preview_default` 而参考/本机 professional 用 `preview_rectify` | 不是参考行为，可能接不住 HybridRAW |
| 大师 RAW 走 `super_raw + professional` alias（旧 `master_raw_super` 路径，当前随大师开关生效） | 非 1:1；SAT 恢复后焦段/出片会坏；M1.2 整套禁用 |
| 大师开关置灰、无清晰关闭态 | 无法做干净的单变量实验 |

→ **不能简单「撤 SAT」**（大师 1:1 要 `rear_sat` 预览 + 主/广/长分路的 RAW/tuning），**也不能「全 SAT」**（会把专业模式和 RAW 输出一起改坏）。按角色拆 `preview` / `raw_output` / `tuning_data_raw`，大师关时恢复原厂 `professional_case`。

### 3.3 基线冻结（2026-12-06）

| 对象 | 值 |
|---|---|
| 本机 | RMX5200 / Android 17（SDK 37）/ 相机 7.006.120 🟢 |
| 参考 APK sha256 | `90e2672d8230ad29d1c6fb2304bfceb9d99660e647fd299bb25d48521fc4fb2e` 🟢 |
| 本机 APK sha256 | `1158f9ab63d4e063c153a7337d5d285880c3f49bd56b677256fee4be423dac59`（与设备一致）🟢 |
| 当前挂载 unit config md5 | `2c6e70021772f62fb532a981e38d21ec` = 模块 xpan payload 🟢 |
| 当前挂载 feature config md5 | `8b7c9d75f961e49031c89112eda5d5ff` = 模块 master_sat payload 🟢 |
| 原厂 unit config sha256 | `3280dc065b5d77bcbfcbd3531db1a5049df8e7428c38b4f43e06e5f6b3fca18c`（`artifacts/camera_unit_config_lafa`；仓库副本，不能直接覆盖手机）🟢 |
| 模块 unit sha256 | master_sat `0b1592ea461a9fe07d11c7bc5a1fc504bf448a4ffc5fedf4378e3a712683bd93`；xpan `44544a2103d08299d30da716cc1ec792b1ed977e2c4874232466d07f95aa87fb` 🟢 |
| 大师 LMT | `master lmt off (stock 6/6)`，无 `master_mode` marker 🟢 |

### 3.4 证据保全与回滚底线

- **只 bind mount，不真写分区**：不写 `/odm`、`/vendor`、`/system`、`/boot`；生成物只落在模块 `payload/` 与模块配置目录；现有调色盘（palette）与 XPAN 挂载不动。
- **每次实验前后**：记录 APK/模块/挂载文件哈希、`mountinfo`、配置变体、设置开关，分别存 `before/` 与 `after/` 并逐项比对；禁止在「不知道挂的是谁」时下结论（第 174 轮 E0 教训）。
- **一键回滚（大师）**：只走 `master_x10.sh off`（撤自己这层、恢复原厂 professional_case、删 marker、重启相机；**不重建 mode 库**）。[restore.sh](../module/lafa_look/bin/restore.sh#L1-L40) 是**整模块重置**（暂停模块、撤全部挂载、删 mode_data、清 POP/HP/XPAN/palette 标记），只作最后兜底；用后需恢复其它已验收功能。不连续重启。

---

## 4. 模块怎么分、哪些文件可以动

### 4.1 继续复用

| 现有实现 | 角色 |
|---|---|
| [MasterModeUnlock.java](../lafa-port/app/src/main/java/local/jiege/hook/mastermode/MasterModeUnlock.java) | 大师身份 tag、algo 补节、现有 RAW alias（M1.2 整套禁用） |
| [MasterCapModeConfig.java](../lafa-port/app/src/main/java/local/jiege/hook/mastermode/MasterCapModeConfig.java) | 实验性 master 捕获配置（marker `master_capmode_config`，不作为最终方案） |
| [MasterStockFilters.java](../lafa-port/app/src/main/java/local/jiege/hook/mastermode/MasterStockFilters.java) | 大师组补原厂滤镜（19+6 候选） |
| [master_sat.sh](../module/lafa_look/bin/master_sat.sh) / [master_lmt.sh](../module/lafa_look/bin/master_lmt.sh) / [xpan.sh](../module/lafa_look/bin/xpan.sh) | SAT 配置挂载、LMT 6 槽切换、XPAN 入口/配置切换 |
| [SettingsActivity.kt](../lafa-port/app/src/main/kotlin/local/jiege/ui/SettingsActivity.kt) | 模块设置页（大师开关目前置灰） |

### 4.2 新增「一个控制器 + 一个配置生成器」

| 新文件（建议） | 职责 |
|---|---|
| `lafa-port/.../hook/mastermode/MasterX10Controller.java` | 唯一状态机：`stock / xpan / master / master+xpan` 四组合（master×xpan 两个独立布尔）；统一决定大师身份、算法节、滤镜、LMT、格式门控，禁止各 hook 各自看 marker |
| `lafa-port/.../hook/mastermode/MasterX10Config.java` | 配置生成器：按「角色」生成 master algo 捕获/预览节、professional_case 变体（预览 / RAW / tuning 分开）、格式门控；**不手写整段 JSON** |
| `lafa-port/.../hook/mastermode/MasterX10Probe.java` | 只读探针：记录 capmode/raw_value/决策节点/文件；验收后删除 |
| `module/lafa_look/bin/master_x10.sh` | 选择并挂载变体、校验 md5、`off` 回滚；不重建 mode 库（XPAN 切换才由 `xpan.sh` 重建） |
| `module/lafa_look/payload/master_x10/` | 生成物：`stock`、`xpan`、`master` 三套 unit/feature 变体；不手改 |

### 4.3 允许修改的路径

- 新增：上述 `mastermode/MasterX10*.java`、`module/lafa_look/bin/master_x10.sh`、`module/lafa_look/payload/master_x10/`；证据放 `artifacts/master-x10/`。
- 最小改动：`ModuleEntry.java`（接线）、`ModuleSettings.java`（开关/默认值）、`SettingsActivity.kt`（大师专区、状态回执）。
- 可最小改：`service.sh`（调用新脚本、作为最后写者）、`master_lmt.sh`/`xpan.sh`（只加变体选择，不改回执格式）；不改 `MasterModeUnlock` 其它功能、`MasterStockFilters` 已验收滤镜逻辑（只改门控）。
- 模块脚本：`service.sh` 是**唯一最后写者**（循环末尾调用 `master_x10.sh`；旧的无条件 `master_sat.sh on` 由它接管）；`master_lmt.sh`/`xpan.sh`/`master_sat.sh` 只由它或 `master_x10.sh` 调用，不再各自直接改 `professional_case`；`xpan.sh` 的旧 `master_sat.sh` 调用改走 `master_x10.sh`。测试前要求连续 60 个守护周期（约 3 秒）内 `master_applied` 与挂载 md5 不变（静默期）。

### 4.4 不许动

- AGENTS.md §九 全部：POP 颜色表、`PopPreviewSplit`/`PopTrace` 三条实况修复、`calculateFinalSize`、`mh.b0.U0=false`、POP 三件套挂载与模式库、`OmniCam-Muse/`。
- 历史禁止：`OemCamSeamlessSettingMap`/`Mode[]`、只换 raw 枚举、只改用例/流表、9 流 `professional_case`、强 capmode33、强 HDR transform、强 `mbUltraHdrEnable`、random MAX。
- 不新写 `mode_data` 的 master 行；不把 X10 的 `ALGO_HR_MASTER_*` 节点名搬进本机配置；不真写分区。
- 旧 marker 依赖由新控制器统一收口、逐步清除；**不删其它已验收功能**。

---

## 5. 分阶段：M0 → M5

> 每个阶段只允许**一个上机变量**；编译通过、菜单出现都不算验收，必须预览 + 成片都看。M2.0 的 `jpg.max=0` 是保护位（不算第二个实验变量）；设置页在 M1.1b 前解除置灰；旧 alias 在 M1.2 整套禁用。

### M0 基线（只读）

| 项 | 内容 |
|---|---|
| 进入条件 | 手机在线、大师关、XPAN 关/开两态各跑一次、无其它窗口在装包/改挂载 |
| 只改一个变量 | 无（只读） |
| 可见结果 | 无变化 |
| 证据 | §3.3 哈希、`mountinfo`、专业/XPAN/GR/POP/HP/25MP 基线截图与样张、`master_lmt.log`、设置页状态、三份 unit config 差异矩阵 |
| 止损 | 哈希不符/挂载层不明/别的窗口在动 → 停，先对齐 |

**M0 必做：三份 unit config 差异矩阵（factory / master_sat / xpan）**

| 配置 | professional_case | professional_hqraw_case | mode_type_list | usecase/feature |
|---|---|---|---|---|
| 原厂 factory | 全 `var_camera`（5 项） | `capture_meta/preview=var_camera`，`raw16_output` 仅 rear_main | 无 xpan | 原厂 |
| 模块 master_sat | 9 项：preview `var_camera`，raw16/raw_output/capture_raw_dol `rear_sat`，capture_yuv 三镜 | `capture_meta/preview=rear_sat`，raw16 三镜 | 无 xpan | feature 补 live_photo/capture_defer（脚本注释，待逐项） |
| 模块 xpan | 同 master_sat | 同 master_sat | rear_wide/rear_main 加 `xpan_mode` | 加 `xpan_case`/opmode 80AC |

### M1 原生 JPG 入口

| 子步 | 进入条件 | 只改一个变量 | 可见结果 | 证据 | 止损 |
|---|---|---|---|---|---|
| M1.0a XPAN 关归零 | M0 完成 | 大师关+XPAN关：原厂 `professional_case`，停 `master_sat` 常挂 | 专业恢复原厂；RAW 保持原厂（可能 0B） | 专业样张/EXIF/挂载 md5/无角标；静默期 3 s | 坏 → 回 M0 |
| M1.0b XPAN 开独立变体 | M1.0a 稳定 | 大师关+XPAN开：只加 xpan 行/case + XPAN 所需算法节（无身份 tag），`professional_case` 保持原厂 | XPAN 入口/取景/成片正常，专业不被 SAT | XPAN/专业样张、md5 | XPAN 坏 → 独立 xpan 变体，不共用 master |
| M1.1a 补 algo 节 | M1.0a/b 稳定 | 补 master 捕获/预览节（预览复制 professional 的 `preview_rectify`；**M1 白名单以 professional 为准，`hybridraw` 留 M3 再加**，缺 `dcg_fusion/mfll` 不补），身份仍关 | 无可见变化；专业/XPAN 不回归 | 挂载 md5、无新增日志错误 | 异常 → 撤节，停 |
| M1.1b 大师入口 | M1.1a 稳定；**先实现身份隔离**（只写 `master.mode.version`；`TAGS_15`/`hq.raw=0`/`force_super_raw=0`/哈苏/铭牌全部显式关掉；设置页取消 `enabled=false`，用测试开关/marker 保证可达）；XPAN 关/开各一次 | 只写身份 tag（2.0），测试开关打开、不改默认 | 出现「大师」入口，能进、不崩；XPAN 开时也不串 | 入口截图、`CameraConfig` 日志、JPG 成片、两组合对照 | 黑屏/闪退/XPAN 串 → 撤 tag，停 |
| M1.2 原生 JPG 路由 | M1.1b 稳定 | **整套禁用 `rawSuper`**（`la()` raw→super_raw + `getApsModeName` master→professional），不是只去 JPG relabel | 大师 JPG 仍能拍，日志 capmode=master | JPG 文件 + capmode/节点日志 + 预览截图 | 失败 → 回滚 M1.1b 构建但标记 M1 未过，**不把 alias 当成品**，停 |

> **阶段状态（2026-12-06 15:40 更新）**：M1.0a 通过（第 323 轮）；**M1.0b 修复后通过**（第 326 轮：`force_super_raw=0` 只在大师真开时写，XPAN 开时专业 1× RAW 恢复 9.65MB 标准 DNG，XPAN 全回归与回滚均通过；证据 [round2b-fix](../artifacts/master-x10/round2b-fix/README.md)、[HANDOFF 第 326 轮](HANDOFF.md#L1262)）。M1.1 尚未开始；0.9× 选 RAW 落 JPEG、0.9×/1× 取景相同仍属既有 Wide21 链路问题，未修。

### M2 原厂 UI 与风格

| 子步 | 进入条件 | 只改一个变量 | 可见结果 | 证据 | 止损 |
|---|---|---|---|---|---|
| M2.0 版本 2.1 独立变量 | M1 通过 | 只改 `master.mode.version` 2.0→2.1；**同时显式注入 `jpg.max.support=0` 作单变量保护**（lafa 缺省且代码默认 true，2.1 可能直接开 JPG MAX）；不碰 hq.raw | JPG MAX 不出现（保护生效）；记录 UI/菜单变化 | 前后截图、门控日志、jpg.max 实际值 | UI 崩/回归坏 → 回 2.0，记录 |
| M2.1 新版大师 UI | M2.0 稳定 | 打开原厂 `master_style_layout`（新版效果 UI） | 大师界面变成参考机的横向效果条 | 截图、UI dump、无闪退 | 崩/白屏 → 回旧布局，记录差异 |
| M2.2 参数栏 | M2.1 稳定 | 打开 Auto/Pro 与 ISO/快门/EV/AF-MF/WB | 参数项可见可调，Auto/Pro 可切 | 截图、参数改动后的成片/EXIF | 参数不生效/崩 → 停，先修参数入口 |
| M2.3 滤镜与铭牌 | M2.2 稳定 | 启用大师组原厂滤镜（当前 19+6 候选）与双层铭牌 | 滤镜条出现原厂名称/铭牌，逐项可开 | 滤镜列表、每项样张、LUT 存在性 | 黑片/缺 LUT → 只保留存在项，不借号 |
| M2.4 原厂 LMT/预设 | M2.3 稳定 | **stock LMT A/B**；发白时切已验证 luma 显示域表（不是风格创作）；预设只读；成片走原生链 | 选定方案下预览不白（stock 白则切 luma）；不承诺与 stock 完全同色 | LMT 哈希、预览/成片对比、预设读取 | 两种都白 → 停，**不烘焙新 LUT** |

### M3 普通 RAW

| 子步 | 进入条件 | 只改一个变量 | 可见结果 | 证据 | 止损 |
|---|---|---|---|---|---|
| M3.1 原生节点接住 | M2 通过；**已记录原厂 RAW 失败基线**（`la()=raw`、无 raw 决策、0B/失败） | 打开大师 RAW/专业 raw support，保持 `raw` 与 master，不改枚举 | 大师 RAW 能出 DNG；失败即停 | 原厂失败日志 + DNG 头（CFA/ColorMatrix/AsShotNeutral）、尺寸、APS 节点日志、预览 | 0B/白片/偏粉/闪退/队列溢出 → 回 M2，不回到 alias |
| M3.2 补本机大师 raw 决策/保存链 | M3.1 证明节点接不住 | 只加本机 `ALGO_HYBRIDRAW_MASTER_*` 的 raw 分支/保存链（配置级） | 同上，DNG 可打开；JPG↔RAW 互切正常 | 同上 + 配置 diff + 互切样张 | 仍失败 → **封 RAW**，报告，不回到 alias |

### M4 JPG MAX / RAW MAX

| 子步 | 进入条件 | 只改一个变量 | 可见结果 | 证据 | 止损 |
|---|---|---|---|---|---|
| M4.1 JPG MAX 菜单 | M3 通过；M2.0 已稳定 2.1 且 jpg.max=0 | 只改 `com.oplus.feature.master.jpg.max.support` **0→1**（记录实际值）；版本保持 2.1、`hq.raw` 保持 0 | 格式菜单出现 JPG MAX | 菜单截图、门控日志、0→1 记录 | 菜单不出/崩 → 回 0，封 JPG MAX（版本不动） |
| M4.2 JPG MAX 成片 | M4.1 菜单出现 | 只按一次 JPG MAX | 出可解码 JPG，尺寸/EXIF 合理 | 文件、EXIF、节点日志 | 队列溢出/abort/0B/白片 → **封 MAX**（见 §8.3） |
| M4.3 RAW MAX | M4.2 通过 | `hq.raw.support=1`，版本仍 2.1 | 出现 RAW MAX，出 DNG | DNG 头、尺寸、日志 | 同 M4.2；JPG MAX 已失败则不试 RAW MAX |

### M5 实况 / 焦段 / 辅助功能

| 子步 | 进入条件 | 只改一个变量 | 可见结果 | 证据 | 止损 |
|---|---|---|---|---|---|
| M5.1 大师实况 | **M1 通过即可**（原生 JPG 稳定）；不依赖 M3/M4；RAW/MAX 封档不影响 | 打开原厂大师实况 tag/配置 | 大师照片是实况，封面正常 | 实况文件、播放截图、相册 | 黑封面/不出片 → 关实况，停 |
| M5.2 焦段 | M5.1 稳定或 M1 通过 | 打开 SAT 多摄焦段 | 0.6/0.9/1/2.7/3 等按本机镜头切换，满幅 | 各档样张、物理 ID、EXIF | 焦段错位/不可选 → 回单摄，记录 |
| M5.3 辅助 | M5.2 稳定 | 原厂预设读取（保存未证）、水印、网格、水平仪、定时逐项开 | 原厂功能可用，不新增自绘 UI | 截图、样张 | 任一已验收功能回归 → 回滚该子项 |

> M5 与 M3/M4 解耦：RAW/MAX 封档不应挡住 JPG 的实况/焦段/辅助；只要求 M1 的原生 JPG 稳定。

---

## 6. 验证矩阵（每拍都要填）

| 场景 | 菜单值 | `BaseMode.la()` | APS captureMode | 决策节点（期望，实际以日志为准） | 采集/编码 | 成片判据 | 预览判据 |
|---|---|---|---|---|---|---|---|
| 大师关·专业 JPG | off | 记录实际（原厂） | professional | 原厂 professional 节点 | 原厂 | 非空 JPG，无大师角标 | 正常、无大师 UI |
| 大师关·专业 RAW | on | `raw` | professional | 本机无 raw 决策（记录实际）；可能 0B | 与基线一致 | 与基线一致；**不要求 DNG** | 与基线一致 |
| 大师 JPG | off | 记录实际（不改） | **master** | 记录实际；不得是 professional alias / SUPER_RAW | 记录实际（目标 HybridRAW 2EXP） | JPG 可解码，风格对 | 与成片同源，不灰不白 |
| 大师 RAW | on | `raw`（不改） | **master** | 期望 `ALGO_HYBRIDRAW_MASTER_MODE`；记录实际 | 期望 RAW16/HybridRAW 2EXP | DNG 有 CFA/ColorMatrix/AsShotNeutral | 可切焦段、不黑 |
| 大师 JPG MAX | jpg_max | `jpg_max` | **master** | `ALGO_HYBRIDRAW_MASTER_HQRAW` | HQRAW | JPG 可解码，门控=2.1+key | 正常 |
| 大师 RAW MAX | hq_raw | `hq_raw` | **master** | `ALGO_HYBRIDRAW_MASTER_HQRAW` | HQRAW | DNG 可打开，尺寸/头部真实 | 正常 |

**每拍同时记录**：mode id/opmode（8009）、capmode、raw_value、决策节点、featureType、sensorMode、流数量、文件头（DNG）/EXIF（JPG）、文件大小与 md5、预览截图、LSPosed/APS 日志。少一项就不算证据。RAW16 是采集/容器口径，不等于每张 DNG 都是 16bit；以文件头为准。菜单 `on` 与 rawValue `super_raw` 不是同一层，本机原厂专业 `la()=raw` 且无 raw 决策。

**铁律**：菜单出现、编译成功、日志有一行「master」都不算验收；必须**预览 + 成片 + 文件可打开**三件事同时成立。

---

## 7. 回归清单

| 功能 | 回归动作 | 通过判据 |
|---|---|---|
| XPAN | 全焦段各拍一张；切后台再回；看水印/显影 | 不黑屏、不崩、65:24 正常、入口在 |
| GR | 进 GR 拍 JPG/RAW | 取景/成片正常，不被大师 LMT 压灰 |
| POP | 五个滤镜各一张；灼影 | 颜色表未被改，效果与验收时一致 |
| 哈苏超清 | 1×/2.7×/5.4× 各一张；实况封面 | 50MP、EXIF、封面正常 |
| 25MP | 1×/3×/2.7× | 4416×5888（或既定档位），不被大师影响 |
| 普通专业（大师关） | JPG/RAW、焦段 | 保持原厂现状；RAW 可能 0B，不要求 DNG；无大师角标 |
| 普通拍照滤镜/调色盘 | 滤镜条、调色盘开关 | 与 HANDOFF §0 一致 |
| 其余已验收项 | 按 [HANDOFF §0](HANDOFF.md#L32) 的 14 项清单逐项：实况视野/片门 HDR·LOG/快捷 0.9/快门声/哈苏柔光等 | 与验收时一致 |

> 任何一项回归失败，先回滚本轮变量，再判断是否与大师改动有关；不要用「先继续做」掩盖。

---

## 8. 风险、回滚、MAX 封档

### 8.1 风险表

| 风险 | 可能性 | 影响 | 缓解 |
|---|---|---|---|
| 真写分区/挂载叠层 | 低 | 相机变砖、难恢复 | 只 bind mount；挂前 drop；md5 校验；一键还原 |
| HAL abort / 队列溢出 | 中高 | 相机闪退、实验中断 | 单变量；看到 `SetupRequestData` overflow 立即停 |
| 大师关专业模式被改坏 | 中 | 专业/RAW 不可用 | M1.0a/b 归零 + 回归；XPAN 单独变体 |
| XPAN 依赖 SAT 配置 | 中 | XPAN 黑屏/崩溃 | 先证明依赖；必要时保留 XPAN 专用变体，不共用 master |
| POP/§九 被误改 | 低 | 已验收功能损坏 | §九 禁改；改前 diff；不碰颜色表 |
| 仓库/手机配置漂移 | 中 | 结论不可信 | 每轮哈希；设备实际文件为准 |
| 大师预览发白/发灰 | 中 | 观感不对 | stock 可能白；用已验证 luma 显示域修正；不烘新 LUT；修不好就报告 |
| 忍不住走 alias | 中 | 非 1:1、后续再坏 | 当前随大师开关生效；M1.2 整套禁用；只有 Zeku 明确同意才作为独立开关 |
| MAX 反复试/发热 | 中 | 浪费时间/风险 | 封档条件；同一层失败 3 次即停；短测、租约、测完 release |

### 8.2 回滚

1. **实验前**写好回滚命令与期望状态、备份哈希/配置；出问题先跑 `master_x10.sh off`（撤挂载、恢复原厂 `professional_case`、删 marker、重启相机；**不重建 mode 库**）。
2. 若脚本失败，用 KernelSU 模块「执行」→ `restore.sh`（整模块重置，最后兜底）；用后要恢复其它已验收功能；仍失败再考虑重启，**不连续重启**；回滚后按 §7 抽查专业/XPAN/GR/POP/HP/25MP 并记录 `after` 哈希。

### 8.3 MAX 封档条件（满足任一即封）

- 出现 `SetupRequestData` 队列溢出 / `RaiseSignalAbort` / provider abort。
- 框架拒收会话（`Unsupported set of inputs/outputs`）且缩减流仍失败。
- 连续 3 次单变量实验都停在**同一层**（菜单/建流/节点/编码）。
- 成片 0 字节、白片、偏粉不可用，或 DNG 无有效 CFA/ColorMatrix。
- JPG MAX 已失败（与 RAW MAX 同一 HQRAW 墙），不再试 RAW MAX。

封档动作：版本回 2.0、`hq.raw.support=0`、撤 MAX 菜单与相关配置，保留证据与结论；不再用 alias/放大冒充。

---

## 9. 仍未知（每轮报告都要列）

1. X10 实际 `oplus_camera_config` 的 master tag 值（sat/hq.raw/live/watermark 等）——文件缺失，PMA110 只是旁证。
2. X10 大师实际滤镜/预设数量（18 款 LUMO 调色盘不能当大师胶片数）；预设/水印/色彩的可见差异是否在「不承诺像素级」范围内。
3. X10 大师实况、焦段、辅助功能的真实行为（公开资料/样片不等于本机可复刻）。
4. 8192×6144 RAW 是真 50MP 读出还是上采样；本轮配置不能直接确证。
5. 本机 HAL 是否接受「rear_sat 预览 + 主/广/长分路 RAW/tuning」的 `professional_case`（流数/并发限制）。
6. 本机 `ALGO_HYBRIDRAW_MASTER_MODE` 在自动曝光下是否能接住普通 RAW（当前条件含 limiter/手动曝光）。
7. 本机 master capmode（33）下 JPG 是否能稳定走通（M1.2 的核心未知）。
8. XPAN 是否依赖被改过的 `professional_case`（M1.0b 要证明）。
9. 本机 7.006 与参考 7.013 的 UI 资源差异（例如参考有 `camera_master_style_intensity`，本机没有）是否影响 1:1。
10. X10 的硬件焦段、画幅、连拍规格目前只有公开资料，未在静态/实测中确证；不能按 X10 的镜头表承诺。
11. 大师自定义预设保存：公开实测称不能保存；`PresetDataRepository` 存在不等于可存，保存能力未确证，不承诺。

---

## 10. 实施派发契约（建议）

- **范围**：只做本文件 §4.3 的新增/最小改动；不改 §九、不改已验收路径、不真写分区。
- **分支/控频**：一窗口一工作树（`tools/wt.sh`），同包名手机只跑一个 APK；每阶段最多 2 次上机、每次拍 1–2 张、相机前台 <60 秒、测完 `release`、不连拍。
- **单变量**：一次上机只改一个开关/配置变体，改前写「假设 → 预期 → 证据 → 回滚」；证据目录/探针：`artifacts/master-x10/roundN/{before,after,config,logs,shots,files}/README.md`，写清假设、变量、结果、是否止损；探针只读、默认关、验收后删除。
- **交接/完成**：每轮更新 HANDOFF（§0 + 轮次，失败也写排除了什么）；功能可用 + 预览/成片都验 + 回归通过 + 注入已清 + 回滚可用，才算完成。

### 执行窗口交接

- 先读本方案与 [HANDOFF 第 321 轮](HANDOFF.md#L1161)；已有工作树 `~/OmniCam-wt/master-x10`（分支 `wt/master-x10` @ `1bd0a1b`），仅有继承的 `Unlock25mp.java` +39 行改动。
- 继承 patch：`artifacts/master-x10/round0/before/inherited-unlock25mp.patch`（干净基线 apply/check 通过；当前工作树已带同一改动）。主树有别人未提交改动；另建工作树前必须核对并保留当前 `Unlock25mp` 行为，不得把主树既有改动当大师改动。
- 停止现状：adb 无设备；未生成 `config-diff.md`/`summary.json`/`round0/README.md`，未做设备快照；**M0 未完成**，不得误认为已验收。
- 本窗口未编译/未安装/未操作相机/未改挂载/未 commit；执行窗口按 A1/B1 与 M0→M5 顺序、每步回滚继续。不清理、不删除上述工作树/补丁/证据。

---

## 11. 已拍板（A1/B1）

### A. 已拍板 A1：纯净原厂 1:1

- **A1（Zeku 已批准）**：只用 OPPO/哈苏原厂大师风格、原厂滤镜、原厂 LMT；lafa SDR 发白时只用已验证 luma 显示域修正（不是风格）。**排除旧 167 色表、Canon/Leica/LUMIX、LUT 烘焙、新的自定义色表。**
- **A2（未采用）**：带旧自研色彩，会偏离 1:1，且旧表与大师链路可能冲突。

### B. 已拍板 B1：原生 RAW/MAX 不通即封档，不用 alias

- **B1（Zeku 已批准）**：保留大师 JPG；RAW/MAX 若走不通就按 §8.3 封档，菜单不开放；**不用 `super_raw + professional` alias、不放大冒充、不硬开 MAX。** RAW/MAX 封档**不挡 JPG 的实况/焦段/辅助**。
- **B2（未采用）**：用 alias 先能用；必须独立开关、标注非 1:1，不推荐。

> 执行约束：按 A1/B1 执行，不再等待拍板；M0→M5 顺序、每步回滚与 §8.3 封档条件不变。

---

## 12. 证据索引

| 内容 | 路径 |
|---|---|
| 大师全史与 W1–W12 审计（11 条作废 + W12 限定） | [master-format-full-history.md](master-format-full-history.md) |
| 参考 JPG MAX 门控 | [max-gates.txt](../artifacts/x10pro/master-routing/max-gates.txt#L1) |
| 参考 master 捕获/预览节 | [oplus_camera_algo_switch_config.plain.json](../artifacts/x10pro/rom/config/oplus_camera_algo_switch_config.plain.json#L525) |
| 本机 master 缺失/ professional 节 | [lafa_algo_switch_config.plain.json](../artifacts/x10pro/rom/config/lafa_algo_switch_config.plain.json#L608) |
| 参考/本机决策节点 | [参考](../artifacts/x10pro/rom/config/oplus_camera_preview_decision_config.plain.json#L1888)、[本机](../artifacts/x10pro/rom/config/lafa_preview_decision_config.plain.json#L3692) |
| 参考/本机/模块 professional_case | [参考](../artifacts/x10pro/rom/config/camera_unit_config#L191)、[本机](../artifacts/camera_unit_config_lafa#L189)、[模块](../module/lafa_look/payload/master_sat/camera_unit_config#L698) |
| 当前大师代码 | [MasterModeUnlock.java](../lafa-port/app/src/main/java/local/jiege/hook/mastermode/MasterModeUnlock.java#L83-L149) |
| 大师 LMT 脚本 | [master_lmt.sh](../module/lafa_look/bin/master_lmt.sh#L98-L122) |
| 整模块重置（最后兜底） | [restore.sh](../module/lafa_look/bin/restore.sh#L1-L40) |
