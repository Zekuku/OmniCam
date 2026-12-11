# 大师 RAW 首次回看闪动｜相册图片内容反编译任务

请离线追踪 realme GT8 Pro 的原厂相册在首次查看新拍的竖版 DNG 时，如何从快速预览切换到正式图片，以及横向图片是哪一步画进相册窗口的。请返回对应的方法调用链和两处以内的真机日志点。

## 输入

- 主要输入是 `~/OmniCam/artifacts/gallery.apk`，`com.coloros.gallery3d` 17.10.7（170100070），SHA-256 `2be5191db9dd1b4943a5bb0dcee848cce690d4199506afc14731f8722a4687f1`。
- 如需核对相机传入的方向和位图，再看 `~/OmniCam/artifacts/OplusCamera_7.006.120.apk`，`com.oplus.camera` 7.006.120，SHA-256 `1158f9ab63d4e063c153a7337d5d285880c3f49bd56b677256fee4be423dac59`。
- 现有反编译证据在主仓库 `artifacts/master-raw-review/`，重点看 `appendix-gallery-inputargs.md`、`appendix-gallery-widgets.md`、`appendix2-gallery-followup.md`。`ae1f0ab` 的 `report-followup2.md` 提出系统窗口旋转假设，本轮真机结果已将其排除。

## 已经测到的证据

1. 原样相机包复现时，两次 `onTaskAppeared` 回调的 `appBounds=1440×3136`、`mSuperLocked=false`、`mNeedRotateTaskLeash=false` 前后均一致。没有 `reparentRotate()` 命中。报告附带的原始指令 `0x46c3da if-eqz` 和 `0x46c416 if-le` 表明，这段赋值要求 `mSuperLocked=true` 并且 `width>height`。系统在更早时刻记录过 `1440×1472` 的画布尺寸，与回调中实际读出的 `appBounds` 是两项不同证据。
2. 使用上一轮实验包，把相机宿主实际显示的位图和用来算框的位图均设为 `960×1280`。相册从原相机 Intent 继续接收原本的图片数据，仍可复现。`21:16:09.811` 左右，相机 `eh.l.run` 实测 drawable `960×1280`、`FIT_CENTER`、窗口 `1440×3136`。
3. 同一次真机录屏，`21:16:10.114` 仍是竖图，`21:16:10.131` 变成横转约 90° 的图片。`21:16:10.214–10.505` 多帧可见一张横图和一张竖图叠在一起、横图逐渐消失，`21:16:10.522` 恢复竖版。室内竖条能清楚区分两张图的朝向。
4. 同一时钟的 SurfaceFlinger 图层记录，横转点前后相机宿主 `#28068` 的 buffer 帧号一直是 `1`，相机相邻窗口的内容也没换帧。相册 `VRI-…ViewGallery#28080` 从帧 `9`（约前 9 ms）更新到帧 `10`（横转时刻）及后续帧。两层都在画，父层矩阵只缩放和平移，旋转分量为零，`buffer_transform.type=0`。现场所见的横图最有可能来自相册刚提交的图片内容。图层记录方式见 [AOSP SurfaceFlinger tracing](https://source.android.com/docs/core/graphics/winscope/capture/adb#surfaceflinger-layers)。

## 要找的相册代码

1. 追 `FastCaptureBitmapRequester`（classes10.dex@`0x673731`）和 `FastCaptureManager` 的 `quickBitmap`、`tempBitmap` 到真正消费它们的控件。区分 `ClipData`、Binder、DNG 内嵌 JPEG、磁盘缓存等来源。分别列出每路的像素实际方向、承载的 EXIF/rotation，以及何时被转进 Drawable、texture 或 `Canvas`。
2. 追横图和竖图叠起来的渐隐路径，重点核对 `ThumbnailTransitionDrawable.g / draw`（classes2.dex@`0x627d00` / `0x628204`）的两个实际子 Drawable 类型、进入顺序、各自的 alpha 和画法。若这次走的是另一套 PhotoPager item 或过渡组件，请给出实际类名、布局入口和识别分支。目标是找到第一张短暂出现的横图由哪个方法画、随后哪张图覆盖它。
3. 在实际链路里查找方向变更，或这张图缺少的一次方向变更。允许追 `Canvas.rotate/concat`、位图矩阵、`ImageView` 图像矩阵、RAW 渲染器或着色器。前几轮只证实 `thumbRotation` 的一处消费者用于算裁切，`is_quick_already_rotated` 的一处覆写未修复，快速入参的一次 `960×1280` 采样为竖图。请继续追真正画到屏幕上的首张 Drawable，检查是否拿了另一张位图或在 Drawable 内重新应用方向。

## 请回传

- 一份 Markdown 报告，列出「首次打开竖 RAW → 第一张快速图 → 渐隐 → 正式图」实际调用链。关键节点附完整类名、方法签名、DEX 偏移和相关 Smali 指令，给出哪一步输出横向像素以及哪个字段决定方向。
- 两个以内可用的真机探针，优先选择横图进入渲染的一处和竖图替换它的一处。列出能核对来源和方向的字段，例如 Drawable 类型、位图宽高、实际绘制矩阵、alpha、缓存来源和同一张照片的关联值。若仍有多个候选，说明一条具体日志如何判别。
