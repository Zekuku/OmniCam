# lafa（RMX5200）BasicTone LMT 研究报告

日期：2026-10-24　设备：realme GT8 Pro / RMX5200 / Android 17 / 相机 7.006.120

## 1. 结论

lafa 的普通拍照色彩链**只有 LMT 一级**，而且这一级的表是恒等映射 —— 相当于一个空插槽。
已验证：把 LMT 的 R/B 平面互换后，成片红蓝颠倒 → **该槽位在普通拍照中真实生效**。

因此"8 套色彩引擎"可以不依赖大师模式，直接以 32³ LMT 表的形式投进这个槽位。

## 2. 链路配置

`/odm/etc/camera/basictone/setting/SimTool_Photo_Normal.ini`

```ini
[LMTLut]  lut_size = 32   LMTLutNum = 8
[SCLut]   SCLutNum = 9    Sat/Cont
[CMCWLut] CMCWLutNum = 9  CoWa/CyMa
[ODTLut]  ODTLutNum = 2   lut_size = 64
[switch]  LMT=1  SC=0  CWCM=0  ODT=0  Vig=0  Merge=0
```

即：**只有 LMT 打开**，SC/CWCM/ODT/暗角全部关闭。这与大师模式的
`SimTool_Photo_Master.ini`（LMT+SC+CWCM+ODT+Vig 全开）形成对比。

## 3. 文件格式

路径：`/odm/etc/camera/basictone/lmt/Photo/Sensor{0..3}/LMTLut{0..7}`
大小：393,216 B = 32³ × 3 × float32

```
平面 c ∈ {R,G,B}：32768 个 little-endian float32
索引：index = (b*32 + g)*32 + r      // r 最内，b 最外（与 .cube 一致）
值：输出通道 c 在输入格点 (r,g,b) 处的值，标称 0..1
```

验证：三张平面均满足 `out_c == 坐标_c/31`（最大偏差 1e-5）→ 恒等。

同一 sensor 的 8 张表：0=2=3=4=5、1、6=7（三种内容），推测按色温/光照条件选择。

### 轴序是怎么确定的

恒等表无法区分轴序（任何轴序都得到恒等）。用 64³ 的 `lmt/LMTLut0`（非恒等）做相关性分析：
输出平面 R 与最内层索引相关系数 +0.889，G 与中间层 +0.872，B 与最外层 +0.899
→ 布局为 `[b][g][r]`，与 .cube 的 r 最快一致。

第一版按 `[g][b][r]` 烘表，成片发紫（g/b 轴互换），修正后正常。

## 4. 已验证的实验

| 实验 | 方法 | 结果 |
|---|---|---|
| 红蓝互换 | 生成 swap 表，bind mount 到 4×8 个文件，重启相机 | 成片红蓝颠倒（天空变橙、树叶变青、砖墙变紫）✓ |
| 恢复 | `umount` 后 md5 与原始一致 | 通过 |

照片证据：`artifacts/test_swap.png`；原始 `artifacts/test_swap.heic`。

## 5. 工具链

`tools/lmt32.py`
- `load_planes / save_planes`
- `identity()`
- `parse_cube() / cube_to_lmt()`：把 33³ 的 .cube（Rec.709）重采样为 32³ LMT

```bash
python3 tools/lmt32.py identity looks/identity.lmt
python3 tools/lmt32.py cube OmniCam-Muse/inputs/master_luts/Portra400.cube looks/portra400.lmt
```

## 6. 编码验证（2026-10-24）

同一机位（三脚架）拍 A（原厂）/ B（挂 Portra）/ C（恢复），并在本地把同一 .cube 套到 A 上得到 A'。

| 比较 | 每通道平均绝对差（0–255） |
|---|---|
| A vs C（两次原厂） | 8.2 / 7.7 / 9.1  ← 基线（测光/白平衡自身波动） |
| A' vs B（本地套 vs 相机套） | **4.6 / 2.9 / 4.4** |
| A vs B（原厂 vs 相机套） | 16.5 / 11.2 / 12.0 |

A' 与 B 的差异**小于**两次原厂之间的差异 → 相机侧 LMT 与本地 .cube 应用基本等价，
说明 LMT 输入是**显示域（gamma 编码）**，.cube 可以直接烘。

## 6.5 三套 look 的上机验证（2026-10-24 14:54）

四张同机位照片：原厂 / Gold200 / HNCS / M9（相机每次只开约 12 秒，拍完即退）。

| 位置 | 原厂 | Gold200 | HNCS | M9 |
|---|---|---|---|---|
| 白桌垫 | 176,169,157 | 164,160,139 | 187,180,169 | 189,183,171 |
| 红边框 | 186,158,136 | 170,147,115 | 196,165,141 | 191,167,138 |
| 黄杯 | 190,143,37 | 175,117,11 | 207,152,10 | 196,153,5 |
| 与超差（MAE） | — | 14.8/13.8/21.0 | 16.1/16.9/18.4 | 16.9/18.1/19.7 |

两次原厂的基线差是 7.9/7.5/8.7，所以三套的差异都是真实生效的。
Gold200 偏暖压暗；HNCS/M9 都把中间调抬亮，M9 略暖、HNCS 略冷，两者性格接近（都是相机 profile 类引擎）。

**踩到的坑**：bind mount 不能叠挂 —— 目标已经是 mount point 时，第二次 `mount --bind` 会失败且不报错，表现是"换了 look 但成片没变"。
必须先 `umount` 再 `mount`。`tools/lookmgr.py` 已修。

## 7. 待解问题

1. ~~LMT 输入编码~~ → 已确认是显示域（见第 6 节）。
2. **预览不走 LMT**：挂 LUT 后取景框颜色不变，只有成片变 → 调参只能靠拍照。
3. **各模式覆盖**：人像/夜景/高像素/GR 是否都走 `Photo_Normal` 这条配置（及其 LMT）。
4. **sensor 映射**：Sensor0..3 与主/长/广/前摄的对应关系。
5. **HDR/Ultra HDR**：LMT 在增益图生成之前还是之后。
6. **多镜头**：目前 4 颗 sensor 都挂了同一张表，0.6x/3x 未单独验证。
7. **运行时切换**：现在每次换 look 要重启相机；hook `readLMTLut` 可以省掉这一步。

## 7. 对移植的意义

- Muse 的色彩引擎绑死大师管线（LMT+SC+CWCM+ODT+64³ 表）；lafa 上不需要。
- 只需要把 8 个家族烘焙成 32³ 表（每 sensor 一张），写进 LMT 槽位。
- 切换方式：bind mount + 重启相机（起步），或 hook `readLMTLut` / `MergeLutTet_resize` 做运行时替换（进阶）。
- 曝光对齐、混合权重这些 Muse 的复杂度可以大幅简化，因为这一级是纯 LUT、没有 ODT。

## 8. 切换模块（lafa Look）

`module/lafa_look.zip`（源码在 `module/lafa_look/`，KSU 模块，ID `lafa_look`）

- `apply.sh <look|stock>`：umount 32 个目标 → 按需 bind → 写 `config/current` → 强停相机
- `service.sh`：开机等 `/odm/.../LMTLut0` 出现 + `sys.boot_completed=1` 后按 `config/current` 挂载
- `webroot/index.html`：KSU WebUI，列出 `looks/` 下的表 + 原厂，点选即切换
- 内置 6 张表：Portra400 / Gold200 / FujiC200 / GR正片 / HNCS / Leica M9

实测：`apply.sh hncs_5550` 输出 `mounted 32/32`，目标 md5 与源一致，相机被强制退出。
