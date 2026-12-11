# lafa 功能机制表（AGENTS.md / HANDOFF.md 的配套）

目标机 realme GT8 Pro（RMX5200 / RE6030L1）：相机 **7.006.120**、相册 **17.10.7**；参考 Muse（PMA110，相机 7.006.119）。
机制核对：2026-12-03。

**"做没做成、验没验收"只看 [`HANDOFF.md`](HANDOFF.md) §0**——本表只回答"这块在 lafa 落在哪个类、还缺什么"，不再存第二份状态。

## 0. 怎么读

| 列 | 含义 |
|---|---|
| 落点 | 提供该能力的类（`lafa-port/app/src/main/java/local/jiege/hook/` 下）或开关；**未实现** = 没有对应代码 |
| 缺口 | 已知没做到的部分；"已实现、未实测"写在缺口里，属于待办不属于结论 |

**模式表**：本机 `mode_data.db` 由原厂 + 模块补丁重组，现在有 `highPixel / tiltShift / gr / professional / xpan / retro_camera(POP)` 等；**大师没有独立模式行**——大师 = `professional`（mode id 4）换一块牌子（vendor tag `com.oplus.feature.master.mode.version`）。街头 / 微距 本机没有。具体项数以真机为准（第 287 轮拉过 `mode_data.db`）。

**已作废的口径不在这里抄第二份**，全部在 HANDOFF §0「⚠️ 已作废结论」；只有两条与功能表强相关，见 §5。

## 1. 相机

| 功能 | Muse 实现 | lafa 落点 | 缺口 / 证据 |
|---|---|---|---|
| 色彩引擎（LMT look） | `MasterColor` + payload LMT | `mastercolor/MasterColor` + 模块 `module/lafa_look`（32 挂载点 / 守护 / 请求） | — |
| 相机内滤镜条（上滑/长按/点按） | `LegacyFilterPanel` | `filterpanel/LegacyFilterPanel` | — |
| look 做成真滤镜（卡片+预览+成片） | （lafa 新增） | `filters/*`（FilterCatalog / FilterEntry / FilterGroupInjector）+ `tools/mslut.py` | 8 个 look 在条尾，`filter_type=lafa_*.bin` 进流水线 |
| 水印机型伪装 | `ModelSpoof` | `watermark/ModelSpoof` + `JpegModelPatcher` / `HeicModelPatcher` | 19 字长预设靠扩 APP1 / Exif item 保缩略图（第 104/107 轮） |
| 快门声（静音/振动下也响） | `ShutterSound` | `shutter/ShutterSound` | 原厂快门音是 1 ms 静音占位。补播等待音效加载，响铃走系统音轨，静音/震动走闹钟音轨（第 102、309 轮） |
| 快启键指定模式 | `KeyLaunchMode` | **未实现** | 没有对应类 |
| 闪光灯/实况按模式分离 | `ModeStateSplit` | `modestate/ModeStateSplit`、`modestate/LiveMode` | 冷启动原厂 `jd.d.H` 仍会重置闪光灯，已加 15 s 守卫（`Flash.resetDefaults`） |
| 自然化（关 AI 细节 / LCE / 柔化） | `NaturalMode` | `natural/NaturalMode` + `natural/NaturalConfig` | 关 AI 细节可用（`configEnhanceNetParamsEnable=0`，**别清零 BlendWeight**，lafa 里那是原图占比）；LCE / 柔化无挂点（json 无 `lceStrength`/`usmStrength`、HDRTransform 无 eps 站点），设置页已隐藏 |
| 25MP | `Unlock25mp` | `common/HighResolution`（门控）+ `unlock25mp/Unlock25mp`、`unlock25mp/Tele25Mp`、`main25/Main25Mp` | 真 25MP = fType 60 采集 + 覆写 `Util.getHighPixelPictureSize`(11776×8832) + `mbOutputSizeDownScaleEnable` 让 SDK 固定的 ÷2 落 4416×5888。已覆盖 1× / 0.9× / 2.7× / 3×；2× / 6× / 0.6× 未覆盖。必须相机开「超清优先」，模块开关只做门控；0.9× 另需解开 eq1112/eq11113 场景检测。判读等 10–15 s、认 `hdrStat 2` + 短链（第 214/215/259/260/264/270/274 轮） |
| 哈苏超清 200MP 门禁 | `HighPixel200mFace` | **已整条删除**（第 185 轮） | 本机门写的是 `aec_face_num <= 0`，有脸也出 200M；Muse 的门是 `isBigFaceScene == true`，方向相反，移植无意义（`face200m.cpp`、`patch_200m_face.py` 一并删除） |
| 哈苏超清：滤镜 / 调色盘 / 柔光入口 | `HighPixelEffects` | `highpixel/HighPixelEffects` + `palette/PaletteCaptureMeta`（真入口 `ApsProcessor.startCapture → createMetaItemInfo`）+ `softlight/SoftLight` | 三项都通（第 183/184/187 轮）；50MP 轮盘 2× 裁切在 `wide/Wide21Stop` |
| 哈苏超清「强制真 50MP」 | — | native 放开 HQRAW 节点 `currentdrcGain`/`fwkLuxIdx`/`fwkDrcIso` | 判据 fType 60 / bkMode 35 / 链里无 45；1× 0.9× 2.7× 3× 已验真，2× 6× 0.6× 仍分箱放大（第 217–224、275 轮） |
| 移轴（成片 + 预览） | `TiltShiftCapture` | `tilt/TiltShiftCapture` | 成片按屏幕旋转把 `mTiltShiftRotateAngle` 减 90；横屏预览给副本 `e - π/2` |
| 4K/60 视频滤镜 | `VideoFilterHighSpec` | `video/VideoFilterHighSpec` | 要开设置「拍摄 → 视频 → 4K/60 滤镜」 |
| 无缝 UI 防崩 | `SeamlessBlurGuard` | `seamless/SeamlessBlurGuard` | 只在裁剪失败时兜底；lafa 是否走该路径未确认 |
| X10 滤镜（清透/琥珀） | `X10FilterPort` | `x10/X10FilterPort` + `tools/mslut.py convert` | 条尾 `lafa_x10_*`；调色盘部分见下行 |
| 调色盘（真正的调色盘算法） | 配置 + palette LUT | `palette/*`（PaletteCaptureAlgo / PaletteCaptureMeta / PalettePreviewGate / PaletteSdkPort / CombineLutProbe） | 开关写 `config/palette_on`；成片也套（第 177–180）；**0/0 会带一层基础影调（饱和 +15%）未修**（第 189 轮）；关开关要重启相机才彻底回原厂（第 212 轮懒卸载） |
| 柔光（HDF/黑柔/白柔） | `SoftLight` | `softlight/SoftLight` | lafa 柔光是滤镜类型 `portrait.softlight.roumei/menglong/menghuan`；预览 `MsRenderHDRTexture`、成片 `MsRenderHDRHostBuffer`（host P010）换物理散射；「关闭对比度增强」无对应符号已隐藏 |
| 大师（色彩 / 滤镜页 / 预设 / LUT 槽 / ProXDR） | `Master*` | `mastermode/*`（MasterModeUnlock 身份 tag、MasterFilterStrip、MasterCapMode*）+ `masterfilter/*` + `masterlut/*` + `mastereffect/*` | 大师 = professional 换牌子；三档满幅 16/21/65mm、片门全开隐藏 HDR/LOG 已验收；**大师 RAW 走不完 HAL 节点图**（9 条流被框架拒收、节点队列溢出），RAW EXIF 仍写 24/72 |
| XPAN | `Xpan*` | `xpan/*`（XpanPort / XpanAssets / XpanLivePhoto / XpanDevelopingVideo / XpanHdrGate / XpanViewfinderClean）+ `tools/xpan_mount.sh` | 配置四层 + 原厂相框 1:1；全焦段 0.6/0.9/2/2.7/6，2×/6× 由「焦段拓展」控制（第 206 轮起默认关）；预览暖表已纳入统一替换（第 272 轮） |
| XPAN 真 50MP 放宽（四阈值） | — | `xpan_limits.h` + `XpanPort` marker `xpan_limits` + 设置页四滑块 | `xpan_limits_relax` 默认关、也是真 50MP 的唯一开关（旧「真 50MP 采集（实验）」第 37 轮删除）；开时 XPAN 分支与 plan[6] 改按用户值（ISO/亮度/夜景/反差）比较，非 XPAN 仍走原厂 limiter；默认值 = 原厂门槛；重开相机生效（第 36–37 轮） |
| POP（retro camera） | `Pop*` | `pop/*` + `natural/PopGlow*`、`natural/PopLutUnify` + 模块 payload | 三件套：`camera_unit_config` 的 `retro_camera_mode` + 特性 protobuf 的 Feature 记录 + `basictone/setting_Retro`；POP 高像素 4416×5888（有人脸也行，第 73 轮）；遗留专属色调滑杆本机无 UI 入口 |
| 街头 / 微距 | — | **不可行** | 模式不存在（滤镜组 `sStreetFilterGroup` / `sMacroFilterGroup` 还在，但模式被配置裁掉） |

## 2. 相册 / 系统

| 功能 | Muse 实现 | lafa 落点 | 缺口 / 证据 |
|---|---|---|---|
| 地址跳转 | `AddressNavigation` | `gallery/AddressNavigation` | 已实现、未实测 |
| 水印系列解锁 | `WatermarkSeriesUnlock` | `gallery/WatermarkSeriesUnlock` | 已实现、未实测 |
| 批量水印 | `BatchWatermark` | `gallery/BatchWatermark` | 已实现（相册 + system_server）、未实测 |
| 相册调色盘（色彩风格 / 重编辑） | `GalleryColorPalette` + `GalleryFilters` | `palette/GalleryColorPalette`、`palette/GalleryFilters`、`palette/GallerySdkPort` | X10 SDK jar 投放 `files/jiege_ipu`（palette on 才投）；A/B 写 `files/jiege/no_gallery_palette`；v4 滤镜照片仍走原厂「滤镜」 |
| GR 相册水印 | `GrGalleryWatermark` | `gr/GrGalleryWatermark`、`gr/GrCameraWatermark` | lafa 原生有 GR，相册端支持范围待核 |
| 视频水印守卫 / XPAN 水印隔离 | `VideoWatermarkGuard` / `XpanWatermarkIsolation` | `watermark/VideoWatermarkGuard`、`watermark/XpanWatermarkIsolation` | XPAN 隔离默认关（相机全 App 共用一条水印槽位，靠进出模式换碟）；要手动开 |

## 3. 模块与工具链

| 项 | 落点 / 状态 |
|---|---|
| KSU 模块 `lafa_look`（LMT 挂载 + 守护 + 请求） | `module/lafa_look/`，产物 `lafa_look.zip` |
| 滤镜 LUT 目录合并 | `module/lafa_look/bin/mslut.sh` |
| 符号指纹 | 相机 312（ok 297 / multi 15）、相册 31，miss 0（真机复验见 HANDOFF §8.1） |
| 相机内入口图标 | `entry/InCameraEntry`——lafa 分支不装，相机回原厂形态 |
| 设置 / 诊断页 | `lafa-port/app/src/main/kotlin/local/jiege/ui/` |
| `tools/` | lmt32 / mslut / spec_lafa / replay_lafa / verify_symbols / verify_looks / lookmgr |

## 4. 还没做的方向

- **快启键指定模式**：未实现。
- **自然化 LCE / 柔化**：lafa 无挂点，要 native 重做。
- **25MP 的 2× / 6× / 0.6×**：未覆盖；1× 已是真读出，不再追"全焦段"（第 215 轮已证无 ~26MP 读出面）。
- **调色盘 0/0 基础影调**：开着 palette 时 0/0 也带一层更暗更艳，第 189 轮定位到取景查表阶段，修法待定。
- **大师 RAW / RAW MAX / JPG MAX**：HAL 节点图走不完，唯一成功先例是"RAW 这一拍走 professional 拍摄模式"（红线，待 Zeku 定）；全史见 [`master-format-full-history.md`](master-format-full-history.md)。
- **6× 真 200MP**：Zeku 2026-12-01 叫停；现状口径 = APS 分箱 + 放大的 50MP（fType 63、6144×8192）。
- **街头 / 微距**：模式不存在，不可行。

## 5. 两条与本表强相关的作废口径

- **200MP 人脸门**：本机 `aec_face_num<=0`、Muse 是 `isBigFaceScene==true`，方向相反；开关与 hook 已删，别再搬。
- **25MP「原厂能力、不需要解锁」**：第 214/260 轮推翻——真 25MP 需要多道干预（见 §1 的 25MP 行）；"尺寸 = 真读出"也不再是判据，要认 fType 与算法链。
