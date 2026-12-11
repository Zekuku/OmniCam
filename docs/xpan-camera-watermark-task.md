# 任务书：相机水印设置页 · 哈苏专区里补出 XPAN 水印卡片

> 交接给新窗口用。开工前先读 [AGENTS.md](../AGENTS.md) 的 §0/§6/§7/§9，再读本文件。
> **状态（11-22 第 124 轮）：已做成并真机验收**。相机 XPAN → 设置 → 水印，HASSELBLAD 组已出现「XPAN · 宽幕人生」大卡片（标「使用中」），照片模式无卡片，相册编辑未受影响。改法与根因见 [HANDOFF 第 124 轮](HANDOFF.md) 与 `lafa-port/.../hook/gallery/XpanCameraWatermark.java`。
> 本文档以下内容保留为当时的问题描述与排查记录，不再更新。

## 1. 目标效果（Zeku 给的参考图，已存仓库）

参考图（原厂 Find X 系列实拍）：
- 相册编辑页：`artifacts/xpan/ref/gallery-xpan-ref.jpg`
- 相机水印设置页：`artifacts/xpan/ref/camera-xpan-ref.jpg`

行为定义（Zeku 原话归纳）：
1. **相册编辑**：XPAN 模式拍的照片 → 编辑 → 水印 → **HASSELBLAD 专区**里多出一个 XPAN 水印样式（排在首位）。
2. **相机**：相机处于 XPAN 模式 → 设置 → 水印 → **HASSELBLAD 分组**里多出一个 XPAN 卡片（大卡片、标「使用中」）。
3. XPAN 水印是**哈苏专区里的一个样式**，不是独立 tab；非 XPAN 场景不出现。

## 2. 已验证的部分（不要重做）

- **相册编辑侧已原生可用**：随便挑一张 XPAN 照片（如 `IMG20261121134613.jpg`）→ 编辑 → 水印，HASSELBLAD 组第一张就是 XPAN 样式，与参考图一致。实测截图：`artifacts/xpan/ref/` 下同批。
- **相机侧传参正确**：XPAN 模式下点设置→水印，日志为
  `editor opened: mode=xpan skill=oplus.watermark.camera capture=true`（探针已删）。
- **相册 APK 自带样式定义**：`assets/watermark_master_styles/hassel_style_xpan_1.json` 存在。
- 相机侧 `com.oplus.camera.util.Util.R0(Activity, modeName, Z, Z, String)` 构造相册编辑 Intent，`ai_master_watermark_mode_name` 取当前模式名（`xp/s0.Ra()`），XPAN 下就是 `xpan`。

## 3. 未完成

相机水印设置页（capture 模式）里，HASSELBLAD 分组**没有** XPAN 卡片。相册编辑侧是好的，说明差异在 capture 模式这条链路。

## 4. 已尝试且失败的方案（别重复）

都在 `WatermarkSeriesUnlock` 里试过、已回退：

| 尝试 | 结果 |
|---|---|
| hook `WatermarkCameraSection.U0()` / `WatermarkMasterSection.M0()` 返回 `Pair(true,true)` | 日志确认已安装，UI 无变化 |
| hook `WatermarkMasterVM.j0()` 返回 true | 已安装，UI 无变化 |
| hook `WatermarkMasterStyle$Companion.isHasselXPANFrame()` 返回 true | 已安装，UI 无变化 |
| 用 `am start` 带 extra 模拟相机入口验证 | **不要再用**：会留下未返回的 Activity，相机等结果导致整屏卡死 |

失败原因判断：这几处都是**读取点**，不是 capture 模式列表的**构建点**；也可能 capture 模式根本没走 `WatermarkMasterVM.L(Z)`。

## 5. 已查到的关键代码位置（相册 17.10.7，dex 文本索引在 `symbols_work/gal_txt/`）

- `WatermarkMasterVM.L(Z)`（classes10.txt，`53f90c`）：
  - 先 `getBuiltInHasselStyles(s0(), false)` 建哈苏基础列表；
  - 末尾（`53fab4`）再判：`j0() && isHasselXPANFrame(当前水印样式 id)` 才把 `M(Z)=getHasselXpanStyles()` 追加上去。
  - 也就是说：**原厂要求"当前水印槽里存的样式本身就是 XPAN"** 才列出 XPAN 样式。
- `WatermarkMasterStyle$Companion.getBuiltInHasselStyles(ZZ)`（classes2.txt，`5be334`）：第二个 boolean 控制是否并入 `getHasselXpanStyles()`（`5be364`）；`L()` 传的是 false。
- 相册编辑 Intent 的 extra 清单：`edit_skill=oplus.watermark.camera`、`ai_master_watermark_mode_name`、`ai_master_watermark_is_capture_mode`、`camera_watermark_photo_style_id`（相机把当前槽位样式 id 也传了）。
- `WatermarkCameraSection`（classes10.txt）里有 `camera_hassel_style_layout` / `camera_hassel_xpan_style_layout` 等布局，capture 模式的哈苏分组可能由这里直接取样式。

## 6. 下一步建议（按优先级）

1. **先定位 capture 模式的列表构建点**：在 `L(Z)`、`getBuiltInHasselStyles`、`WatermarkCameraSection` 的取数处加只读日志（打印当前 mode、样式 id 列表、是否走 L），用**真实相机入口**触发一次，确认 capture 模式走哪条路。**不要改 UI，只读**。
2. 找到构建点后，用"会话标志"方式（见下）条件性追加 XPAN 样式：`PhotoEditorActivity.onCreate` 读 `ai_master_watermark_mode_name`，等于 `xpan` 时置标志；在列表构建的 after 回调里把 `getHasselXpanStyles()` 的项补进哈苏组（去重）。
3. 若 capture 模式确实不走 VM：考虑 hook `WatermarkCameraSection` 的哈苏列表 adapter 数据源，或在 `getBuiltInHasselStyles` 的 after 里按会话标志追加（注意不要重复追加，L() 之后还会再 append 一次）。

会话标志参考实现（上一轮已写过、已回退，可照抄）：

```java
private static volatile boolean xpanSession;
// PhotoEditorActivity.onCreate(before): xpanSession = "xpan".equals(intent.getStringExtra("ai_master_watermark_mode_name"));
```

## 7. 操作纪律（血泪教训）

- **不要用 `am start` 模拟相机水印入口**。真实相机入口必须由 Zeku 点：相机 → XPAN 模式 → 设置 → 水印。
- 每次测试前先确认 XPAN 配置挂载在：`tools/xpan_mount.sh status`。**挂载丢了还进 XPAN，相机会整屏卡死**（预览正常、所有按钮无响应，force-stop 重启仍复现）。
- 卡死恢复：`tools/xpan_mount.sh on b2` → force-stop 相机 → 重开，相机会落回照片模式。详见 HANDOFF 第 109 轮。
- 手机租约：改相机/装包/点屏前 `tools/phone.sh acquire --purpose "..."`，干完立刻 `release`；只读命令免租约。
- 不要动 §9 清单；改`OmniCam-Muse/` 只读。
- 测完把相机留在**照片模式**，别留在 XPAN。

## 8. 当前环境状态（2026-11-22 12:15）

- 手机：装的是 main 树干净包（12:03 装，无探针）；相机=照片模式可用；XPAN 配置已 `xpan_mount.sh on b2` 挂上。
- 模式库：`mode_data.db` 里 `xpan` 被临时移到 `position_mode_panel`（可恢复；当初为了退出卡死做过，单独改它无效）。
- 代码：`WatermarkSeriesUnlock` 已回退到 HEAD，无未提交改动；`.gitignore` 的改动是别的窗口的。
- 其它窗口：`xpanframe` 在做 XPAN 相框/实况，动 `/odm` 挂载前先看 HANDOFF 与租约。

## 9. 相关文件

- 水印解锁主代码：`lafa-port/app/src/main/java/local/jiege/hook/gallery/WatermarkSeriesUnlock.java`
- XPAN 相框/隔离：`lafa-port/app/src/main/java/local/jiege/hook/watermark/XpanWatermarkIsolation.java`、`hook/xpan/`
- 参考截图：`artifacts/xpan/ref/`
- HANDOFF：第 105–109 轮（水印解锁、XPAN 相框显示实验与撤销、相机卡死恢复）
- 挂载工具：`tools/xpan_mount.sh`（on/off/status，b1/b2）
- XPAN 样式 JSON 样例：`artifacts/xpan/frame/factory/hassel_style_xpan_1.json`
