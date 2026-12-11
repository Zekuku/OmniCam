# 补查：离线 CamX 已有输出，但 CMB 关键日志缺失（分支 + 掩码 + 快照落盘）

> 只读静态分析 + 现有崩溃快照。输入：`libcamxmetadata.so`（Build ID `1e19df39652c4bc1d36bf4963fe4a0dc`，sha256 `528d503e…`）、`libcamxsettingsmanager.so`（sha256 `9239678f…`）、`com.qti.settings.sm8850.so`（sha256 `79c917f0…`）、`libcamxcommonutils.so`（sha256 `da3d4cd5…`），以及第 148 轮的 32 份离线快照（tar.gz sha256 `3c186cc71cbf3f9f210ec7b6ef6fce08e3e7a780f4dc26db9766695669a0c8e5`）。
> 地址约定：**模块相对地址 = REA/Ghidra 地址 − 0x100000**。本轮未改设备、未改配置、未复现。

## 0. 结论：CMB 日志缺失能证明什么

1. **"同组 META ERROR 有、CMB ERROR 没有"不是过滤，是分支不同。** `GetFreeHolder` 里两处 `[CMB_ERROR] Cannot get metadata` 都不在 abort 路径上：
   - 0x44924 那处属于 `client 标志==0 或 holder 列表为空` 的"安全返回"分支；
   - 0x4459c 那处属于更早的另一条返回分支。
   本次中止走的是 0x448b0 → **0x448d4 调 DumpMetaClientInfo** → 0x448e8 → 0x44a5c（RaiseSignalAbort），**根本不经过 0x44924**。所以在 A 类（池满且列表非空）和 C 类（分配成功但 holder 为空）路径上，CMB ERROR 从设计上就不会出现；B 类（分配失败）的 `Create failed` 才会以 level1 出现。
2. **VERB/INFO 缺失是掩码为零（被门控），不是没落盘。**
   - 快照里 CamX tag 只有 **5851 条 E + 94 条 D**（D 是 DPrintF 的 ParameterParser，不走 g_logInfo），**I/W/V/DUMP 全为 0**；同一批文件里 ChiX（另一套 chiLog 掩码）有 10501 W / 1597 I / 2263 E。说明文件、flush、崩溃收集都正常，缺的是 CamX 各 level 的掩码位。
   - `AllocateBuffers` 的 VERB 调用点**自己**先测 `g_logInfo[5] & 0x01000000`（内联位测试），为零时连格式化都不做；Reuse buffer 同样先测 `g_logInfo[2]` bit24。两条 VERB/WARN 在掩码层就被拦。
   - DUMP 多一个入口条件：0x1439dc 先测 level12 mask bit24，未命中再看 `g_logInfoUpdated != 0`（更新标志由 `UpdateLogInfo` 或首次 `LogSystem` 懒初始化写入，取决于被拷入的 `DebugLogInfo+0x88` 是否为 1）。无论走哪条，最终 `LogSystem` 仍按 level12 掩码判定；**0 条 DUMP 与"level12 掩码 bit24=0"一致**，但不能单独区分"inline 被拦"与"LogSystem 被拦"。
3. **r148 实际生效的 CamX level 掩码只有 level1 全组**（level2/4/5/12/13 至少没有放行任何一条）。证据是 210 条 `[ERROR][META]` 能出，而任何 CamX INFO/VERB/DUMP/WARN 一条都没有，同时 ChiX 各 level 正常。这与"总闸关闭分支把掩码清零、level1 不被 `UpdateLogInfo` 覆盖"的静态结论完全吻合；但第 148 轮的脚本又确实在重启 provider 前把 `persist.vendor.camera.oplus.enableLogging` 设为 `true` 并校验过。**两者矛盾，本轮无法从快照单独判定原因**（见 §5、§6）。
4. **33 ms 缺口不能单独作为"这些行没生成"的证据。** 崩溃线程自己的文件停在 00.983525601，崩溃头 01.016528517；但另外 10 个线程的文件含 12:43:01.0xx 的行（最晚 01.038314871），说明崩溃收集读到了 SIGABRT 之后的活缓冲。对**崩溃线程自己**，这 33 ms 是"没有日志调用"还是"最后一段未 flush"无法区分；所以不要用它来推断 CMB 行不存在。

---

## 1. 快照实测（先看数据）

| 项 | 值 |
|---|---|
| 文件 | 目录内 32 个 `Camx_OfflineLog_*__Tid*_Session2_Segment1.txt`；压缩包根目录另有 1 个 4,519 B 的 `*_Session2_Crash_Dump.log`（仅 debuggerd 13 行，无 CamX 行） |
| 行时间范围 | 12:42:53.866387062 — 12:43:01.038314871 |
| CamX tag | **E 5851 / D 94 / I 0 / W 0 / V 0 / DUMP 0** |
| CamX `[ERROR][META]` | **210** |
| ChiX tag | W 10501 / I 1597 / E 2263 / D 232 |
| 崩溃线程 30384 | 4,573 行、808,219 B；最后常规行 12:43:00.983525601（ChiX MCXCORE）→ 33.0 ms 后 SIGABRT |
| 有崩溃后行的线程 | 10 个（最晚 12:43:01.038314871） |
| CMB 关键字 | `Allocate buffers`=0、`Create failed`=0、`Dump ChiMetadatamanagerImpl`=0、`CMB_`=0、`Cannot get metadata`=0、`OfflineCamera_SettingParameter`=0 |

**最有力的一条**：`DumpMetaClientInfo` 的调用点在 abort 前 0x448d4，进入后会先看 level12 掩码 bit24，未命中再看 `g_logInfoUpdated`。即便它把字符串交给 `LogSystem`，`LogSystem` 仍会按 level12 掩码拦截。**0 条 DUMP 与 level12 掩码 bit24=0 一致**；本快照无法把"inline 被拦"和"LogSystem 被拦"分开，但两者都指向同一个掩码位没有生效，而不是"没落盘"。

---

## 2. 四个 CMB 调用点逐条核对（模块名 / Build ID / 相对地址 / 分支 / 证据）

模块：`/vendor/lib64/libcamxmetadata.so`，Build ID `1e19df39652c4bc1d36bf4963fe4a0dc`，sha256 `528d503e1df4e49c94f71135a3518c0d24b620a2d77c8abb800fb68cde5ca726`。全部调用 `CamX::Log::LogSystem`（同一个 logger），组掩码一律 `0x01000000`（bit24，Meta）。

### 2.1 GetFreeHolder 的 abort 路径（关键）

| 地址 | 指令/作用 |
|---|---|
| 0x443b0 | 函数入口 |
| 0x448ac | `AllocateBuffers` 返回后 `cbz w0,0x44a40`（0=成功转 0x44a40；非 0 直接落到 0x448b0） |
| 0x448b0 | `ldr w9,[x19,#0x3b8]`；**`cbz w9,0x44924`**（field==0 → 安全返回分支） |
| 0x448c0–0x448c8 | freeList begin/end 比较；**`b.eq 0x44924`**（列表空 → 安全返回分支） |
| 0x448d4 | `bl DumpMetaClientInfo`（先 dump） |
| 0x448dc–0x448e0 | `ldr w11,[x19,#0x470]; cmp #1; b.ne 0x44a60`（中止开关非 1 则不崩） |
| 0x448e4–0x448e8 | `ldr x28,[x19,#0x3a0]; cbz x28,0x44a5c`（回调为空 → **RaiseSignalAbort**） |
| 0x44924 | **CMB ERROR 块**（level1，fmt 0x11745，LogSystem 调用 0x4497c）；只在上面两个 `b.eq/cbz` 命中时进入 |
| 0x4459c | 另一条更早的 CMB ERROR（level1，fmt 0x11bc43，LogSystem 调用 0x445c0），未命中 |

**最短证据**：tombstone `#01 pc 0x44a5c` 是 `bl RaiseSignalAbort`（本函数唯一一处）；它只能从 0x448e8 的 `cbz x28` 到达，而 0x448b8/0x448c8 两个分支在 field!=0 且列表非空时都不会跳到 0x44924。故本次 **CMB ERROR 不可能生成**。这也回答了"为什么同组 META ERROR 有 210 条"：那些来自 `camxnativemetabuffer.cpp`、`camxmetadatapool.cpp` 等其他调用点，level1 掩码恒为 `0xFFFFFFFF`，与 CMB 分支无关。

### 2.2 MetaClient::AllocateBuffers 的 VERB

- 入口 0x3d4e0；日志调用点 **0x3dd54**（level=5，group=0x01000000，fmt 0x10fe1a）。
- **调用方自己的门控**：0x3dce4 `ldr x4,[GOT→g_logInfo]` → 0x3dcec `ldrb w12,[x4,#0x2b]` → `tbz w12,#0, skip`。`g_logInfo+0x2b` 的 bit0 正是 **level5 掩码的 bit24**。为零时**不调用** GroupToString/LogSystem。
- 结论：r148 里 logVerboseMask bit24=0，这一行连生成都没有。

### 2.3 DumpMetaClientInfo 的 DUMP

- 入口 **0x43970**；DUMP 调用点 **0x43a3c**（level=12，group=0x01000000，fmt 0x107c0）。
- **门控**：入口检查 client 在用过（`[x14+0x184c]`）与 subClient 在用（`[x5+0x28]`）；随后 0x1439d4 `ldr x8,[g_logInfo+0x60]`、0x1439dc `tbnz w8,#0x18, log`，否则 0x1439e0 `ldr w15,[g_logInfoUpdated]; cbz→log`。mask 命中或 updated 非零才进入格式化。
- 之后 `LogSystem`（0x4c570）开头仍做 `g_logInfo[12] & 0x01000000` 判定；为零则直接返回（不 vsnprintf）。因此 **level12 掩码 bit24=0 时，DUMP 无论走哪条前置分支都不会落盘**。
- 注意：`g_logInfoUpdated` 由 `UpdateLogInfo`（当 `DebugLogInfo+0x88==1`）或 `LogSystem` 首次懒初始化（同一个 +0x88 条件）置 1；它不是无条件为真。本轮只能确认"DUMP 没出现"，不能确认它走到了哪一道门。

### 2.4 Reuse buffer 的 WARN（旁证）

- 调用点 0x44c60（level=2，group bit24）；调用前 0x144bdc–0x144bf4 读 `g_logInfo+0x13` bit0（= level2 掩码 bit24）作为内联门控。日志掩码全 0 → 不生成。

**小结**：四个点都走 `LogSystem`，没有第二套 logger；真正的分叉是（a）CMB ERROR 的**分支**没走到，（b）VERB/DUMP/WARN 的**掩码**为 0。

---

## 3. 配置 → g_logInfo：Meta bit24 的完整路径

| 步骤 | 模块/函数（相对地址） | 做了什么 |
|---|---|---|
| 1. 配置解析 | settingsmanager `OverrideLogSettingsAtConfigureFile` 0x151f0（从 `GetInstance` 0x123e0 调用） | `GetIntegerConfiguration("OemOverrideLogSettings","camxLogGroupNum")` → 37；`GetBooleanListConfiguration` 读 8 个掩码；第 i 个 0/1 → `1<<i`，写入 `this+0x10/+0x18/+0x28/+0x38`（coreCfg/dump/info/verbose） |
| 2. 覆盖文件优先级 | `LoadOverrideSettings` 0x12d50（com.qti.settings.sm8850.so） | 用同名 hash 从覆盖表取值，命中则覆盖步骤 1 的值；`systemLogEnable` 的 bit4 也在这里写 |
| 3. 组 DLI | settingsmanager `OverrideUpdateLogSettings` 0x15d48 | **仅当** `bVar3 & bVar5`（三总闸任一 true 且机密日志判定放行）为真，才把掩码拷进临时 DebugLogInfo：DLI+0x20=info、+0x28=verbose、+0x60=dump、+0x68=coreCfg；否则整块写 0（level0/1 不被写） |
| 4. 落地 | commonutils `CamX::Log::UpdateLogInfo` 0x4bd90 | 拷到全局 `g_logInfo`，并置 `g_logInfoUpdated=1` |
| 5. 运行期 | commonutils `CamX::Log::LogSystem` 0x4c570 | 先做 `g_logInfo[level] & groupMask`，再做两个 int 闸（+0x80 systemLogEnable / +0x84 enableAsciiLogging） |

**r148 的实测状态**：level1 全组（未被覆盖），其余全 0 ⇒ 第 3 步走的是"清零分支"，或第 3 步从未生效、而 g_logInfo 来自别处（见 §5）。配置文件里的 INFO/VERB bit24 与 DUMP bit24 **没有反映到 g_logInfo**。

**会话重读**：`UpdateLogSettings` 0x112e9c 由 `UpdateOverrideProperties` 0x112f04 在末尾调用；而 `UpdateOverrideProperties` 由 `LoadDynamicSettings` 0x113b24（虚表槽 +0x10）调用。后者在 `GetInstance` 之外的上层调用方不在本轮给定的 4 个库里，**无法静态钉死是"provider 启动时"还是"每次建会话时"**。r148 证据只能证明它在 12:42:55.576（第一条 CamX ERROR 进入离线文件）之前已经执行过一次。

---

## 4. 离线 logger 的暂存、落盘与 33 ms 缺口

- 写入：`OfflineLogger::AddLog` 0x3b530。按线程取 TLS 队列（`s_threadLocal*` 一组 TLS 变量），定位到当前 segment，`memcpy` 文本进内存，更新 segment 描述（`this+0x38`，0x40 B/条，含长度与线程序号）。当前 segment 满时通过虚表调 `RequestNewLogQueue`(slot3) / `RequestFlushLogQueue`(slot2) 排队，由独立的 flush 线程写文件（`FlushLogToFile` 0x3c650，文件名 `Camx_OfflineLog_<time>__Tid<tid>_Session<N>_Segment<M>.txt`）。
- 崩溃收集：`BackupRecentModifyLog` 0x409d0 把本次 session 各线程的 segment 文件复制到 `OfflineLog_CrashLog_*`。快照里每个线程只有 **Segment1** 一个文件，说明收集时各线程都在第一个 segment 内（未写满 1 MB 级上限）；同批的 `Crash_Dump.log` 只有 debuggerd 的 13 行，不含 CamX 队列内容。
- 证据：
  - 10 个线程的文件含 `12:43:01:0xx`（SIGABRT 之后）的行，最晚 01.038314871；说明收集发生在信号之后，且"活缓冲"能被读到。
  - 崩溃线程 30384 的文件在 00.983525601 后直接接 debuggerd 的 `F DEBUG` 行；它的 33 ms 尾巴是否在收集时被包含，无法从快照自身证明。
- 因此：**对其他线程**，掩码为 0 的结论不依赖 tail；对**崩溃线程**，不要用"没有某行"反推"没生成"，除非能证明它被 flush（见 §6 的最小方案）。

---

## 5. 为什么掩码会是零：三个候选（本轮无法定论）

第 148 轮脚本在重启 provider 前执行了 `setprop persist.vendor.camera.oplus.enableLogging true` 并校验 `getprop == true`，配置 md5 也在新 provider 的 mount namespace 校验为 `55d73161…`。按静态逻辑，`bVar3` 应为真、掩码应生效；但快照显示只有 level1。候选原因：

1. **属性在 provider 内不可见/读不到**：provider 域实测 `u:r:hal_camera_default:s0`，属性域 `u:object_r:vendor_camera_prop:s0`；该域的 property read 权限本轮未验证。若被 SELinux 拦，`property_get` 返回默认值 → 总闸 false。
2. **生效时机**：`UpdateOverrideLogSettings` 只在 `LoadDynamicSettings/UpdateOverrideProperties` 时跑；如果 r148 的 provider 在 setprop 之前已经初始化过 settings（或属性被随后清空），之后的会话不会重算。
3. **g_logInfo 来自另一条 bootstrap**：`LogSystem` 首次调用时若 `g_logInfo+0x88==0 && g_logInfoUpdated==0`，会从 `OfflineLogger::GetLogInfoMask` 拷一份掩码并置 updated=1；若 `OfflineLogger` 的 mask 被别的库以"零掩码 + ascii=1"设置过，也能得到本次的现象。

> 关键判据（下一次必须抓 logcat）：
> - `Confidential Log determination: isReleaseVersion = %d, isTestLogEnabled = %d` —— 打印即证明走到了总闸判定；
> - `initLog sceneLogId=%#lx` —— **只在总闸为真的分支里**打印；
> - 随后任意 `CamX: [ INFO]` / `[CORE_CFG]` 行 —— 证明掩码真的写进了 `g_logInfo`。
> 三条都没有 → `OverrideUpdateLogSettings` 没跑或总闸 false；有 `Confidential` 无 `initLog` → 总闸 false（查属性可见性/时机）。

---

## 6. 能否从现有证据定 A/B/C？

**不能。** 只能拿到两条弱约束：
- **B（追加分配失败）** 会由 `NativeMetaBuffer::Create` 打 level1 的 `[ERROR]Create failed` / `Invalid maxNumContexts` / `Initialize failed failed`；这些走 level1 掩码，**不受掩码清零影响**。快照里一条都没有。但它们在崩溃线程的 33 ms 尾巴内也可能被丢，所以**不能据此排除 B**（只能是"B 的概率下降"）。
- **A/C** 在 abort 路径上没有任何必然的 level1 文本，本快照不可能区分。
- `GetFreeHolder` 的两个 CMB ERROR 文本在 A/C/B 的 abort 路径上都不会打印（§2.1），**不要用它们做判据**。

---

## 7. 最小观测方案（一次试拍）

### 7.1 准备（沿用 r148 的离线通道，改动最小）

1. 继续用 r148 的 `CameraHWConfiguration.config`（`enableAsciiLogging=1`、INFO bit24、VERB bit24、DUMP bit24 原本就有），单文件 bind 到 `/odm/etc/camera/CameraHWConfiguration.config`，重启 `vendor.camera-provider`；
2. 总闸：`setprop persist.vendor.camera.oplus.enableLogging true`；**同时在 shell 里再设 `persist.sys.assert.panic true` 作为冗余**（它是第二个总闸，属 `persist.sys.*`，与 vendor 属性不同域，可用来区分"属性可见性"问题）；
3. **在重启 provider 之前**起 `adb logcat -b all -v threadtime > /tmp/r149.log`，一直抓到拍完崩溃后 10 s。

### 7.2 先验证通道（不拍也能做）

```bash
grep -E 'Confidential Log determination|initLog sceneLogId' /tmp/r149.log
grep -E ' (V|D|I|W|E) CamX:' /tmp/r149.log | grep -E '\[ (INFO|VERB|DUMP|CORE_CFG)\]' | head
```

- 有 `initLog sceneLogId` + 任一条 `[ INFO]/[CORE_CFG]` CamX 行 → 掩码已生效，进入 7.3；
- 有 `Confidential` 无 `initLog` → 总闸 false：查 `getprop`、SELinux avc（`dmesg | grep avc`）、再试只设 `persist.sys.assert.panic`；
- 两者都没有 → `UpdateLogSettings` 没执行：改用"在相机打开后再触发一次 provider 重启"或整机重启后再试。

### 7.3 一次 JPG MAX 试拍后的判据（离线快照 grep）

| 看到的组合 | 结论 |
|---|---|
| 有 `[ VERB] ... Allocate buffers ...` + 有 `Create failed`/`Invalid maxNumContexts`/`Initialize failed failed` | **B**（追加分配失败），再用 NativeMetaBuffer 的具体 ERROR 细分 |
| 有 `Allocate buffers` + 三条 ERROR 都没有 | **C**（分配成功但 holder 为空） |
| 没有 `Allocate buffers`，DUMP 表里该 rClient 的 holder 全部 `isUsed 1` | **A**（池满，cap==end） |
| DUMP 表里有空闲 holder 但 abort | C 的更强证据（分配成功但取回 NULL） |
| 既没有 Allocate 也没有 DUMP，但 `initLog`/`INFO` 标记都在 | 崩溃线程尾巴被丢：换 logcat 路线（模块 overlay 提供 `/vendor/etc/camera/camxoverridesettings.txt`，内容 `systemLogEnable=1` + bit24 掩码），或临时把 INFO 也打开提高 flush 频率后重拍 |

> 注意：`Allocate buffers` 是 level5/bit24，`Dump ChiMetadatamanagerImpl` 是 level12/bit24，二者都要求 VERB/DUMP 掩码真的进到 `g_logInfo`；验通道是前置条件。

---

## 8. 未知与边界

1. r148 总闸为何未生效（§5 三候选），本轮无法定论；给出 logcat 判据。
2. `UpdateLogSettings` 的上层调用时机（启动一次还是每会话）不在给定库内，未钉死。
3. `hal_camera_default` 对 `vendor_camera_prop` 的 read 权限未验证（只读到域/属性 context）。
4. 崩溃线程 33 ms 尾巴是否被收集，无法从快照自证（其他线程证明收集晚于信号）。
5. `DumpMetaClientInfo` 入口的 `[x5+0x28]` 检查与 `[x14+0x184c]` 在本次均应为非零（与 GetFreeHolder 同一 client/subClient），但未运行期取证。
6. 本轮未改设备；只读访问 `/proc/pid/attr/current`、`getprop -Z`。

## 9. 证据产物

- 快照统计：`artifacts/max-camx-cmb/r149-snapshot-stats.txt`
- 反编译：`artifacts/max-camx-cmb/decomp_OfflineLogger_AddLog.c`、`decomp_OfflineLogger_FlushLogToFile.c`、`decomp_OfflineLogger_BackupRecentModifyLog.c`、`decomp_AlwaysOnLogSystem.c`
- 原始快照：`~/.codex/worktrees/maxfmt/OmniCam/artifacts/max-camx-offline/r148-camx-crash.tar.gz`（sha256 见上）
