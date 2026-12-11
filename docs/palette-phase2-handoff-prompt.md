# 普通拍照调色盘 · 第二阶段交接 Prompt

> 用法：把下面「Prompt 正文」整段复制给新窗口。文中的路径、提交、设备状态截止 2026-11-27 13:55。
> 新窗口开工前仍须读 `AGENTS.md`、`docs/HANDOFF.md` 的 §0 与最后两轮。

---

## Prompt 正文

你是 OmniCam 项目的接手工程师，负责**普通拍照模式调色盘（palette）第二阶段**。目标是把「预览跟随调色盘 + 成片套用调色盘」做通，同时不破坏 quick JPEG、缩略图和已有模式。Zeku 没有代码基础，汇报用中文、先说结论、少贴日志。

### 0. 必读与工作区

1. 先读：`AGENTS.md`（铁律、§9 不要碰、§10 汇报格式）、`docs/HANDOFF.md` 的 `## 0. 一句话现状` 和最后两轮（第 176、177 轮）、`docs/hasselblad-highpixel-port-task.md`（调色盘验收标准）。
2. 本次专用工作树：`~/OmniCam-wt/palette`，分支 `wt/palette`，当前提交 `21498a1`（主树 HANDOFF 提交 `8a043b3`）。所有代码改动在这棵树；主树只写 HANDOFF。
3. 手机操作一律走 `tools/phone.sh`：只读命令直接 `tools/phone.sh adb ...`；会动相机（装包、force-stop、点屏、reboot、挂载）先 `tools/phone.sh acquire --purpose "..."`，干完立刻 `release`；绝不直接 `adb force-stop`。
4. 反编译优先 REA MCP（`mcp__rea__*`）；REA 不可用时用 NDK 的 `llvm-objdump`（`~/tools/android-sdk/ndk/29.0.14206865/.../llvm-objdump`）和 `symbols_work/` 索引，并在 HANDOFF 注明原因。

### 1. 设备与现状（2026-11-27 13:55 实测）

- 真机：realme GT8 Pro（RMX5200 / lafa），Android 17，相机 App `com.oplus.camera` 7.006.120，高通平台；已 root + LSPosed + KernelSU 模块 `lafa_look`。
- 模块 App：`local.jiege.camera`（Hydrogen 1.1.0），手机装的是 `OmniCam-wt/_builds/palette-51dba99-dirty.apk`（SHA-256 `73df44e0…`，12:45 安装）。这版 `PaletteCaptureAlgo` 读的是旧语义：`files/jiege/palette_capture_off` 存在 → 不装成片 hook；工作树源码已改成「只有 `palette_capture_on` 才装」，**尚未重新编译**。
- 当前是**安全基线**：调色盘链路默认关闭。`/data/adb/modules/lafa_look/config/palette_on` 不存在；`palette.sh apply` 会撤掉所有调色盘挂载；`/odm/lib64/libBasicTonePhoto.so` 是原厂 `0839ce40a6563f67eced2a6e0e2942ec`（538,784 B）；三份相机配置是原厂（`aps_algo_color_palette`=0、`COLOR_PALETTE`=0）；`files/jiege/palette_capture_off` 存在。
- 基线拍照已验证：13:49 按快门落盘 `IMG20261127134913.jpg`（2,911,382 B，SOI `ffd8`），相册不转圈。**任何实验结束都要回到这个可用状态。**
- 调色盘 UI 能打开：X10 SDK dex 仍在 `files/jiege/ipu/x10_palette_sdk.dex`（5,357,164 B，只读），补的是 `PaletteSeekbarColorTable/PaletteColorTable` 等数据类；但当前拖动不改变预览、成片不套用。
- 模块脚本已更新：`palette.sh`（6,764 B）、`service.sh`（12,762 B）；模块 zip 已重打 `wt/palette/module/OmniCam Hydrogen.zip`（262.1 MB，sha256 `3b73bda37e868266b049dccdfea0c2943d898a03e503da738a82a42bdbd68e97`）。

### 2. 已经查明的事实（不要重复踩坑）

1. **13:36「拍照只出缩略图、一直转圈」的根因**：只把 BasicTone 换回原厂、却仍挂三份 palette 配置（`oplus_camera_algo_switch_config` 里 5 处 `aps_algo_color_palette`）。APS 收到 palette 采集算法，但原厂 BasicTone 没有后端，处理阶段永不返回，最终 JPEG 不落盘。**结论：配置挂了、后端不在 = 相机不出片。任何实验不允许留下这种组合。**
2. **调色盘能力在 BasicTone 后端里**：X10 后端 `libBasicTonePhotoX10.so` 含 `PaletteSCLutMalloc`、`m_iPaletteFlag`、`SimTool_Palette_Photo_*.ini`、`Using_PalettePath` 等；X9 后端 `libBasicTonePhotoX9.so` 只有普通 `SCLut`，**没有 palette**。所以预览要出调色盘，必须走 X10 后端（或另做 app 侧 LUT）。
3. **X9U 的 router shim 逻辑（已反汇编，8,960 B）**：`process()` 读 `args+0x10` 的 mode、`args+0x68` 的 palette 字节；仅当 `palette != 0 && (mode == 6 || mode == 8)` 才选 X10，否则选 X9；日志 tag `X10ToneRoute`，格式 `mode=%d palette=%u backend=X%d`。完整链路实测：成片 `mode=6 palette=1 backend=X10`（最终 JPEG 正常 3072×4096），预览 `palette=0 backend=X9`（所以预览不跟手）；quick JPEG 红绿假色、点开等待久。
4. **X9U 参考实现就是 Muse**：`OmniCam-Muse/`（Find X9 Ultra PMA110，相机 7.006.103）用同一套 4 个库，并且额外挂 `camera_unit_config`、`camera_unit_feature_config.protobuf`、`oplus_camera_aps_config` 等 6 份配置；`OmniCam-Muse/docs/MODULE.md` 有调色盘/成片/pipeline 的说明。lafa 的 `oplus_camera_aps_config` 是加密的（50,776 B），Muse 的是明文 73,631 B，直接挂有版本/字段风险。
5. **quick JPEG 来源线索**：`libAlgoProcess.lafa.so` / patched `libAlgoInterface.so` 内有 `APSRefFrameProcessor::dumpQuickJpegIfNeed`、`ApsCallbackPreview::setAllExtensionDataToQuickJpeg`、`com.oplus.aps.quick.bitmap.*`、`quickjpeg.b2y.delay` 等符号；Muse 的明文 APS 配置里 `com.oplus.aps.quick.bitmap.support=1`、`quick.bitmap.uhdr.support=1`、`quick.bitmap.r2y.parallel=1`、`quick.ux.state=10007`、`quickjpeg.b2y.delay=10`。
6. **app 侧已有 palette 代码**：lafa APK 里 `Lut3dDataManager`、`CombineLutHelper` 都在；`Lut3dDataManager.q()` 有「palette branch skip process, capModeName」和「paletteFlag: false」分支，走 `CombineLutHelper.process(...)`。缺的是 SDK 的 `PaletteColorTable/PaletteSeekbarColorTable/CombineLutProcessUnitSDK`（已用 X10 dex 补上）。
7. **实验资产**：
   - 4 个库原件：`artifacts/palette-normal/libs_muse/`（shim `libBasicTonePhoto.so`、X9、X10、Muse 补丁 `libAlgoInterface.so`）。
   - 我准备好的「强制全走 X10」shim：`artifacts/palette-normal/shim_x10_all.so`，md5 `ca8e4564322cc75ae3b0b1088b7a85c8`。做法是把 vaddr `0x4d48` 的 `ands w24,w10,w11`（文件偏移 `0xd48`，原字节 `58 01 0b 6a`）改成 `mov w24,#1`（`38 00 80 52`）。**这只是实验件，不要直接进默认 payload。**
   - 旧实验脚本：`artifacts/palette-normal/apply_x9u_chain.sh`、`revert.sh`、`control.sh`（引用已清理的 `/data/local/tmp/omnicam-20261127-palette`，只能当参考，不能直接跑）。
   - 证据图/照片：`artifacts/palette-normal/`（reference.jpg、boot2/、x9u_test/、final/、gallery/ 等）。

### 3. 任务与验收

**目标**：普通拍照、后置主摄 1×、JPG 下：
- 打开调色盘拖动/滑页时，**预览实时变化**（与参考机一致）；
- **最终 JPEG 套用调色盘**（同一场景南北/左右极值两张要有明显差异）；
- **quick JPEG / 缩略图颜色正常、加载不异常变慢**；
- 不影响 POP、HP、XPAN、大师、柔光、普通拍照出片。

**硬约束**：
- 调色盘保持**默认关闭**（`palette_on` 显式开启才生效），未验收前不得改成默认开。
- 绝不在「原厂 BasicTone + palette 配置」组合下让相机跑（会不出片）。
- 一次只改一个变量；每个实验先写回滚步骤；实验结束必须回到 §1 的安全基线。
- 不碰 AGENTS §9 的冻结项（POP 三件套、pop_lut、OmniCam-Muse 只读等）。
- 收工写 HANDOFF 新一轮（现象/根因/改法/验证/设备状态），提交代码，清 `/data/local/tmp` 临时目录，还租约。

### 4. 推荐路线（按顺序，允许在证据前停下改路线，但要先跟 Zeku 说）

**阶段 A：先验证「预览能不能由 X10 后端提供」**
1. 用原版 shim 复现完整链路（4 库 + 3 配置 + basictone 调色盘数据），打开相机滑调色盘，同时抓 `logcat -s X10ToneRoute` 和 BasicTone 日志（`grep -E 'Palette|paletteFlag|Using_PalettePath|PaletteSCLut'`）。记录**预览帧**的 `mode/palette` 和**成片帧**的 `mode/palette`。
2. 换成 `shim_x10_all.so`（强制所有调用走 X10），同样抓日志 + 截图，看预览是否开始跟手、X10 的 `paletteFlag` 是否为 1、是否加载 `SimTool_Palette_Photo_*.ini`。
   - 若预览跟手：说明只需修正路由（或 palette 标志），继续阶段 B。
   - 若预览仍不跟：说明预览请求里的 palette 标志/参数是 0，转到 app 侧查：谁给预览设置 palette；`Lut3dDataManager.q()` 的 palette 分支、`CombineLutHelper.process` 的返回值去了哪里；必要时用 Xposed 只读探针记录字段，不要直接改行为。
3. 只做预览实验时，尽量**不挂 `oplus_camera_algo_switch_config` 的 palette 采集开关**，避免成片再次挂起；若必须挂，先禁用快门测试或准备立即回退。

**阶段 B：quick JPEG**
1. 复现全链路，拍一张后在 MediaStore/相机缓存找到 quick 图（参考 `dumpQuickJpegRefFrame`、`setAllExtensionDataToQuickJpeg`），记录尺寸/格式/颜色，和最终 JPEG、内嵌 240×320 缩略图对比。
2. 读 Muse 的 `oplus_camera_aps_config` 与 X9U 其它配置，对比 lafa 的 quick/P010 相关键；优先只改单个键（例如 `com.oplus.aps.quick.bitmap.uhdr.support`、`r2y.parallel`、`quick.ux.state`），验证 quick 图是否恢复正确/是否只剩等待。
3. 若 quick 图是 X10 P010 被当 NV21 写 JPEG：在 `libAlgoInterface`/`libAlgoProcess` 的 quick 路径做格式转换，或禁用 quick 生成（要实测相册等待是否可接受）；不要靠「关掉整个调色盘」掩盖。
4. 只有在明确 quick 无法在合理时间内修复时，才向 Zeku 提「关闭 quick、等最终 JPEG」的折中，并给对比数据。

**阶段 C：兜底方案（先报 Zeku 再动手）**
若原生链路证明走不通，才考虑自研：拍后按 LUT 处理最终 JPEG + app 侧预览 LUT（Shader/CombineLut）。写清与原生方案的差异、代价和回滚，不许默默降级。

### 5. 常用命令（复制前先核对当前状态）

```bash
cd ~/OmniCam
tools/phone.sh status

# 开启调色盘（实验）：先停相机、置标记、apply、核对挂载
tools/phone.sh acquire --purpose "调色盘实验：开启"
tools/phone.sh force-stop
tools/phone.sh adb shell "su -c 'touch /data/adb/modules/lafa_look/config/palette_on'"
tools/phone.sh adb shell "su -c 'sh /data/adb/modules/lafa_look/bin/palette.sh apply'"
tools/phone.sh adb shell "su -c 'mount | grep -E "libBasicTone|oplus_camera_(config|algo_switch|preview_decision)|basictone"'"

# 回安全基线（优先）：删标记再 apply；或直接重启（bind mount 全消失）
tools/phone.sh adb shell "su -c 'rm -f /data/adb/modules/lafa_look/config/palette_on'"
tools/phone.sh adb shell "su -c 'sh /data/adb/modules/lafa_look/bin/palette.sh apply'"
tools/phone.sh release

# 抓路由日志
tools/phone.sh adb shell "su -c 'logcat -c'"
tools/phone.sh adb shell "su -c 'logcat -s X10ToneRoute'"

# 编译（如需）
cd ~/OmniCam-wt/palette
flock -w 900 /tmp/omnicam_build.lock -c './gradlew :app:assembleDebug --no-daemon --console=plain'
```

### 6. 交付物

- 能复现的结论 + 证据（日志关键行、截图、照片路径、md5）；
- 工作树提交（分支 `wt/palette`），需要时重打模块 zip；
- HANDOFF 新一轮；
- 给 Zeku 的白话汇报：现在什么能用、什么还不能、下一步是什么、怎么回退；
- 如果决定换路线（例如放弃原生 quick、改拍后 LUT），先写 2–3 个选项和代价让 Zeku 选，不许直接改默认行为。

### 7. 一句话提醒

预览要调色盘，绕不开 X10 BasicTone 的 `PaletteSCLut`；X10 又正是 quick/成片格式问题的来源。先把「谁该走 X10、谁该走 X9/原厂」分清楚，再谈效果——不要用「多挂几份配置碰运气」的方式叠实验。
