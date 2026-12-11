# 反编译补查：CamX 元数据日志的原厂开关

目标机 realme GT8 Pro / RMX5200 / lafa，相机 7.006.120。只读分析已有文件，交付报告。手机保持现状。

## 要解决的问题

第 144 轮从打开相机前持续抓 `logcat -b all`，抓到 JPG MAX 崩溃，但没有 CMB 分支日志。第 145 轮已确认 `CamX::Log::LogSystem` 受内部日志开关控制，且完整设置名未确定。下一次试拍前，需要知道 lafa 这套库实际接受的开关，能否用它输出区分池满、追加失败、追加后 holder 为空的日志。已有 [首次报告](max-meta-failure-report.md) 与 [第 145 轮报告](max-meta-followup-report.md)。

## 输入与查法

1. 已取的 `/vendor/lib64/com.qti.sfw.settings.so`（SHA-256 `cb07be19de3b97b7dc0eda9544400072298e13560e7eaf0ddaea8a047ca83d10`）。沿 `SFWInternalSettings::Initialize`、`LoadOverrideSettings`、`LoadOverrideProperties`、`InitializeDefaultDebugSettings` 找完整键名及读取顺序。确认是 Android 属性、配置文件或其他来源，核对前缀怎样拼接、文件路径、十进制/十六进制格式、默认值，以及何时重新读取。
2. 已取的 `/vendor/lib64/libcamxcommonutils.so`（SHA-256 `da3d4cd54b677b3d8fd58a71d8dd5630e3b1ea95d2d3754df03aa6e92d3b2301`）。从 `LogSystem` 和 `OfflineLogger::SetLogInfoMask` 追 `DebugLogInfo` 两个输出开关的赋值来源。若设置库只读取掩码，定位实际把开关传进来的调用方。用对应 lafa `libcamxmetadata.so` 核对这些 CMB 日志的 group、level，以及它们是否仍能通过该开关输出。
3. 作为同一次试拍的辅助证据，请引用已取的 `/product/framework/com.oplus.camera.unit.sdk.jar`（SHA-256 `3873cc99d2bd8af0f14d8e1c4d5c5fcd750686ae39ef6df99e391baf2041933f`）。给出 `ProfessionalMode.needAddToTarget` 完整类名与 DEX 方法签名、`KEY_PREVIEW_FEATURE_TYPE` 的声明类和读值方法。确认能否在建拍摄目标时记录 APS 原值、预览判定为空的情况与 `mRawValue`。注意第 144 轮的 `sendOplusExtCamCmd featuretype 3` 尚未证明与该字段同源。

## 交付

- 一张设置表，列出文件或属性全名、默认值、读取位置、最小日志组/级别、读入时机及恢复原值的办法。指出是否需要重启相机服务，说明结论的文件、Build ID 或 SHA-256、函数及模块相对地址。不能确认的键名或权限明确标为未知。
- 一张 CMB 证据表，列出每种失败所需的明确日志组合。日志缺失时，写清必须先验证哪些同组日志能正常输出，才能据此排除分支。
- 一段可用于复核 APS 原值的观测说明，明确区分真实 APS 值与空结果回退值。此次只给出观测位置和字段。
