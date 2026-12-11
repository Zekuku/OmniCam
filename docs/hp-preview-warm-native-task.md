# 哈苏超清预览「偏暖两态跳变」· 原生侧取证任务书

> 写给接手的 AI 窗口。先读 `AGENTS.md`（铁律、§0 对齐、§6 一次一个变量、§9 不要碰、§10 汇报格式），
> 再读 `docs/HANDOFF.md` 的 `## 0. 一句话现状` 与**第 189、193、194、196 轮**（这段历史全部关于本问题）。
> Zeku 没有代码基础：汇报用中文、先说结论、少贴日志、给能看懂的截图/数字。

---

## 0. 一句话任务

**查清「哈苏超清（mode 24）取景器偏暖」在原生链路里的真正来源**：是预览在两套处理路径之间交替，
还是 AWB/传感器模式在两套估计之间切换。**查清之前不许改链路、不许再叠加补丁。**

---

## 1. 现象与已经确认的事实（别重复踩）

### 1.1 现象（Zeku 原话）
- 进哈苏超清，取景偶尔偏暖（灯发橙、暗部压），过一会儿或"开调色盘随便滑两下再重置"就变正常；
- 普通照片模式也偶发；触发条件不明（"不知道怎么又触发了"）。

### 1.2 已用逐帧量测确认（第 196 轮，证据在 `artifacts/palette-preview/`）
- 测量方法：**同一场景每秒截一张**，取预览区域（去掉上下 UI，约 y=420..1900）算均值 RGB 与 `R/B`。
- 哈苏超清取景在 **R/B≈1.09–1.14（正常）** 与 **R/B≈1.23–1.27（偏暖）** 两个状态之间跳变；
- **原厂行为**：冷启动进哈苏超清，第 1 秒偏暖，第 2–6 秒回到 1.12–1.14，之后偶发暖帧；
- **照片模式**同法采样稳定（1.145–1.175），没有这种跳变；
- ⚠️ 之前"一张开、一张关"的对比**全部被这个跳变污染**，第 189/193/194 轮的结论已作废（HANDOFF 有撤回记录）。

### 1.3 已经排除（不要重做）
| 假设 | 结果 | 证据 |
|---|---|---|
| 调色盘 0/0 的 LUT（SC16Lut4）有色偏 | 否，0/0 时 palette 分支本来就 bypass | `MergeLut only palette, but bypass due to 0!`（libCombineLut 字符串） |
| 把 `lmt/LMTPhotoLut0..3` 换恒等表 | 无关；只把 0/0 饱和度抬了 21% | 第 196 轮 A/B |
| `lmt/SCLut0..8` 是暖色来源 | 否（撤回过一次，重测仍否） | 第 194 轮补记二 |
| 改 `SimTool_Preview_Palette_Normal.ini` / `SimTool_Palette_Photo_Normal.ini` 的 switch 段 | 20 秒内成对 A/B 只差 ~2/255 | 第 196 轮 |
| 换模式强制重跑 `CombineLutHelper.init` | **反而有害**：把偶发变成持续 1.06↔1.26 跳变 | 第 196 轮 |
| 调色盘开/关、点重置 | 不是原因；"重置后正常"是等到了状态收敛 | 第 196 轮 |

### 1.4 目前代码状态（重要）
主树 HEAD = `47015ae`。手机上装的 APK sha256 `e3a9b2a9…`（2026-11-28 22:28 装），含以下 hook，**全部默认关**：
| 类 | marker（存在才启用） | 作用 |
|---|---|---|
| `hook/palette/PreviewLutModeRefresh` | `files/jiege/lut_mode_refresh_on` | 换模式时让 `Lut3d` 缓存失效（强制重跑 f() 的分支已删） |
| `hook/palette/PalettePreviewTables` | `files/jiege/palette_preview_tables_on` | 预览 init 的 lmt 目录换成私有副本（palette.sh 已不再 stage） |
| `hook/palette/PalettePreviewGate` | `files/jiege/palette_gate_on` | 值全 0 时让 `g(mode)` 返回 false（**已知拖值会崩，别开**） |
| `hook/palette/CombineLutProbe` | `files/jiege/combine_lut_probe` | 打印 `CombineLutHelper.init/process` 与 `Lut3dDataManager.f` 的实参 |

**接手第一件事：确认手机上的 APK 与主树一致**（`tools/phone.sh status` 的 sha256 vs `sha256sum lafa-port/app/build/outputs/apk/debug/app-debug.apk`）。
**任何新探针都必须在 marker 后面、默认关；收工前删 marker 并在 HANDOFF 记明。**

---

## 2. 要验证的假设（按顺序，一次一个）

### H1（首选）：预览在两套流之间交替
哈苏超清可能同时存在「高像素/remosaic 预览流」与「常规 binned 预览流」，或 12MP/50MP 预览切换，
两条链路的色彩处理不同 → 取景在两者之间交替出现暖/正常。
**判据**：暖帧时刻的日志里应出现与另一态不同的 `sensorMode / streamConfig / remosaic / pictureSize` 等字段。

### H2：AWB 在混合光源下两套估计之间切换
场景是室内暖灯 + 屏幕冷光，AWB 可能在两套 gain 之间来回。
**判据**：暖帧对应 `AWB gain`（r/g 比）显著不同；关掉 AWB 自适应（或固定白平衡）后跳变消失。

### H3：BasicTone / palette 标志按帧变化
`params->palette` / `iPaletteFlag` / `Using_PalettePath` 在某些帧被打开，套用了 capture 级表。
**判据**：暖帧对应 `paletteFlag=1` 或 `Using_PalettePath` 变化（注意 0/0 时 palette 分支会 bypass，别只看这个）。

> 三选一的顺序建议：先把 H1/H2 用**只读日志**判掉（成本最低），再动 H3 的 native 探针。

---

## 3. 现成工具与命令

### 3.1 租约（多窗口共用一台手机）
```bash
tools/phone.sh status                                  # 只读
tools/phone.sh acquire --purpose "HP预览暖色原生取证"    # 动相机前必须
tools/phone.sh force-stop                              # 停相机（需租约）
tools/phone.sh release                                 # 干完立刻还
```
**绝不直接 adb force-stop 抢前台。**

### 3.2 进模式（不要滑模式栏）
```bash
tools/phone.sh adb shell 'am start -a com.oplus.camera.action.SHORTCUT_TYPE_MENU \
  -n com.oplus.camera/com.oplus.camera.Camera --ei mode 24 --ez rear true --ez front false'
```
本机实测 mode ID：照片 0 / 夜景 1 / 人像 2 / 大师 4 / 视频 6 / 风光 30 / GR 32 / 哈苏超清 24 / XPAN 21 / POP 34。

### 3.3 逐帧采样（本问题的标准量法，务必照做）
```bash
tools/phone.sh acquire --purpose "逐帧采样"
tools/phone.sh force-stop; sleep 1
# 进目标模式后立刻开始，每秒一张
tools/phone.sh adb shell 'am start ... --ei mode 24 ...' >/dev/null 2>&1
for i in $(seq 1 12); do tools/phone.sh shot artifacts/hp-warm/run1_s$i.png >/dev/null 2>&1; sleep 1; done
tools/phone.sh force-stop; tools/phone.sh release
```
量测脚本（R/B 与饱和度，**固定裁剪区**）：
```python
from PIL import Image; import numpy as np
def st(p):
    im=np.asarray(Image.open(p).convert('RGB'),dtype=np.float32)
    A=im[420:1900,0:1387]; m=A.mean(2)<245
    r,g,b=[float(A[...,c][m].mean()) for c in range(3)]
    return round(r,1),round(g,1),round(b,1),round(r/max(b,1),3)
```
**判读规则**：`R/B ≥ 1.22` 记为暖帧，`1.09–1.16` 记为正常帧；第 1 帧常是过渡/黑帧，**不要拿它当基线**。

### 3.4 现有探针（marker 开）
```bash
# 打印 init/process/f 的实参（日志 tag: CombineLutProbe）
tools/phone.sh adb shell "su -c 'echo 1 > /data/user/0/com.oplus.camera/files/jiege/combine_lut_probe'"
tools/phone.sh adb shell "su -c 'chown 10195:10195 /data/user/0/com.oplus.camera/files/jiege/combine_lut_probe'"
# 读
L=$(tools/phone.sh adb shell "su -c 'ls -t /data/adb/lspd/log/modules_*.log | head -1'" | tr -d '\r')
tools/phone.sh adb shell "su -c 'grep -a CombineLutProbe $L | tail -40'"
```
已知输出形态：
- `f(1,2,highPixel) M=… O=… P=…`，`f -> true`
- `init(6): /odm/etc/camera/basictone/lmt | …/odt | …/setting | 1 | 2 | …/palette`（palette 路径）
- `init(5)`（非 palette 路径）
- `process(9): 0 | 0 | 0 | 0 | 0.0 | 0.0 | 0.0 | [Ljava.lang.String;@… | [64]`（末位 64 = lutSize）

---

## 4. 原生侧取证怎么做（按 H1/H2 的顺序）

### 4.1 先做只读日志（不写代码，成本最低）
1. `logcat -c` 后进哈苏超清，逐帧截图，同时在后台抓：
   ```bash
   tools/phone.sh adb logcat -v time > /tmp/hp_warm_logcat.txt &
   ```
   （流式 logcat **不要**走 phone.sh，会占锁；直连 adb 或用后台 job。）
2. 抓取关键词：`AWB|awb|white.?balance|sensorMode|SensorMode|remosaic|Remosaic|streamConfig|pictureSize|paletteFlag|Using_PalettePath|BasicTone|APS`。
3. **把暖帧时间戳与日志对齐**（截图文件名带秒即可），列出「暖帧时刻独有的日志行」。
   - 若暖帧对应同一条日志反复出现两次不同取值 → H1/H2 成立，继续定位是哪一方；
   - 若暖帧时刻无任何日志差异 → 说明是纯图像域（H3 或 LUT 侧），转 4.2。

### 4.2 需要 native 侧时
- **优先 REA MCP**（`mcp__rea__*`，先加载 skill `reverse-engineer-anything`）；**一次只跑一个重任务，禁止并发**（并发会吃光内存导致 WSL 崩）。
- 目标文件：`/my_product/lib64/libCombineLut.so`（预览色调合成，含 `PaletteSCLutMalloc`/`MergeLutTet`/`SimTool_Preview_Palette_Normal.ini`）；
  `/odm/lib64/libBasicTonePhoto*.so`（成片 BasicTone / X9-X10 路由）；`/odm/lib64/libAlgoInterface.so`（APS 参数下发）。
- 只读地把 so pull 到 `artifacts/hp-warm/` 再分析；**不要替换 /odm 下的库做实验**（成片链路要它）。
- 想加 native 探针：**只允许在 shim 位置**（`libBasicTonePhoto.so` 已被我们的 `tone_route.c` 替换），并且 marker 默认关。

### 4.3 需要 App 侧探针时
- 参照 `lafa-port/app/src/main/java/local/jiege/hook/palette/CombineLutProbe.java` 的写法：hook 全部重载、**带序号、不去重**（去重会漏掉重复 init，第 196 轮踩过）。
- 编译/装机走 skill `omnicam-build-install`；装完必须 force-stop 再开相机。

---

## 5. 可接受的结论形态

**必须能回答**：暖帧出现的**触发条件**是什么，对应链路的哪一步；
- 若 H1：是哪个流/模式在交替（给出日志字段与取值）；
- 若 H2：AWB 两套 gain 的来源（给出 gain 数值与切换条件）；
- 若 H3：哪个标志位/表被换（给出行号/符号/地址与证据）。

**不允许**用"改了 X 之后看起来好了"结案——本问题会自己收敛，必须给出**可重复的逐帧对照**（暖帧/正常帧各 ≥3 帧，且两组有明确日志差异）。

---

## 6. 收工要求（缺一不算完）

1. 证据放 `artifacts/hp-warm/`（逐帧截图 + 日志片段 + 量测表格），**结论回写 `docs/HANDOFF.md` 新一轮**（现象/根因/证据/改法/验证/设备状态）；
2. marker 全删、临时探针默认关、`/data/local/tmp` 只留必须项；
3. 相机 force-stop、`tools/phone.sh release`；
4. 若改了代码：编译 → 装机 → 冷启动验证 → 提交（备注写现象/根因/改法/验证）。

---

## 7. 现状快照（2026-11-28 22:40）

- 主树 HEAD `47015ae`；工作树干净（除 `docs/agent-playbook.md` 等他人改动）。
- 手机：APK `e3a9b2a9…`（含第 196 轮全部 hook，均默认关）；调色盘 **on**（`palette_applied` 有值、shim `e9cca7…`、两处 palette tag=1）；
  预览私有表目录已删（`palette_preview` 不再生成）；无实验 marker；相机已停、租约已还。
- 已作废结论（**别再引用**）：第 189 轮"0/0 门控"、第 193 轮"独立预览表修好 0/0"、第 194 轮"强制重跑 init 修好换模式"、第 194 轮补记一"SCLut 无关"（其测法不成立，后被补记二推翻再确认）。
