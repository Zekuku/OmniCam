# OmniCam 功能审查台账

基线为 2026-11-30 的 GT8 Pro 主线 `6e9673a`。清单按模块设置、系统注入入口、模块启动脚本和近期合入记录交叉建立。早期证据见 [第 1–18 批复盘](functional-audit-retrospective-20261128.md) 和 [交接记录](HANDOFF.md)。大师模式、POP 模式专项及已取消的 200MP 人脸门禁按约定排除。共用代码在影响普通拍摄、哈苏超清、XPAN、相册或模块本身时纳入。

「已审」表示已核对实际接入和失败路径。「复审」表示有旧批次证据，但近期改动或覆盖缺口待核对。「待审」表示还要沿当前接入追踪。实拍、听感等真机验收单独记录。台账随审查推进。

| 范围 | 实际入口与主要代码 | 当前覆盖和待办 |
|---|---|---|
| 普通照片滤镜、调色盘 | 拍摄设置的滤镜手势、调色盘开关；`LegacyFilterPanel`、`PaletteSdkPort`、`PaletteCaptureAlgo`、`PreviewLutModeRefresh`、`NeutralPhotoPreview`、`palette.sh` | 复审。旧第 4、21、22、27 批。第 203–204 轮新改取景颜色，待核对 0/0、切模式、关闭重开、预览与成片。 |
| 哈苏超清与焦段 | `HasselbladHighPixel`、`HighPixelEffects`、`PaletteCaptureMeta`、`ZoomFocal`、`hp.sh` | 复审。第 18、23 批已核对配置和回执。第 30 批审过 50MP 与 200MP 点档范围，修正 50MP 焦段开关误受满画幅控制。切镜头、取景、成片待真机。 |
| 实况取景与水印 | `LivePhotoEis`、`LivePhotoFov`、`LiveClipSize`、`HighPixelLiveSize` | 待审近期变更。209 轮普通照片单次冷启后 FOV 0.9995，第二次及播放复验待手机。第 32 批用原厂色度选项修复哈苏超清带水印关防抖崩溃，并保留原厂水印画布；1×／12MP 真机可播放、视野量测与用户确认通过。其余焦段、50MP 与水印样式待验。 |
| 实况色彩、转码与录像抓拍 | `LivePhotoColor`、`LiveVideoGamut`、`HighPixelLiveColor`、`LiveColorEncode`、`VideoLivePhoto` | 复审。第 9、10、17、25、26 批已覆盖路径、任务身份、原片保护、超时和旧设置。复核 50MP 两种色彩档新拍摄链、录像抓拍及异常后下一张。 |
| 普通视频和移轴 | `VideoFilterHighSpec`、`TiltShiftCapture`、`VideoWatermarkGuard` 的本机调用入口 | 复审。第 7 批核对滤镜规格和移轴请求去重。第 34 批确认 GT8 Pro 录像水印使用原厂压缩入口并补接缺图保护，电脑回归通过。HDR／规格切换、录像水印和移轴横竖屏待真机；大师视频专项排除。 |
| 自然化、25MP、柔光 | `NaturalMode`、`NaturalConfig`、`Unlock25mp`、`SoftLight`，以及当前设置入口 | 复审。第 1、11、28 批修复旧值和时序。第 33 批核对共用柔化文件并修复冷启旧值和失败重试，核对 25MP 与柔光的接入。仍待真机验证 HEIF／实况下的 25MP、柔光取景与成片、切镜头后的参数归属。 |
| 普通拍照焦距、21mm 和 GR | `Wide21*`、`wide21.sh`、`ZoomFocal`、`GrLmtRedirect`、`GrStylePanelGuard`、`gr_lmt.sh` | 复审。第 8、12 批及 21mm 专项已有旧证据；第 30 批核对并修复等效焦距连点计时，普通照片点档模拟通过。各模式切换与实际显示待真机。 |
| XPAN | `XpanPort`、`XpanLivePhoto`、`XpanViewfinderClean`、`XpanWatermarkIsolation`、`xpan.sh` | 复审。第 4、12–14、16 批已审旧入口、挂载和显影发布。第 30 批核对新增 6× 与开关隐藏，修正关闭时的原厂 2× 隐藏。显影与净化组合待核对。 |
| 快门声音、按模式记忆 | `ShutterSound`、`CameraSoundForced`、`ModeStateSplit` | 复审。第 2、15、19、28 批和用户的闪光灯冷启验收。核对近期默认值下关闭分支与系统侧入口。 |
| 相册、水印、EXIF | `AddressNavigation`、`BatchWatermark`、`WatermarkSeriesUnlock`、`ModelSpoof`、`JpegModelPatcher`、`HeicModelPatcher`、`WatermarkSettingSummary` | 复审。第 3、20、28 批已有批量和回退证据；剩余系列解锁、地址入口及特殊文件类型。 |
| 相册调色盘 | `GalleryColorPalette`、`GalleryPaletteScope`、`GalleryFilters`、`service.sh` | 复审。第 195 轮验收基础编辑，第 27 批修投放状态，第 31 批修编辑器往返、读取和加载失败回退。真机待查两个相册编辑器并行、冷启动及相片间往返。 |
| 通用注入和设置 | `ModuleEntry`、`Symbols`、`Settings`、`SettingsStore`、`ModuleSettings` 及设置 UI | 复审。第 5、24 批覆盖回执和先落盘再停相机；第 35 批核对通用布尔默认值，修复哈苏超清和 XPAN 应用期间切回页面后子项不同步。第 36 批修复回退后重试错认旧回执，电脑模拟通过。仍待核对隐藏或未接入项，实机复测设置页切换及模块返回结果。 |
| 模块、诊断、打包及回退 | `service.sh`、`post-fs-data.sh`、`status.sh`、`restore.sh`、`uninstall.sh`、`Diagnostics.kt`、`pack_module.py`、`phone.sh` | 复审。第 5、6、23、27 批有防回归证据；第 29 批修诊断命令等待。第 37 批修复模块首页和日志状态误报，第 38 批修复导出照片缓存残留及并发混用，电脑回归通过。仍待真机验证导出，并核对发布校验和回退流程。 |

装机记录已确认第 22–28 批的 `1c399f99…` APK 和 `6dafedd9…` ZIP 于 11-28 安装，后续有新版测试 APK。第 32 批装机验证了哈苏超清带水印实况。第 33 批 adb 检测到手机，装机记录为该轮测试 APK `21d08f26…`，第 33–34 批仅电脑回归和手机只读检查。
