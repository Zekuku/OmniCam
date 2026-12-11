# 反编译补查：JPG MAX 已建流，第一次拍摄请求没有选中它

目标机 realme GT8 Pro / RMX5200 / lafa，原厂相机 7.006.120。用 REA 做只读分析，交回报告与证据。参考 [第一份报告](max-meta-failure-report.md) 和 [第 144 轮日志摘录](../artifacts/max-meta-live/r144-jpg-max-logcat-excerpt.txt)。无需改包、改配置、上机再拍或修改相机库。

## 新证据

- 11:13:00，选择 `jpg_max` 后 App 仍在 `rear_sat` 会话，选中 `professional_hqraw_case`。它给 `rear_main`（物理 ID 2）建了 8192×6144、格式 32 的 `surface_key_picture` 对应流。
- 11:13:05，第一次拍摄请求在 `getCaptureSurface` 里只加了 1920×1440 的 `surface_key_preview` 和 `surface_key_picture_metadata`，随后 `captureBurst`。该段日志里没有 8192×6144 的拍摄目标。仍需确定这是不是正常的分段拍摄流程。
- 11:13:06，服务在 `libcamxmetadata.so+0x44a5c` 同点中止。从打开相机前就连续抓了 `logcat -b all`，日志里没有报告列出的 CMB 分支信息。设备的 `OfflineLog_CrashLog…` 同样只留崩溃栈。池满、追加失败和追加后拿到空值仍未区分。

## 查这两件事

1. **先查拍摄请求何时把高分辨率流加进去。** 输入为主仓库 `artifacts/OplusCamera_7.006.120.apk`，以及有原生 JPG MAX 的 PMA110 或 PMX110 原厂相机 APK（有匹配文件才比较）。从日志字面量 `getCaptureSurface, add surface wrapper`、`takePicture, captureBurst request to HAL` 找实际类和方法，追 `surface_key_picture` 和 `surface_key_picture_metadata` 的选择条件。普通 JPG、JPG MAX 和参考机分别在哪一段加入实际拍摄流？哪些条件把 8192×6144 排除出第一段，或者让它由后续段、HAL 内部流负责？核对 `capture_raw10_fullsize` 的声明是否会影响这个选择，并指出控制字段的赋值来源。配置里出现流名只证明它被声明过。
2. **确认关键元数据日志原本去哪。** 输入为 [第一份报告](max-meta-failure-report.md) 中同 Build ID 的 `libcamxmetadata.so`、`com.qti.chi.offline.so`，只在确认日志调用归属需要时查看它们实际调用的日志库。追 `Allocate buffers for rClient`、`Cannot get metadata` 和 `Dump ChiMetadatamanagerImpl` 的日志调用，确认输出目的地、级别/组、是否受配置或编译开关控制，以及是否存在已经可读的日志文件。若有厂商原生诊断开关，给出其真实读入位置和默认值供评估。若无可读输出，给出能区分报告 A/B/C 的最少观测字段与判定条件。

## 交付

- Markdown 报告。用一句话说明第一段是否理应带 8192 流，再用一句话说明 CMB 日志的实际去向。无法从文件确认的部分列为未知。
- 表格列出 APK/库版本或 Build ID、DEX/模块相对地址、方法、分支条件和参数来源。附最短反编译片段。给出接下来只比较一个变量时，看到什么能证实或推翻当前判断。
