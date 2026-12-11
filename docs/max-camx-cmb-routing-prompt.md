# 反编译补查：离线 CamX 有输出，但关键 CMB 日志没有落盘

目标机 realme GT8 Pro / RMX5200，原厂相机 7.006.120。只用已有库和真机证据做只读分析。手机现已恢复原 APK、原配置和空日志总闸。

## 已经实测

- 第 148 轮按照 [CamX 设置报告](max-camx-settings-report.md) 启用离线通道。新相机服务核对到配置 MD5 `55d731617ac8be9ad49bb220cf9bc2bf`，文件只有三个字节变动：`enableAsciiLogging=1`、INFO bit24 和 VERB bit24。DUMP bit24 原来已开。日志总闸生效，设备创建了离线文件目录。
- 12:43:01，JPG MAX 仍在 `libcamxmetadata.so+0x44a5c` 中止。主线程崩溃快照最后一条常规日志在 12:43:00.983525601，第一条崩溃头在 12:43:01.016528517，相隔约 33 ms。
- 崩溃快照 33 份文本合计有 210 条 `CamX: [ERROR][META…]`，无 `CamX: [ VERB][META…]`、`CamX: [ DUMP][META…]`，也没找到 `CMB_`、`Cannot get metadata`、`Dump ChiMetadatamanagerImpl`、`OfflineCamera_SettingParameter`。普通 Meta ERROR 能写入，尚无法由缺失判断 A/B/C。
- [关键日志](../artifacts/max-camx-offline/r148-camx-crash-excerpt.txt)。完整快照在此工作树 `artifacts/max-camx-offline/r148-camx-crash.tar.gz`，SHA-256 `3c186cc71cbf3f9f210ec7b6ef6fce08e3e7a780f4dc26db9766695669a0c8e5`。设备上的这批文件在留证后已清理。

## 范围

1. 已核对的 `libcamxmetadata.so`（Build ID `1e19df39652c4bc1d36bf4963fe4a0dc`）。从 `GetFreeHolder`、`MetaClient::AllocateBuffers`、`DumpMetaClientInfo` 的实际调用点出发，逐条确认 CMB 日志是否还有调用方自己的门控、是否调用不同 logger，及传入的级别和组掩码。特别解释为什么在已经看到同组 ERROR 的情况下仍可能完全没有 CMB ERROR。
2. 已取的 `libcamxsettingsmanager.so`、`com.qti.settings.sm8850.so`、`libcamxcommonutils.so`。追 Meta bit24 的 VERB/DUMP 从配置解析、启动和会话重读到 g_logInfo 的最终写入。核对离线 logger 崩溃快照的保留窗口、暂存与落盘顺序，解释日志最后约 33 ms 的缺口是否足以丢掉这些行。区分日志被门控与生成后未落盘。
3. 若静态或快照足以选出 A/B/C，只给证据及不确定项。否则给最小的只读观测位置或已确认的厂商日志配置。目标是一次试拍能辨别失败分支。保留相机服务的正常失败处理。

## 交回

一份 Markdown 报告，先说明 CMB 日志缺失能证明什么，再给每个必要调用的模块名、Build ID 或 SHA-256、相对地址、分支和最短证据。若仍无定论，列出一个最小观测方案和对应判据。
