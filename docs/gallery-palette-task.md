# 任务书：相册调色盘（色彩风格 / 重编辑）移植到 lafa

2026-11-28 · 基线 HEAD `492e565` · 状态：**已验收并固化（第 195 轮）**——结果与坑见 `docs/HANDOFF.md` 第 195 轮；固化见同轮补记。

## 0. 一句话

把 Muse 的「相册调色盘」——相册编辑 → 色彩风格页（风格列表、调色盘面板、按照片 `filter.info` 还原相机滤镜+调色盘）——搬到 realme GT8 Pro（lafa）。**移植代码已经在仓库里且与 Muse 逐字相同**，缺的是接线、X10 SDK jar 投放和验证。

## 1. 目标效果（Zeku 口径）

相册里打开一张相机照片 → 编辑 → 色彩风格：能看到调色盘面板并能调色；照片里记录过的滤镜/调色盘能按 `filter.info` 还原。
不涉及相机取景里的调色盘（那个已验收，见 HANDOFF 第 177–192 轮）。

## 2. 本轮核实的事实

- 代码在位且与 Muse 一致（`diff` 为空）：
  - `lafa-port/app/src/main/java/local/jiege/hook/palette/GalleryColorPalette.java`（开关 + jar 加载器 + P010 路径）
  - `.../palette/GalleryPaletteScope.java`（按照片 `filter.info` 决定 palette / filter 模式）
  - `.../palette/GalleryFilters.java`（把模块滤镜追加进相册风格列表）
  - 对照：`OmniCam-Muse/app/src/main/java/local/jiege/hook/palette/` 同名三文件
- **未接线**：`ModuleEntry` 的 GALLERY 分支在 lafa 上提前 `return`（只装 WatermarkSeriesUnlock + BatchWatermark），`GalleryColorPalette.installGallery` 只在非 lafa 分支调用。
- **未投放 jar**：`module/lafa_look/payload/` 下没有 `ipu/`；`module/lafa_look/service.sh` **没有任何相册段**（没有 jiege_ipu、没有 chown/chcon）。设备上 `/data/user/0/com.coloros.gallery3d/files/jiege_ipu/` 不存在。
- 相册：`com.coloros.gallery3d` 17.10.7（versionCode 170100070，targetSdk 36）——与 Muse 文档记录的 17.10.7 同版本。
- 系统 jar：`/product/framework/com.oplus.camera.unit.sdk.jar`（5.32 MB）在；JNI 库 `libCombineLutJni.so`、`libPalette-Jni.so`、`libCombineLut.so` 在 `/product/lib64`。
- X10 jar（含 `PaletteProcessUnitSDK`、`CombineLutProcessUnitSDK`、`PaletteColorTable`）：`OmniCam-Muse/module/payload/ipu/com.oplus.camera.unit.sdk.jar`，5.2 MB，sha256 `86400b09f0a0e9ee7d00a6e2e6e2efcca3146fb2f6e4d7aef75eaea0a59fc69a`。
- 门禁：`feature_is_support_color_palette` 要求 `ro.product.first_api_level >= 37`，本机 36；其余条件（相机 `com.oplus.feature.color.palette.support`、IPU 调色盘）palette 链已满足。
- 相机调色盘链现在是**开且已成功**：`config/palette_applied` = `on 1795839659`，6 条 lafa_palette 挂载，相机 `files/jiege/palette_capture_on` 在；`/odm/etc/camera/basictone` 已合并 X10 的 `palette/{SDR,HDR}/SC16Lut*` 与 `setting/SimTool_Palette_*`；`/odm/lib64` 已挂 X10 的 `libBasicTonePhoto.so`（shim）与 `libAlgoInterface.so`。
- 相册符号表：`assets/symbols.json` gallery 段 33 个 key，含 `ColorPaletteMode`、`ColorPaletteMode.lazy`、`Config.getBoolean`（当前日志 31 resolved / 0 missing）。

## 3. Muse 原实现（四条链路，照搬别自创）

1. **开关**：hook `Config.getBoolean(String, boolean, boolean)`，把 `feature_is_support_color_palette` 答真。
2. **SDK jar**：把 X10 的 `com.oplus.camera.unit.sdk.jar` 放到相册私有目录 `files/jiege_ipu/`（root:root 0444、SELinux 类别取目录的），再替换相册 ClassLoader 的 `sharedLibraryLoaders` 里那个 SDK jar 加载器——用 `ClassLoaderFactory.createClassLoader` 建**共享命名空间**加载器（库路径 `/product/lib64:/system/lib64`），两机 JNI 库相同。
3. **出图路径（P010）**：相册给 SDK 的是 GL 纹理；X10 SDK 的「纹理直送 APS」分支本机没有。hook `PaletteProcessUnitSDK.isTextureRequest` 返回 false，并 `processImage` 前把当前线程的 EGL context 塞给 SDK（`setShareGlContext`），SDK 走 GL 流水线：GPU 转 P010 → `ipuColorPaletteProcess` → `libBasicTonePhoto.so`（palette.sh 挂的 X10 shim，相册传 CamMode 6）→ X10 后端。色表来自 `/odm/etc/camera/basictone/palette`。
4. **哪些照片进 palette 模式**：`GalleryPaletteScope` 把 `ColorPaletteMode.lazy` 包一层，编辑前读照片扩展数据 `filter.info`：version(float@0) ≥ 5 且 `isPalette`(@140)/`paletteAlgoUsed`(@144) = 1，或照片没有 `filter.info` → palette 模式；否则走原厂 filter 编辑（palette 模式会在滤镜前多套一层 BasicTone，而本机相机 v4 照片的 `src.image` 已经在 BasicTone 之后，套两层颜色会偏）。
5. 附带：`GalleryFilters` 在 SDK 的 `FilterGroupManager.init` 之后，把模块滤镜追加进普通组/大师组（依赖 `/odm/etc/camera/meishe_lut`、`filters_lut` 里有对应 LUT）。

## 4. 第一件事：只读探测（先量，再动手）

装一个「只接线 + 打日志」的包（行为不改），确认下面 5 条，**再决定路线**：

1. `sharedLibraryLoaders` 字段能不能拿到；`ClassLoaderFactory.createClassLoader` 的 7 参签名在 Android 16 上是否可用（失败会打 `camera unit SDK loader replacement failed`）。
2. jar 能被相册读到、能加载 `PaletteProcessUnitSDK`（日志 `gallery palette editor enabled`）。
3. `feature_is_support_color_palette` 是否被答真（若单 hook 无效，改用「hook 配置类全部静态 boolean + String 参数方法」的写法，参考 `WatermarkSeriesUnlock.hookSeriesGates`）。
4. 编辑一张**普通滤镜照片**，日志 `editing <uri>: filter mode`（预期）。
5. 拍一张「调色盘开」的照片，把它的 `filter.info` version/isPalette 读出来（探针打印，别猜）：
   - 若是 v4/无标记 → 相册只会走原厂滤镜编辑，**没有调色盘面板**。这时停下来向 Zeku 报事实、给选项：
     A. 只为「新标记照片」开放调色盘（需要相机侧写 `filter.info` v5 标记 + `src.image` 存 BasicTone 之前，工作量大、动相机链）；
     B. 强制所有照片 palette 模式（风险：二次基础影调，颜色偏；先在一张照片上 A/B）；
     C. 先只交付「风格列表 + 模块滤镜」（`GalleryFilters`），调色盘面板等标记方案定了再做。

## 5. 实施步骤（每步可回滚）

**Step 1 资源**
- 把 X10 jar 放进 `module/lafa_look/payload/ipu/com.oplus.camera.unit.sdk.jar`（sha256 见上）。
- 5.2 MB 不入 git：仿照 `payload/palette` 的做法加进 `.gitignore`，并在 `tools/pack_module.py` 里加「缺失时从 `OmniCam-Muse/module/payload/ipu/` 复制」的兜底（参考它已经在做的 `payload/master_color`）。
- 打包后确认 zip 里含 `payload/ipu/com.oplus.camera.unit.sdk.jar`（`unzip -l`）。

**Step 2 service.sh 投放（照抄 Muse `module/service.sh` 199–211 行）**
- `GALLERY=/data/user/0/com.coloros.gallery3d`；`GALLERY_UID=$(stat -c %u "$GALLERY")`（设备上是 u0_a175）。
- `mkdir -p "$GALLERY/files/jiege_ipu"`；`cmp -s || cp -f`；`chown $GALLERY_UID`；`chmod 0711` 目录、`chmod 0444` jar、`chown 0:0`；`restorecon` 目录；`chcon "$(ls -dZ "$IPU_OUT" | awk '{print $1}')" <jar>`（root 文件 restorecon 拿不到 MLS 类别）。
- 就绪标记写 `$GALLERY/files/jiege_ipu/ready`（hook 侧以「jar 可读 + ready 在」为开关，jar 不可读时开关不打开——Muse 同款语义）。
- 时机：相册数据目录存在的 boot 后阶段（lafa service.sh 里 palette/watermark 段之后新增一段，别破坏现有 palette 段）。

**Step 3 ModuleEntry 接线**
- lafa GALLERY 分支、`WatermarkSeriesUnlock` 之前：`GalleryColorPalette.installGallery(classLoader)`。
- 加 A/B 开关：`<gallery data>/files/jiege/no_gallery_palette` 存在时跳过（相机进程读不到 `/data/adb`，别用 `skip()` 的相机路径）。
- 安装顺序：`Symbols.install("gallery", ...)` 已在前面；`GalleryColorPalette` 自己会装 `GalleryFilters`。

**Step 4 验证 + 收口**
- 相册 force-stop 重开 → 日志检查 `GalleryColorPalette` 四行 + `GalleryPaletteScope: installed`。
- 编辑照片：色彩风格页是否出现调色盘；调值预览是否变；保存后再进是否保留。
- A/B：写 `no_gallery_palette` 重开相册，确认回到原厂（可回滚）。
- 截图存 `artifacts/gallery-palette/round-<n>/`；HANDOFF 记轮次。

## 6. 风险与回滚

- 相册编辑器崩溃/黑图/颜色错：删 `files/jiege_ipu`（或 `ready`）+ force-stop 相册，即回原厂；jar 是只读投放，不动系统分区。
- 相册调色盘渲染依赖相机 palette 链（basictone 表 + `/odm/lib64` 的 X10 shim）。palette 关闭/未成功时**不要**打开相册调色盘，否则必失败；hook 侧按 `ready` 标记 + （可选）palette 状态决定是否安装。
- 不动相机侧 palette 代码：第 189–192 轮另一窗口在改预览 LUT，别掺。
- 不动 §9 清单、不在相机里自建 UI。

## 7. 验收（Zeku 可验证）

1. 相册打开照片 → 编辑 → 色彩风格：看到调色盘面板 / 模块滤镜，拖一下画面立刻变，保存后再进值还在。
2. 日志：`GalleryColorPalette: gallery palette editor enabled`、`GalleryPaletteScope: installed`；编辑时 `editing <uri>: palette mode` 或 `filter mode` 与照片实际一致。
3. 关闭 marker 后行为与现在一致（可回滚）。

## 8. 环境状态（2026-11-28 14:25）

- HEAD `492e565`（另一窗口在做相机 palette 预览 LUT，第 189–192 轮）；工作区有他人未提交改动（`ModuleEntry.java`、`PalettePreviewTables.java`、`docs/agent-playbook.md` 等）——**只 add 自己的文件**。
- 手机上装的是 14:18:16 的 `app-debug.apk`（sha256 `4c67112c…`，38.8 MB，「预览独立表验证：LMTPhotoLut 恒等」）。
- 相机前台租约被 `#72000123` 持有（预览验证中），做本任务前先 `tools/phone.sh status`。
- 调色盘链：`palette_applied` = `on 1795839659`；`palette_capture_on` 在；6 条 lafa_palette 挂载。
- 相册 17.10.7；设备无 `files/jiege_ipu`。

## 9. 纪律

- 先读 `AGENTS.md`（结论先行、先对齐再动手、一次一个变量），动相册/相机前 `tools/phone.sh acquire`。
- 独立工作树 `tools/wt.sh add gpal`（同一包名手机只能跑一个 APK；装包前确认没别的窗口在验）。
- 先做第 4 节的只读探测并**向 Zeku 复述理解**（尤其「调色盘面板对哪些照片开放」），他点头再写实现。
- 收工：HANDOFF 追加轮次（时间/现象/根因/改法/验证/设备状态）、清调试注入、还租约、`tools/cleanup.py`。

## 10. 参考

- `OmniCam-Muse/docs/MODULE.md`「相册调色盘」（第 5–13 行）
- `OmniCam-Muse/module/service.sh` 199–211（jar 投放）、`module/lafa_look/service.sh`（现有段落，找插入点）
- `docs/lafa-features.md` 第 53 行（相册调色盘状态 🧱）
- `lafa-port/.../hook/palette/` 三个文件；`ModuleEntry.java` GALLERY 分支
- `tools/pack_module.py`（payload 打包）、`module/lafa_look/bin/palette.sh`（相机调色盘链，理解依赖）
