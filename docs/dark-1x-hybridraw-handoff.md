# 交接给新窗口：普通拍照「偶发暗片」的下一层根因 —— hybridraw 帧选择把 EV-12 帧当成 EV0 基准，融合死等

> 由暗片专项窗口（第 266 轮）在 2026-12-01 22:55 转交。**整段可直接粘贴给新窗口。**
> 一句话：暗片不是 0.9× 专属，**1× 也会中**；现场日志已经证明是 **hybridraw 挑错基准帧 → EV12 融合等不到完成 → 输出没做色调映射的线性帧**。下一步就是找「怎么让基准帧一定落在 EV0」或「等不到时优雅降级」。

## 0. 已确认事实（**不要重复验证**）

- **暗片签名**（三份独立样本一致）：
  - 像素：mean ≈ 5–7（正常 105–115），×14 拉伸后画面结构正常 → 是**线性帧**，不是欠曝、不是全黑。
  - MakerNote：@@fType 61 / bkMode 28 / hdrStat 1 / lightUp 0 / cvtm -1@@（正常片 @@hdrStat 2 / lightUp 1 / cvtm 176~240@@）。
  - 对应 tag 来源：@@hdrStat@@←@@hybridraw_status_flag@@、@@lightUp@@←@@hdrtransform_lightup@@、@@cvtm@@←@@hybridraw_cvtm_status@@（默认 -1）。
- **不是测光**：暗片与同场景正常片 EXIF 曝光完全一致。
- **不是 HAL 崩溃**：暗片前后 @@/data/tombstones@@ 无新增（第 263 轮那批崩溃是另一个问题，已修）。
- **不是 0.9× 专属**：最新一张 @@IMG20261201224056@@（22:40:56）是 **1×**（5.0mm / 24mm / DZ 1.1429），同样暗。
- **已经修掉/排除的**（别重开）：
  1. HAL 换镜头表半套（第 263 轮，@@wide21.sh@@ 已补齐）；
  2. **0.9× 100% 暗**：是第 266 轮那条「让 APS 也把 0.875 判主摄」的补丁引起的，**已回退**（@@Wide21mm.satHandoffEnabled@@ 只认旧开关），回退后 0.9× 连拍 10/10 正常；
  3. **XPAN 补丁污染**：@@xpan_raw_case@@ 会全局改 HAL 的 hdrTransform，已由 XPAN 窗口收敛（重启后不再自动出现）；
  4. **「重启后第一张必暗」**：回退后复测两个会话首张都正常，**该结论作废**。
- **现在还剩的问题**：上面那类偶发暗片（1× / 0.9× 都可能中），发生率大约 1/10~1/30。

## 1. 现场证据（探针抓到，可直接复查）

证据目录：@@artifacts/dark-photo/round266/hit-224138/@@（照片 @@IMG20261201224056.heic@@ + 20 MB @@logcat.txt@@ + @@context.txt@@）

同一会话两张的 hybridraw 日志对比：

| | 22:40:56 **暗片** | 22:39:19 **正常片** |
|---|---|---|
| @@check expAlignParams:EV0BaseId,EV12Id,EV24Id,EV0Count,EV12Count,EV24Count@@ | @@7,8,8,4,4,1@@ | @@3,-1,-1,4,0,0@@ |
| @@after pick frame:EV0BaseId,EV12Id@@ | @@8@@ | @@3@@ |
| @@isEv12Finish: 0@@ | **54 次** | — |
| @@isEv12Finish: 1@@ | **0 次** | — |
| 结果 | 融合等不到 EV12 → 落线性帧 → 暗 | EV12Count=0（没有 EV12 帧）→ 不需要等 → 正常 |

**机制推断**：帧选择器按清晰度挑基准帧；当 EV0 那几帧被判模糊（手持/微动），它挑了一张 **EV-12 帧（索引 7/8）当 EV0 基准**。融合状态机要求基准来自 EV0 集合，于是永远等不到"EV12 完成" → 放弃 → 输出未做 hdr2sdr 的线性帧。

另一条可疑线索：日志里有 @@hybridraw: ev12AlignResult: 1, ev24AlignResult: 0, ev0GlobalBlur: 0, inputMode: 10, captureMode: 1, isexposed: 0, is2Dol: 1@@，@@ev0GlobalBlur@@ 值得在暗/亮两批里对比。

## 2. 下一步（按顺序做，一次一个变量）

### E1（先做）测 @@persist.camera.hybridraw.baseframeid@@ 能不能钉住基准帧
HybridRaw 里读这个属性（lib 里有 @@DumpSwitches::dumpGetBaseFrameId@@ 与 @@persist.camera.hybridraw.baseframeid@@ 字符串）。
- 做法：@@su -c 'setprop persist.camera.hybridraw.baseframeid <n>'@@ → @@tools/phone.sh force-stop@@ → 开相机 → 1× 连拍 **10 张**（2.5 s 间隔，拍完等 60 s 再拉）→ @@python3 tools/dark09_measure.py --dir <目录>@@ → 同时 @@grep -a 'after pick frame'@@ 看 @@EV0BaseId@@ 是否被钉住。
- 判据：如果 @@EV0BaseId@@ 变成固定值且暗片消失 → **这就是模块级兜底**（把 setprop 写进 @@module/lafa_look/service.sh@@，marker 门控、默认关）。
- **务必回滚**：@@setprop persist.camera.hybridraw.baseframeid ""@@（或删属性），这是 @@persist.@@ 属性，不删会跨重启。
- 注意：这个属性可能只在特定算法路径被读，先确认它对 @@ALGO_HYBRIDRAW_DAYTIME_2DOL@@ 生效。

### E2 确认「暗片 ↔ 运动」相关性
- 用探针已有的 @@hit-*@@ 日志 + 新抓样本，统计每条暗片对应的：@@motion_detected@@、@@ev0GlobalBlur@@、gyro/@@aiMotionMask@@ 相关行、@@isEv12Finish@@；
- 同时抓 10 张"静止（手机放桌上）"的 1× 连拍做对照；
- 判据：暗片是否都与 @@ev0GlobalBlur != 0@@ 或运动标志同现。若成立，可考虑"运动时降级单帧计划"。

### E3 兜底（只有在 E1/E2 都拿不出干净解时才做）
- app 侧：检测到「融合未完成」的成片（如通过 capture result 的 vendor tag，或拍照后读新文件的 MakerNote）→ 自动补拍一张；
- 或拍照前若运动标志为真 → 走单帧计划（画质降级，需 Zeku 拍板）。

## 3. 验收标准
1. 同一亮场 1× 连拍 **20 张**，暗片 0 张（mean ≥ 80、@@hdrStat 2@@、@@cvtm != -1@@）；
2. 0.9× 连拍 10 张同样全正常，EXIF 仍 5.0mm/21mm/DZ1.0；
3. 1× 真 25MP / 2× / 2.7× / 3× 回归通过；
4. 不改 @@/odm@@、不动已验收路径、探针与 marker 默认关，收工写 HANDOFF 并提交。

## 4. 环境与工具（现成）

| 项 | 状态 |
|---|---|
| 工作区 | @@~/OmniCam@@，HEAD 含 @@e55cddd@@（SAT 补丁回退） |
| 设备 APK | @@47b9eddb…@@（22:11 装，回退版；设备内哈希已核对） |
| markers | @@files/jiege/unlock25mp/{enabled,main25,tele25}@@；@@wide21@@ **已删**（不要再建，它会让 0.9× 100% 暗） |
| 暗片探针 | 设备 @@/data/local/tmp/omnicam-darkprobe/@@（@@probe.sh@@ 常驻，命中 @@hdrStat 1@@ 自动存 @@hit-*/@@）；重启后要重新 @@sh probe.sh start@@ |
| 度量工具 | @@python3 tools/dark09_measure.py --dir <目录>@@（输出 mean/p50/fType/bkMode/hdrStat/lightUp/cvtm + EXIF） |
| 证据 | @@artifacts/dark-photo/round266/@@（hit-224138 = 本次 1× 暗片现场；repro2035 = 8/8 暗；acc2214 = 回退后 10/10 正常） |
| 租约 | 交接时被另一窗口持有（#da8bf3d0，XPAN 偏紫）；上机前先 @@tools/phone.sh status@@ |

## 5. 约束红线
- 只读 adb 免租约；**点屏/开关相机/装包先 @@tools/phone.sh acquire@@，干完立刻 release**。
- 不写 @@/odm@@；HAL 表只走模块 bind mount。
- 不改已验收路径（1× 真 25MP、3×/2.7×、0.9× 档实现、调色盘、实况护栏）。
- 提亮/融合相关的调试开关一律 marker/编译开关门控、**默认关**，收工清源码与设备 marker。
- 拿不到根因就停：写清"排除了什么、下一步查哪"，不要凑改动。
