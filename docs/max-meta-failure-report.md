# 大师 JPG MAX / RAW MAX 拍摄失败：元数据分配失败点静态取证

> 只读分析，未改代码/配置、未装包、未复现崩溃、未替换相机库。所有输入文件由手机只读取出并核对 SHA-256。
> 地址约定：REA/Ghidra 装载基址 **0x100000**，故 `Ghidra 地址 = 模块相对地址 + 0x100000`；三份 ELF 的 `.text` 满足 `vaddr == 文件偏移`，因此**模块相对地址 == 文件偏移**。

**已证实的第一个失败点**：拍摄请求准备输入元数据时，相机服务向**离线元数据客户端 `OfflineCamera_SettingParameter`（usage 0、subClient 0、当前帧）**索取 holder（`ChiMetadatamanagerImpl::GetFreeHolder`），该客户端**取不到空闲 holder 且该路径被配置为"出错即中止"**，于是走上 `CamX::OsUtils::RaiseSignalAbort()` → `raise(SIGABRT)`，进程死。崩溃点是 `libcamxmetadata.so+0x44a5c`，是本轮唯一可证实的"第一失败点"。

**还缺的运行证据**：`GetFreeHolder` 到达中止块有三条互斥入口（holder 全占用且列表已满 / 追加分配失败 / 分配成功但 holder 为空），静态无法判断本次是哪一条；区分它们要的是崩溃前那几行 CMB 日志（本轮未抓 logcat，只有 tombstone）。

**最值得核对的一个条件**：`professional_hqraw_case` 的流声明。lafa 原厂只有 `capture_meta(var_camera) / preview(var_camera) / raw16_output(rear_main)`；PMA110 与 X10Pro 原厂的同一用例都额外声明 **`capture_raw10_fullsize`**（每颗物理相机一条）与逐摄 `raw_output`。lafa 自己的 `gr_mode_hq_raw_case` 已经有 `capture_raw10_fullsize`，说明这个流类型在本机可用，只是 MAX 用例没声明。

---

## 1. 输入与身份

| # | 文件（设备路径） | SHA-256（本轮核对） | Build ID |
|---|---|---|---|
| 1 | `/vendor/lib64/libcamxmetadata.so` | `528d503e1df4e49c94f71135a3518c0d24b620a2d77c8abb800fb68cde5ca726` | `1e19df39652c4bc1d36bf4963fe4a0dc` |
| 2 | `/vendor/lib64/hw/com.qti.chi.offline.so` | `b7517e889c424aef6077a46c148d96b77206f1363f17b079c60230e11b74ad61` | `784fc3b1aff242297d460cd81cab63f7` |
| 3 | `/odm/lib64/hw/camera.oemlayer.v2.so` | `240a634bc982f2c9f0c24697c4f29c22965b5f1498ca2999437437171ca84de0` | `6b68f8acbfcbed51c05419e783b9d28e` |
| 4 | `/data/tombstones/tombstone_27/28/29` | 本地留存 3.3 MB，未改 | —（SIGABRT，10:29:23 / 10:29:40 / 10:33:07） |

- 第 3 项本地副本与设备同 SHA，直接复用 `artifacts/halcompare/camera.oemlayer.v2.lafa.so`；第 1、2 项经 `/data/local/tmp` 中转 `adb pull`（`su` 复制后立即删除设备临时目录）。
- 三个 tombstone 的 `#00–#05` 帧**完全一致**（逐行比对），因此 RAW MAX 两条与 JPG MAX 一条是同一条失败链。
- 崩溃线程 `binder:24699_3`，进程 `/vendor/bin/hw/vendor.qti.camera.provider-service_64`，signal 6 (SIGABRT)，无 Abort message。

### 1.1 栈 PC 的性质（本轮已逐条反汇编核实）

**本组 tombstone 里 `#01–#05` 的 PC 都是"调用指令地址"（即 `bl` 那一句本身），不是返回地址。** 返回地址应为 PC+4。判断依据：每个 PC 处的 4 字节都恰好是一条 `bl`，且其目标与上一帧函数名一致。

| 帧 | 模块相对地址 | 该地址的指令 | 目标 | 性质 |
|---|---|---|---|---|
| #00 | libc `raise+136` | — | — | `raise()` 函数内部位置 |
| #01 | `libcamxmetadata.so+0x44a5c` | `bl 0x7de60(PLT)` | `CamX::OsUtils::RaiseSignalAbort` | 调用点 |
| #02 | `libcamxmetadata.so+0x45db4` | `bl 0x7dc50(PLT)` | `ChiMetadatamanagerImpl::GetFreeHolder` | 调用点 |
| #03 | `com.qti.chi.offline.so+0x78e24` | `bl 0x86e48` | `ChiMetadataManager::Get` | 调用点 |
| #04 | `camera.oemlayer.v2.so+0x12dadc` | `bl 0x2bb858(PLT)` | `OemLayer::OMetadataMgr::CreateMetaWithUsage` | 调用点 |
| #05 | `camera.oemlayer.v2.so+0x12e650` | `bl 0x2bb0d8(PLT)` | `OemLayer::OUsecaseDefault::CreateCaptureRequestInputMeta` | 调用点 |

---

## 2. 调用与参数表

| 函数（入口） | 文件 | 模块相对地址 | 条件 / 参数 | 参数来源 |
|---|---|---|---|---|
| `OUsecaseDefault::ExecuteCaptureRequest` | 3 | 入口 `0x12e4f0` | 帧 #05 调用点 `0x12e650` 调用 `CreateCaptureRequestInputMeta` | `OCamera3Dev::ProcessCaptureRequest` → `ODeviceManager::ProcessCaptureRequest` ← `camx.device-impl.so`（HIDL/AIDL `processCaptureRequest`） |
| `OUsecaseDefault::CreateCaptureRequestInputMeta` | 3 | 入口 `0x12da5c` | 仅当 `*(uint*)(*(this+0x88)+0x30) >= 2` 时进入"逐槽分配私有元数据"循环，循环次数 `*(long*)(this+0x120)`，每轮传 `usage = 0`（该 `+0x30` 字段名未逐字段核实，行为上像逻辑相机下的相机/槽计数） | `this+0x88` = 逻辑相机信息指针；`this+0x120` = 私有元数据槽计数（既作循环上限，也作 `SetPrivateChiMetaForReqObj` 的 count 传入） |
| `OMetadataMgr::CreateMetaWithUsage` | 3 | 入口 `0x1b6b70`（28 B） | **尾调用** `(*(ops+0x48))(ops, NULL, 0, usage)`：`ldr x0,[x0]` / `mov w3,w1` / `mov x1,xzr` / `mov w2,wzr` / `br x16`。因是 `br` 而非 `bl`，栈里没有它自己的帧 —— 这解释了为什么 #04 直接压在 #03 之上 | 参数即 #04 传入的 `(manager, usage=0)` |
| `ChxOfflineMetaOps::OfflineMetadataCreateWithUsage` | 2 | 入口 `0x78cd0`（1024 B） | `usage` 枚举选 client：0→`"OfflineCamera_SettingParameter"`、1→`"OfflineCamera_RealtimeOutput"`、2→`"OfflineCamera_RealtimeOutputPhy"`、3→`"OfflineCamera_OfflineReprocess"`；`usage>=4` 不注册、只打 ERROR 后返回 NULL（**不会崩**）。每个 (ops, usage) 只注册一次，clientId 缓存在记录 `+0x10/+0x14/+0x18/+0x1c` | 客户端名与 "注册实参"（0/2/5 等）硬编码在该函数；ops 由 #04 传入 |
| `ChiMetadataManager::Get`（CHI 包装） → `ChiMetadatamanagerImpl::Get` | 1 | 入口 `0x45d30` | 帧 #02 调用点 `0x45db4` 调用 `GetFreeHolder`。`Get(param_1, param_2, param_3, mgr)`：`param_1 = clientIndex | subClient<<16`，`param_2 = frameNumber`，`param_3 = timeout` | 先校验 `(param_1>>24)==0 && 1 <= (param_1&0xffff) <= 0xf`；**不合法时只打日志返回 NULL，不崩** ⇒ 本次 clientIndex 合法（1..15） |
| `ChiMetadatamanagerImpl::GetFreeHolder` | 1 | 入口 `0x443b0`（3556 B） | 进入前提 `*(int*)(impl + idx*0x2730 + 0x184c) != 0` 且 subClient 在用标志 `!= 0`（否则也是"打日志返回 NULL"路线） | `idx = clientIndex`，impl 内有 15 个 `MetaClient`（ctor `0x3f900` 在 `this+8` 起、步长 `0x2730`） |
| `MetaClient::AllocateBuffers` | 1 | 入口 `0x13d4e0` | 返回码：**0=成功**；**1=`ChiMetadata::Create(...) == NULL`**；**4=`bufferCount == 0`**。调用方传 `bufferCount = 当前空闲 holder 数 + 1`，且 `0xffffffffffffffff` 有 ubsan 溢出检查 ⇒ **4 实际不可达 ⇒ 失败码只能是 1** | 参数含 pTags / tagCount / bufferCount / clientPacked / 分配类型，来自 `MetaClient` 与管理器创建参数 |
| `ChiMetadata::Create` | 1 | 入口 `0x136780` | 类型参数硬编码 **0** → `NativeMetaBuffer::Create(params, ctx)`；类型非 0/1 时打 `[ERROR]Unknown Type,  failed to create metadata`（本路径不适用） | 参数由 `AllocateBuffers` 用管理器字段拼出 |
| `NativeMetaBuffer::Create` | 1 | 入口 `0x167c40` | 三条可观测失败日志：`[ERROR]Create failed` / `[ERROR]Invalid maxNumContexts %d, does not match with create params %d` / `[ERROR]Initialize failed failed` | `CMBCreateParams`（pTags、tagCount、bufferCount、context 计数等） |

### 2.1 中止块（最短片段）

```c
/* ChiMetadatamanagerImpl::GetFreeHolder  module 0x448b0 */
LAB_001448b0:                                  /* free-list 扫描未取到空闲 holder / 追加分配失败 的公共落点 */
  if (m_flag_273b8 != 0 &&                     /* ctor 里恒置 1 */
      freeList_end != freeList_begin) {        /* ⇒ 该 client 的 holder 列表非空 */
      DumpMetaClientInfo(this, packedClientId);        /* 打印每个 rClient 的名字/ClientId/isUsed */
      if (*(int *)(impl + 0x27470) == 1) {             /* 来自 MDMCreateParams+0x98 的高 32 位 */
          if (*(void **)(impl + 0x273a0) == NULL)      /* 0x448e8: cbz x28, 0x44a5c */
              CamX::OsUtils::RaiseSignalAbort();       /* 0x44a5c  <-- 崩溃点 */
          else (*callback)(0x4e25, 0, 1, cbArg);       /* 有回调时只发消息，不崩 */
      }
      /* 只有在"没崩"的情况下，才会走到后面"驱逐最旧 holder 并复用"的兜底 */
      ...
  }
```

- 交叉引用：全函数只有 **一处** `bl RaiseSignalAbort`（`0x44a5c`），唯一入口是 `0x448e8` 的 `cbz x28, 0x44a5c`。
- 三个 tombstone 的崩溃寄存器 `x28 = 0`，与"回调指针为 NULL"一致（`0x448e8` 到 `0x44a5c` 之间没有指令改写 x28）。
- `impl+0x2746c` / `impl+0x27470` 是 `MDMCreateParams+0x98` 的低/高 32 位（ctor 行：`*(u64*)(this+0x2746c) = *(u64*)(param_1+0x98)`）；`impl+0x273a0` = `MDMCreateParams+0x00`（中止回调指针）。

### 2.2 到中止块的三条互斥入口（静态区分到此为止）

| # | 入口条件 | 代码位置 | 可观测区分 |
|---|---|---|---|
| A | free-list 里没有空闲 holder，且 `cap == end`（holder 列表已满，不能追加） | `0x144720 cmp` + `0x144724 b.ls 0x1448b0`（`cap-begin <= end-begin`，即 `cap==end`） | 崩溃前**不会**出现 `[CMB_DEBUG] Allocate buffers ...` |
| B | `MetaClient::AllocateBuffers` 返回 1（即 `ChiMetadata::Create` 返回 NULL） | `0x1448a8 bl AllocateBuffers` 后 `0x1448ac cbz w0,0x144a40` 落空 → `0x1448b0` | 崩溃前**会**出现 `[CMB_DEBUG] Allocate buffers for rClient %d %s %zd, bufferCount %u`，随后是 `NativeMetaBuffer` 三条 ERROR 之一 |
| C | `AllocateBuffers` 返回 0 但取回的 holder 为 NULL | `0x144a54 cbnz x21,0x144c64` 落空 → `0x144a58 b 0x1448b0` | 同 B 的前半段日志，但无 ERROR |

**已可排除**：
- 「池未建立 / client 未注册」——中止块要求 `freeList_end != freeList_begin`，即该 client 至少已有一个 holder；且 `Get` 的索引校验通过（索引非法只打日志）。
- 「usage 枚举越界」——`usage>=4` 只打 `Create offline metadata fail` 并返回 NULL，不进 `GetFreeHolder`。
- 「非法 client 索引」——同 `Get` 的索引校验。

**仍无法从已存记录确定**：本次是 A 还是 B/C；若是 B，`NativeMetaBuffer::Create` 三条失败里是哪一条；以及 usage 0 这个 client 的 holder 上限/当前占用数。

---

## 3. 8192×6144 RAW 的声明方与供帧先后

| 环节 | 证据 | 状态 |
|---|---|---|
| 8192×6144 这个尺寸的**声明源** | `/odm/etc/camera/CameraHWConfiguration.config` 第 104–107 行：`[OemSupportedCustomRAWFullSizes]` / `Size[lafamain] = 8192;6144; 8192;4608; 6144;6144; 8192;3776; 8192;5460`（`lafawide` 同样列 8192×6144） | **已证实**（配置文件 + 函数） |
| 该尺寸怎么写进静态元数据 | `OStaticMetadataUtil::ConfigRAWFullSize(uint camId, camera_info*)`，入口 `0x1a9440`：`GetKeyCount("OemSupportedCustomRAWFullSizes")` → 拼 key `%s[%s]`（相机名）→ `GetValuesCount` / `GetUIntegerListConfiguration` → `OMetadataUtils::SetMetadataValue(*(camera_info+0x10), 0x41, values, count & ~1)` | **已证实**（反编译 + 设备配置） |
| 该函数**不**创建流、不供帧 | 全函数只做配置读取 + 静态元数据写入，无缓冲/流/pipeline 调用 | **已证实** |
| 会话里流确实建成了 | 第 141/142 轮 `dumpsys media.camera`：逻辑 0、operation mode 32777（= 配置里 `professional_mode = 8009` 按十六进制解释）；物理 ID 2 声明 8192×6144、格式 `0x20` 的 RAW 输出，`Frames produced: 0`、`Total buffers: 0` | **已证实**（交接记录） |
| 先后关系 | 崩溃在 `ExecuteCaptureRequest` 内的 `CreateCaptureRequestInputMeta`，即请求**还没提交**给下层（`ProcessCaptureRequest` 尚未返回、更未到 sensor/RAW node）就中止 | **已证实** |
| 8192 流由谁实际供帧 | 需要 `SensorModePolicy::InitSensorMode`（`0x16fca8`）、`ConfigPolicy::ConfigStreams`（`0x1412d0`）、RAW/HW node 的联调证据；本轮**没有**跑到那一步，也无日志 | **未知**（静态只知流已配置成功，未产帧） |

结论：这一层能证明的是"**尺寸由原厂 HAL 配置声明、app 据此请求、流配置成功、请求期元数据先死**"；不能证明 8192 缓冲会不会真的被供出来。

---

## 4. 对照表（正常路径 / 两种 MAX / 原厂参考）

| 项 | lafa 普通大师 RAW（已验收） | lafa RAW MAX | lafa JPG MAX | PMA110 / X10Pro 原厂 | 状态 |
|---|---|---|---|---|---|
| app 门控 | 无 | `hq.raw.support` | `master.mode.version == 2.1`（`la.l0.A()`） | 各自版本 | 交接记录（本轮未复验字节码） |
| APS 决策节点 | `ALGO_HYBRIDRAW_MASTER_HQRAW`（普通 RAW 另有节点） | `ALGO_HYBRIDRAW_MASTER_HQRAW` | 同左 | `ALGO_HR_MASTER_HQRAW` | 交接记录 |
| `professional_hqraw_case` 流声明 | —（普通 RAW 用 `professional_case`） | `capture_meta:var_camera` / `preview:var_camera` / `raw16_output:rear_main` | 同左 | PMA110：`capture_meta:var_camera` / `preview:rear_sat` / **`capture_raw10_fullsize`×4** / **`raw_output`×4** / `capture_raw10_dol`×4 / `preview_in_preview:rear_sat`；X10Pro：同类但 ×3、无 `capture_meta` | **已证实**（配置文件逐条比对） |
| `professional_case` 流声明 | `preview/capture/capture_raw/raw_output/capture_raw_dol` 全 `var_camera` | — | — | 逐摄 `raw_output` + `capture_raw10_dol` + `preview_in_preview`；PMA110 另有 `capture_meta:var_camera` | **已证实** |
| 本机是否存在 `capture_raw10_fullsize` 能力 | `sat_photo_case` / `ai_high_pixel_case` / `gr_mode_hq_raw_case` 都在用 | **未在本用例使用** | 同左 | 在用 | **已证实** |
| 会话 RAW 输出尺寸 | 4096×3072，有帧 | 8192×6144，`Frames produced: 0` | 同左 | 未知（无该机会话 dumpsys） | 已证实（lafa）/ 未知（参考） |
| 请求期输入元数据 | 成功 | **崩在中止块** | **崩在中止块** | 未知 | 已证实（lafa） |
| `impl+0x27470`（出错即中止开关） | 未观测（未崩） | 运行时为 1（由崩溃反推） | 同左 | 未知 | **静态推断** |
| 中止回调指针 | — | NULL（tombstone `x28=0`） | NULL | 未知 | **已证实** |
| `CreateCaptureRequestInputMeta` 语义 | — | 与 PMA110 **一致** | 同左 | — | **已证实**（归一化反汇编逐行比对，仅 9 处差异且全是 rodata 偏移与源码行号 797→826） |
| `OMetadataMgr::CreateMetaWithUsage` | — | 与 PMA110 **逐字节一致**（28 B） | 同左 | — | **已证实** |
| `OStaticMetadataUtil::ConfigRAWFullSize` | — | 456 B，与 PMA110 仅 rodata 偏移不同 | 同左 | — | **已证实** |
| `OemSupportedCustomRAWFullSizes[lafamain]` 参考值 | — | 8192×6144 | — | **缺输入**：PMA110 的 `/odm/etc/camera/CameraHWConfiguration.config`（odm.img 为 EROFS + LZ4，本机无 erofs 工具，未提取） | 未知 |

---

## 5. 最值得核对的一条原厂差异

**`professional_hqraw_case` 缺 `capture_raw10_fullsize`。**

- 参考机（PMA110、X10Pro）两个 MAX 所在用例都把"全尺寸 RAW10"作为内部采集流逐摄声明，再另出 `raw_output`；lafa 原厂同一用例只有一条 `raw16_output: rear_main`。
- 这不是"lafa 不支持"：lafa 自己的 `gr_mode_hq_raw_case` 就是 `capture_meta:var_camera + preview:var_camera + capture_raw10_fullsize:var_camera + raw_output:rear_main`，与参考机的 hqraw 用例结构最接近，且 `sat_photo_case`/`ai_high_pixel_case` 也在用同一流类型。
- 与本次失败的可能联系（**假设，未证实**）：请求里"私有元数据槽数" `this+0x120` 与流声明同源；流组合不同会改变请求期需要的元数据量与分配次数，而 `GetFreeHolder` 的中止块正是"取不到 holder"的出口。

**判定标准（看到什么算什么）**
- 若把该用例补齐 `capture_raw10_fullsize`（或直接改用 `gr_mode_hq_raw_case` 的流组合）后，崩溃前仍出现同一个 `GetFreeHolder+0x6ac` 中止 ⇒ 该差异**与本次失败无关**，回到第 2.2 节的 A/B/C 分支去分辨。
- 若中止消失、或改走"驱逐旧 holder"兜底并出片 ⇒ 该差异成立，MAX 的关键前提是"内部全尺寸 RAW10 采集流"，而不是靠一条 8192 RAW16 直接从 sensor 拿。

**本轮不建议直接上机改配置**：任务书只要求报告与只读观测点；且该改动会动到已验收的大师用例。

---

## 6. 最小只读观测方案（下一轮照此抓，不改任何东西）

1. **抓崩溃前的 CMB 日志**（最关键，能直接分出 A/B/C 与 Create 失败原因）：
   ```
   adb logcat -b all -v threadtime > /tmp/max.log   # 先起，再按下快门
   ```
   过滤：`CMB_`、`Dump ChiMetadatamanagerImpl`、`SubClient info`、`Cannot get metadata`、`OfflineCamera_`、`Use offline metadata manager`、`Create failed`、`maxNumContexts`、`Initialize failed`。
2. **字段判定**
   ```
   [ DUMP] ... + Dump ChiMetadatamanagerImpl rClient name %s ClientId %u index %u subIndex %u isShared %u isUsed %u type %u
   [ERROR] ... [CMB_ERROR] Cannot get metadata rClient %d subclient %d frameNumber %d
   [ VERB] ... [CMB_DEBUG] Allocate buffers for rClient %d %s %zd, bufferCount %u
   [ WARN] ... [CMB_DEBUG] Reuse buffer %d from rClient %s id %u subclient %u frameNumber %d handle %p %p
   ```
   - 有 `Allocate buffers ...` 且紧跟 `[ERROR]Create failed` / `Invalid maxNumContexts` / `Initialize failed` → **B**（追加分配失败），下一步查 `NativeMetaBuffer` 的 context/region 参数。
   - 无 `Allocate buffers`，DUMP 里该 rClient 的 holder 全部 `isUsed 1` → **A**（池满），下一步查该 client 的 holder 上限与 `this+0x120` 槽数。
   - 出现 `Reuse buffer ...` 而没有中止 → 走了驱逐兜底（说明中止开关才是"崩不崩"的直接原因）。
3. **会话期确认 client 表**：`RegisterClient[%d][%s] tagCount:%d partialTagCount:%d mgr:%p` 会给出每个 rClient 的 id 与名字，用来确认 `OfflineCamera_SettingParameter` 拿到的是几号 client、tag 数是否为 0。
4. **正常路径对照**：同一会话里先拍一张普通大师 RAW，在同一组过滤条件下应能看到该 client 的 `Allocate buffers` 正常返回；比较两次数值差异即可判断 MAX 多要了多少 holder。
5. **不要**为了取证去改挂载或装包；上述 1–3 全为只读。

---

## 7. 复现命令（本轮实际用过）

```bash
# 只读取库（vendor 分区 adb pull 无权限，需 su 复制到 /data/local/tmp 再 pull，用后删除）
tools/phone.sh adb shell "su -c 'mkdir -p /data/local/tmp/max-meta-rea && cp /vendor/lib64/libcamxmetadata.so /vendor/lib64/hw/com.qti.chi.offline.so /data/local/tmp/max-meta-rea/'"
tools/phone.sh adb pull /data/local/tmp/max-meta-rea/libcamxmetadata.so     artifacts/max-meta-rea/libs/
tools/phone.sh adb pull /data/local/tmp/max-meta-rea/com.qti.chi.offline.so artifacts/max-meta-rea/libs/
tools/phone.sh adb pull /data/tombstones/tombstone_29                      artifacts/max-meta-rea/tombstones/
tools/phone.sh adb shell "su -c 'rm -rf /data/local/tmp/max-meta-rea'"
sha256sum artifacts/max-meta-rea/libs/*.so    # 与第 1 节一致
```

反编译产物（本轮证据）：`artifacts/max-meta-rea/decomp/`（GetFreeHolder.c/.asm、AllocateBuffers.c、NativeMetaBuffer_Create.c、ChiMetadata_Create_type.c、OfflineMetadataCreateWithUsage.c/.asm、OUsecaseDefault_CreateCaptureRequestInputMeta.c/.asm、ConfigRAWFullSize.c 等）；笔记：`artifacts/max-meta-rea/notes.md`。
