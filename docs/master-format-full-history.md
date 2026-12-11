# 大师 RAW / RAW MAX / JPG MAX 全史与结论审计

> 汇总时间：2026-11-27 11:00　汇总：AI（lead）
> 覆盖：第 82、83 轮（2026-11-14）到第 174 轮（2026-11-27），所有与这三个格式有关的工作。
> 目的：把**做过什么、怎么得出的、哪些结论是错的**一次说清，避免下一个窗口重踩。

---

## 0. 怎么读这份文档

### 0.1 证据等级（全文通用）

| 标记 | 含义 | 例子 |
|---|---|---|
| 🟢 **实测** | 真机发生过，有日志/文件/截图/md5 | tombstone 栈、DNG 读头、dumpsys |
| 🟡 **静态** | 反编译或配置比对得到的代码/数据事实 | 伪代码、JSON、字符串 |
| 🔴 **推断** | 由上面两类推出来的猜测，未直接验证 | "缺 deterministic config" |

**本项目的头号教训：把 🔴 推断当成 🟢 事实，是这一系列轮次反复翻车的根本原因。**

### 0.2 一句话现状（2026-11-27）

- **普通 RAW**：菜单能开，按快门**不出片**（会话被拒收，或节点队列溢出崩溃）🟢
- **RAW MAX**：菜单能开，按快门**闪退**（同一处 abort）🟢
- **JPG MAX**：菜单能开，按快门**闪退**（与 RAW MAX 同一栈）🟢
- **唯一出过真 DNG 的路**：第 82 轮「把大师 RAW 交给专业模式 super_raw 链路」，实拍 10.37 MB DNG 🟢（后因恢复 SAT 失效）

---

## 1. 三个格式是什么

| 界面选项 | App 内部值 | 决策节点 | 目标产物 |
|---|---|---|---|
| **RAW** | `raw`（第82轮起被 hook 改 `super_raw`） | 本机无接受 `raw` 的节点；`super_raw` 命中 `ALGO_SUPER_RAW_NOLINT` | 4096×3072 RAW16 → APS 写 DNG |
| **RAW MAX** | `hq_raw` | `ALGO_HYBRIDRAW_MASTER_HQRAW`（本机）/ `ALGO_HR_MASTER_HQRAW`（参照机） | 想要 8192×6144 DNG |
| **JPG MAX** | `jpg_max` | 同一个 `...MASTER_HQRAW` 节点，最后编码成 JPG | 大尺寸 JPG |

**结构事实**（🟡 第169轮两机 dex 逐行比对）：两机 raw 出口 `BaseMode.la()` / `qa()` **逐行同构**，
都是 `super_raw → raw → hq_raw → jpg_max → none` 五档；菜单取值表同为 `off / jpg_max / on / hq_raw`。
⇒ "两机 raw 逻辑不同"这个假设从第一天就是错的（见 §3 W10）。

---

## 2. 时间线

### 2.1 第 82 轮（2026-11-14）：第一次真正推进

| 时间 | 做了什么 | 怎么知道的 | 结果 |
|---|---|---|---|
| 15:08 | 大师 RAW MAX 试拍 | 🟢 logcat | 用例要三摄 8192×6144 RAW16 → `ForwardDeterminConfigInfo` SIGABRT |
| 15:18 | 大师普通 RAW 试拍 | 🟢 logcat | `format: 32` 被 BasicTone/CFR 拒收（`Wrong Format: 32`）→ 0 字节 |
| 15:29 | 12MP + hybridraw | 🟢 成片 | 7488×5616 但惨白偏粉（缺 gamma/LTM 锚点） |
| 16:22 | 原厂专业模式 RAW 取证 | 🟢 日志+配置 | `super_raw` / `ALGO_SUPER_RAW_NOLINT` / 6 帧 / RAW16 4096 / **APS 直接写 DNG，颜色正常** |
| 16:47 | 大师复用该链路 | 🟢 **实拍文件** | hook `la()` raw→super_raw + hook `getApsModeName` master→professional → **IMG20261114164654.dng 10.37 MB 真 DNG** |
| 17:05 | 产品化 | 🟢 | 挂到「大师模式」开关，删 5 个实验 marker，菜单只留 JPG / RAW |

**隐性代价**：同一轮为修 RAW 把 `master.mode.sat.support` 置 0（大师退成单摄）。

### 2.2 第 83 轮（2026-11-14）：代价暴露——焦段错位

- 🟢 EXIF：0.9× 变超广角裁切（2.31mm / DZ9.19）、2.7× 变广角裁切（5.00mm / DZ3.10）
- 🟡 根因：第 82 轮关 SAT → 大师退单摄 → HAL 把 0.875 判给超广角、2.7 判给主摄
- 🟢 试恢复 SAT：JPG 变焦正常，但 **RAW 下不能选焦段**
- **Zeku 13:45 拍板**：JPG 和 RAW 都保持单摄，三档对应三颗镜头满幅 16/21/65mm

### 2.3 第 166–168 轮（2026-11-26）：正式做 MAX

| 轮次 | 做了什么 | 怎么知道的 | 结论 |
|---|---|---|---|
| 166 | 查 GR RAW MAX 有时 50MP 有时 12MP | 🟢 DNG 头 | 按 ISO 降档；**易误判点**：24mm 那两张 12MP 是大师 RAW，不是 GR |
| 167 | 产出 RAW MAX 任务书 v3 | — | 交接文档 |
| 168 | 代号/决策块/用例三轮实验 | 🟢 探针 | 见下表 |

第 168 轮探针对照（🟢）：

| 场景 | captureMode | featureType | bracket | 8192 门控 |
|---|---|---|---|---|
| GR RAW MAX（能出 50MP） | `grmode` | **60** QUADBAYER | **35** HR_PSL_QBC | start_preview 阶段 false |
| 大师 RAW MAX 代号=professional | `professional` | 3 专业 MFNR | 0 | false |
| 大师 RAW MAX 代号=master | `master` | **1** ALGO_NONE | 0 | false |

### 2.4 第 169–174 轮：接手窗口

| 轮次 | 做了什么 | 怎么知道的 | 结果 |
|---|---|---|---|
| 169 | 参照机 APK 全量反汇编 + 三方配置对照 | 🟡 dex/JSON | 两机 raw 逻辑同构；本机 `algo_switch_config` 无 master 节；参照机 `inAps` tag 不存在而本机=1 |
| 169补 | Zeku 当场纠正"主摄 RAW 最大 4096" | 🟢 dumpsys+DNG头 | 8192 合法；GR 实拍 8192×6144（75.5 MB） |
| 170 | B2/B3/B4/B5 四补丁逐个上机 | 🟢 探针+日志 | 决策可改（1→61）但出 42MP 白图 / 普通 RAW abort |
| 170补 | 逐行比 GR 与大师建流 | 🟢 logcat | **取流完全一样**，只差 captureMode 代号 |
| 171 | 补 `[OemCamSeamlessSettingMap]` 0x8009 六行 | 🟢 上机 | **仍 abort，栈与流一字不变** |
| 172 | JPG/RAW MAX 常显；试开 HAL 日志 | 🟢 上机 | 四项菜单都在；HAL 明细被 `isTestLogEnabled=0` 挡住，vendor tag 也绕不过 |
| 173 | 反编译 sensor mode 两张表 | 🟡 Ghidra+objdump | `Mode[]` 查询函数**零调用**（死代码）；真正在跑的是 uilayer 的 `GetSensorModeIndexByCaps` |
| 174 | 发现挂的是实验配置 + 四次单变量实验 | 🟢 日志+md5 | 见 §2.5 |

### 2.5 第 174 轮的四次实验（今天）

| 实验 | 改了什么 | 结果 |
|---|---|---|
| **E0** | 先查"到底挂的哪份配置" | 手机挂 `1cbda986`（第169轮实验版），模块 `2c6e7002` 早被顶掉；再 umount 露出原厂 `5f10a620` |
| **E1** | RAW 流 由 `rear_main` 改 `var_camera`（不再钉物理相机） | `physicalId` 2→-1；**第一层崩溃（GetFreeHolder）消失**，改崩在 `ForwardDeterminConfigInfo` |
| **E2** | 恢复模块原版配置，拍普通 RAW | **不崩不出片**：`endConfigureLocked: Unsupported set of inputs/outputs`（9 条流超限） |
| **E3** | 用例 9 条流 → 6 条 | 会话通过，但崩在同一处 |
| **E4** | 再删到 3 条（正好 APS 要的 3 条） | **仍然同一处 abort** |

E4 之后把 abort 那一行找出来了（🟡+🟢）：

```c
// NodeBase::SetupRequestData（文件 0x228e34）
if (请求不在节点的表里 && 节点的待处理队列已满) {
    OLogE("%s frame:%u counter:%u overflow size:%zu");   // 0xc78
    RaiseSignalAbort(NULL);                               // 0x2292c4 尾调用，故无 abort message
}
```

⇒ 真实机制是**"某节点一直不收单 → 队列满 → HAL 自保式自杀"**，不是"缺一份配置"。

---

## 3. 已作废 / 错误的结论（逐条声明）

> 每条写清：**当时怎么得出 → 为什么错 → 现在正确的说法 → 推翻它的证据**。

### W1 ❌「本机主摄 RAW 最大只有 4096×3072，出不了 50MP RAW」

- **怎么得出**：第 82 / 141 轮看 `dumpsys media.camera` 的公开 RAW 输出列表只看到 4096×3072；配置写的 8192 没单独验证。
- **为什么错**：`availableRawSizes` 里明确有 8192×6144；GR RAW MAX 实拍 DNG 读头就是 8192×6144（75.5 MB）。
- **现在的说法**：8192 合法、能出；但**是否真 50MP（remosaic）读出仍未证实**（可能含放大）。
- **证据**：第 169 轮 Zeku 当场纠正；`IMG20261126181633.dng` 读头。

### W2 ❌「补 [OemCamSeamlessSettingMap] 的 0x8009 六行就能修」

- **怎么得出**：第 171 轮三方配置对照，发现本机 0x8009 的 sensor mode 登记是 0x0000，参照机是"真实 caps"，判断为缺登记。
- **为什么错**：补完六行上机，**栈与请求流一字不变**（🟢）。第 173 轮进一步证明：这张 `Mode[]` 表的查询函数 `GetSensorModeIndex` 在本库**零调用**（objdump 全库无 `bl`、无 PLT 桩、无函数指针），是死代码。
- **现在的说法**：往 `Mode[]` 加行**不可能改变行为**，该配置表不在通路上。
- **证据**：第 171 轮 `b6` 日志；第 173 轮 `sensor-mode-index-findings.md`。

### W3 ❌「Mode[63..65] 第二列是 caps、0x0000 是占位」

- **怎么得出**：把 `[OemCamSeamlessSettingMap]` 的两段（前段 `sensorName[caps][opMode]`、后段 `Mode[N]`）混淆了。
- **为什么错**：`Mode[N]` 列语义是 operation_mode / feature_mask / index / sensorList；0x0000 是**合法 feature_mask**（`Mode[2]`、`Mode[54]` 也是 0x0000）。
- **现在的说法**：第 2 列是 feature_mask，不是 caps；"参照机六条真实 caps"这个前提不成立。
- **证据**：第 173 轮 `init_sensor_mode_index.c` 伪码 + 配置原文。

### W4 ❌「配置全基线」

- **怎么得出**：第 172 轮只看到 mount 里有 `camera_unit_config`、模块 payload 也在，就认定生效的是模块配置。
- **为什么错**：实际挂的是第 169 轮实验文件 `1cbda986`；模块 20:16 挂的 `2c6e7002` 早被顶掉；再 umount 一层直接露出原厂 `5f10a620`。
- **后果（严重）**：**第 169–172 轮的全部结论都建立在实验配置上**，其中若干"做 X 没用"的判断需要打折。
- **现在的说法**：实验前后必须 `md5sum` + 逐层 `umount` 确认；结束必须还原。
- **证据**：第 174 轮 E0。

### W5 ❌「崩因是缺 deterministic config」

- **怎么得出**：第 168/170/171 轮只看崩溃栈的**符号名**（`ForwardDeterminConfigInfo`），从名字推断"找不到确定性配置"。
- **为什么错**：第 174 轮用符号表 + 尾调用分析确认：`ForwardDeterminConfigInfo+0x2908` 那条其实是 `bl SetupRequestData`，而 `SetupRequestData` 末尾是 **`b RaiseSignalAbort`（尾调用，不改返回地址）**，所以栈把调用者算到了 Forward 头上。真实 abort 是**节点队列溢出保护**。
- **现在的说法**：是"某节点一直不收单、队列积压到上限 → HAL 自杀"，不是查表失败。
- **证据**：第 174 轮 `work/setup_request_data.c` + 符号地址表。

### W6 ❌「改用例就能解决」

- **怎么得出**：第 169–171 轮反复改用例（hqraw-gr / hqraw-ref / hqraw-ref-min），看到崩溃点变化就认为方向对。
- **为什么错**：第 174 轮 E1–E4 四个单变量实验证明，改用例只是**换了个崩溃层**（离线元数据 → 框架拒收 → 队列溢出），**从未走到出图**。
- **现在的说法**：用例是必要条件之一，但不充分；master 拍摄模式下没有跑通的组合。
- **证据**：`b9`/`b10`/`b11`/`b12` 四份日志。

### W7 ❌「GetSensorModeIndex 是按 caps 查表」

- **怎么得出**：第 172 轮从参数类型（uint, std::string）推断第一个参数可能是 caps。
- **为什么错**：第 173 轮确认 key 是 **feature_mask + 传感器名**，caps 不参与；且该函数**零调用**。
- **现在的说法**：真正在跑的是 uilayer 的 `GetSensorModeIndexByCaps`，key = `<sensor>[0xCAPS][0xOPMODE]`，先精确、返回码 6 才回落 `[-1]`。
- **证据**：第 173 轮两份伪码。

### W8 ❌「Ghidra 地址 = 文件偏移」

- **怎么得出**：第 172 轮直接拿 Ghidra 地址去 objdump 里 grep 调用点。
- **为什么错**：两者差 **0x100000**（镜像基址）。因此当时"找不到调用者"和"有 3 个 xref"两个判断都建立在错地址上；后来证明那 3 个 xref 落在 `.eh_frame`，是假阳性。
- **现在的说法**：Ghidra 地址 = 文件 vaddr + 0x100000；tombstone 里是模块相对地址（= 文件 vaddr）。
- **证据**：第 173/174 轮 objdump 复核。

### W9 ❌「JPG MAX 与 RAW MAX 同一物理前提，把菜单开出来就能用」

- **怎么得出**：第 143/145 轮看到两者都走 `...MASTER_HQRAW` 节点，认为只是编码不同。
- **为什么错**：菜单确实能开（第 172 轮已常显），但**一按快门就崩**；JPG MAX 会话声明的 8192×6144 RAW 流 "Frames produced: 0"。
- **现在的说法**：门控（菜单）只是第一关，**拍摄链路才是墙**，且与 RAW MAX 是同一堵墙。
- **证据**：第 142 轮 tombstone 27/28；第 172 轮四项菜单实机确认。

### W10 ❌「换个 raw 值（super_raw / hq_raw）就能出片」

- **怎么得出**：第 169 轮看到专业模式靠 super_raw 出 DNG，推断大师答同一个词即可。
- **为什么错**：第 169 轮 Stage B 实测——改 super_raw 仍 0 字节；改 hq_raw 在 8192 上崩。两机 raw 逻辑同构也说明"词"不是差异。
- **现在的说法**：raw 值只是入口；能否出片取决于**拍摄模式（APS captureMode）**与 HAL 节点图能否走完。
- **证据**：第 169 轮 Stage A/B；第 174 轮探针（raw=super_raw 但 apsCapMode=master）。

### W11 ❌「9 条流的 professional_case 是可用配置」

- **怎么得出**：SAT 移植时照抄一加 15 用例结构，认为条数多只是"更全"。
- **为什么错**：第 174 轮 E2 实测 framework 直接拒收（Unsupported set of inputs/outputs），**不崩也不出片**；原厂 `professional_case` 只有 5 条流。
- **现在的说法**：流表有硬上限；SAT 移植把用例从 5 扩到 9 条已超限。
- **证据**：`b10-baseline-raw-20261127.log`。

### W12 ⚠️「大师 RAW 已验收」——需要限定

- **怎么得出**：第 82 轮实拍 `IMG20261114164654.dng`（10.37 MB，ColorMatrix 正常），第 140 轮又修好回看方向，于是记为"已验收"。
- **为什么要限定**：那是**第 82 轮方案**（单摄 + super_raw + getApsModeName→professional）成立时；2026-11-18 为修 JPG 焦段**恢复 SAT** 后，RAW 又拍不出（当时 HANDOFF 已写"已知代价"，Zeku 确认接受）。
- **现在的说法**：不是没做出来过，是**后来被 SAT 回退掉了**。这决定了今天的最优解（§5）。
- **证据**：第 82 轮实拍文件；第 83 / 11-18 轮记录。

---

## 4. 目前仍然成立的事实（可直接拿来用）

| # | 事实 | 等级 | 怎么来的 |
|---|---|---|---|
| F1 | 大师会话 opMode = **0x8009**（与专业模式同 opMode）；`mode_operation_mode` 里没有 master | 🟢🟡 | 配置 JSON + b8 日志 `operation_mode: 0x8009` |
| F2 | 大师 RAW 一拍的 APS 拍摄模式是 **master**，raw 值已被 hook 成 super_raw | 🟢 | 第 174 轮 MasterMaxProbe |
| F3 | 崩溃真实位置 = `NodeBase::SetupRequestData` 的**节点队列溢出保护**，传 NULL 故无 abort message | 🟡🟢 | 伪码 + 符号表 + tombstone |
| F4 | 崩溃前应有 `"%s frame:%u counter:%u overflow size:%zu"` 错误日志（被 release 闸门挡住） | 🟡 | 伪码 0xc78 |
| F5 | `Mode[]` 查询函数零调用；`[OemCamSeamlessSettingMap]` 的 Mode 段对运行无影响 | 🟡 | 第 173 轮 objdump |
| F6 | RAW 流钉在物理相机（rear_sat 会话 + rear_main 流）会触发逐 physical camera 建离线元数据，进而在 GetFreeHolder 崩 | 🟢 | 第 174 轮 E1（改 var_camera 后该崩溃消失） |
| F7 | 逻辑相机（device 0）`physicalIds = [3,2,4]` | 🟢 | dumpsys 缓存 |
| F8 | GR 与大师的建流组合可以完全一样，差别只在 captureMode 代号 | 🟢 | 第 170 轮补记逐行比对 |
| F9 | 本机 `professional_case` 被 SAT 移植扩到 **9 条流**，会超限被拒收 | 🟢 | 第 174 轮 E2 |
| F10 | 8192×6144 RAW 是合法输出（GR 实拍）；是否真 50MP 读出未证实 | 🟢🔴 | DNG 读头 |
| F11 | `hq.raw.support`（RAW MAX 菜单）与 `master.mode.version == 2.1`（JPG MAX 菜单）是两个独立门控，现已常开 | 🟢 | 第 172 轮四项菜单 |

---

## 5. 现在卡在哪、还剩哪条路

### 5.1 卡点

**master 拍摄模式下，HAL 节点图走不完一次 RAW 拍摄**：给 9 条流被框架拒收；给 6 条 / 3 条能建流，但节点队列积压到溢出、HAL 自杀。
这不是配置问题，是这条链路在本机 ROM 里没有对应实现。

### 5.2 唯一的解（需 Zeku 点头）

把 **RAW 这一拍的 APS 拍摄模式**改回 `professional`（第 82 轮验证过：super_raw + professional → 10.37 MB 真 DNG）。

- 现状：代码里**有**这个 hook（`ApsDataConvert.getApsModeName`），但探针显示**没生效**（apsCapMode 仍是 master）。
- 风险边界：只改 RAW 这一拍；JPG、取景、焦段全不动。
- 为什么必须问：任务书 §5 写着「不许借 GR / 专业模式链路」——这正是那条红线。

### 5.3 不要再做的事

- ❌ 改 `[OemCamSeamlessSettingMap]` / `Mode[]`（不在通路上）
- ❌ 换 raw 值（raw / super_raw / hq_raw 都已试）
- ❌ 只改用例或只改流表（E1–E4 已证只换崩溃层）
- ❌ 指望 release 版 HAL 打日志看真相（`isTestLogEnabled=0`，vendor tag 也绕不过）
- ❌ 在实验配置上做判断而不先核对 md5

---

## 6. 证据文件索引

| 内容 | 路径 |
|---|---|
| 任务书 v2（现状 / 已排除的路） | docs/master-raw-v2-task.md |
| 任务书 v1（Stage A） | docs/master-raw-port-task.md |
| MAX 格式任务书 v2 | docs/max-formats-task.md |
| 第 143 轮崩溃点报告 | docs/max-meta-failure-report.md |
| 第 145 轮补查 | docs/max-meta-followup-report.md |
| sensor mode 两张表全解 | artifacts/master-raw-v1/sensor-mode-index-findings.md |
| 物理钉扎 / 用例来源 | artifacts/master-raw-v1/usecase-pinning-findings.md |
| 参照机三方配置对照 | artifacts/master-raw-v1/hwconfig-master-diff.md |
| SeamlessPolicy 结论 | artifacts/master-raw-v1/seamlesspolicy-findings.md |
| Stage A 两机比对 | artifacts/master-raw-v1/stage-a-findings.md |
| MAX v3 Stage 1 | artifacts/max-v3/stage1-findings.md |
| 反编译伪码 | artifacts/master-raw-v1/work/*.c |
| 日志 | artifacts/master-raw-v1/logs/b2 … b12-*.log |
| 配置变体 | artifacts/master-raw-v1/CameraUnitConfig.*、artifacts/max-v3/camera_unit_config.* |

---

## 7. 给下一个窗口的三句话

1. **先核基线再动手**：`md5sum` + 逐层 `umount`，确认挂的到底是谁。
2. **分清 🟡 静态事实和 🔴 推断**：栈上的符号名不等于机制，名字像"deterministic config"不代表真是它。
3. **红线只有一条**：要不要让 RAW 这一拍走 professional 拍摄模式——**必须 Zeku 点头**，别自己开。
