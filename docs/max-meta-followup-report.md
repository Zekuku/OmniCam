# 补查：JPG MAX 第一段请求为何不带 8192 流；CMB 日志去了哪里

> 只读分析。未改包、未改配置、未上机再拍、未替换相机库。输入含设备只读取出的 2 个 SDK jar、2 个日志/设置库、1 份离线崩溃日志与 1 份元数据表。

**第一段是否理应带 8192 流**：不必然带。`ProfessionalMode.needAddToTarget` 在 `mRawValue` 为 `jpg_max` / `hq_raw` 时对"format 32 的 `surface_key_picture`"只答 `featureType == 60 || featureType == 64`；本次日志显示第一段只有 preview + picture_metadata，说明当次 APS featureType 不在这两个值里 —— 这是代码里显式允许的分支，不是漏加，也不是分段流程造成的。

**CMB 日志的实际去向**：`CamX::Log::LogSystem` 通过 `__android_log_write` 写 **tag = `CamX`** 的 logcat，另有一条 `OfflineLogger` 文件通道（目录 `/data/vendor/camera/offlinelog`）；这台机器上两条都被关着 —— 全缓冲区 28,518 行里 **tag 为 `CamX` 的行 0 条**、offlinelog 目录不存在、也没有任何 `logInfoMask` 类属性，所以那几行 CMB 从未产生，而不是被过滤掉了。

---

## 1. 输入与身份

| 对象 | 位置 | 身份 |
|---|---|---|
| 相机 APK | `/product/app/OplusCamera/OplusCamera.apk`（本地 `artifacts/OplusCamera_7.006.120.apk`） | md5 `957895656393ed26b8b17b82f0e6f5ba`，203,780,542 B，37 个 `classes*.dex`，versionName 7.006.120 |
| **日志代码所在** | `/product/framework/com.oplus.camera.unit.sdk.jar` | sha256 `3873cc99d2bd8af0f14d8e1c4d5c5fcd750686ae39ef6df99e391baf2041933f`，5,319,483 B（内含单个 `classes.dex`，5,319,360 B） |
| 适配层 | `/product/framework/com.oplus.camera.unit.sdk.adapter.jar` | sha256 `5ddf19ea569cd414c762052a4919f4e0c20b62ab543258b2029fe5535879937d`，2,939,239 B |
| CamX 日志实现 | `/vendor/lib64/libcamxcommonutils.so` | sha256 `da3d4cd54b677b3d8fd58a71d8dd5630e3b1ea95d2d3754df03aa6e92d3b2301`，467,672 B |
| CamX 设置 | `/vendor/lib64/com.qti.sfw.settings.so` | sha256 `cb07be19de3b97b7dc0eda9544400072298e13560e7eaf0ddaea8a047ca83d10`，68,128 B |
| 元数据/离线库（沿用第 143 轮） | `libcamxmetadata.so` / `com.qti.chi.offline.so` | BuildID `1e19df39…` / `784fc3b1…` |
| 本次崩溃的离线日志 | `/data/vendor/camera/OfflineLog_CrashLog_2026-11-24--11-13-06-143586_Session1_Crash_Dump.log` | 4,519 B，13 行，**只有 debuggerd 栈** |

**取证方法学上的更正**：`getCaptureSurface, add surface wrapper`、`captureBurst request to HAL`、`surface_key_picture` 这些字面量**不在相机 APK 的任何 dex / 资源 / assets 里**（37 个 dex 全量字节扫描，0 命中；`surface_key` 连前缀都不存在）。对整个 `/product/app`、`/product/priv-app`、`/system(_ext)/app`、`/product/framework`、`/system(_ext)/framework`、`/odm`、`/my_product` 下 272 个 apk/jar/dex 做只读字节扫描，只有 4 个文件命中：上面两个 jar + `/my_product/product_overlay/framework/` 下的同名副本。**所以 OPPO 相机的拍摄/选流逻辑在 framework jar 里，不在 APK 里**；本轮把这 2 个 jar 的 `classes.dex` 包成最小 APK（manifest 取自原厂 APK）后用 REA/JADX 反编译。

---

## 2. 第一段为什么没有 8192：调用与判定表

| 层 / 位置 | 方法（DEX 代码单元偏移） | 作用与分支条件 | 参数来源 |
|---|---|---|---|
| 会话建立 | `BaseMode.buildStreamSurface`（`0x016c` 处打日志） | 遍历 `camera_unit_config` 里该 case 的 `linkedList`，逐条算尺寸/物理 ID，建 `SurfaceWrapper`；`raw16_output` → 8192×6144 + `physicalId 2` | 配置 `usecase_info/professional_hqraw_case`（`capture_meta`/`preview`/`raw16_output`）+ `SurfacePool` |
| 类型→usage | `BaseMode.getSurfaceUsageBySurfaceType` | `raw16_output` / `raw_output` / `capture` / `capture_yuv` / `capture_raw` → **`surface_key_picture`**；`capture_raw10_fullsize` / `capture_fullsize` → **`CAPTURE_FULL_SIZE`**（另一个 key）；`capture_meta` → `PICTURE_METADATA` | 硬编码 switch |
| 选流决策 | **`ProfessionalMode.needAddToTarget`**（`0x0081`=`"hq_raw"`、`0x008c`=`"jpg_max"`） | `switch (mRawValue)`；`jpg_max`/`hq_raw` 分支内：format 32 且 `surface_key_picture` ⇒ **`return featureType==60 \|\| featureType==64`**（不满足直接 false，不回落到基类）；format 37 且 `surface_key_picture` ⇒ `featureType!=60 && !=94 && isFullSizeEnable()`；`CAPTURE_FULL_SIZE` ⇒ 仅 `rear_sat && sensorMask>=3 && (featureType==60\|\|94)` 时按 pipeline 掩码判；`PICTURE_METADATA` ⇒ 恒 true（并置 `mbUseCaptureMeta`） | `mRawValue`（`com.oplus.configure.raw.control.value`）、`mPreviewResult[KEY_PREVIEW_FEATURE_TYPE / _SENSOR_MASK]`（APS 判定） |
| 基类兜底 | `BaseMode.needAddToTarget` | 普通模式走这里：`surface_key_picture` 看 APS `KEY_CAPTURE_FORMAT_LIST` 是否含该 surface 的 format；列表为空时退回 `format == mRequestFormat`；`featureType` 为 60/92/97 时排除 | 同上 |
| 尺寸闸门 | `BaseMode.decisionTargetSizeIsNeedAdd` | 只对 `surface_key_tuning_raw` 和"前摄 35/YUV"特判；**对 rear 的 format 32 picture 不设限**（返回 true） | — |
| 落表 | `BaseMode.buildTargetSurface` | 先 `mAddTargetSurfaces = new HashMap<>()`，再对每个 `SurfaceKey` 调 `needAddToTarget`，true 才 put | — |
| 分段表 | `BaseMode.addCaptureSurfaceList`（`0x0029`=`"surface_key_picture"`） | 有分段时 `mCaptureTargetSurfacesList[i]` 按 `mRequestFormatList[i] == surfaceKey.getFormat()` 才 put；`surface_key_picture`（RAW）进不了 YUV 段 | `mRequestFormatList` |
| 发请求 | `Camera2Impl.takePicture`（`0x006f` 前的 `mCaptureTargetSurfacesList == null` 判断在 84–87 行） | **只有 `mCaptureTargetSurfacesList == null` 时才** `getCaptureSurface(tag, mAddTargetSurfaces, set)`；否则走分段 | — |
| 加目标 | `Camera2Impl.getCaptureSurface`（`0x006f` 打日志） | 纯搬运：遍历当前 map，`findWrapper(usage, cameraType, format, halSize)` 命中就 `arraySet.add` + `updateBuilderTarget` | 传入的 map |
| 提交 | `ExtensionSessionProcessorImpl.realCapture`（`0x0330`=`"captureBurst request to HAL"`） | 扩展会话下真正下发 | — |

### 2.1 三处最短片段

```java
// ProfessionalMode.needAddToTarget   (mRawValue = "jpg_max" / "hq_raw")
if (32 == surfaceKey.getFormat() && "surface_key_picture".equals(surfaceKey.getUsage())) {
    return 60 == iIntValue || 64 == iIntValue;      // iIntValue = APS KEY_PREVIEW_FEATURE_TYPE
}
if (37 == surfaceKey.getFormat() && "surface_key_picture".equals(surfaceKey.getUsage())) {
    return 60 != iIntValue && 94 != iIntValue && isFullSizeEnable(str) && (…pipeline 掩码…);
}
if (CameraSessionEntity.SurfaceUsage.CAPTURE_FULL_SIZE.equals(surfaceKey.getUsage())) { /* 仅 rear_sat + 60/94 */ }
if (CameraSessionEntity.SurfaceUsage.PICTURE_METADATA.equals(surfaceKey.getUsage())) { mbUseCaptureMeta = true; return true; }
```

```java
// Camera2Impl.takePicture
if (cameraRequestTag.mCaptureTargetSurfacesList == null) {   // ← 本机这次是 null
    getCaptureSurface(cameraRequestTag, cameraRequestTag.mAddTargetSurfaces, arraySet);
    arraySet.forEach(…);
}
```

```java
// BaseMode.addCaptureSurfaceList
if ("surface_key_picture".equals(surfaceKey.getUsage())) {
    while (i < cameraRequestTag.mRequestFormatList.length) {
        if (cameraRequestTag.mRequestFormatList[i] == surfaceKey.getFormat() || …hdrBrightenIndex == i)
            cameraRequestTag.mCaptureTargetSurfacesList[i].put(surfaceKey, null);
        i++;
    }
}
```

### 2.2 对照：三台机器"实际拍摄流在哪一段加"

| 场景 | 决定 key | 加进请求的条件 | 段 |
|---|---|---|---|
| lafa 普通 JPG | `surface_key_picture`（`capture`/`capture_yuv`，format 35） | 基类逻辑：APS `CAPTURE_FORMAT_LIST` 含 35，或列表空时 `35 == mRequestFormat` | **第一段**（同 preview 一起） |
| lafa 普通大师 RAW（已验收） | `mRawValue = raw` → 基类前先过 `format 32/35 ⇒ true` | 恒 true（无 featureType 门槛） | 第一段 |
| **lafa JPG MAX / RAW MAX** | `raw16_output` → `surface_key_picture`（format 32，8192×6144） | **`featureType == 60 \|\| 64`**；否则显式 false | 满足时第一段；不满足时**没有任何段**（不是"挪到后续段"） |
| 参考机（PMA110/X10Pro） | 同 jar 同一份代码（该 jar 版本随 ROM，本轮未取参考机 jar） | 同左 | 未知（缺参考机 APS 判定与 jar） |

**结论**：`capture_raw10_fullsize` 的声明**会影响**这张表，但它落在另一个 key（`CAPTURE_FULL_SIZE`）上，门槛是 `rear_sat + sensorMask>=3 + featureType 60/94 + pipeline 掩码`；它**不会**把 8192 的 `surface_key_picture` 带进第一段。把流名写进配置只证明"建过这个流"，不等于"这次请求会要它"。

---

## 3. CMB 日志去哪了

| 环节 | 事实 | 证据 |
|---|---|---|
| 打印入口 | `CamX::Log::LogSystem` → `__android_log_write(prio, "CamX", msg)` | `libcamxcommonutils.so` 0x28330（thunk→0x14c570），字符串 `CamX` 为该 tag |
| 第二条通道 | `CamX::OfflineLogger::AddLog` → 目录 `/data/vendor/camera/offlinelog` | 库里字符串 `/data/vendor/camera/offlinelog`；设备上该目录**不存在** |
| 门控 | `LogSystem` 开头：`g_logInfo` 未初始化时先从 `OfflineLogger::GetLogInfoMask()` 拷一份 `DebugLogInfo`（`SetLogInfoMask` 负责落入 impl），随后 `if (两个 enable 标志都是 0 且无 FILE* 句柄) return;` —— **未命中就直接返回，连 vsnprintf 都不做** | 反编译 0x14c570 开头 + 0x13a860 `SetLogInfoMask` |
| 级别/组 | `LogSystem(groupMask, level, fmt, fileName, …)`：level 1→prio 6、level 0xD/4→prio 4 等映射表 `DAT_00116f34`；groupMask 用 `Log::GroupToString` 展开 | 同上 |
| 本机实际状态 | 全部缓冲区 28,518 行中 **tag 为 `CamX` 的行 0 条**（严格匹配 `(^| )([VDIWEF])[ /]CamX *:`；注意泛匹配 `CamX` 会命中 8 条 debuggerd 栈里的 `CamX::HALDevice::ProcessCaptureRequest` 符号名，那不是日志）；`CMB` 泛匹配 0 条；`/data/vendor/camera/offlinelog` 不存在；无任何 `logInfoMask` 类属性 | 设备只读实测（11:37/11:41） |
| 崩溃时离线日志 | 只有 debuggerd 栈 13 行（`#00 raise+132` … `#12 ABBinder::onTransact`），无任何 CamX 行 | 11:13:06 的 `OfflineLog_CrashLog_…_Crash_Dump.log`（4,519 B） |
| 厂商开关 | `com.qti.sfw.settings.so` 里有 `logInfoMask / logWarningMask / logVerboseMask / logCoreCfgMask / assertMask`，由 `SFWInternalSettings::LoadOverrideProperties` / `InitializeDefaultDebugSettings` 装载；掩码经 `OsUtils::GetPropertyString`（Android 属性）读入 | 库字符串 + 反编译 |
| OPPO 自己的开关 | 属性 `persist.vendor.camera.oplus.enableLogging` **存在但为空**（未设）；`persist.vendor.camera.isNeedDebugParam`、`persist.vendor.camera.debugParam.apsAlgoFlag` 同样为空 | `getprop` 只读实测 |

**未知（不猜）**：`logInfoMask` 对应的属性/设置项**完整名字与默认值**本轮没有静态钉死——设置库通过通用属性读取（未留字面前缀字符串），`SFWInternalSettings::Initialize` 里也没找到可直接读的 key 字面量。要钉死它需要继续反编译 `SFWInternalSettings::Initialize`/`LoadOverrideSettings`（1,992 B）并跟踪 `DebugLogInfo` 字段，或直接读 `Settings.Global`/属性表。

---

## 4. 下一轮"只比一个变量"

**变量**：APS 判定里的 `KEY_PREVIEW_FEATURE_TYPE`（同一台机、同一 case，只换拍摄模式：普通 JPG / 普通大师 RAW / JPG MAX）。

| 观察值 | 结论 |
|---|---|
| MAX 下 featureType ∈ {60, 64} **且**第一段请求里出现 8192 目标 | 与本报告一致：8192 该进请求，崩溃发生在"带 8192 的请求"上 |
| MAX 下 featureType ∈ {60, 64} **但**第一段仍只有 preview+metadata | **推翻**本报告对 `needAddToTarget` 的读法（或 SurfacePool 里没有该 size），需回查 `buildTargetSurface` 的 sizeSet 与 `findWrapper` |
| MAX 下 featureType ∉ {60, 64}（如 56/94） | 与本报告一致：8192 本来不进第一段 ⇒ **这次崩溃与 8192 目标无关**，要把注意力放回"元数据池为什么给离线 SettingParameter client 发不出 holder"（第 143 轮 A/B/C） |
| 普通 JPG 下也拿不到 `surface_key_picture` | 说明共用逻辑有别的闸门，先查 `mRequestFormat` / `CAPTURE_FORMAT_LIST` |

**要判断 A/B/C（池满 / 分配失败 / 空 holder）**：当前没有任何可读通道 —— CMB 三行都在关闭的 CamX 日志里，离线日志只抄栈。必须先打开 CamX 日志（改属性或 settings，属变更，需 Zeku 同意），打开后按第 143 轮给的判定表读：
`[CMB_DEBUG] Allocate buffers for rClient …` 是否存在 → 有则 B（`ChiMetadata::Create` 返回 NULL，看 `[ERROR]Create failed`/`Invalid maxNumContexts`/`Initialize failed`），无则 A（列表满）；出现 `[ WARN] … Reuse buffer …` 而未崩说明中止开关才是直接死因。

---

## 5. 未知与边界

1. 参考机（PMA110/X10Pro）的 `com.oplus.camera.unit.sdk.jar` 与 APS 判定未取，故"参考机在哪一段加 8192"只能按同源代码推断，未证实。
2. `featureType` 的取值域（60/64/94/56…）语义未展开；只确认 60/64 是 `jpg_max`/`hq_raw` 下 RAW16 picture 的放行值。
3. `this+0x120`（第 143 轮"私有元数据槽数"）在本轮未与 jar 侧对照，仍属未知。
4. `logInfoMask` 的确切属性名/默认值未钉死（见 §3）。
5. 本轮未改任何设备状态；`/data/local/tmp/omnicam-maxscan` 为只读取证中转目录，收尾已删。

---

## 6. 复现命令（本轮实际使用）

```bash
# 1) 定位日志代码在哪个文件（只读，扫 272 个 apk/jar/dex）
adb shell "su -c 'sh -'" < artifacts/max-meta-live2/scan_device.sh
# 2) 拉 framework jar（su cp + chmod 644 + pull）
adb shell "su -c 'cp /product/framework/com.oplus.camera.unit.sdk.jar /data/local/tmp/omnicam-maxscan/ && chmod 644 /data/local/tmp/omnicam-maxscan/*.jar'"
adb pull /data/local/tmp/omnicam-maxscan/com.oplus.camera.unit.sdk.jar artifacts/max-meta-live2/jars/
# 3) 抽 dex → dexdump -d（找字面量所在类/方法）
# 4) 把 dex 包成最小 APK（AndroidManifest.xml 取自原厂 APK）→ REA inspect_android_package / inspect_android_method
```

产物：`artifacts/max-meta-live2/`（jars/、dex、`unit_sdk.dump.txt`、decomp/、libs/、crashlog/）。
