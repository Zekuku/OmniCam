# 补查：CamX 元数据日志的原厂开关（可执行版）

> 只读静态分析 + 设备只读核对。未改包、未改配置、未改属性、未再拍、未重启相机。所有结论给出文件 SHA-256、函数与模块相对地址（**模块相对地址 = REA/Ghidra 地址 − 0x100000**）。
> 本轮输入在原有两个 .so 之外，另只读拉取了 3 个库与 1 个配置文件补齐链路（身份见 §1），设备侧只做了 `ls`/`getprop`/`sha256sum`。

## 0. 先给结论（三句话）

1. **第 145 轮的"SFW 设置库"不是真正喂给 `g_logInfo` 的那条路**。`com.qti.sfw.settings.so` 只 import 了 `CamX::Log::LogSystem`，**没有** import `CamX::Log::UpdateLogInfo`；真正把开关写进 `g_logInfo` 的是 `libcamxsettingsmanager.so` 的 `OverrideUpdateLogSettings`（0x15d48）→ `CamX::Log::UpdateLogInfo`。所以"能输出 CMB 日志"的开关必须在 settingsmanager 这条链上找。
2. **本机 CMB 日志一行都没有，不是被过滤，是两个总闸都关着**：`g_logInfo+0x80`（`systemLogEnable`）与 `g_logInfo+0x84`（`enableAsciiLogging`）在"主开关关闭"分支里被同时写 0（前者 0、后者取 `enableAsciiLogging` 默认 0），`LogSystem` 在最前面直接 return，连 `vsnprintf` 都不做。主开关是三个属性任一为 `true`：`persist.vendor.camera.oplus.enableLogging` / `persist.sys.assert.panic` / `persist.camera.assert.panic`（本机依次为空 / false / 空）。
3. **"只设两条属性"不够，logcat 还差一个 `systemLogEnable`**：`g_logInfo+0x80` 的来源是 `LogOverrideSettings` 标志字节 bit4，而 `LoadOverrideSettings` 在覆盖表里查不到 `systemLogEnable` 时把它保留为初值 0（汇编 0x115fdc–0x11601c：默认值取自当前 bit4，未命中不写回），配置文件又没有这个键。所以：
   - **要走 logcat**：必须提供 `camxoverridesettings.txt` 且含 `systemLogEnable=1`（本机三个搜索目录是 `/vendor/etc/camera`（**该目录不存在**）、`.`（=/，erofs 只读）、`.`），即**必须靠模块 overlay 新增该文件/目录**（普通 bind 不行：`/vendor/etc/camera` 这个挂载点本身不存在，而 /vendor 是只读 erofs）。同时要 `persist.vendor.camera.oplus.enableLogging=true` 和 bit24 掩码。
   - **不想加挂载也能取证（推荐先走这条）**：把 `[OemOverrideLogSettings] enableAsciiLogging = 1;` 写进 `CameraHWConfiguration.config` 后单文件 bind（第 142 轮已验证的做法），日志走 **offline logger**（`/data/vendor/camera/offlinelog`），不依赖 `systemLogEnable`；再开总闸 + bit24 掩码即可拿到 `Allocate buffers` 等行。

---

## 1. 身份与调用链（谁读、谁写、谁生效）

| 角色 | 文件 | 身份 | 关键函数（模块相对地址） |
|---|---|---|---|
| **真正生效的开关写入者** | `/vendor/lib64/libcamxsettingsmanager.so`（本地 `artifacts/opengate/vendor/libs/`） | sha256 `9239678fe02e3d40a586dbfa4a605c7379f2047df300f114b6a75878d8363fb5`（与设备 `sha256sum` 一致） | `SettingsManagerImpl::GetInstance`（0x123e0，构造内联）→ `OverrideLogSettingsAtConfigureFile`（0x151f0）→ `LoadOverrideSettings` → `LoadOverrideProperties` → 运行期 `UpdateOverrideProperties`（0x12f04）→ `UpdateLogSettings`/`OverrideUpdateLogSettings`（0x15d48）→ `CamX::Log::UpdateLogInfo` |
| 默认值提供者 | `/vendor/lib64/com.qti.settings.sm8850.so` | sha256 `79c917f038d8861385ec1811f916e1f7c42331ae3bd77216f3c8b51971762754` | `LegacyInternalSettings::InitializeDefaultSettings`（0x112d0）、`InitializeDefaultDebugSettings`（0x127a0）、`LoadOverrideSettings`（0x12d50）、`LoadOverrideProperties`（0x23400） |
| 配置文件读取器 | `/odm/lib64/libhwconfigurationutil.so` | sha256 `1f97cc74c3bd97fa1830483f2a4d44f91b5caa04bb8881cc38e4863b1018fb74` | 字符串 `/odm/etc/camera/CameraHWConfiguration.config`、`/vendor/etc/camera/CameraHWConfiguration.config`；导出 `GetIntegerConfiguration` / `GetBooleanListConfiguration` |
| **日志门控实现** | `/vendor/lib64/libcamxcommonutils.so` | sha256 `da3d4cd54b677b3d8fd58a71d8dd5630e3b1ea95d2d3754df03aa6e92d3b2301` | `CamX::Log::LogSystem`（0x4c570）、`UpdateLogInfo`（0x4bd90）、`OfflineLogger::GetLogInfoMask`（0x3a820）、`SetLogInfoMask`（0x3a860） |
| CMB 日志所在模块 | `/vendor/lib64/libcamxmetadata.so` | sha256 `528d503e1df4e49c94f71135a3518c0d24b620a2d77c8abb800fb68cde5ca726` | `MetaClient::AllocateBuffers`（0x3d4e0）、`ChiMetadatamanagerImpl::GetFreeHolder`（0x443b0）、`NativeMetaBuffer::Create`（0x67c40）、`DumpMetaClientInfo` |
| 本轮补查的"SFW 设置库" | `/vendor/lib64/com.qti.sfw.settings.so` | sha256 `cb07be19de3b97b7dc0eda9544400072298e13560e7eaf0ddaea8a047ca83d10` | `SFWInternalSettings::Initialize`（0x51b0）、`LoadOverrideSettings`（0x80e0）、`LoadOverrideProperties`（0x88b0）、`InitializeDefaultDebugSettings`（0x5720） |
| 配置文件（实际被读的那份） | `/odm/etc/camera/CameraHWConfiguration.config` | sha256 `5e476177cf1fa3c2c5fce0ef3bcb41a883ca388c85af0cd141f40be7e6a56998`，302,407 B，erofs 只读 | §2.1 的 `[OemOverrideLogSettings]` |

### 1.1 读取顺序（`SettingsManagerImpl::GetInstance` 内联构造，0x123e0）

1. `memset(this+8, 0, 0x280)`，`m_pOverrideSettingsStore = OverrideSettingsFile::Create()`；
2. 加载 settings 库（`LoadLibraryBasicOps("settings")`：扫 `/vendor/lib64` 里文件名同时含 `settings` 与 SoC 名 `sm8850` 的 .so，取 `CamxOverrideSettingsOpsEntry`）→ `com.qti.settings.sm8850.so`；
3. ops+0x20 `InitializeDefaultSettings(this+8)`；
4. `OverrideLogSettingsAtConfigureFile(this)`（读 `[OemOverrideLogSettings]`，见 §2.1）；
5. ops+0x28 `InitializeDefaultDebugSettings()`（补 `DebugLogInfo` 默认值，不动日志掩码字段）；
6. ops+0x38 `LoadOverrideSettings(store, this+8)`（读 `camxoverridesettings.txt` + 属性表，见 §2.2/§2.3）；
7. ops+0x30 `LoadOverrideProperties(store, 1)`；
8. 运行期 `UpdateOverrideProperties`（0x12f04）→ 重新 `property_list` → `LoadOverrideProperties(store, 0)` → `UpdateLogSettings` → `OverrideUpdateLogSettings` 组 `DebugLogInfo` → `CamX::Log::UpdateLogInfo`。

> 也就是说：**配置文件在 settings-manager 对象构造时读一次**；属性表在构造时读一次，并在每次 `UpdateOverrideProperties` 时重读。要改配置文件/首轮属性，必须让相机 provider 进程重建（force-stop 相机或重启 `vendor.qti.camera.provider-service_64`）；只 force-stop 相机 App 有时不够（provider 常驻）。

### 1.2 `com.qti.sfw.settings.so` 这条链说明了什么、没说明什么

- `Initialize`（0x51b0）顺序：`InitializeDefaultSettings` → 写自身默认 `DebugLogInfo`（impl+0x200..0x238，默认 `+0x208=0x3FFEDFF00000000`、`+0x210=1`、`+0x218=0x700000000`、`+0x220=8`、`+0x238=0`）→ `UpdatePlatformSettings` → `LoadOverrideSettings` → `LoadOverrideProperties(1)` → `UpdateSettingsManagerPublicSettings`。
- 两个 Load 函数都通过 `CamX::SettingsManager::GetInstance()` 的虚表 +0x40 取"静态设置对象"，再用该对象虚表取键值：vtable+0x10/0x20 = u64、+0x28 = bool、+0x40 = string(512)。**键是 32 位哈希**（裸设置名，不含属性前缀）；完整键名见表 2。
- 它读到的值只写进自己的 Impl（`impl+0x240..0x280` 等），**没有任何路径写进 `g_logInfo`**：该库 import 表只有 `LogSystem/GroupToString/GetFileName`，没有 `UpdateLogInfo`、也没有 `OfflineLogger::SetLogInfoMask`。所以第 145 轮"沿 SFW 找开关"方向本身没错（键名对），但**生效点找错了库**。

---

## 2. 设置表

### 2.1 配置文件（优先级最低，但本机实际在用它）

文件：`/odm/etc/camera/CameraHWConfiguration.config`（erofs 只读；`mount` 实测 `ro`，`touch` 返回 Read-only file system）。
节：`[OemOverrideLogSettings]`（第 2407 行起），键用`GetIntegerConfiguration` / `GetBooleanListConfiguration` 读，**十进制整数 / 0-1 分号列表**；列表长度由 `camxLogGroupNum=37` 决定（文件里实际写了 43 个值，只取前 37）。

| 键（文件内全名） | 默认（本机文件值 / 库默认） | 读入位置 | 生效级别（g_logInfo 下标） | 恢复办法 |
|---|---|---|---|---|
| `camxLogGroupNum` | 37 | `OverrideLogSettingsAtConfigureFile` 0x151f0 | 只决定列表长度，不参与门控 | 不改 |
| `logWarningMask` | 文件全 0 / 库默认 `0xFFFFFFFFFFFFFFFF` | 同上 → `this+0x40`（=LogOverrideSettings+0x38） | **2（WARN）** | 改回原串/删文件（需 bind mount） |
| `logEntryExitMask` | 文件全 0 / 库默认 0 | → `this+0x20` | 10（ENTRY_EXIT，按偏移推断） | 同上 |
| `logCoreCfgMask` | 文件 {1,3,7,16} / 库默认全 1 | → `this+0x10` | **13（CORE_CFG）** | 同上 |
| `logConfigMask` | 文件 {1,3,7,16} / 库默认 0 | → `this+0x08` | **不参与 level 掩码**（未进 DLI；用途未证实） | 同上 |
| `logDumpMask` | 文件 {16,19,24} / 库默认全 1 | → `this+0x18` | **12（DUMP）** | 同上 |
| `logInfoMask` | 文件 {1,7,16} / 库默认 0 | → `this+0x28` | **4（INFO）** | 同上 |
| `logPerfInfoMask` | 文件全 0 / 库默认 0 | → `this+0x30` | 6（PERF，按偏移推断） | 同上 |
| `logVerboseMask` | 文件全 0 / 库默认 0 | → `this+0x38` | **5（VERB）** | 同上 |
| `enableAsciiLogging` | 文件 `0` / 库默认 0 | → `this+0x58`（=LogOverrideSettings+0x50） | 写入 DLI+0x84（非 level 掩码） | 同上 |
| `logRequestMapping` | 文件 `1` / 库默认 1 | → 标志字节 bit3 → DLI+0x50=0xFFFFFFFF | 11（REQUEST_MAPPING） | 同上 |

**本机实际生效的掩码（总闸打开时）= 文件值**：WARN 全关、INFO 只开组 1/7/16、VERB 全关、DUMP 开组 16/19/**24**、CORE_CFG 开组 1/3/7/16。
Meta 组（metadata）是 **bit 24（0x01000000）**：所以只有 DUMP 级别覆盖了 CMB 所在组，INFO/VERB/WARN 都没有。

### 2.2 覆盖文件（优先级高于 §2.1）

- 文件名：`camxoverridesettings.txt`，构造路径 `<dir>/camxoverridesettings.txt`；`OverrideSettingsFile::Initialize`（0xe8b0）按 **3 个目录**依次尝试：`/vendor/etc/camera`（0x6908 字符串）、`OEMUtils::GetDataDirectoryPath(6)`（该库/图层里对应 `/data/vendor/camera`）、`.`（当前目录）。规范上的完整路径是 `/vendor/etc/camera/camxoverridesettings.txt`，**本机不存在**；`/data/vendor/camera/camxoverridesettings.txt` 也不存在。
- 行格式：`name=value`；也可用 `0x<hash>=value` 直接给 32 位键（`if (*p=='0' && (p[1]|0x20)=='x') strtoul(...,0)`）；以 `;` 开头的行跳过；空白会被去掉。
- 值格式：数字用 `strtoull(value, NULL, 0)` → **十进制、0x 十六进制都行**（bool 用 ParseSettingBool，接受 0/1/true/false）。
- 键名就是表 2 的裸名（`enableAsciiLogging`、`logInfoMask`…），**不带属性前缀**。

### 2.3 Android 属性（运行期开关）

| 属性全名 | 读取点 | 默认/本机实测 | 作用 | 恢复 |
|---|---|---|---|---|
| `persist.vendor.camera.oplus.enableLogging` | `OverrideUpdateLogSettings` 0x15d48（三种任一 == "true"） | 本机为空 | **日志总闸**（之一） | `setprop ... ""` |
| `persist.sys.assert.panic` | 同上 | `false` | 总闸（之一） | 改回 `false` |
| `persist.camera.assert.panic` | 同上 | 空 | 总闸（之一） | `setprop ... ""` |
| `persist.camera.logVerboseMask` | 同上（`sscanf("%x")`，**仅当 camxoverridesettings.txt 不存在时**） | 空 | 直接替换 logVerboseMask（level 5） | `setprop ... ""` |
| `persist.camera.logInfoMask` | 同上 | 空 | 直接替换 logInfoMask（level 4） | 同上 |
| `persist.camera.logWarningMask` | 同上 | 空 | 直接替换 logWarningMask（level 2） | 同上 |
| `persist.camera.log.scene` / `persist.sys.log.ae/awb/af` / `persist.sys.log.debugexif` | 同上 | 空 | 场景掩码 / 3A 日志附加位；不改 | — |
| `ro.version.confidential`、`ro.build.release_type`、`oplus.autotest.camera.debug.forcelog` | 同上（"机密日志"判定） | 空 / `false` / **`true`** | `[OemCommonCapbility] enableConfidentialLog=TRUE` 时用于压制；本机 `forcelog=true` 且非正式版，判定 `isReleaseVersion=0, isTestLogEnabled=1`，**放行** | — |
| `vendor.debug.camera.*` / `persist.vendor.camera.*`（通用） | `SettingPropertyCallback`（0x106d4）插入哈希表：键 = `hash(完整属性名)` | — | 设值会进入覆盖表（存整名，值见 0x106d4）；但设置 getter 用的是 `hash(裸名)`（§1.2），**本地静态未找到把两者对齐的步骤**；因此该通用前缀对日志字段是否生效**未证实**，不作为本报告的操作建议 | 不涉及 |

> 提示：`persist.camera.log*Mask` 的默认值字面量是 `"0"`，代码里 `(short)buf == 0x30` 视为"未设置"直接跳过；所以要设就设非零值，例如 `1000000`。

### 2.4 库默认值（`LegacyInternalSettings::InitializeDefaultSettings`，0x112d0，供对照）

| 字段（大结构偏移） | 默认值 |
|---|---|
| systemLogEnable（0x74c） | **1**（注意：DLI 的 bit4 在无覆盖文件时仍为 0，见 §2.6） |
| enableAsciiLogging（0x6738） | **0** |
| logRequestMapping（0x6d8） | 1 |
| logDRQEnable（0x6d0）/ logMetaEnable（0x6d4） | 0 / 0 |
| traceErrorEnable（0x75c）/ traceGroupsEnable（0x6ac8） | 0 / 0 |
| assertMask（0x6604） | 0 |
| logWarningMask（0x6d28）/ logCoreCfgMask（0x6cf8）/ logDumpMask（0x6d00） | 全 1 / 全 1 / 全 1 |
| logInfoMask（0x6d10）/ logVerboseMask（0x6d20）/ logPerfInfoMask（0x6d18） | 0 / 0 / 0 |
| logConfigMask（0x6cf0）/ logEntryExitMask（0x6d08）/ logCallstackMask（0x6ce8） | 0 / 0 / 0 |

### 2.5 `g_logInfo` 与两个总闸（`LogSystem` 0x4c570 / `UpdateLogInfo` 0x4bd90）

```
g_logInfo 初值（.data，libcamxcommonutils.so 文件偏移 0x70010，144 B）：
  +0x00 = 0xFFFFFFFF (level0)   +0x08 = 0xFFFFFFFF (level1)
  +0x10..0x68 = 0               +0x70 = 0xFFFFFFFF (level14)
  +0x78 = 0 (FILE*)             +0x80 = 1 (systemLogEnable)   +0x88 = 0
```

- 组掩码判定：`if ((g_logInfo[level] & groupMask) == 0) return;`，level 范围 0..14。
- `UpdateLogInfo(src, flag)` 把 `src+0x10..0x70` 的 12 个 level 掩码（**跳过 +0x38**）、`src+0x78`（FILE*）、`src+0x80`（两个 int）、`src+0x88`（u32）拷进 `g_logInfo`；**不写 +0x00/+0x08**，所以在未发现其他写入者的前提下 level1（ERROR）恒为初值 `0xFFFFFFFF`（全组放行）。
- 两个 int 的语义（由 `OverrideUpdateLogSettings` 0x1614c 的 `stp w9,w11,[x29,#-0x18]` 与 `LogSystem` 的读取确认）：
  - `+0x80 = systemLogEnable`（文件默认 1）：为 1 才走 logcat 分支；
  - `+0x84 = enableAsciiLogging`（默认 0）：为 1 时 logcat 只保留 level1/13，以及组掩码与 `0x10080`（HAL/Core）相交的 level4，其余转 offline。
  - 两者都 0 且无 FILE* → **函数开头直接 return**（主开关关闭时正是这种状态，所以第 144/145 轮一条 CMB 都没有）。

### 2.6 `systemLogEnable` 这个坑（决定走 logcat 还是 offline）

`LoadOverrideSettings` 里 `systemLogEnable` 的两次写回（大结构 0x74c 与 `LogOverrideSettings+0x78` bit4）在汇编 0x115fdc–0x11601c 是：

```asm
ldrb  w9,  [x22,#0x78]      ; 当前标志字节
ubfx  w12, w9,#4,#1         ; bit4（本机初值 0）
str   w12, [sp,#4]          ; getter 的默认值 = 当前 bit4
... getter(store, 0x748D6B1, &sp+4) ...
cmp   w16,#1
orr   w15,w17,w14,LSL#4     ; 未命中时 bit4 仍为 0
strb  w15,[x22,#0x78]
```

配置文件不读 `systemLogEnable`（`OverrideLogSettingsAtConfigureFile` 只读 `traceGroupsEnable`/`enableAsciiLogging`/`offlineLoggerMaxAllLogSize`/`logRequestMapping` 和 8 个掩码），所以**只能由覆盖文件提供**。`camxoverridesettings.txt` 的 3 个目录是 `/vendor/etc/camera`（本机**不存在**）、`.`、`.`（provider 的 cwd 实测为 `/`，erofs ro；`/proc/19023/cwd -> /`）。因此：

| 目标 | 需要的额外动作 | 日志落点 |
|---|---|---|
| **logcat**（`CamX` tag） | 用模块 overlay 新增 `/vendor/etc/camera/camxoverridesettings.txt`（含 `systemLogEnable=1`；目标目录不存在，bind 挂不上去，只能 overlay）；再加总闸 + bit24 掩码 | `logcat -b all` |
| **offline 文本**（不改 `systemLogEnable`） | 把 `[OemOverrideLogSettings] enableAsciiLogging = 1;` 与掩码写进 `CameraHWConfiguration.config`，单文件 bind 覆盖；再加总闸 | `/data/vendor/camera/offlinelog/`（`OfflineLogger` 默认启用：`IsEnableOfflinelogger` 返回 state!=2） |

> 两个 `persist.camera.log*Mask` 属性只解决"掩码"，解决不了 bit4；它们仍是 `camxoverridesettings.txt` 不存在时的有效旁路（§2.3）。

### 2.7 最小操作（按上一节二选一）

```bash
# 公共：总闸 + 重启 provider（实测服务名 init.svc.vendor.camera-provider）
adb shell su -c 'setprop persist.vendor.camera.oplus.enableLogging true'
adb shell su -c 'setprop ctl.restart vendor.camera-provider'

# 路线 1（offline，改动最小）：先准备改写后的 CameraHWConfiguration.config
#   [OemOverrideLogSettings] 里：enableAsciiLogging = 1;
#   logInfoMask 第 24 位改 1（保留 1/7/16）：0;1;0;0;0;0;0;1;...;1(24);...
#   logVerboseMask 第 24 位改 1
#   然后 bind mount 该文件到 /odm/etc/camera/CameraHWConfiguration.config，再重启 provider
#   （第 142 轮已用同法覆盖 camera_unit_config；备份原文件、记 md5）
adb shell su -c 'ls -la /data/vendor/camera/offlinelog/'

# 路线 2（logcat）：模块 overlay 提供 /vendor/etc/camera/camxoverridesettings.txt
#   内容：
#     systemLogEnable=1
#     logInfoMask=0x01010082
#     logVerboseMask=0x01000000
#   同时保留总闸；重启 provider 后：
adb logcat -b all -v threadtime | grep -E ' (V|D|I|W|E) CamX *:'
```

恢复：`setprop persist.vendor.camera.oplus.enableLogging ""`；撤销 bind/overlay 文件；重启 provider。`persist.*` 会跨重启保留，务必清。

---

## 3. CMB 证据表（按失败分支）

CMB 三类日志都在 `libcamxmetadata.so`，**组掩码一律是 `0x01000000`（bit 24，Meta）**；级别由调用点实参确认。下表的"放行"只算**掩码层**，前提是 §2.6/§2.7 的通道已经打开（总闸 + `systemLogEnable` 或 offline 的 `enableAsciiLogging`）。

| 日志（原文前缀） | 调用点（模块相对） | level | 组 | 本机默认掩码是否放行 |
|---|---|---|---|---|
| `[ VERB] ... [CMB_DEBUG] Allocate buffers for rClient %d %s %zd, bufferCount %u` | `AllocateBuffers` 0x3d4e8 内（fmt 0xfe1a） | **5** | bit24 | 否（logVerboseMask 全 0） |
| `[ERROR] ... [CMB_ERROR] Cannot get metadata rClient %d subclient %d frameNumber %d` | `GetFreeHolder` 内（fmt 0x11745，两处） | **1** | bit24 | **是**（level1 恒 0xFFFFFFFF） |
| `[ERROR]Create failed` / `Invalid maxNumContexts` / `Initialize failed failed` | `NativeMetaBuffer::Create` 内 | **1** | bit24 | **是** |
| `[ WARN] ... [CMB_DEBUG] Reuse buffer %d from rClient %s ...` | `GetFreeHolder` 内（fmt 0x10844） | **2** | bit24 | 否（logWarningMask 全 0） |
| `[ DUMP] ... + Dump ChiMetadatamanagerImpl rClient name %s ClientId %u ...` | `DumpMetaClientInfo` 内（fmt 0x107c0） | **12** | bit24 | **是**（logDumpMask 含 24） |
| `[ VERB] ... [CMB_DEBUG] Release buffers for rClient %s ...` | 释放路径 | 5 | bit24 | 否 |

| 失败分支 | 崩溃前应出现的日志组合 | 判读 |
|---|---|---|
| **A 池满**（free-list 无空闲且 cap==end） | **无** `Allocate buffers`；`Dump ChiMetadatamanagerImpl` 表里该 rClient 的 holder 全部 `isUsed 1`；随后中止 | 有 DUMP 表、无 Allocate、无 Create ERROR → A |
| **B 追加分配失败**（`ChiMetadata::Create` 返回 NULL） | `Allocate buffers for rClient ... bufferCount N` **紧跟** `Create failed` 或 `Invalid maxNumContexts` 或 `Initialize failed failed` | 有 Allocate + 三条 ERROR 之一 → B |
| **C 分配成功但取回 holder 为空**（`AllocateBuffers` 返 0，`holder==NULL`） | 有 `Allocate buffers ...`，**没有**上面三条 ERROR | 有 Allocate、无 ERROR → C |
| 中止开关才是直接死因 | 出现 `Reuse buffer ...` 而未崩 | 需要 logWarningMask bit24 才可见 |

**日志缺失时先验证什么（必须按顺序）**：
1. 通道先开：logcat 路线要 `logcat -b all` 里能搜到任意 `CamX` tag 行；offline 路线要 `/data/vendor/camera/offlinelog/` 出现本轮新文件且能 grep 到 `CamX` 行。都不行时按 §2.6 检查 `systemLogEnable`/`enableAsciiLogging`，不要先怀疑 A/B/C。
2. 同组同级别最容易证明的：`Dump ChiMetadatamanagerImpl`（level12 / bit24）。它由 `logDumpMask` 放行，本机配置已含 24；如果它也不出现，**不能**据此排除 A/B/C，只能说明开关/掩码没生效。
3. 再验证 level4 路径：配置的 `logInfoMask` 含组 7/16，任意 `[ INFO]` 的 HAL/Core 行应出现；若也没有，说明 `level4` 掩码没加载。
4. 只有 1–3 都成立后，"没有 `Allocate buffers`" 才能作为 A 的证据；否则先修开关。

若设置属性 + 重启 provider 后连 `CamX` tag 都没有：先确认 `OverrideUpdateLogSettings` 是否真的在相机打开时被执行（它由 `UpdateOverrideProperties`/`LoadDynamicSettings` 调用；静态未钉死上层调用点）。此时可再 force-stop 相机 App + 重启 provider，或整机重启后再试，仍无则回到 §5 的未证实项，不要据此推断 A/B/C。

另：`GetFreeHolder` 的中止块在 `RaiseSignalAbort` **之前**调用 `DumpMetaClientInfo`，所以 A 分支的 DUMP 表在崩溃前一定有机会打印（前提是通道开）。

---

## 4. 复核 APS 原值的观测说明（只读/只记录，不改行为）

### 4.1 类与方法签名（`com.oplus.camera.unit.sdk.jar`，sha256 `3873cc99d2bd8af0f14d8e1c4d5c5fcd750686ae39ef6df99e391baf2041933f`）

- 类：`com.oplus.ocs.camera.producer.mode.ProfessionalMode`，descriptor `Lcom/oplus/ocs/camera/producer/mode/ProfessionalMode;`。
- 方法：`public boolean needAddToTarget(String, String, SurfaceKey, PreviewParameter.Builder, CameraRequestTag)`，
  DEX 原型 `(Ljava/lang/String;Ljava/lang/String;Lcom/oplus/ocs/camera/common/surface/SurfaceKey;Lcom/oplus/ocs/camera/metadata/parameter/PreviewParameter$Builder;Lcom/oplus/ocs/camera/common/util/CameraRequestTag;)Z`，
  代码起点 `0x2f5be0`（`classes.dex` 内偏移），`registers=22`。
- 字段：`mPreviewResult : Lcom/oplus/ocs/camera/appinterface/CameraPreviewCallbackAdapter$PreviewResult;`；`mPreviewResultLock : Ljava/lang/Object;`；`mRawValue : Ljava/lang/String;`。
- `KEY_PREVIEW_FEATURE_TYPE`：
  - 声明类 `com.oplus.ocs.camera.common.parameter.apsadapter.ApsDecisionParameter`；
  - 字段类型 `Lcom/oplus/ocs/camera/common/parameter/apsadapter/ApsBaseParameter$Key;`；
  - 键名 `"com.oplus.preview.feature_type"`，类型 `Integer.class`，**默认值 Integer(0)**（`<clinit>` 里 `const/4 v3,#0` 后 `Integer.valueOf(0)`，该 v3 一直复用到该 Key，见 0x200960–0x200ad6）；
  - 读值方法：`PreviewResult.get(ApsBaseParameter$Key)` → `PreviewResultHelper.get(String, Class, Object)` → `ApsBaseParameter.get(name,type,default)`（**命中 null/缺失时返回 default**，不是 null）。要区分"真值 0"与"回退 0"，用 `PreviewResult.containsKey(String)` 或 `getApsTotalResult().containsKey(name)`。

### 4.2 三层观测点（从生到熟）

| 层 | 位置 | 能看到什么 | 适用 |
|---|---|---|---|
| 最原始 | `ApsAdapterDecision$DecisionResult.mApsDecisionFeatureType`，在 `PreviewResultHelper.setApsDecisionResult(DecisionResult, boolean)` 里被拷进 `KEY_PREVIEW_FEATURE_TYPE`（0x1fe9b8–0x1fe9c8） | APS 下发的原始 feature type（int） | 想证明"APS 原值"而不受任何默认值污染时 |
| 中间 | `PreviewResult.get(KEY_PREVIEW_FEATURE_TYPE)` + `containsKey` | 决策链实际消费的值 + 是否存在 | 对比"原值 vs 被谁清掉" |
| 目标构建时 | `ProfessionalMode.needAddToTarget` 入口/分支 | `mPreviewResult==null?`、featureType（0=回退）、`mRawValue`、`cameraType`/`stage`、`surfaceKey.getUsage()/getFormat()`、`cameraRequestTag.mRawValue`、`mbUseCaptureMeta` | 直接回答"建目标时 APS 判定为空/是什么" |

**建拍摄目标处可直接记录的字段（不改返回值）**：
```
mRawValue（ProfessionalMode 字段；同一值在构造 tag 时已拷到 CameraRequestTag.mRawValue，见 0x2f7f96）
mPreviewResult == null          // 真正"APS 判定为空"的标志
featureType = mPreviewResult == null ? -1(哨兵) : get(KEY_PREVIEW_FEATURE_TYPE)
featureTypePresent = mPreviewResult != null && mPreviewResult.containsKey("com.oplus.preview.feature_type")
sensorMask = get(KEY_PREVIEW_SENSOR_MASK)   // 缺失为 null
str（cameraSlave）/ str2（stage）/ surfaceKey.getUsage()/getFormat()
cameraRequestTag.mRawValue / cameraRequestTag.mApsDecisionFeatureType（若已填）/ mbUseCaptureMeta
```
> 注意：**不要**把 `get(...)` 的 0 当作"APS 真值 0"；必须同时记 `mPreviewResult==null` 与 `containsKey`，否则 0 既可能是空回退、也可能是真值。

### 4.3 与第 144 轮 `sendOplusExtCamCmd featuretype 3` 的关系

- DEX 里另有独立的 `CameraRequestTag.mFeatureType : I` 与 `mApsDecisionFeatureType : I`；APS 链写的是 `mApsDecisionFeatureType`（`DecisionResult` → `KEY_PREVIEW_FEATURE_TYPE`）。
- `sendOplusExtCamCmd` 走的是扩展命令通道，本轮在 `unit.sdk.jar` 里**没有**找到把它的 "featuretype" 参数写成 `KEY_PREVIEW_FEATURE_TYPE` 或 `mApsDecisionFeatureType` 的代码；"featuretype 3" 只出现在日志拼接字符串与 `mFeatureType` 的读点，**同源关系仍未证实**。不要把 featuretype 3 当作 APS 的 featureType。

---

## 5. 未知与边界

1. 通用属性前缀 `vendor.debug.camera.<name>` / `persist.vendor.camera.<name>` 与设置 getter 的 `hash(裸名)` 之间，未见对齐代码（属性表按 `hash(完整属性名)` 建键，getter 按 `hash(裸名)` 查）；**该通道对日志字段是否生效：未知**，未作为建议。
2. `camxoverridesettings.txt` 的 3 个搜索目录里，第 2 个是 `OEMUtils::GetDataDirectoryPath(6)`，按图层字符串推为 `/data/vendor/camera`，**未在运行期证实**；第 3 个是 `.`。
3. `logEntryExitMask` / `logPerfInfoMask` / `logConfigMask` 的 level 归属由 DLI 偏移映射推断（10/6/不参与），未用运行日志逐条验证。
4. 运行期重读时机：`UpdateOverrideProperties` 由 `LoadDynamicSettings` 虚表调用，上层调用点未在本地库中静态钉死；保守按"重启 provider"处理。
5. 属性 SELinux 权限：`persist.camera.*` 是否允许 shell 设置、provider 是否允许读取，未在设备上试写；设置前先 `getprop` 确认写入生效。
6. offline 路线未实机验证：`/data/vendor/camera/offlinelog` 目录能否由 cameraserver 创建、文件是否可直接 grep（`AddLog` 的落盘封装本轮未逐字节确认），以及 `OfflineLogger` 的启用状态（`IsEnableOfflinelogger` 只看 state!=2，正常 0/1，但未在运行期取到）。
7. `systemLogEnable` 的 bit4 默认 0 结论来自汇编语义（未命中不写回）；若 OPPO 另有未发现的写入者（本轮只找到 `LoadOverrideSettings` 一处），实际行为可能不同——这决定 logcat 路线是否必须加覆盖文件。
8. 本轮未改任何设备状态；只读拉取的文件与校验见 §1，`/data/local/tmp/omnicam-maxcfg` 已删除。

## 6. 证据产物

- 反编译文本：`artifacts/max-camx-settings/decomp/`（`Legacy_InitializeDefaultSettings.c`、`Legacy_LoadOverrideSettings.c`、`Legacy_LoadOverrideProperties.c`、`OverrideUpdateLogSettings.c`、`OverrideLogSettingsAtConfigureFile.c`、`UpdateOverrideProperties.c`、`OverrideSettingsFile_Initialize.c`、`SettingPropertyCallback.c`、`GetSettingsStringHashValue.c`、`CamX_Log_UpdateLogInfo.c`、`LoadOverrideSettings.c`、`LoadOverrideProperties.c` 等）
- 库与配置副本：`artifacts/max-camx-settings/libs/`、`artifacts/max-camx-settings/cfg/`
- DEX 转储：`artifacts/max-meta-live2/tmp_unitsdk.dump` 为 89 MB 脚手架，本轮分析后已删除（需要时可从 `unit_sdk.dex` 用 `dexdump -d` 重新生成）。
