# 大师 RAW 任务书 v2（交接新窗口，2026-11-26 23:25）

> 目标机：realme GT8 Pro（RMX5200 / lafa），相机 7.006.120，Android 17，已 root + LSPosed。
> 参考机：Find X9 Ultra（PMA110）、Find X10 Pro Max（PMX110）、一加 15（PLK110）。
> 上一版任务书：`docs/master-raw-port-task.md`（v1，Stage A 已按它做完）。本文件是**接着往下做**的那一版。

## 0. 任务与验收

让**大师模式的普通 RAW**出 4096×3072 真 DNG（可解码、有 ColorMatrix / AsShotNeutral、不偏粉），
**代号必须保持原厂 `master`**（不许改写成 professional），不崩、不卡、大师 JPG 不受影响。

RAW MAX / JPG MAX 现在是**常显**的（见 §2），可以作为同一条链路的对照组，但验收只看普通 RAW。

## 1. 现在就能接手的起点

| 项 | 值 |
|---|---|
| 手机装的 APK | `8d03f8dc…`（工作树 `~/OmniCam-wt/maxv3`，分支 `wt/maxv3`，HEAD `c70bab5`） |
| 用例 | 原版 `1cbda986…`（`/odm/etc/camera/config/camera_unit_config`，没有额外 bind） |
| 硬件配置 | 原版 `e1d07556…`（上一轮的实验已回滚，`umount` 过） |
| marker | `master_mode`、`master_max_probe`、`master_vendor_log`（其余 master_raw_* 已清） |
| 相机 | 已停，租约已还，随时可用 |
| 日志属性 | 全部复位（`persist.camera.logInfoMask=0` 等） |

开工先跑：`git status --short`（主树）+ `tools/phone.sh status`。

## 2. 已经确证的事实（别重查）

1. **App 侧 raw 值两机同构**：本机 `BaseMode.la()`（classes12.txt:988340）与参照机 `BaseMode.qa()`（classes7.dex 0x19296c）逐行相同；
   普通 RAW 都答 `"raw"`，RAW MAX 才答 `"hq_raw"`。⇒ "补一个词"这条路不成立。
2. **决策表**：lafa 里**没有任何节点接受 `raw_value="raw"`**；`ALGO_HYBRIDRAW_MASTER_HQRAW`（algo[34]）接受 hq_raw/jpg_max，
   默认 12MP BINNING + RAW16 + HR_PSL；参照机 PMA110 的同名节点是 RAW10 + QBC + 2DOL（50MP 默认）。
3. **JPG MAX / RAW MAX 已常显**：`MasterModeUnlock.VERSION="2.1"`（JPG MAX 要求精确 2.1）+ 不再强制 `hq.raw.support=0`。
4. **崩溃点固定**：`SIGABRT ← ChiMetadatamanagerImpl::GetFreeHolder ← ChxOfflineMetaOps::OfflineMetadataCreateWithUsage
   ← OemLayer::OUsecaseDefault::CreateCaptureRequestInputMeta`；请求流固定为
   `capture_meta 1920×1440 + preview + capture_raw10_fullsize 8192×6144 + raw_output 4096×3072`。
   **只在 captureMode=master 时崩**；GR 模式用同一套流不崩。
5. **`DetermineBySnapshot`（0x26cef4）改写 caps 位图**：0x0008=Izoom、0x0010=QBC、0x0020=FullSizeRaw；
   关键分支 `if ((caps>>5 & 1)==0) caps &= 0xffc7;` —— **没有 FullSizeRaw 位就把 QBC 一起清掉**。
6. **caps 表来源**：`OCommonContext::InitSensorModeIndexList`（**0x24c000**）解析 `OemCamSeamlessSettingMap` 建表；
   `SensorModePolicy::GetSensorModeIndex`（**0x270ce0**）按 key 查表。字符串 `OemCamSeamlessSettingMap`（0x1892a1）的 4 个 xref 全在建表函数里。
7. **`GetSensorModeIndexByCaps` 不在 oemlayer 库里**——本库只有 `parm is empty, please config it`（0x16c7d7），
   所以查表失败**静默回默认值**，logcat 里看不到错。
8. **配置表三方对照**（lafa / PLK110 / PMA110）：master 的 opMode(0x8030) 条目三机一致；差异只在**专业模式 0x8009 的 sensor mode 登记**
   （本机是 `caps=0x0000` 占位，参照机是 6 条真实 caps）。**补了这 6 行后仍然 abort**，说明不是这块拼图。

## 3. 已经排除的路（别再试）

| 试过的 | 结果 |
|---|---|
| 把 `la()` 的 raw 改答 `super_raw` / `hq_raw` | 0 字节 / 仍在 8192 上崩 |
| B2：master 算法白名单整块换参照机（`master_raw_native`） | 决策动了（featureType 1→61），RAW MAX 出 42MP 白图 |
| B3：把 HQRAW 节点结果换成 12MP BINNING（`master_raw_12mp`） | 仍 abort（用例要 8192） |
| 改用例 `raw16_output 4096` + `isFullSizeEnable` 答假（`master_raw_force12`） | app 侧 raw16 表面仍是 8192(app)/4096(hal) → abort |
| 让普通 RAW 命中 12MP 链（`master_raw_rawnode`） | **相机假死**（预览帧加不进去），比 abort 更难恢复 |
| 补 `CameraHWConfiguration` 的专业模式 sensor mode 六行 | 仍 abort（栈与流完全不变） |
| 开 CamX info 日志（`persist.camera.logInfoMask`） | 能开，但 oemlayer 明细被 release 门槛挡住（`isTestLogEnabled=0`） |
| 注入 vendor tag `com.oplus.offlinelogAlwaysOn=1`（`master_vendor_log`） | 注入成功（patched 12 vendor tags），日志仍关 |
| 真写 `/odm` 分区 | 不需要：三份配置都是普通文件，bind mount 等效且可回滚 |

## 4. 下一步：把 caps 表的 key 读出来（**已完成，见 §4.1**）

> ⚠️ **2026-11-26 第 173 轮已做完这一节**，结论与本节原来的假设不同，先读 §4.1 再往下：
> - `Mode[]`（feature_mask 表）的查询函数 `GetSensorModeIndex` 在本库**零调用**，表建了没人查 ⇒ 往这里加行无效；
> - 真正在跑的是 `camera.oemlayer.uilayer.so` 的 `GetSensorModeIndexByCaps`（caps 表），而 fullsize 行本来就是通配 `[-1]`；
> - `Mode[63..65]` 第 2 列是 **feature_mask** 不是 caps，`0x0000` 是合法值不是"占位"。
> - **这两张配置表都不在通路上，不要再改**；新卡点是 `CreateCaptureRequestInputMeta` 的「多 physical camera → 逐个建离线元数据」分支。
> 细节：[`artifacts/master-raw-v1/sensor-mode-index-findings.md`](../artifacts/master-raw-v1/sensor-mode-index-findings.md)

### 4.1 第 173 轮结论（2026-11-26 23:45）

| 问题 | 答案 |
|---|---|
| ① 建表读什么 | key `Mode[i]`；前 3 个整数 = **operation_mode / feature_mask / index**，第 4 个起是传感器名；**只有 operation_mode == 当前 `*(uint*)(ctx+0x4238)` 的行入库**；记录 32 字节 `{u32 feature_mask, u32 index, vector<const char*> names}`；**不排序不去重**，顺序 = 文件行序 |
| ② 查询 key | 线性扫描：先 `feature_mask` 32 位精确相等，再传感器名 strlen+memcmp 整串相等；命中返回 index，表空/全不中返回 **-1**；**caps 不参与** |
| ② 但它是死代码 | objdump 全库无 `bl 0x170ce0`、无 PLT 桩、无函数指针；REA 报的 xref 全在 `.eh_frame`（假阳性） |
| ③ 真正在跑的查表 | `StaticSupportCapabilities::GetSensorModeIndexByCaps`@uilayer 0x1205f8：先 `<sensor>[0xCAPS][0xOPMODE]`，**返回码 6 才回落** `<sensor>[0xCAPS][-1]`；caps **完全相等**；两次失败 → 报 `please config` 且不写出参 |
| ③ master 配哪一行 | **没有可补的行**：fullsize（0x0020/0x0030）已是通配行；master/GR 的表内差别只有 `lafamain[0x0004]`（2 vs 41，binning 类）；master 会话 opMode 实测 **0x8009** |
| 下轮抓手 | `CreateCaptureRequestInputMeta+128` = `CreateMetaWithUsage(usage=0)`，只在逻辑相机 physical 数 ≥2 时循环；GR 那次 `physicalId:-1`，master 那次 `rear_main physicalId 2` |

要回答三个问题，全部离线（REA + Ghidra，库已拉下来：`artifacts/master-raw-v1/work/lib/camera.oemlayer.v2.so`，2.9 MB）：

1. **`InitSensorModeIndexList`（0x24c000）**：每条 `SensorModeIndexInfo` 从 `OemCamSeamlessSettingMap` 读哪几个字段？
   排序/去重规则是什么？`sensor[caps][opMode]` 三者谁先比？
2. **`GetSensorModeIndex`（0x270ce0）**：查询 key 的顺序、是否要求 caps **完全相等**、**查不到返回什么**（默认 index 是多少、caps 怎么填）。
3. 把 **master（featuretype 61）** 这次请求实际带的 caps 与表项对齐：缺的是哪一位（多半是 0x0020 FullSizeRaw），
   对应要在 `CameraHWConfiguration.config` 的哪张表、哪一行补。

顺带验证一个假设：**上次补的 0x8009 六行为什么没生效**——很可能查询 key 里的 opMode 不是 0x8009，或要求 caps 精确相等。

### REA 调用约定（这轮踩过的坑）

```text
open_binary(path)                    # 不要传 detail
search_procedures(pattern=…)         # 参数名是 pattern；mode 只接受 literal/regex
procedure_pseudo_code(procedure=…)   # 参数名是 procedure，可传符号名或 0x 地址
procedure_callers(procedure=…), xrefs(address=…), search_strings(pattern=…)
```
返回里正文在 `normalized_result`（有时是字符串，有时是对象，先打印类型再取字段）。

## 5. 上机纪律（沿用 AGENTS.md，但这里再强调）

1. 一次只改一个变量，**每个变量一个 marker，默认关**，验证完删干净并写 HANDOFF。
2. 改配置/挂载前先 `umount` 旧层；手写 bind mount **必须** `chcon u:object_r:vendor_configs_file:s0`。
3. 改完必须重启相机进程；如果改的是 `/odm/etc/camera/*`，还要 kill `vendor.qti.camera.provider-service_64` 让它重读。
4. **决策表补丁会让相机假死**（不是崩溃）。解卡四步：删 marker → `force-stop` → 还卡就 `kill -9` provider → 重开相机，
   用 `tools/phone.sh ui` 能读到控件树即说明界面活着。
5. 相机一停立刻 `tools/phone.sh release`；不要长时间开着相机。
6. 不许改大师代号，不许借 GR / 专业模式链路（Zeku 明确红线）。

## 6. 文件索引

| 内容 | 路径 |
|---|---|
| 上一版任务书（Stage A 结论） | `docs/master-raw-port-task.md` |
| 本轮全部结论 | `docs/HANDOFF.md` 第 169–172 轮（含 4 段补记） |
| 三方配置对照 | `artifacts/master-raw-v1/hwconfig-master-diff.md` |
| SeamlessPolicy 结论 | `artifacts/master-raw-v1/seamlesspolicy-findings.md` |
| 伪码 | `artifacts/master-raw-v1/work/{fwd_determin_pseudo.c,determine_by_snapshot.c,get_sensor_mode_index.c}` |
| 对照脚本 | `artifacts/master-raw-v1/work/hwcfg_{cmp,full,3way,caps,ops}.py` |
| 日志证据 | `artifacts/master-raw-v1/logs/b2…b8-*.log`（b8 是开了 CamX info 的那份） |
| 一份 8192×6144 参考 DNG | 手机 `/sdcard/DCIM/Camera/IMG20261126181633.dng`（GR RAW MAX，75.5 MB） |

## 7. 收工清单

- [ ] 撤掉本轮所有 marker（`master_vendor_log` 也要撤），恢复原版配置（`/odm/etc/camera/*` 无额外 bind）
- [ ] 相机 `force-stop`，租约 `release`
- [ ] HANDOFF 写"第 XXX 轮"：现象 / 根因 / 改法 / 验证 / 设备状态 / 排除了什么
- [ ] `git status` 干净后提交（只 add 自己的文件）
- [ ] 中间产物清理：`python3 tools/cleanup.py`（先 dry-run）

## 8. 如果只能做一件事

**把 `InitSensorModeIndexList`（0x24c000）和 `GetSensorModeIndex`（0x270ce0）的 key 读出来**，
回答"master 的 featuretype 61 该配哪一行"。这一个答案决定后面是"补一行配置"还是"这条路在 master 代号下根本不通"。
