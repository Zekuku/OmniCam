# 大师模式 SAT 与 MAX 格式移植任务书

## 目标与当前基线

参考 OPPO Find X10 Pro Max（PMX110，ColorOS 17.0.1.202，相机 7.013.51），让 realme GT8 Pro（RMX5200 / lafa，相机 7.006.120）的**大师模式**支持 JPG 和 RAW 共用 SAT 切镜会话，并逐项实现 JPG MAX、RAW MAX。验收时区分 SAT 会话、实际选用的物理镜头、参与成片的物理输入，以及传感器读出和最终输出尺寸。

- Zeku 实测 lafa 原厂**专业模式** JPG 走 SAT、RAW 走单摄。现装的**模块大师模式**已恢复 SAT 支持，普通 RAW 曾能成片，但恢复 SAT 后 Zeku 确认焦段不可选。这是首个待定位的回归。[先前的 SAT 改动](HANDOFF.md#L8666)
- 当前源码通过 `MasterModeUnlock` 保留 `raw → super_raw` 与 APS `master → professional` 适配，仍压住 `hq.raw.support`，大师版本保持 2.0。`Wide21Stop.nativeStops()` 只用于哈苏超清，大师使用 SAT 倍率映射。新工作树只继承已提交内容，开工先核对当前部署和这几处源码差异。[MasterModeUnlock](../lafa-port/app/src/main/java/local/jiege/hook/mastermode/MasterModeUnlock.java) · [Wide21Stop](../lafa-port/app/src/main/java/local/jiege/hook/wide/Wide21Stop.java)

## 参考 ROM 与 APK 证据

参考 APK SHA-256 为 `90e2672d8230ad29d1c6fb2304bfceb9d99660e647fd299bb25d48521fc4fb2e`。REA 完成包身份核对（父记录 `ev_d2d7f94775ea59f0184ef578b00898e07490be0ac1bbf9b713b4efb640a86dc1`）。JADX 在整包方法索引阶段超出 Java 堆。本轮用 SDK Build Tools 36.0.0 的 `dexdump` 复核 APK 内 `classes.dex`、`classes7.dex` 方法，所用 DEX 副本与 APK 成员逐字节一致。ROM 部分使用此前从同版本 OTA 提取的配置。 [参考 APK](../artifacts/x10pro/camera_7.013.51.apk) · [REA 证据包](../artifacts/x10pro/master-routing/max-formats-rea-evidence.json) · [OTA 提取记录](HANDOFF.md#L4475)

| 层 | 已确定的静态行为 | 待取证 |
|---|---|---|
| SAT 与切镜 | `em.n0.getSupportFunction("func_sat_camera")` 直接读 `master.mode.sat.support`。`em.n0.F7()` 在开关为真时设置变焦配置字段，`Eg()` 也经该开关走额外分支 | PMX110 实际配置值与四格式切换时的运行状态。[SAT 字节码](../artifacts/x10pro/master-routing/sat-branches.txt#L10) · [Eg 字节码](../artifacts/x10pro/master-routing/format-branches.txt#L1064) |
| 普通 JPG | PMX110 的 `professional_case` 声明 `rear_sat` 预览和三颗物理镜头各自的 RAW 相关输入。APS `MASTER` 的混合 RAW 决策入口要求 `isFromMainMenu` 和 `isHybridRawEnable` | 具体拍摄时的 APS 分支和物理输入。[ROM 会话](../artifacts/x10pro/rom/config/camera_unit_config#L191) · [APS 入口](../artifacts/x10pro/rom/config/oplus_camera_preview_decision_config.plain.json#L393) |
| 普通 RAW | 参考 ROM 的 `ALGO_SUPER_RAW` 条件含 `APS_CAPMODE_PROFESSIONAL`、`rawValue != none` 和曝光门限，默认 RAW16、binning。另有 `master` 算法表，主摄实体里 `super_raw=0`、`hybridraw=1`。App 的 `em.b0.Tb()` 会查询 RAW 键支持、镜头切换能力和 `raw.camera.type.support` | 查清 PMX110 选普通 RAW 时的真实 `raw_value`、capmode、用例和文件输出。`Tb()` 是候选入口，其返回值与焦段禁用的关系仍待追踪。[普通 RAW 决策](../artifacts/x10pro/rom/config/oplus_camera_preview_decision_config.plain.json#L693) · [master 算法表](../artifacts/x10pro/rom/config/oplus_camera_algo_switch_config.plain.json#L525) · [RAW 支持条件](../artifacts/x10pro/master-routing/format-branches.txt#L215) |
| JPG MAX / RAW MAX | `em.n0.ek()` 分别过滤 `jpg_max` 和 `hq_raw`。JPG MAX 依赖大师版本**精确等于 2.1**以及 `master.jpg.max.support`，RAW MAX 检查 `master.hq.raw.support`。两值均可进入 `ALGO_HR_MASTER_HQRAW`，还需 `hqRawIsoLimiter` 和 `turboRawNightLimiter`。该节点默认请求 RAW16、2DOL、HybridRAW，后续按档位及场景改分支。PMX110 HQ RAW 用例声明 `rear_sat` 预览和各物理镜头的 `capture_raw10_fullsize` 等流 | 逐格式确认编码器、物理镜头、传感器读出尺寸和落盘尺寸。[菜单过滤](../artifacts/x10pro/master-routing/format-branches.txt#L1097) · [JPG MAX 门控](../artifacts/x10pro/master-routing/max-gates.txt#L1) · [MAX 决策](../artifacts/x10pro/rom/config/oplus_camera_preview_decision_config.plain.json#L1888) · [HQ RAW 用例](../artifacts/x10pro/rom/config/camera_unit_config#L192) |

静态资料能证明参考 ROM 定义了 SAT 预览与各镜头输入，参考机各格式默认路由、实际参与曝光的镜头和融合行为仍需配置实值或真机证据。

## 接手执行顺序

1. **先定位普通 RAW 的焦段锁。** 从 lafa 原厂专业 JPG/RAW 与当前模块大师 JPG/RAW 做四组对照。对同一拍摄条件记录格式值、焦段控件可用状态、有效 SAT 支持、逻辑/物理 camera ID、切档前后会话、请求倍率和 APS capmode。顺着 `pref_raw_control_key` 的变更回调追到变焦启用判据，以及 session 的 `professional_case` 选择点。参考机先追 `em.b0.Tb()` 的调用方，再核对 `em.n0.F7()/Eg()`，以实际分支为准映射 lafa 对应方法。将焦段禁用与切档后会话拒绝分别取证。保住当前可用的 DNG 路径，每轮只改变一个判据或一处路由。
2. **找 lafa 可用的 SAT RAW 流组合。** 对比目标运行时加载的配置和仓库候选。当前候选 `professional_case` 的预览为 `var_camera`，多项 RAW/元数据流指向 `rear_sat`。PMX110 对应配置为 `rear_sat` 预览，RAW 输入分列至各物理镜头。先确定 lafa 支持的逻辑/物理流归属、RAW10/RAW16、尺寸、并发组合和 DNG 标定，再决定是否最小调整用例。确认普通 RAW 可切镜、出有效 DNG 后继续 MAX。[lafa 用例](../module/lafa_look/payload/master_sat/camera_unit_config#L698) · [PMX110 用例](../artifacts/x10pro/rom/config/camera_unit_config#L191)
3. **独立验证两个 MAX 分支。** lafa 已有 `ALGO_HYBRIDRAW_MASTER_HQRAW`，先比较该分支与 PMX110 的输入、门限、featureType、传感器模式和输出路径。旧试验的 RAW MAX 请求 `8192×6144` RAW16，而当时枚举到的 lafa RAW_SENSOR 上限为 `4096×3072`，camera provider 在 `ForwardDeterminConfigInfo` 处 SIGABRT。压低输入后出现的 42MP 偏粉成片仍缺相关调校元数据。先取目标机实际可用的 RAW10 full-size/2DOL、RAW16、remosaic 和标定证据。按镜头限制开放范围，保留可回退的 12MP 基线。只有真实读出、稳定成片且颜色/元数据通过才开放对应 MAX 选项。当前证据尚不足以承诺 lafa 原生 50MP RAW。[lafa HQRAW 决策](../artifacts/x10pro/rom/config/lafa_preview_decision_config.plain.json#L4221) · [失败样张与日志摘要](HANDOFF.md#L6404)
4. **验证与交付。** 在独立工作树记录 APK 摘要及模块挂载基线，借租约短测。各格式选 `0.6× / 0.9× / 2× / 2.7×`，连续切换 JPG↔RAW、再试两个 MAX 实际支持的镜头。比对逻辑会话、物理镜头和 APS 日志，检查 JPG 可解码、DNG 有真实 CFA 数据及 ColorMatrix/AsShotNeutral、文件非零、视野正常。保留延迟复读，检查文件最终完整性。焦距 EXIF 作为辅助证据，镜头与视野以物理 ID 和同机位画面对照为准。遇 provider 崩溃、空片或偏粉立即回退当轮实验，附完整日志和复现条件。[项目手机与回滚约定](../CLAUDE.md)

本轮为离线取证与交接。普通 RAW 的 SAT 切镜和两个 MAX 的真机实现仍待验证。
