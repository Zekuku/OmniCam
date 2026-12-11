# 交接 Prompt · 第 184 轮：找到「哈苏超清」真正的拍摄入口，把调色盘与柔光搬进去

> 把这一整段发给新窗口即可开工。你的名字是 AI 助手，称呼用户为「Zeku」，每条回复第一句以「Zeku，」开头，中文短句、先结论后原因。

## 1. 你的任务（一句话）

在 realme GT8 Pro 原厂相机里找到 **哈苏超清（highPixel）模式真正的拍摄入口**，把「插入 `aps_algo_color_palette`」和「把 `SOFT_LIGHT_OPEN/TYPE` 写进拍摄请求」两个动作搬到那个入口上，然后用同场景 A/B 量化证明成片真的变了。

## 2. 背景（够用就行，别重新调研）

- 项目：`~/OmniCam`（本地 git，无远端）。目标是把原厂砍掉的功能加回来。
  - 手机 App `local.jiege.camera`：LSPosed 模块，挂进 `com.oplus.camera` 改行为，源码在 `lafa-port/`。
  - root 模块 `lafa_look`：开机 bind mount 配置/滤镜，源码在 `module/lafa_look/`（调色盘链路在另一棵树 `wt/palette`）。
- 设备：realme GT8 Pro（RMX5200 / RMX5200_17.0.0.106(CN01)），相机 **7.006.120**，已 root + LSPosed + ADB。
- 本机相机 APK 本地副本：`artifacts/OplusCamera_7.006.120.apk`（203,780,542 B）。设备上路径 `/product/app/OplusCamera/OplusCamera.apk`。
- 反编译文本索引（只读、可 grep，别改）：`symbols_work/cam_txt/`（37 个 `classes*.txt`）。

## 3. 已经确证的事实（**不要重复验证**）

1. **哈苏超清的拍摄不调用 `com.oplus.camera.module.BaseMode.pi(Bundle)`**。实证：同一份探针代码在「照片」模式按快门打出了
   `PaletteCapture: insert palette at 7: [aps_algo_hybridraw, aps_algo_oplus_segment, aps_algo_basic_tone, aps_algo_cfr, aps_algo_fb_hdr_convert, aps_algo_rotate_mirror, aps_algo_upscale, aps_algo_color_palette, aps_algo_hdr_transform]`，
   切到哈苏超清再按快门，**一条都没有**。
2. **柔光写请求的挂点 `FilterPresenter.captureRequest` 在哈苏超清里 0 次调用**（上一轮探针结论）。→ 调色盘与柔光成片侧卡的是**同一个缺失入口**，不是两个独立问题。
3. 哈苏超清拍摄请求（`ApsProcessor.createMetaItemInfo` 之后的 `KEY_CAPTURE_ALGO_LIST`）恒为 7 项：
   `[aps_algo_hybridraw, aps_algo_cfr, aps_algo_fb_hdr_convert, aps_algo_filter, aps_algo_rotate_mirror, aps_algo_upscale, aps_algo_hdr_transform]`
   同时 `palette=true`（面板真在用）、`filterOpen/filter` 随滤镜条变化、`softLight=<open>/<index>` 里 index 能识别（2=梦幻）但 open 恒 false。
4. **配置侧已经按参考机 Muse 对齐过，仍然没用**：`aiHighPixel` 的 capture entity 0/1 都置 `aps_algo_color_palette=1`（工具 `tools/align_highpixel_palette.py`，产物 160,994 B），palette 三个 lib + basictone 合并都已挂上，拍摄钩子 marker `palette_capture_on` 也在——请求里照样没有那个节点。**根因是入口缺失，不是配置。**（该实验已把 payload 配置还原成 `b5b310ac…`，别以为现在挂的是对齐版。）
5. 参考实现位置：
   - Muse（只读参考，**不许改**）`OmniCam-Muse/`：`module/payload/oplus_camera_algo_switch_config` 里 `aiHighPixel` entity 0/1 都开 palette；`app/src/main/java/local/jiege/hook/x10/PaletteCaptureAlgorithms.java`、`X10FilterPort.java` 是它的注入实现。
   - 我们这边：`wt/palette` 工作树的 `lafa-port/app/src/main/java/local/jiege/hook/palette/PaletteCaptureAlgo.java`（插节点）、`module/lafa_look/bin/palette.sh`（挂载）。
   - 柔光：`wt/hp` 工作树 `.../hook/highpixel/HighPixelEffects.java`（`hookSoftLightCapture` 写 `CameraParameter.SOFT_LIGHT_OPEN`，对 HP 不生效）。

## 4. 已经试过并失败/被撤回的路（别重犯）

| 试法 | 结果 |
|---|---|
| 只写 `mbFilterOpen=true` + `mFilterType="portrait.softlight.menglong"` | **成片全黑**（`IMG20261127190657.jpg` 全 0，滤镜节点加载不到 LUT）→ 已撤回 |
| 只写 `mbSoftLightOpen=true` + `mSoftLightType="portrait.softlight.menglong"` | **相机进程崩**：`St16invalid_argument: stoi: no conversion`（该字段要的是数字档位，不是字符串） |
| 在 algo 配置里给 `aiHighPixel` 补 `aps_algo_color_palette` | 请求里不出现（见事实 3/4） |
| 给 HP 找 Meishe 的 `MsRender*` 入口 | 四个探针全 0 次调用，HP 成片不走 Meishe |
| 调色盘 + HP 同开（上一轮） | 曾崩在 `BasicTone::freeLutCPU ← destroy ← releaseHandle ← basicToneRefUnregisterV1`（走我们 8,960 B 的 `libBasicTonePhoto.so` 路由壳）。本轮对齐配置下**没再复现**，但仍是风险点 |

## 5. 判定标准（做到什么算完成）

- 哈苏超清拍摄请求里**出现 `aps_algo_color_palette`**，且位置在 `aps_algo_hdr_transform` 之前；
- 同场景 A/B：调色盘「影调 −100」与「0」两张，**成片可测量地不同**（meanRGB / 平均饱和 / 全图平均差，不只靠肉眼）；
- 柔光「无」与「梦幻」两张，请求里 `softLight=true` 且成片可测量地不同（柔光本来就是低反差软化，允许差异小，但要有数）；
- 相机不崩、成片不是全黑、不是 36 MB 的裸缓冲区误写成 .jpg；
- 关掉模块开关后行为回到原厂。

## 6. 调查步骤（全部离线，先不要动手机）

1. 用 **REA**（`mcp__rea__*`，先加载技能 `reverse-engineer-anything`）看 `artifacts/OplusCamera_7.006.120.apk`；`symbols_work/cam_txt` 只用来快速定位，结论必须回 REA 确证。
2. 定位哈苏超清的模式类：符号表里 `symbols_work/cam_txt/classes.txt:3208` 有 `const-string "HighPixelMode"`（反射取名）。找它的真实类名、父类（大概率是 `BaseMode`）、以及它**重写了哪些拍摄相关方法**。
3. 找入口的三条线索，逐条排除：
   - 谁把拍摄 `Bundle` 交给 presenter / camera manager（`BaseMode` 的同类方法有哪些、HP 覆盖了哪个）；
   - 谁写 `mApsAlgoFlag` 这个 key（`classes*/*.txt` 里 grep `mApsAlgoFlag`），HP 是否另有一份；
   - `ApsProcessor.createMetaItemInfo` 之前，HP 的 `CameraRequestTag` 是谁填的（我们已经在 `createMetaItemInfo` 里挂了 `HighPixelDiagnostics`，它就是观察点）。
4. 找到候选方法后，先写**只读探针**（模块自己的 `Log` + marker 门控，默认关）确认：拍摄时它真被调用、参数里能拿到那个 `Bundle` / `CameraRequestTag`。

> ⚠️ 日志坑：`android.util.Log` 打的日志**不会**进 LSPosed 的 `modules_*.log`，只有 `local.jiege.hook.common.Log`（走 `XposedBridge.log`）会。`PaletteCaptureAlgo` 现在用的就是 `android.util.Log`，我上一轮因此误判「hook 没装上」。新写的探针一律用模块 `Log`。

## 7. 实现步骤（一次一个变量）

1. 在找到的入口里插 `aps_algo_color_palette`：规则与 `PaletteCaptureAlgo` 相同——必须在 `aps_algo_hdr_transform` / `aps_algo_face_info` / `aps_algo_post_proc` 之前插入，绝不能追加在 `hdr_transform` 之后（那会让硬件 JPEG 编码器拒绝 10-bit 缓冲，出 36 MB 裸数据或等 13 秒）。
2. 同一入口写柔光：`CameraParameter.SOFT_LIGHT_OPEN`（bool/`1`）与 `SOFT_LIGHT_TYPE`（**注意上面「stoi」崩溃：这个字段要数字档位**，先用 0/1/2 之类整数试，别塞 `portrait.softlight.*` 字符串）。
3. 两步都放在 `Settings.get(ModuleSettings.HIGH_PIXEL_EFFECTS)` 与各自 marker 后面，默认可用但可一键关。
4. 编译装包 → 上机看请求日志（`hp_request_log` marker 会打 `HighPixelRequest` 一行）→ 再拍照。

## 8. 上机验证协议（必须量化）

- 上机前 `tools/phone.sh status`：**先确认租约没被别人持有**；拿到 `tools/phone.sh acquire --purpose "..."`，干完立刻 `release`。
- 装包：`tools/phone.sh adb install -r -d <apk>`；装完 `tools/phone.sh force-stop` 再开相机（LSPosed 改动必须重启相机进程）。
- 切模式：点模式条上的字（`input tap`），**不要在 y≈2870 上横滑**（会触发系统手势把相机切后台）。定位芯片 x 坐标的办法：截图后用 PIL 扫 y∈[2840,2900] 的亮像素簇。
- 拍照：`input tap 720 2552`（快门）；等 8–9 秒再取文件。
- 取片：`adb pull /storage/emulated/0/DCIM/Camera/<最新>.jpg`，用 PIL 量尺寸 / 字节数 / meanRGB / 平均饱和 / 两张全图平均差，不要只看大小。
- 证据落 `artifacts/hp/round184/`（README + 照片 + 日志摘录）。

## 9. 红线（碰了会返工或出事）

- 不改 `OmniCam-Muse/`（只读）；不删 `module/lafa_look/payload/pop_lut/` 的颜色表；不重建「POP 三件套」挂载与模式库。
- 不在相机 App 里自建 UI（不加悬浮层/自绘控件），只复用原厂入口。
- 手机设置镜像 `/data/misc/apexdata/<uuid>/prefs/local.jiege.camera/module_settings.xml` 只改内容，**权限保持 664**（改成 660 会让相机读不到，所有开关回落默认，哈苏超清直接消失）。改完必须重启相机。
- **调色盘开关只写 `config/palette_on` 然后等守护进程自己 apply**；手动 `palette.sh apply` 与 `service.sh` 守护进程并发过一次，把 `/odm/etc/camera/basictone` 挂成空目录（已修，别再犯）。
- 调试注入（探针/日志/marker）验收后必须清掉，并在 HANDOFF 记明。
- 两个窗口同时在用这台手机：同包名 APK 只能存在一份，装包前看 `tools/phone.sh status` 的 `by_short`。
- 用工作树，不要在主树直接改：`tools/wt.sh add <名字>`；产物落 `../OmniCam-wt/_builds/`。

## 10. 现状快照（交接时刻）

- 主树分支 `main`，HANDOFF 已写到「第 183 轮 · 续十一」，提交 `e5a7889`；证据 `artifacts/hp/round183/`。
- 相关工作树：
  - `../OmniCam-wt/hp`：分支 `wt/hp`，提交 `b3df7c2`（`70f5e64` A 项、`f7763a0` B 项、`7eb06f3` 柔光列表修复、`00043b3`/`8d17008` 已撤回）。
  - `../OmniCam-wt/palette`：分支 `wt/palette`，`e14401b`（调色盘链路）。
  - `../OmniCam-wt/hpbuild`：detached，`f7763a0` + `e14401b` 的合并（`5e85ed5`），**测试用合并树**，未合 main。
- 已构建包：`../OmniCam-wt/_builds/hp-safe-1946.apk`（sha256 `bab9386949453f84…`，含 HP 效果 + 调色盘代码，柔光列表已修）；回滚基线 `palette-e14401b.apk`（`6802fb2f…`，Hydrogen 1.1.1）。
- 设备：palette 开关「开」且链路已挂（`libBasicTonePhoto.so` 8,960 B、basictone 143 文件、algo 配置 `b5b310ac…`）；`hp_request_log` 等调试 marker 已清；相机可能被其它窗口占着，开工先 `tools/phone.sh status`。

## 11. 交付物

1. 代码：入口 hook 的实现（在 `wt/hp` 或新的 `tools/wt.sh add hpcap` 工作树），探针默认关、可一键关。
2. 证据：`artifacts/hp/round184/README.md`（结论 / 请求日志 / A/B 量化 / 截图索引）。
3. `docs/HANDOFF.md` 追加「第 184 轮」：现象 / 根因 / 改法 / 验证 / 设备状态 / 调试注入是否已清。
4. 给 Zeku 的回复按固定格式：结论 → 白话原因（≤2 句）→ 他怎么验证（具体到点哪个按钮、看第几张照片）→ 下一步 → 状态（装了什么包、相机是否开着、租约是否已还、HANDOFF 是否已写）。

## 12. 一句话提醒

**不要再从「配置」或「算法开关」下手了**——配置已经按参考机对齐过、无效；这次唯一的功课是那个没被调用的拍摄入口。找到它，两个功能一起通。
