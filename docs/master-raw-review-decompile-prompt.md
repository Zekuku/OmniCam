# 大师 RAW 竖拍首次回看闪动｜反编译任务

请离线分析 realme GT8 Pro（RMX5200 / lafa）这两份当前手机实际使用的原厂 APK，追踪从相机左下角缩略图进入相册时，第一段画面用的显示框是怎么计算出来的。请返回一份 Markdown 报告与必要的方法片段。

| 输入 | 本机路径 | 包名 / 版本 | SHA-256 |
|---|---|---|---|
| 原厂相机 | `~/OmniCam/artifacts/OplusCamera_7.006.120.apk` | `com.oplus.camera` 7.006.120 | `1158f9ab63d4e063c153a7337d5d285880c3f49bd56b677256fee4be423dac59` |
| 原厂相册 | `~/OmniCam/artifacts/gallery.apk` | `com.coloros.gallery3d` 17.10.7（170100070） | `2be5191db9dd1b4943a5bb0dcee848cce690d4199506afc14731f8722a4687f1` |

用你手头的反编译工具即可。若可用，优先使用 REA 查看真实 DEX 中的方法体与调用关系。若 APK 版本不一致，请在报告里标明，以免误用混淆符号。此轮只要分析、证据和可能的验证点。

## 复现和验收

1. 大师模式选普通 RAW，竖着拍一张新照片，点左下角缩略图首次打开。等 3 秒再点也能复现。画面会先被横向 4:3 的框裁住，紧接着切成竖向 3:4。
2. 从相机入口再打开已经看过的同一张照片，就不会闪。横拍 RAW 和竖拍 JPG 也正常。
3. 验收标准是新拍竖版 RAW 的首次回看从第一段可见画面起就用正确的竖框。相机屏幕方向、照片方向及两个正常对照要同时成立。

## 已有真机证据

- 录像第 446–450 帧到第 452 帧显示，快速预览的图案一直是竖着的，变的是裁切框。相机和相册的屏幕旋转状态均为 `ROTATION_0`。
- 竖拍 DNG 的原始像素和内嵌 JPEG 均为 `4096×3072`，方向标签均为 6。MediaStore 中方向是 `90`，尺寸是 `4096×3072`。横拍 DNG 方向标签为 1，MediaStore 方向是 `0`。
- 相机 `xp.s0.kc` 收到 `960×1280` 的预览，并建立向相册的 Intent。其原生过渡链路一度将临时位图转成 `1280×960` 后交给 `bh.s.r`。单独让 `bh.s.r` 使用竖向尺寸，以及单独保留过渡位图竖向，均未消除闪动。
- 相册收到的快速预览已经是 `960×1280`。在 `PhotoInputArgumentsViewModel.f` 里单独设 `is_quick_already_rotated=true`，仍然闪。相册数据模型的原始尺寸是 `4096×3072`，`mediaRotation=90`、`thumbRotation=90`。
- 以相册回看入口为零点，约 `150 ms` 已调用 `SlotContainerView.setRecommendSize(3072,4096)`，约 `1365 ms` 收到 `864×1152` 的 `ThumbnailTransitionDrawable` 并再次建议 `3072×4096`，约 `1427 ms` 提交 `setContentSize(3072,4096)`。本次窗口里没记到已探测的 drawable `draw` 和 transition adapter `r(Rect)`。探针未命中只说明该次记录没看到这条调用。
- 另一轮窗口日志先出现 `setRequestedOrientationBefore resize rectRect(0,0-1440,1472)`，之后变为全屏 `1440×3136`。尚未验证这个矩形是否参与横框的绘制。

## 要追的调用链

### 1. 优先查相机启动相册的第一段画面

- 从 `xp.s0.kc(View, Uri, String, Bitmap, int, int, cq.e)` 出发。相机 `classes23.dex` 的已有定位是 `0x1f0eac` / `0x1f0ec0` 写 `preview_bitmap`，`0x1f0eca` 附近为过渡位图方向处理，`0x1f1156` 附近调用 `bh.s.r`，`0x1f1266` 附近构造 `eh.l`，随后提交到 `eh.m.r` 使用的执行器。请核对这些位置与实际 DEX。
- 追 `aq.l1.l(View,Bitmap)`、`bh.s.r(Bitmap)`（相机 `classes12.dex`，已有定位 `0x0e0dcc`）及 `bh.s.s(Rect)`。区分左下角缩略图的起始矩形、动画目标矩形、真正把图像裁住的矩形。说明每个矩形从哪个宽高算出、何时被读取、在哪个坐标系里。
- 追 `eh.l.<init>(eh.m,Bitmap,int,Intent,Rect)`、`eh.l.run()`（相机 `classes9.dex`，已有定位约 `0x0cd664`）、`eh.m.i()` 和相关回调。已有线索表明 `eh.l` 的单独 `int` 参数来自 HDR 色彩模式选择（0 或 2），请核对。重点看传入的 `Rect` 最后有没有被真正用于显示，以及首帧发生在哪个 surface 或 view 上。
- 若这条链路接到 `SurfaceControlViewHost`、`TaskView`、`setWindowCrop`、`setMatrix` 或 `FlexibleWindowManager.calculateFlexibleWindowBounds`，请追到第一个写入可见裁切框或窗口尺寸的调用。若实现位于单独的系统组件中，请指出具体类和方法、引用的 JAR 或 APK 及所需版本证据。

### 2. 查相册接手前后的哪条路径显示第一帧

- 从 `com.oppo.gallery3d.app.ViewGallery` 的入口和 `PhotoInputArgumentsViewModel.f(FragmentActivity,Intent,Bundle)` 追 `preview_bitmap`、`is_quick_already_rotated`、URI、方向与过渡矩形，注明每个相关 extra 的实际 key、类型、默认值和对应读取点。
- 对照 `com.oplus.gallery.fastcapture.a.d(uzo,Intent,g58)`、`PhotoItemViewData`、`PhotoSlotLoadingProxy.x(sr60,Drawable)`、`SlotContainerView.setRecommendSize` / `setContentSize`、`ThumbnailTransitionDrawable.draw` 和 `com.oplus.gallery.photo_page.ui.transition.adapter.a.r(Rect)`。重点确定这些方法负责过渡前、过渡中还是正式内容加载。如果存在更早的绘制路径，给出其入口、分支条件和真正的尺寸来源。
- 查清新照片首次打开时是否存在 `Quick`、`Temp`、`Final` 状态差异或类似分支。检查 `cq.e` 里已有线索指向的 `j` 字段（当次首次打开为 `true`）。说明它怎样赋值、又在哪里消费。若无法从静态链路区分「旧照再开」和「刚拍首开」，请列出需真机采值才能区分的分支。

## 请回传的结果

1. **报告摘要**。第一段画面归谁画，横框由谁写，哪个动作使它恢复成竖框。分别标明真机已知、DEX 已证实和待验证推断。
2. **相机到相册调用链**。给出调用方及被调用方的包名、DEX 文件、类和完整方法签名。关键分支及写尺寸的位置附 DEX 偏移或可重定位的 Smali 指令。反编译伪代码有歧义时补对应的 Smali 片段。
3. **字段及矩形表**。列出第一段画面和正式照片各自的位图宽高、方向、显示框、坐标系、写入点和读出点。比较新拍竖 RAW、同图重开、横 RAW、竖 JPG。未实测的组合标出推断或未知。
4. **一个最小真机验证点**。给出能证实根因的首选日志位置、精确签名、要记录的字段，以及闪动和正常情况应分别看到的值。若证据已经足以提出最小修复点，请附具体分支和预期值。
5. **必要片段**。贴出支撑以上结论的调用点、条件和矩形计算代码。若中途需要额外系统文件，请列明文件名称、可能路径、需要它的确切方法及先前已查过的路径。
