# 任务书：哈苏超清真 50MP（21mm / 65mm 强制 fType=60；6× 尝试真高像素）

> 交给新窗口执行。开工先按 AGENTS.md 走：读 AGENTS.md → `git status --short` → `docs/HANDOFF.md` §0 与第 215、216 轮 → `tools/phone.sh status`。
> 本任务书里标「已查实」的都是当轮用真机样张核过的，可以直接引用；标「未知」的必须自己验，别靠推断下结论。

## 0. 一句话

哈苏超清现在**有时出真 50MP（fType 60，真 remosaic），有时出假 50MP（fType 63，12.5MP 分箱 + AI 放大）**，而且没规律地按场景切换。
本任务做两件事：**①让 21mm（主摄）和 65mm（长焦光学）稳定走 fType=60；②6× 尝试用长焦 200MP 传感器做出真 50MP。**

**2× 明确不动**：Zeku 2026-11-30 拍板，允许 2× 继续用 **9.6MP 源放大**（保留现在 48mm 的取景），不为了让 2× 凑 12MP 去改取景。其它焦段允许继续走 63。

## 1. 已查实（2026-11-30，真机样张，不要重做）

### 1.1 真假 50MP 的两条判据（**本任务所有验收都用它们**）

| 判据 | 真（fType 60） | 假（fType 63） |
|---|---|---|
| MakerNote（EXIF tag 37500） | `fType=60` + `bkMode=35` | `fType=63` + `bkMode=28` |
| 边缘能量往返保留率（6144→3072→6144） | **12.6% / 19.4%**（高频掉得多） | **63.2% / 67.6%**（高频是插值造的，往返几乎不掉） |

- 判据 1 来自第 43 轮，本次复核一致；判据 2 本轮新增，两档拉得很开。
- 现成脚本：`artifacts/25mp-zoom-q0/round215/{makernote.py,ftype_scan.py,edge_retention.py}`，直接拿来用。
- **只看尺寸 6144×8192 判断真假＝错的**，两种都会出这个尺寸。
- **别用 `algo` 列表里的 `45` 判断真假**：45 在普通 12MP 成片和 6× 的假 50MP 里都会出现，不具特异性。只认 `fType` + `bkMode`，再用边缘保留率交叉验证。

### 1.2 本轮实测（同一场景、同一台机器）

| 时间 | 镜头 | 输出 | fType | DZ | ISO | 判定 |
|---|---|---|---|---|---|---|
| 14:33 | 主摄 21mm | 6144×8192 | **60** | 1.1429 | 1600 | 真 |
| 16:07 | 长焦 65mm | 6144×8192 | **60** | 1.0 | 3200 | 真 |
| 16:25 / 16:30 / 16:34 | 主摄 21mm | 6144×8192 | 63 | 1.0 | 500 | 假 |

- 已排除嫌疑：`unlock25mp` 的决策配置 staging（删 `files/jiege/unlock25mp/enabled` 重启相机后仍是 63）。
- **未证假设**：HQRAW 节点要求 `currentdrcGain < 4.0`；今天真的两张都是较暗场景（ISO 1600/3200），假的都是亮场景（ISO 500，画面里有亮屏）。下一步第一件事就是验它。

### 1.3 2× / 6× 的现状（**2× 已接受、不再改；6× 是本次要救的**）

| 焦段 | 输出 | fType | 数码变焦 | 镜头 | 传感器真正用到的面积 |
|---|---|---|---|---|---|
| 2×（48mm） | 6144×9216 | **63** | 2.2857 | 主摄 | **9.6 MP** |
| 6×（144mm） | 6144×9216 | **63** | 2.2187 | 长焦 | **10.2 MP** |

样张在 `artifacts/zoom5/round10/`（154631 / 154227 / 154637）。

### 1.4 物理约束（**决定了什么能做、什么做不了**）

- 主摄：满幅 **8192×6144 = 50.3MP**，等效 21mm。
  - 48mm（2×）= 裁 2.2857× → **最多 9.6MP**。想在这个焦段拿到 12MP，**物理上不可能**。
  - 42.5mm = 裁 2.02× → 12.3MP；**要 12MP 就必须把 2× 的取景放宽约 12%** —— Zeku 2026-11-30 已否决（宁可保留 48mm 取景 + 9.6MP），所以 **2× 不在这任务范围内**。
- 长焦：满幅 **16384×12288 = 200MP**，等效 65mm；现在的 50MP 是 2×2 合并的 8192×6144。
  - 144mm（6×）= 裁 2.2187×：用 8192×6144 读出 → 只有 10.2MP（**这就是现在的样子**）；用 **16384×12288 读出 → 40.9MP**。
  - **6× 想做真 50MP，唯一的路子是把 6× 的采集改成 200MP 读出再裁**，这条是本任务最大的一块肉。
- 超广 4096×3072（12.6MP），本任务不碰。

### 1.5 现有补丁通道（**本任务直接复用，不要另造**）

- 决策配置 `/odm/etc/camera/config/oplus_camera_preview_decision_config.json` 是密文；`libAlgoProcess.so` 的 `apsDecryptBuff` 解密后，我们的 native 钩子**就地改缓冲区**。
- 入口：`lafa-port/app/src/main/cpp/natural_mode.cpp:867-870` 依次调用
  `injectHasselbladTags / patchApsBracket / patchApsEvList / patchApsHqrawLive`（实现在 `hasselblad_tags.cpp`）。
- 手法：先压掉 JSON 里字符串外的空白腾出空间 → 改/插内容 → 补空格到原长度。**缓冲区长度不能变**。
- 开关靠 marker（都在 `/data/user/0/com.oplus.camera/files/jiege/`）：`hasselblad_hp`（模式开关，Java 侧 `HasselbladHighPixel` 维护）、`hp_aps_nonzl`、`hp_aps_ev`、`hp_aps_nohqraw`。
- **注意**：`hp_aps_nohqraw` 现在的作用是「实况开着时让 HQRAW 不成立」，是为了修黑封面；改条件时别把它拆了。

### 1.6 HQRAW 节点的完整条件（**要放宽的就是这里**）

节点 `ALGO_HYBRIDRAW_MASTER_HQRAW`（`multiAlgo.algo` 里按 `mode` 找，别写死下标）：

```
and:
  or:
    eq  raw_value == "hq_raw"
    eq1 raw_value == "jpg_max"
    eq2 captureMode == "APS_CAPMODE_XPAN_PARALLEL"
    and:
      or2: captureMode == "APS_CAPMODE_AI_HIGH_PIXEL"
           (或 captureMode == AISCENERY 且 aiSceneryHighPixel ∈ {50,200})
      lt  currentdrcGain < 4.0          ← 主要嫌疑
      or:
        and2: logicCameraId == 2 且 (elt fwkLuxIdx ≤ 300 或 lt fwkDrcIso < 2000)
        and:  logicCameraId == 4 且 (elt fwkLuxIdx ≤ 320 或 lt fwkDrcIso < 3200)
  not_eq logicCameraId != 3
```

- `logicCameraId`：2 = 主摄，4 = 长焦，3 = 超广（已被排除）。**说明主摄和长焦本来就是 HQRAW 的合法目标，只是被门槛挡住。**
- 放宽方式：**等长或变长的数字替换**（缓冲区有空白余量），例如 `4.0`→`99`、`300`→`999`、`320`→`999`、`2000`→`9999`、`3200`→`9999`。
- **务必只在该节点的子串范围内替换**——同一份配置里 `currentdrcGain`、`fwkDrcIso` 在别的节点也出现。

## 2. 目标（按优先级，能全做最好，做不完按顺序保）

- **G1（必做）**：哈苏超清 **21mm（0.9×/1× 主摄全幅）和 65mm（2.7× 长焦光学）** 稳定 fType=60。
- **G2（不做，已拍板）**：2× **保持现状** —— 6144×9216、9.6MP 源放大、48mm 取景。**不许为了凑 12MP 去放宽取景。**
- **G3**：哈苏超清 **6×** 尝试用长焦 **200MP 读出**裁出真正的高像素（理论 40.9MP）；做不到则退到 **≥12MP 源**放大。
  - **注意物理约束**：144mm 下用 50MP 读出面裁只剩约 10.2MP，**12MP 兜底同样要靠更大的读出面**。若 200MP 不可请求，6× 就只能保持现在的 10.2MP —— 如实记录，别硬凑。
- 其它焦段（0.6×、0.9×以下、3× 等）**允许继续 63**，不在本任务范围。

## 3. 必须先回答的问题（按顺序，最小实验优先）

- **U0（30 分钟，最优先）**：亮场为什么会掉到 63？
  同一场景**把光调暗**（关掉显示器/挡住窗户）再拍一张，看 fType 是否回到 60。
  - 回到 60 → 假设成立（drcGain 是主因），G1 的补丁方向明确。
  - 仍是 63 → 说明另有原因（焦段？captureMode？实况？），继续二分：换焦段、确实况、换镜头。
- **U1**：强推 HQRAW 在亮场会不会**黑片/高光死白**？（第 43 轮有过 6144×8192 全零的先例，mean 0.0）
  判据：成片 mean 不能接近 0；高光不能整片焊死；相机不能崩。
- ~~**U2（决策点 D2）**：2× 要 12MP 就必须放宽取景（48mm→约 42.5mm）~~ → **已关闭**：Zeku 2026-11-30 决定 2× 保留现状（9.6MP 放大、48mm 取景），不为凑 12MP 改取景。执行窗口不要再动这条。
- **U3**：6× 能不能请求 200MP 读出？`com.oplus.200m.supported.picturesize=16384x12288` 存在，200MP 模式在本机可用（第 183 轮实测能出 16384×12288）；但 200MP 是 7fps 单帧路径，APS 计划、bracketMode、输出尺寸都要跟着改，**先只做读取面验证，别一上来改整条链**。

## 4. 路线（每次只改一个变量，改完 force-stop 再验）

1. **U0 对照实验**（只读 + 两张样张，不改代码）。
2. **G1 强制 HQRAW**：新增 marker `hp_force_hqraw`（默认关）+ 设置页开关「强制真 50MP」，native 侧放宽 §1.6 的门槛。
   - 只在 `hasselblad_hp` 同时存在时生效，非哈苏模式一律不碰。
   - 先只开「放 drcGain」这一条，验通了再放 lux/iso；一次只动一个数。
3. **G3 6×**：先只读量清楚现在 6× 实际请求的是哪一档读出（8192×6144 还是 4096×3072）、裁了多少，再验证能不能拿到 200MP 读出（`com.oplus.200m.supported.picturesize=16384x12288`），最后才谈裁切与输出。
4. **2× 与其它焦段**：一律不动，只做回归验证（不能被改坏）。

## 5. 停止条件（命中任一条就停，写 HANDOFF，别硬上）

| 判据 | 动作 |
|---|---|
| 强制 HQRAW 后出现**全黑片 / 整片死白 / 相机崩溃**，且换场景/换焦段仍复现 | 停。开关默认关保留，记录样张与 fType，写结论 |
| U0 证明 fType 与亮度无关、且找不到可控开关 | 停，把已排除项写清楚，等 Zeku 定 |
| 6× 的 200MP 读出不可请求，或请求后管线走不通 | 退到 G3 兜底：6× 用 ≥12MP 源放大（若做不到，就保持现在的 10.2MP 并如实记录，别硬凑） |
| 任何改动让 **1×/2.7× 的真 50MP 回归失败** | 立即回滚，停 |

## 6. 验收（每条都要 fType + 边缘保留率双证据）

| 焦段 | 期望 | 记录项 |
|---|---|---|
| 21mm 1×（主摄全幅） | **fType=60**，6144×8192，画面正常 | fType / bkMode / algo / mean / 边缘保留率 / 是否崩溃 |
| 65mm 2.7×（长焦光学） | **fType=60**，尺寸不变 | 同上 |
| 2×（回归项） | **保持现状**：6144×9216、9.6MP 源放大、48mm 取景（Zeku 已拍板允许） | 尺寸 / fType / 画质不能比现在差 |
| 6× | 真高像素（理想 ≥40MP 真实像素）；兜底 ≥12MP 源；都做不到就保持 10.2MP 并写明原因 | 读出尺寸、裁切系数、真实像素、fType |
| 回归 | 0.6× / 3× 允许仍为 63，但**不能崩、不能黑片** | 样张 + fType |

**"真实像素"算法**：`传感器满幅像素 ÷ DZ²`（主摄 50.3MP、长焦 200.9MP）。输出尺寸再大也不代表真实像素多。

## 7. 已知坑（都是踩过的）

- **相机进程的 logcat 看不到**，诊断走 `hookProbe` → `files/jiege/native_probe.log`。
- 决策配置在 palette 开着时是明文、关着时是密文，两条形态都要覆盖。
- **共享 tmp 目录会被别的窗口删文件**：分析前先把样张复制到自己的 evidence 目录。
- `unlock25mp` 开着时决策配置被它接管（marker `enabled`），做哈苏实验前确认它的状态，避免把它的改动当成本任务的变量。
- **变焦点（0.6/0.9/2/2.7/6）用 adb 点不动**：那一排是一个 `ImageView`（bounds 约 [384,1301][664,1581]），tap 会变成对焦，横向拖动会切模式（实测切到了人像 3×）。要么让 Zeku 手点，要么先把触摸区探清楚。
- 手机是共享的：动手前 `tools/phone.sh status`，装包/点屏/开相机要 `acquire`，办完立刻 `release`。

## 8. 红线

- **不写 /odm**，不重建 palette 三件套挂载，一律走 §1.5 的内存补丁通道。
- **不动普通拍照已验收的 25MP**（1×/3× 的放宽与滑块语义）。
- **2× 保持现状**（9.6MP 源放大、48mm 取景），**不许**为了凑 12MP 改取景 —— Zeku 2026-11-30 已拍板。
- 不许把「尺寸是 6144×8192/9216」当成果；判定只认 fType + 边缘保留率。
- 新开关**默认关**；失败路径必须能一键回到现状。
- 收工必须写 `docs/HANDOFF.md` 新的一轮（时间/现象/根因/改法/验证数据/设备状态），并清掉调试注入。

## 9. 证据与工具

| 内容 | 路径 |
|---|---|
| fType / 倍数扫描 | `artifacts/25mp-zoom-q0/round215/ftype_scan.py` |
| MakerNote 解析 | `artifacts/25mp-zoom-q0/round215/makernote.py` |
| 边缘能量往返保留率 | `artifacts/25mp-zoom-q0/round215/edge_retention.py` |
| 2×/6× 复核 | `artifacts/25mp-zoom-q0/round215/zoom_crop_check.py` |
| 50MP 真假汇总 | `artifacts/25mp-zoom-q0/round215/50mp-real-or-fake.txt` |
| 2×/6× 样张 | `artifacts/zoom5/round10/IMG20261129154631.jpg` 等 |
| 决策配置明文（lafa） | `artifacts/popframe/decrypted/lafa/oplus_camera_preview_decision_config.json.plain` |
| 传感器读出表 | `artifacts/25mp-zoom-q0/round215/sensor-modes.txt` |
| 补丁实现 | `lafa-port/app/src/main/cpp/hasselblad_tags.cpp`（`patchApsHqrawLive` 等） |
| 模式开关 | `lafa-port/app/src/main/java/local/jiege/hook/highpixel/HasselbladHighPixel.java` |
| 点档/轮盘 | `lafa-port/app/src/main/java/local/jiege/hook/wide/Wide21Stop.java`（2×/6× 是本模块加的：`com.oplus.dual.zoom.value`、`com.oplus.more.tele.zoom.point.value`） |

## 10. 执行状态

### 第 217 轮（2026-11-30 17:00 起，**离线**；手机不在，未上机）

- **G1 补丁已写完、默认关**：模块设置「拍摄 → 哈苏超清 → 强制真 50MP」（`hasselblad_hp_force_hqraw`）。
  实现 `hasselblad_tags.cpp::patchApsHqrawForce`：放开 HQRAW 的 `currentdrcGain` 门槛，同时用 zoomRatio
  把影响钉在主摄 1×（<1.6）与长焦光学 2.7×（2.6–2.95），2×/3×/6× 不变。
- **任务书的字面量要更正**：真配置里是 `4.0000`，不是 `4.0`（§1.6 照抄 JSON pretty print 会失配）。
- **U0 加一轴**：第 43 轮已实测「亮场 ISO 538 + 实况开」时 HQRAW 成立（fType 60，只是黑片），所以
  「亮 → 63」要区分是**反差（drcGain）**还是**实况开关**（我们自己的 eq1115 门）。上机按 亮/暗 × 实况开关 的 2×2 矩阵拍四张。
- **离线验证**：`tools/hqraw_patch_test/run.sh` 用真代码 + 真配置跑 21 项检查全过（只改 HQRAW 节点、
  长度不变、与实况门共存、幂等、其它配置不动）。
- 细节、上机步骤、回滚见 [`artifacts/hqraw/hqraw.md`](../artifacts/hqraw/hqraw.md)，HANDOFF 第 217 轮。

### 第 222–223 轮（19:09—19:35，上机）
- **判定条件闭环**：同一暗场，放开 lux/ISO 门槛后 fType 63→60（ISO 6205、边缘保留 18.2%），证明暗场掉 63 完全由 `fwkLuxIdx ≤ 300` / `fwkDrcIso < 2000` 造成；`drc_gain`、`AecLux`、`sensorIso` 的公式已从 `ApsPreviewDecisionTree::isoRelatedParameters` 反汇编读出。
- **Zeku 拍板**：暗场强制保留，**并进「强制真 50MP」一个开关**（不再有第二级 marker），默认仍关。
- 细节见 HANDOFF 第 222、223 轮与 [`artifacts/hqraw/hqraw.md`](../artifacts/hqraw/hqraw.md)。

### 第 224 轮（19:27—19:35，上机回归）
- **G1 达成**：1×（含暗场，ISO 6205）与 2.7× 长焦均稳定 fType 60 + 6144×8192。
- **2× 保持现状**：6144×8192 / fType 63 / 48mm；开关开时不再触发 HAL 崩溃。0.6×、6× 仍 63，无黑片。
- 开关「强制真 50MP」默认关，一次应用七处门槛；删 marker 即回原厂。见 HANDOFF 第 222–224 轮。
