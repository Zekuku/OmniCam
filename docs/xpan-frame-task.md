# 新窗口任务书：XPAN 原厂相框（1:1 复刻 hassel_style_xpan_1）

2026-11-21 · 目标机 realme GT8 Pro（RMX5200 / lafa）· 参考：OPPO Find X10 Pro Max（PMX110）
状态：**素材与样式已找到并离线核对，未写代码、未上机**。

## 0. 一句话

原厂 XPAN 相框不是我们设计——OPPO 自己有一套现成样式 `hassel_style_xpan_1`（白底、上下宽边、左上机型+拍摄参数、右上 HASSELBLAD、左下 XPAN 字标），**素材和 JSON 都在本机相册 APK（17.10.7）里**。任务就是把它 1:1 搬到相机成片上，不重新设计。

![原厂同款效果](../artifacts/xpan/frame/mockups/F-factory-hassel_style_xpan_1-preview.jpg)

## 1. 已拿到的原厂素材（离线，已验证）

| 内容 | 来源 | 备注 |
|---|---|---|
| 样式定义 | 相册 APK：`assets/watermark_master_styles/hassel_style_xpan_1.json`（7,666 B） | 已存 [artifacts/xpan/frame/factory/hassel_style_xpan_1.json](../artifacts/xpan/frame/factory/hassel_style_xpan_1.json) |
| XPAN 字标 | 相册 APK drawable `xpan_watermark_dark`（345×140 webp，APK 内实际文件名 `res/B5n.webp`） | 已转 PNG：[xpan_watermark_dark.png](../artifacts/xpan/frame/factory/xpan_watermark_dark.png) |
| HASSELBLAD 字标 | drawable `hasselblad_watermark_dark`（1475×118 webp，APK 内 `res/-J_.webp`） | [hasselblad_watermark_dark.png](../artifacts/xpan/frame/factory/hasselblad_watermark_dark.png) |

**版本吻合**：素材来自 `artifacts/gallery.apk` = `com.coloros.gallery3d` 17.10.7，和手机上相册版本一致（HANDOFF §2）。相机 APK（7.006.120 与 X10 7.013.51）**都没有**这两张图。

## 2. 原厂样式参数（照抄，别改）

- `baseImageSize = 291`；`size = {left:15, right:15, top:95, bottom:95}`；`imageOffset = {15, 95}`；`background = {backgroundType:0, color:#FFFFFF}`。
- 画布换算：每边像素 = `margin × min(宽,高) / baseImageSize`，结果向上取**奇数**（`MasterWatermarkElementProcessor.dp2Pixel`、`MasterWatermarkCreator.calculateFinalSize`）。
  XPAN 内容 7872×2912 时：左右 ≈151 px、上下 ≈951 px → **成片约 8174×4814**。
- 三组元素：
  - 左下 `xpan_watermark_dark`：86×35 单位，`leftVerticalCenter`、leftMargin 25.5；
  - 右上 `hasselblad_watermark_dark`：184.28×14.65（另有 `xpanWidth/xpanHeight` 184.28/14.65），`rightVerticalCenter`、rightMargin 26、topMargin 4.58；
  - 左上文字组：机型（`textSource:0`，19.53 单位，#000000，weight 500）+ 拍摄参数（`textSource:1`，13.97 单位，#99000000，topMargin −3），leftMargin 24；字体 `AvenirNext.zip`（远程 URL、fontType 2）。
- 生效条件写死在样式里：元素带 `isXpanImage:true`，`xpanMinScale 2.65 / xpanMaxScale 2.75`（XPAN 比例 2.703 正好落在区间）；`processImage` 里有一段对 xpan 图的比例/来源判断，比例不符会直接 return（不画）。

## 3. 关键未知（必须先用最小实验确认）

1. **相册里能不能直接选**：按 `XpanWatermarkIsolation` 的注释，XPAN 样式是"在相册编辑器里、XPan 模式下"选进共享水印槽的。**先让 Zeku 试**：进 XPAN → 拍/开一张 → 相册编辑 → 水印 → 看有没有"哈苏 XPAN / 边框"样式；有就直接选，选完回相机拍一张，看是否变成白框。**这是零代码路径，优先。**
2. **相机怎么拿图**：`processImage` 里 `bitmapSourceType` 0 → `Resources.getIdentifier(name,"drawable",pkg)`（相机 APK 里没有这两张图 → 拿不到）；3 → 从 `files/photo_watermark/<styleId>/<resName>` 读文件（POP 的 pld 用的就是 3）。**大概率要把 JSON 里的 0 改成 3**，并把 PNG 放进样式目录；文件名用 `bitmapResName`（不带扩展名时按原样拼路径，需实测补 `.png`）。
3. **画布尺寸听谁的**：当前 XPAN 出片带高 488（realme 品牌样式的 60 单位按 360 基数算 ≈485），不是样式里写的 95/291 → 说明 XPAN 这条可能另有 `com.oplus.xpan.hswatermark.height` 之类的控制。实验里同时看日志 `mXpanHsWatermarkHeight`、`calculateFinalSize`、`watermark size not valid`。
4. **字体**：AvenirNext 是远程字体（fontType 2），没网/没下载时文字可能不画或回退。实验里看文字是否出现，缺字就先只做框+字标，文字后补。

## 4. 执行顺序（每步只改一项，上机留证据）

| 步 | 做什么 | 通过标准 | 失败说明 |
|---|---|---|---|
| M0 | 只读：`tools/phone.sh status`、模块版本、当前水印样式目录、XML 偏好；备份 `files/photo_watermark/realme_brand_imprint_inspirationPhoto_1` | 基线记录完整 | — |
| M1 | **零代码**：让 Zeku 在相册编辑器里试选 XPAN 样式，回相机拍一张 | 出白框、约 8174×4814 | 相册没这个入口 → 走 M2 |
| M2 | 把原厂 JSON + 两张 PNG 放进 `/data/user/0/com.oplus.camera/files/photo_watermark/hassel_style_xpan_1/`，JSON 里 `bitmapSourceType` 0→3、`bitmap`/`bitmapResName` 指向文件名，手动把样式槽（`pref_ai_master_watermark_photo_style_id` + open + capture switch）指向它，拍一张 | 白框出现 | 图仍不出来 → 看日志定位是 getIdentifier 还是文件路径问题 |
| M3 | 用模块把 M2 自动化：只在 XPAN 进入时切样式槽、离开恢复（复用 `XpanWatermarkIsolation` 的 slot 备份/恢复），默认关 + marker | 自动化等价 M2 | 槽位互串 → 检查 backup 键与样式目录备份 |
| M4 | 竖拍 2912×7872 验一遍（框在上下还是四周，按原厂 JSON 的 direction 行为） | 与横拍同款 | 竖拍异常 → 记录并只放开横拍 |
| M5 | 收尾：普通/大师/POP/GR 回归，清调试注入，写 HANDOFF | 回归无变化 | — |

- 每步失败立刻还原（样式目录删掉 + 槽位恢复）；不要叠改。
- 日志关键字：`MasterWatermarkElementProcessor`、`bitmapSourceType`、`readImageFromProvider`、`calculateFinalSize`、`createWatermarkBitmapHold`、`WatermarkStyles.load`、`watermark size not valid`、`mXpanHsWatermarkHeight`。

## 5. 护栏

- **只影响 XPAN**：marker + 模式判断；默认关；普通照片/大师/POP/GR 的水印与尺寸不能变。
- 不在相机 App 里自建 UI（AGENTS.md §6）；只动原厂水印样式链路。
- 不碰：POP 三件套挂载、已验收功能、系统分区；不删相机数据（只增删 `files/photo_watermark/<新样式>`）。
- 上机走 `tools/phone.sh` 租约；代码用独立工作树（`tools/wt.sh add xpanframe`，从 `main` 起）。
- 停止条件：相机服务重启、黑/白片、其它模式水印回归、连续两次 `watermark size not valid` → 停手回滚并写 HANDOFF。

## 6. 验收

1. XPAN 横拍：白框 + 左上机型/参数 + 右上 HASSELBLAD + 左下 XPAN 字标，尺寸 ≈8174×4814（或按实测的原厂值），画面不裁不拉伸。
2. 竖拍：同款边框方向正确。
3. 相册打开/缩放正常；水印参数仍在 JPEG 里可再编辑。
4. 普通照片、大师、POP、GR 各拍一张：水印与尺寸不变。
5. 关开关后 XPAN 回到当前状态；无服务重启/闪退；租约归还；HANDOFF 记录。

## 7. 素材与代码位置

- 原厂样式与素材：[artifacts/xpan/frame/factory/](../artifacts/xpan/frame/factory/)（JSON + 两张 PNG；PNG 不进 git，按 §1 从 `artifacts/gallery.apk` 重新导出）
- 效果预览：[F-factory-hassel_style_xpan_1-preview.jpg](../artifacts/xpan/frame/mockups/F-factory-hassel_style_xpan_1-preview.jpg)
- 水印机制取证：[artifacts/xpan/watermark/xpan-watermark-evidence.md](../artifacts/xpan/watermark/xpan-watermark-evidence.md)
- 代码：`XpanWatermarkIsolation`（水印槽 + `WatermarkStyles.load` 钩子）、`XpanRawPipeline`（APS 算法集，含 `aps_algo_watermark`）、`MasterWatermarkCreator`、`MasterWatermarkElementProcessor.processImage/readImageFromProvider/dp2Pixel`、`MasterWatermarkJsonReader.getTargetDir`

## 8. 明确不做

- 不做自研相框（之前那三版 A/B/C 是我自己画的设计稿，作废，别用）。
- 不改分辨率/裁切/取景；只加水印框。
- 不做实况视频画框（首版只静态 JPEG；原厂样式里 `videoDisplayRect` 相关另议）。
