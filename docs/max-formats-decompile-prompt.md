# 反编译任务：GT8 Pro 大师 JPG MAX / RAW MAX 拍摄失败

在桌面用 REA 做只读分析。目标机为 realme GT8 Pro（RMX5200 / lafa），相机 7.006.120。分析结果交回 OmniCam 的 MAX 工作窗口，用于判断下一轮是否存在一项可验证的原厂配置差异。只需报告、证据和只读观测点。无需改代码、安装包、改系统配置、复现崩溃或替换相机库。

## 已有证据

- JPG MAX、RAW MAX 的原生菜单都已分别打开。每次只开一种格式。实验仅将 `professional_hqraw_case` 替换为 lafa 原厂声明 `capture_meta: var_camera`、`preview: var_camera`、`raw16_output: rear_main`，其余用例保持第 142 轮基线。两种格式都在按快门后让相机服务中止，无新增照片。
- 2026-11-24 10:29:23、10:29:40、10:33:07 的设备 `/data/tombstones/tombstone_27`、`tombstone_28`、`tombstone_29`，分别对应两条 RAW MAX 试验期记录和一条 JPG MAX 记录。三个栈都在 `vendor.qti.camera.provider-service_64`，信号 SIGABRT。调用顺序如下。

| 调用 | 崩溃栈模块 PC |
|---|---|
| `OUsecaseDefault::ExecuteCaptureRequest` | `camera.oemlayer.v2.so+0x12e650` |
| `OUsecaseDefault::CreateCaptureRequestInputMeta` | `camera.oemlayer.v2.so+0x12dadc` |
| `ChxOfflineMetaOps::OfflineMetadataCreateWithUsage` | `com.qti.chi.offline.so+0x78e24` |
| `ChiMetadatamanagerImpl::Get` | `libcamxmetadata.so+0x45db4` |
| `ChiMetadatamanagerImpl::GetFreeHolder` | `libcamxmetadata.so+0x44a5c` |

- JPG MAX 崩前的 `dumpsys media.camera` 显示逻辑 ID 0、operation mode 32777，物理 ID 2 声明了 8192×6144、格式 `0x20` 的 RAW 输出，`Frames produced: 0`、`Total buffers: 0`。同会话另有 1920×1440 RAW 和预览流。公开 RAW 输出上限为 4096×3072，厂商模式表出现 8192×6144。当前只能确认高分辨率请求被声明。

## 输入文件

| 顺序 | 文件 | 崩溃版本 Build ID |
|---|---|---|
| 1 | lafa `/vendor/lib64/libcamxmetadata.so` | `1e19df39652c4bc1d36bf4963fe4a0dc` |
| 2 | lafa `/vendor/lib64/hw/com.qti.chi.offline.so` | `784fc3b1aff242297d460cd81cab63f7` |
| 3 | lafa `/odm/lib64/hw/camera.oemlayer.v2.so` | `6b68f8acbfcbed51c05419e783b9d28e` |
| 按需 | lafa 原厂 `artifacts/OplusCamera_7.006.120.apk`，以及 Find X9 Ultra（PMA110）或 Find X10 Pro Max（PMX110）的对应库和 ROM 配置 | 各自记录实际值 |

本地资料根目录为 `~/OmniCam`。第三个库已有匹配副本 `artifacts/halcompare/camera.oemlayer.v2.lafa.so`。前两个库已确认存在于手机上的对应路径，可用只读 ADB 取出。以下为本轮核对的 SHA-256，按表格顺序排列。

```text
528d503e1df4e49c94f71135a3518c0d24b620a2d77c8abb800fb68cde5ca726  libcamxmetadata.so
b7517e889c424aef6077a46c148d96b77206f1363f17b079c60230e11b74ad61  com.qti.chi.offline.so
240a634bc982f2c9f0c24697c4f29c22965b5f1498ca2999437437171ca84de0  camera.oemlayer.v2.so
```

配置对照从 `artifacts/halcompare/lafa_camera_unit_config.json`、`module/lafa_look/payload/xpan/camera_unit_config`、`artifacts/pma110/rom/camera_unit_config` 和 `artifacts/x10pro/rom/config/camera_unit_config` 开始。APS 对照用同一目录下相应的解码决策表。lafa 节点为 `ALGO_HYBRIDRAW_MASTER_HQRAW`，X10 参考为 `ALGO_HR_MASTER_HQRAW`。这些表定义候选分支，第 142 轮未记录实际命中的 APS 节点。

## 查什么

1. **先查为什么拿不到拍摄元数据。** 在 `GetFreeHolder` 确认崩溃栈 PC 对应的调用与命中条件，并沿 `Get`、`OfflineMetadataCreateWithUsage`、`CreateCaptureRequestInputMeta` 向上追。列出影响选择元数据池的参数、单位或枚举、来源，以及该池在会话何处注册。检查静态证据能否区分池未建立、选择了不匹配的池、池耗尽或其他条件。无法从已存记录确定的运行值逐项标出。
2. **再查 8192×6144 RAW 流的生产方。** 围绕目标机实际对应的 `isFullSizeEnable`、`buildStreamSurface` 或实际同职责方法，只追够解释 `jpg_max` / `hq_raw` 怎么选择用例、尺寸、逻辑/物理相机与流格式。确认声明输出后由哪条配置或请求路径实际供帧，以及它跟元数据准备失败的先后关系。第一项若已给出确切的共用失败点，优先把第一项证据交回。
3. **只比较一条可核实的原厂差异。** 若能定位到某个选择条件或配置项，对照一台资料齐全的原厂 MAX 机，以及 lafa 已知可用的普通 RAW 或原厂高像素路径。给出最小的只读观测方案，说明在正常路径和 MAX 路径应看到什么值、看到什么会推翻当前解释。参考库缺失时标明缺哪个输入。

## 交回什么

- 一份 Markdown 报告。开头三行给出已证实的第一个失败点、还缺的运行证据、最值得核对的一个条件。
- 一张调用和参数表，每行含文件、Build ID 或 SHA-256、函数名、模块相对地址、条件/参数及它的来源。附最短的反编译片段和关键交叉引用。标清栈 PC 是调用点、返回地址还是函数内位置。
- 一张正常路径、两种 MAX、原厂参考的对照表。已证实、静态推断和未知标清。如果仍缺日志，只列最少的只读观测位置、字段和判定标准。
