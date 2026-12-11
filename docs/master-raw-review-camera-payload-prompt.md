# 大师 RAW 首次回看闪动｜相机过渡图和交接位图反编译任务

请查原厂相机在新拍竖 DNG 首次回看时，怎样生成左下角小缩略图、相机过渡窗口用图，以及随后给相册显示的图。此前两条链已经过真机检验。请直接找这些位图的来源、方向和异步交接时的选择条件。

## 输入

- 原厂相机 `~/OmniCam/artifacts/OplusCamera_7.006.120.apk`，`com.oplus.camera` 7.006.120，SHA-256 `1158f9ab63d4e063c153a7337d5d285880c3f49bd56b677256fee4be423dac59`。
- 如需追相册消费者，用 `~/OmniCam/artifacts/gallery.apk`，`com.coloros.gallery3d` 17.10.7，SHA-256 `2be5191db9dd1b4943a5bb0dcee848cce690d4199506afc14731f8722a4687f1`。
- 已有报告 `763fdfa:artifacts/master-raw-review/report4-cache-miss-first-draw.md` 和同目录 `report-followup.md`。上一份报告里 `PhotoSlot` 的全名在交付的 `pslp.smali` 中核对为 `com.oplus.gallery.photopager.PhotoSlot`。

## 同一次新拍首开证据

| 手机时间 | 日志或录屏中的事件 |
|---|---|
| 22:15:28.451–28.464 | `eh.l.run()` 给相机宿主 `eh.m.k` 设置 `BitmapDrawable(1280×960)`。全屏窗口 `1440×3136`。 |
| 22:15:28.550 | 相册 `ViewGallery` 的 `Activity.onCreate`，来源是 DNG `REVIEW`。 |
| 22:15:28.613 起 | 录屏显示一个横的 4:3 图片浮在相机界面上，照片物体也横转。 |
| 22:15:28.767 | `PhotoPageTransitionManager.i` 的参数是 `ColorDrawable`，alpha 分桶为 0，intrinsic=-1×-1。槽位、封面 `hx00.d` 和大尺寸 `ImageView/BitmapDrawable` 未记录到相册图片。 |
| 22:15:28.793 | 相册窗口首次 `finishDrawingLocked`。 |
| 22:15:28.880 左右 | 图层 `#30905` 是相机宿主内容，保持 buffer 1。`ViewGallery #30917` 已提交多个缓冲帧。两层仍可见，窗口和 buffer 都无旋转。该次追踪仅记录几何，下一段内容换帧没有逐帧数据。 |
| 22:15:28.896 | 录屏中显示区域突然长高，图片内容仍横着。随后横图和竖图重叠，横图渐淡，到 22:15:29.279 恢复竖图。 |
| 22:15:30.126 | 相册 `SlotContainerView.setThumbnailDrawable` 第一次记录 `ThumbnailTransitionDrawable`，intrinsic `864×1152`。 |

第 135–136 轮曾将 `bh.s.r` 和 `eh.l` 的输入都换为 `aq.l1.l` 使用的 `960×1280`，相机宿主实际显示也验证为竖图。那次录屏开始是竖图，交接后仍短暂出现第二张横图，再与竖图渐变。同步图层记录显示相机宿主仍是 buffer 1，相册窗口换帧，两个窗口都没有旋转。修改宿主那一张只够改变第一段画面。相册过渡封面的一次数值为透明色块，无法说明后来每一帧画了什么。

## 请追的代码

1. **相机三个出口和位图的原始写入者**。从 DNG 保存结束生成 `cq.e` 开始，追左下角实际显示的位图、`aq.l1.l` 接到的位图、`xp.s0.kc` 交给 `eh.l` 和 `bh.s.r` 的位图，以及相册收到的位图。特别查 `cq.e.i/j/k/l` 各自语义、写入时间和用途，以及第一次点击和重开怎样改变是否转 90°。标清相册 `ClipData.preview_bitmap`、`SharedElementThumb`、`ICameraTransBitmap.getCameraBitmap()` 的 `quickBitmap/tempBitmap` 是否同源，有无各自预旋或去旋。请追到实际生成器和每路第一次对外返回的位置。
2. **宿主与 Gallery 的第二段交接**。从 `eh.l.run` 设置 `eh.m.k` 到撤掉宿主，确认相册为何会换新 buffer，是否接到了相机另一路预览位图或镜像。重点找在 `SlotContainerView` 设置非空缩略图之前，能渲染或接力那张快速图的画图方法。沿 Binder／ClipData 的消费者或 Camera `SurfaceControl` 镜像与截图路径追证据。一条相册封面方法收到色块并不足以排除其他快速预览消费者。

## 请回传

- 一份 Markdown 表，列出左下角小缩略图、相机过渡位图、交给相册的几路快速图、新照有无缓存两种分支。每项注明源头、方向、输入输出宽高、修改方向的位置、类名、完整方法签名与 DEX 偏移，关键点附原始指令。
- 最多两处真机探针。优先选相机多个位图出口的共同位置，以及真正消费第二段横图的位置。列出能关联同一次相机快门的位图对象身份、宽高、实际旋转角和接收路径。可同时指出一个能改在共同源头、覆盖两段的最小改法，以及横拍 RAW 和 JPG 如何保持原有分支。
