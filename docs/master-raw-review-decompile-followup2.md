# 大师 RAW 首次回看闪动｜反编译补查

> 已有第一次补查报告 `a27e4cc:artifacts/master-raw-review/report-followup.md`。如继续本问题，请直接看本文末尾的「第二次补查」。

请继续分析 realme GT8 Pro 竖拍普通 RAW 后，从相机左下角第一次回看时的横框。上一份反编译报告在主仓库提交 `c01e709` 的 `artifacts/master-raw-review/report.md`。本轮请查清真机实际执行的显示链路和相册接手时机。请回传一份 Markdown 报告，包含关键调用点的 Smali。

## 输入

- 相机 `~/OmniCam/artifacts/OplusCamera_7.006.120.apk`，`com.oplus.camera` 7.006.120，SHA-256 `1158f9ab63d4e063c153a7337d5d285880c3f49bd56b677256fee4be423dac59`。
- 相册 `~/OmniCam/artifacts/gallery.apk`，`com.coloros.gallery3d` 17.10.7，SHA-256 `2be5191db9dd1b4943a5bb0dcee848cce690d4199506afc14731f8722a4687f1`。
- 优先用以上 APK。如果调用链落到系统的 `FlexibleTaskView` 或 `FlexibleWindowManagerService`，实机已确认存在 `/system/framework/oplus-framework.jar`、`/system/framework/oplus-services.jar`、`/system/framework/services.jar`。系统构建指纹是 `realme/RMX5200/RE6030L1:17/CP2A.260605.016/B.cbd45c_1986209_1970039:user/release-keys`。按实际引用选择对应 JAR。

## 新真机证据

- 两次都闪。`xp.s0.kc` 收到 `image/x-adobe-dng`、位图 `960×1280`、`cq.e.i=90`、`cq.e.j=true`、`cq.e.k=false`。`bh.s.r` 都收到 `1280×960`，写出的 `H` 都为 `Rect(0,1028,1440,2108)`。上轮单独替换 `bh.s.r` 的输入尺寸后，用户仍看到闪动。
- 两次均未记录到相机 `com.oplus.camera.feature.integration.animation.p.a` 的调用。探针选择的方法原型是 `a(View 子类, SurfaceControl, Rect, Rect)`，本轮没有保留相机进程安装该探针的成功标记。请核对该方法的完整原型，也请追实际消费者。
- 第二次相册进程已确认装上 `com.oplus.gallery.photopager.SlotAnchorLayout.onMeasure(int,int)` 探针，发生闪动时没有命中。系统日志中的相册 PID 与探针安装 PID 相同。相册过程还出现了 `PhotoPager [findViewPagerConstructor] no match constructor found for [Context, AttributeSet, int, int]`，尚未验证它是否影响布局选择。
- 第二次日志时间线如下。以相机收到回看事件为起点。这些日志记录了代码事件，画面真正提交到屏幕的时间还要从实际消费链确认。

| 手机时间 | 相对时间 | 事件 |
|---|---:|---|
| 20:14:15.798 | 0 ms | `xp.s0.kc` 收到竖 DNG |
| 20:14:15.858 | 60 ms | `bh.s.r` 写入横框 `1440×1080` |
| 20:14:15.873 | 75 ms | `com.oplus.flexiblewindow.FlexibleTaskView.surfaceCreated`，尺寸 `1440×3136` |
| 20:14:15.976 | 178 ms | 相册 `PhotoPager` 报构造方法不匹配 |
| 20:14:16.010 | 212 ms | `FlexibleWindowManagerService.setRequestedOrientationBefore` 将 `ViewGallery` 调到 `1440×1472` |
| 20:14:16.059 | 261 ms | `WindowManager` 记录 `ViewGallery.finishDrawingLocked` |
| 20:14:16.241 | 443 ms | 相机 `OCAM_IntegrationUIManager.onAnimationEnd` |

## 只追这两条实际链路

1. **相机与系统窗口交接**。从 `xp.s0.kc` 中提交 `eh.l.run()` 的位置出发，追它对 `eh.m.i()`、`FlexibleTaskView` 及相册启动的分支。列出 `bh.s.H` 的直接读者以及 `bh.s.g()` 的调用方和条件。查明确切哪条分支会实际调用 `p.a`，哪些分支会跳过或改用其他矩形、临时位图及 surface。异步 `execute()` 的提交点只能证明排队顺序。请给出实际调用 `show/apply` 的方法、它所在的线程和必要的先后条件。
2. **相册窗口的第一段布局**。从 `com.oppo.gallery3d.app.ViewGallery` 的首次启动和 `PhotoPager` 的构造失败日志追到兜底分支。确定此次嵌入窗口是否创建 `SlotAnchorLayout`，以及哪一个 View 或 Surface 真正提交第一张图。追相册哪一个调用触发 `setRequestedOrientationBefore`，它传的参数从哪来，框从 `1440×1472` 变大时系统或相册会怎样重算图片画框。如果相册还有更早的快速预览或过渡，请找到它的真实位置、原始尺寸和旋转读取点。

## 请回传的内容

1. **可执行的调用链**。列出类、完整方法签名、DEX/偏移、线程、分支条件和写入的矩形。直接消费 `bh.s.H` 的位置至少回传一处，并附上该调用命中与跳过的条件。
2. **第一帧与切换的证据**。标出相机临时图层、嵌入相册窗口、相册图片分别何时有机会显示。注明哪个量能区分「相机先显示横框」和「相册接手时显示横框」。建议的数值判据须能解释为什么单独替换 `bh.s.r` 的输入仍然闪。
3. **最多两个真机探针**。给出精确类名、参数、返回类型和应打印的字段。明确哪一条日志能判断画框归谁画。如果只剩系统方法待查，写出必需的 JAR 及所缺的方法体。

## 第二次补查｜相册开始绘制后画面仍转横

继续用本文列出的原厂相机 `7.006.120`、原厂相册 `17.10.7`，查**画面内容的第二次旋转**。先查两份 APK，只有调用链进入系统时再用同版本的框架 JAR。现有参考是主仓库 `a27e4cc:artifacts/master-raw-review/report-followup.md` 和 `appendix2-gallery-followup.md`。

### 新真机证据

- 对照组仍闪。`eh.l.run` 执行后，其请求 `b` 和实际 `eh.m.k` drawable 都是 `1280×960`，窗口 `1440×3136`，`FIT_CENTER`，`z=false`。
- 修复组在同一次 `xp.s0.kc` 里，拿 `aq.l1.l(View,Bitmap)` 已使用的竖位图，同时替换 `bh.s.r(Bitmap)` 和 `eh.l` 构造器的输入。原相册 Intent 和里面的位图照常交付。真机 `20:46:44.031` 确认 `eh.l.run` 结束时，请求 `b` 和实际 drawable 都变为 `960×1280`，`FIT_CENTER`、窗口 `1440×3136`、`z=false`，用户仍看到闪动。没有捕获 `eh.m.onTaskWindowDraw(int,boolean)` 的日志。
- 用同一修复组再次拍摄并录屏。系统在 `20:48:37.210` 调整 `ViewGallery` 窗口为 `1440×1472`，`20:48:37.241` 记录 `finishDrawingLocked`。画面在 `20:48:37.373–37.406` 是竖版，场景中的黑色竖条也是竖的。`20:48:37.423–37.473` 照片内容出现约 90° 旋转，黑色竖条变为横的。录屏止于闪动中，后续恢复竖版由现场观察确认。横转发生在 `finishDrawingLocked` 记录后约 182 ms。`finishDrawingLocked` 只证明相册窗口提交过绘制，不能确认当时真正显示的图层。

### 现在要分析的两条路径

1. **相机的后续旋转或裁切**。从 `eh.l.run` 设置第一次 `eh.m.k.setImageBitmap` 起，列出后续所有仍能改变该 ImageView 或它所属 surface 的旋转、矩阵、位图和裁切的路径。重点查 `eh.m` 接到相册就绪信号后到 `OCAM_IntegrationUIManager.onAnimationEnd` 之间的回调与事务，例如 `bh.s.g` 到 `p.a` 的 `MirrorTransaction.setMatrix`、`bh.o.run`、`p0.b.run`。确认是否会把已竖的图再旋 90°、显示另一张位图，或从 `ThumbnailRectOrientation90/270` 等数据获得旋转。给出明确的旋转值来源、分支条件和目标 surface 名称。
2. **相册第一次真正显示照片的路径**。从 `ViewGallery.finishDrawingLocked` 后的快速预览到正式照片，追 `FastCaptureBitmapRequester`、`FastCaptureManager`、PhotoPager item 工厂和 `FIRST_FRAME_RENDERING_STATE` 门控。找到最先提交图片像素的实际 View/Drawable 和紧接着覆盖它的 View/Drawable。核对首张位图到底来自 Intent、Binder `quickBitmap/tempBitmap`、DNG 内嵌 JPEG，还是其他缓存。解释何处根据 `cq.e.i`、`thumbRotation`、`mediaRotation` 或额外的方向字段再转 90°，何处切回竖版；如果没有转向，给出真实的应用矩阵来佐证。

### 请回传

1. 一份 Markdown，给出这段约 180 ms 内的实际绘制、接力和旋转顺序。每个关键节点附包名、DEX 偏移、完整方法签名、目标 View 或 surface，以及传入与输出的方向、矩阵或位图尺寸。
2. 两个以内的真机日志点，能分别判断「相机仍可见的 surface 自己旋了」或「相册接手时呈现了另一张横转图片」。注明观察哪一行能判定，预期值是什么，其他候选在哪里被排除。
3. 最小修复建议只在能指向明确的 **第二次旋转写入点** 时附上。若静态证据不足，返回卡住的类、方法及还缺的确切信息。
