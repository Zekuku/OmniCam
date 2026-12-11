# 交接给新窗口：XPAN 成片偏紫（绿通道缺失）

> 2026-12-01 22:00，由 XPAN/大师窗口（第 268–269 轮）转交。目标：查清并修掉 XPAN 模式**成片**偏品红/紫。
> 一句话现状：XPAN 预览是暖调（正常），但**成片**绿通道比红低 ~30、蓝比绿高 ~15%，整张偏紫；同一场景普通 1× 成片颜色正常。

## 0. 环境与当前状态（先看，别重装）

- 工作区：`~/OmniCam`，分支 `main`，最近提交 `4cf38d6`（含第 268/269 轮）。
- 手机：realme GT8 Pro（RMX5200，lafa），root + LSPosed（模块包名 `local.zk.camera`），相机 7.006.120。
- 手机上装的包：`lafa-port/app/build/outputs/apk/debug/app-debug.apk`，**sha256 `772215c9…`**（21:19 装，含第 268、269 轮改动）。
- 设置镜像（hook 读这个）：`/data/misc/apexdata/2be53315-762d-499f-9476-10e2516088ea/prefs/local.zk.camera/module_settings.xml`
  - 当前：`master_mode_unlock=false`（大师关）、`xpan_mode=true`（XPAN 开）。
- 模块：Hydrogen 1.1.2，设备目录 `/data/adb/modules/lafa_look`（仓库副本 `module/lafa_look/`）。
  - 当前 `master_applied=off`：6 个 LMT 槽（`/odm/etc/camera/basictone/lmt/LMTLut0..5`）挂的是**原厂表**。
  - `config/palette_on` 存在 → 调色盘链开着（会挂 79 MB 的 `libAlgoInterface.so` + `oplus_camera_config` 等）。
- 相机当前没开；最后模式 `highPixel`。租约：`tools/phone.sh acquire --purpose "…"` / `release`。

## 1. 已确认事实（**不要重复验证**）

| 项 | 数值/结论 |
|---|---|
| XPAN 成片尺寸 | 2912×7872（65:24），HEIC |
| XPAN 成片通道均值 | R≈135.8 / G≈105.2 / B≈125.3，R/G≈1.26、G/B≈0.86（**绿缺失=品红**） |
| 重复性 | 21:39、21:46、21:47 三批共 5 张，全部同样的品红 |
| MakerNote | fType 60、hdrStat 2、lightUp 0、cvtm 16（HDR 变换跑过，不是暗片那条） |
| 同场景 1× 普通照片 | R≈107.9 / G≈102.7 / B≈91.4（正常暖调） |
| XPAN **预览** | 同一台机器截图量得 R/G≈1.19、G/B≈1.15（暖，但**不偏紫**）→ 问题在**成片/编码链**，不是预览 LUT |
| 大师开关 A/B | `master_mode_unlock=true`（大师开）时拍 XPAN，**照样偏紫**；`false` 时也偏紫 → **不是**第 268 轮 `la.l0.W()` 那道闸门 |
| 与 XPAN HDR 指令补丁的关系 | 已把补丁作用域改成「进 XPAN 才打、离开还原」（第 269 轮）；XPAN 内补丁是打上的（日志 9 条 `PATCHED`）；但**打补丁的时机变了**，见 §3 假设 1 |

## 2. 关键背景：这张图是怎么来的

- 第 120–121 轮验收过 XPAN 的**相框/显影实况/全焦段出片**，但**没有做过颜色数值验收**——偏紫可能是长期存在、最近才被注意到，也可能是第 269 轮引入。基线未知，先别预设。
- 第 269 轮把 9 处 `libAlgoInterface.so` 指令补丁从「库加载时一次性打」改成「`LiveMode` 发布 `xpan` 时打、离开还原」（`lafa-port/app/src/main/cpp/natural_mode.cpp` 的 `installXpanHdrTransform/setXpanHdrTransform`、`XpanHdrGate.java`）。
  - 补丁内容包括：`hdrTransformRegister(+0xd9c)` 清 odtOnly 的 bit34、`hdrTransformProcessSrc/ProcessFinal/RefProcess` 的 GammaEnable、`hybridRaw*` 的 nonProf、`doBasicToneProcessV1` 的 emCamMode/algo84。
  - **odtOnly/GammaEnable 直接决定色彩变换走哪条分支**，所以「补丁晚打」完全可能让 XPAN 会话用错色彩路径 → 品红。这是头号嫌疑。
- XPAN 与大师共用 CombineLut 的 6 个 LMT 槽（第 46 轮结论）：模块 `service.sh` 的 `master_want()` 现在是「`files/jiege/master_mode` 存在 **且** live_mode ∈ {professional,xpan} 才 on」。
  - 大师关着 → marker 不存在 → XPAN 也拿**原厂表**。第 46 轮修的是预览亮度（`master64_luma.lmt` 主要是亮度曲线，chroma 只能吃到 1.18×），**理论上解释不了 30 点的绿缺失**，但先 A/B 排除。
- 调色盘链会替换 `libAlgoInterface.so`（79 MB，X9U 版）并挂 `oplus_camera_config` / `oplus_camera_algo_switch_config` / `oplus_camera_preview_decision_config.json`。这些是**进程级**的，XPAN 也会受影响，见 §3 假设 3。

## 3. 假设与验证顺序（一次一个变量，改完上机量）

### 假设 1（首选）：补丁打晚了，XPAN 会话/决策已按未打补丁的代码配好
**验证**：加一个临时 marker（例如 `files/jiege/xpan_hdr_at_load`），在 `installXpanHdrTransform(handle)` 里若 marker 存在就**立刻 apply**（模拟第 269 轮之前的加载时打补丁），`XpanHdrGate.reset()` 不要把它清掉。装包后：重启相机 → 进 XPAN → 拍 2 张 → 等 20 s → 拉取量 RGB。
- 若**不紫** → 确认是时机问题：修法是把「补丁生效」前移到会话创建之前（例如相机以 XPAN 启动时在 `installXpanHdrTransform` 里直接 apply；或 `XpanHdrGate` 在模式恢复前就置位）。
- 若仍紫 → 排除，进入假设 2。

### 假设 2：LMT 槽用错（原厂表 vs master64_luma）
**验证**：改 `module/lafa_look/service.sh` 的 `master_want()`——`live_mode=xpan` 且 `config/xpan` 存在时返回 `on`（不管大师 marker）；push 脚本到 `/data/adb/modules/lafa_look/service.sh`，等守护进程重挂（或重启手机/手动 `sh bin/master_lmt.sh on`），确认 `master_applied=on` 后拍 XPAN 对比。
- 若颜色变好 → 把该逻辑固化（XPAN 也需要 master 表），并回归普通照片/大师。

### 假设 3：调色盘链的 `libAlgoInterface.so` 改了 XPAN 的色彩实现
**验证**：`touch /data/adb/modules/lafa_look/config/palette_off`（或删 `palette_on`），重启相机（palette 会懒卸载并换回原厂库，必要时重启一次），拍 XPAN 对比。
- 若正常 → 问题在调色盘链的库/配置，需要给 XPAN 单独走原厂库或在色链里补 XPAN 分支。

### 假设 4：成片编码/色彩空间（ODT / ICC / 色域标记）
**验证**：把一张 XPAN 成片和一张普通 1× 成片的 HEIC 容器信息、ICC/`colr`/`nclx` 标记、以及 APS 请求里的色彩相关 tag 拉出来对比（`artifacts/xpan` 里已有 `xindex.py`、`cfg/` 等现成材料）；确认 XPAN 成片是不是缺 ODT、或按 BT.2020/P3 编码却按 sRGB 解码。
- 这条最费时，放最后；如果 1–3 都排除再做。

## 4. 测量方法（必须按这个口径，否则数字不可信）

1. **等成片**：拍完等 **10–30 秒**，或用 `ls -l` 看文件大小稳定（XPAN 成片约 **780–880 KB**；普通 0.9× 临时片只有 ~250 KB，会被二次覆盖）。**拍完立刻拉会拿到临时片**，颜色/亮度都不对——本轮已经踩过这个坑。
2. 拉文件：`adb pull /sdcard/DCIM/Camera/IMGxxxx.heic /tmp/xp/`
3. 量颜色（PIL + pillow_heif）：
```python
from PIL import Image
import pillow_heif, numpy as np
pillow_heif.register_heif_opener()
im = Image.open(path).convert('RGB'); a = np.asarray(im).astype(np.float32)
print(im.size, a.mean(), a[...,0].mean(), a[...,1].mean(), a[...,2].mean())
```
   判据：G 明显低于 R 和 B（如 R=136 G=105 B=125）就是偏紫；正常参考 R≈108 G≈103 B≈91（同一盏灯、同一场景）。
4. 亮度/元数据：`python3 tools/dark09_measure.py --dir /tmp/xp`（输出 mean/fType/hdrStat/lightUp/cvtm/EXIF）。

## 5. 约束红线（和项目 AGENTS.md 一致）

- 不写 `/odm`；系统改动只走 KSU 模块 bind mount。
- 不动已验收路径：1× 真 25MP、3×/2.7×、0.9× 档本身、调色盘、POP、相册水印。
- 相机租约：`tools/phone.sh acquire --purpose "…"`，动完立刻 `release`；只读命令不用租约。
- 一次只改一个变量；每条结论要有上机证据（日志/截图/成片数值）；**每轮写 `docs/HANDOFF.md`** 并提交。
- marker / 临时探针默认关，收工清设备上的 marker 与 `/data/local/tmp` 的临时文件。
- 改代码前先看 `git status --short`（多窗口共用主树，别人的改动不要卷进来）。

## 6. 现成证据（直接用）

- 第 269 轮记录：`docs/HANDOFF.md` 第 269 轮（含 XPAN 补丁作用域改动与验证数据）。
- XPAN 偏紫实测：本轮 `artifacts/xpan-hdr-scope/`（截图 s3_xpan/s4_back、测量输出）与本轮 HANDOFF 更正段。
- XPAN 相关历史：`docs/HANDOFF.md` 第 120–121 轮（相框/显影实况）、第 46 轮附近（XPAN 与大师共用 LMT）、第 211 轮（回预览闪绿）。
- 工具：`tools/phone.sh`（租约/adb）、`tools/ui.py`（控件坐标）、`tools/dark09_measure.py`（成片度量）。

## 7. 验收标准

1. XPAN 成片（2912×7872）的 R/G、G/B 与同场景 1× 成片**同向且接近**（不再出现 G 比 R 低 25+ 的品红）；
2. 普通照片（1×、0.9×、3×）颜色与改动前一致（回归）；
3. XPAN 的相框、显影实况、全焦段出片不回退；
4. 改动默认安全可回滚（marker/开关），并写进 HANDOFF。
