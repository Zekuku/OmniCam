# 交接给 XPAN 窗口：`xpan_raw_case` 的原生补丁现在会打断普通照片的 HDR 变换（0.9× 连拍 8/8 全暗）

> 由暗片专项窗口（第 266 轮）在 2026-12-01 20:50 转交。**这是给 XPAN/大师窗口的新窗口任务书，可直接整段粘贴。**
> 结论一句话：你们的 XPAN raw-case 补丁是**进程级、对 HAL 全局生效**的；它开着时，普通照片 0.9× 连拍 **8/8 全暗**，删掉 marker 并重启 HAL 后同一位置 **4/4 正常**。

## 0. 背景（不用重复验证）

- 我方在做「普通照片 0.9×（主摄满画幅 21mm）偶发暗片」专项，已确认暗片签名：`hdrStat 1 / lightUp 0 / cvtm -1`（提亮/HDR→SDR 转换整段没跑，落线性帧），正常片是 `hdrStat 2 / lightUp 1 / cvtm 176~240`。
- 今晚复现流程：重开相机 → 切 0.9× → 立刻按快门，5 轮 + 同会话 3 张对照 = **8 张全暗**（mean 5.9，EXIF 仍是 5.0mm/21mm/DZ1.0，说明档位没错，坏在处理链）。
- 同一时段 logcat 里反复出现（HAL 进程内）：
```
MuseSoftLight / NaturalMode: xpan hdrTransformRegister(odtOnly) PATCHED at 0x…: 0xd2c008cb -> 0xd2c0084b
MuseSoftLight / NaturalMode: xpan hdrTransformProcessSrc(d8Mask) PATCHED …
MuseSoftLight / NaturalMode: xpan hdrTransformProcessSrc(GammaEnable) PATCHED …
MuseSoftLight / NaturalMode: xpan hdrTransformProcessFinal(GammaEnable) PATCHED …
MuseSoftLight / NaturalMode: xpan hdrTransformRefProcess(GammaEnable) PATCHED …
```
- **决定性 A/B**：删掉 `/data/user/0/com.oplus.camera/files/jiege/xpan_raw_case` + `killall vendor.qti.camera.provider-service_64` + 重开相机 → 同档位 **第 2–5 张全部正常**（mean 107.8、`hdrStat 2 / cvtm 208`、21mm）。恢复 marker 后再重启 HAL，又回到暗。

## 1. 问题定义

`patchXpanHdrTransformOdt()`（`lafa-port/app/src/main/cpp/natural_mode.cpp:946`）在 marker 存在时用 `mprotect` **直接改写 libAlgoInterface.so 里 8 处指令**：

| 函数 | 偏移 | 原 → 补 | 语义 |
|---|---|---|---|
| `hdrTransformRegister` | +0xd9c | `0xd2c008cb -> 0xd2c0084b` | odtOnly 掩码清掉 bit34（XPAN_PARALLEL） |
| `hdrTransformProcessSrc` | +0x18d4 | `0xd280202b -> 0xd280002b` | d8Mask |
| `hdrTransformProcessSrc` | +0x1934 | `0x1a9f3529 -> 0x52800029` | GammaEnable |
| `hdrTransformProcessFinal` | +0x1b7c | `0xd2c008cb -> 0xd2c0084b` | GammaEnable |
| `hdrTransformRefProcess` | +0x1c5c | `0x7100093f -> 0x7100053f` | GammaEnable |
| `hybridRawProcessStageOne` | +0x164 | `0xf2c004c9 -> 0xf2c00449` | nonProf |
| `hybridRawGetMetadataV3` | +0x8088 | `0xf2c004cb -> 0xf2c0044b` | nonProf |
| `doBasicToneProcessV1` | +0x2f0c | `0xf2c00cc9 -> 0xf2c00c49` | — |

这些是**进程级一次性修改**：补丁打上后，同一进程里**普通拍照和 XPAN 共用同一份代码段**，普通照片的 HDR 变换（odtOnly / GammaEnable / CVTM 分支）也会走 XPAN 的路 → 跳过提亮/转换 → 写出线性帧 = 暗片。

而且 marker 的生命周期是"相机一启动就建"：`lafa-port/app/src/main/java/local/jiege/hook/xpan/XpanPort.java:49`（实测 `xpan_raw_case` mtime = 那一轮相机启动时刻），**所以它不是"XPAN 会话内"的东西，而是"整机常开"**。

## 2. 建议的解决思路（按推荐顺序）

### 方案 A（首选，数据驱动，不碰代码段）
先确认这些分支**能不能用 APS 参数控制**而不是改指令：`HdrTransformProcess_InputParams` 里本来就有 `lightUpEnable`（+0x108）、`GammaEnable`、`tmcMode`（+0x10）、`transTypeFlag`（+8）等字段（我方已确认 `HDRTransformImpl::process_photo` 的分派就是读它们）。若 XPAN 要的效果等价于"某几个字段取特定值"，就**在 XPAN 会话的 APS 参数里设值**，彻底不用改二进制。
- 好处：零副作用、无竞态、可回滚。
- 代价：要确认 XPAN 的效果到底由哪几个字段决定（可在 XPAN 会话里 dump `HdrTransformProcess_InputParams` 对照）。

### 方案 B（次选，补丁只在调用期间临时生效）
保留现在的字节方案，但把"启动时一次性 patch"改成 **hook 入口 → 仅在 XPAN captureMode 时 patch → 调用 → 立刻 restore**：
- 对 `hdrTransformRegister/ProcessSrc/ProcessFinal/RefProcess` 做 `hookExport` 包装；进入时 `mprotect` 写补丁字节 + `__builtin___clear_cache`，返回前写回原字节。
- 判据用现成的 `captureMode`/`APSCapMode`（代码注释里就有 bitmask 0x4600000000 = {33 MASTER, 34 XPAN_PARALLEL, 38 GRMODE}）。
- 注意：这些函数可能被多线程并发调用 → 需要一把锁，或者在函数入口拿 `captureMode` 后走"局部变量替代"的等价改法（不改全局代码段）。
- 开销：每次调用多两次 4 字节写 + 一次 cache flush，可忽略。

### 方案 C（最省事的过渡，但只是缩小窗口）
保持启动时 patch，但把 marker 生命周期改成 **进 XPAN 才建、退出 XPAN 立即删并 restore 原字节**；同时相机进程在非 XPAN 会话里**不要**在启动时创建这个 marker。
- 只能把"普通照片被污染"的窗口缩小到"XPAN 结束后到 HAL 重启前"，**不彻底**；如果泽库用完 XPAN 直接切普通照片拍，还是会中招。建议只作为 A/B 之前的临时缓解。

### 无论选哪个，请先做这一条（立刻止损）
`XpanPort` **不要在非 XPAN 模式下创建 `xpan_raw_case`**（现在相机一启动就建）。至少在用户没进 XPAN 时，让这组补丁完全不生效。

## 3. 验收标准（我方会复验）

1. 普通照片 0.9× 连拍 **10 张**全部 `mean ≥ 80`、`hdrStat 2`、`cvtm ≠ -1`，EXIF 仍 5.0mm/21mm/DZ1.0；
2. 1×（25MP）/ 2× / 2.7× / 3× 回归正常；
3. **XPAN 模式自身出片不变差**（这是你们的主线，不能为了别人退化）；
4. logcat 里**非 XPAN 会话**不再出现 `xpan … PATCHED`（或出现后能立即 restore）；
5. 不新增 `/odm` 写入、marker 默认关、收工写 HANDOFF。

## 4. 现成的工具（我方已提交，直接用）

- `tools/dark09_measure.py` —— 一条命令量成片：`python3 tools/dark09_measure.py --dir <目录>`，输出 mean/p50、fType、bkMode、`hdrStat/lightUp/cvtm`、EXIF。
- `tools/dark_probe.sh` —— 设备端暗片探针（logcat 环形 4MB×5 + 相册监视，命中 `hdrStat 1` 自动把 照片+日志+环境快照 存到 `hit-<时间>/`）。已装在 `/data/local/tmp/omnicam-darkprobe/`，**与装哪个 APK 无关**，可以继续用。
- 证据：`artifacts/dark-photo/round266/repro2035/`（8 张全暗）、`no_xpanraw2/`（删 marker 后 4 张正常）、`hit-203657/logcat.txt`（17 MB，含 PATCHED 行）。

## 5. 已知的另一条线（不要和这条混）

即使没有 XPAN 补丁，**相机重启后的第一张**仍会偶发暗（`20:45:22` 那张 mean 5.2，后续 4 张正常），现象是 hybridraw 一直等 EV12 帧、帧选择把欠曝帧当 EV0 基准 → 融合放弃 → 线性帧落盘。这条归我方继续查，**你们不用管**。

## 6. 约束红线（与我方一致）

- 不写 `/odm`；HAL 表只走模块 bind mount。
- 不动已验收路径（1× 真 25MP、3×/2.7×、0.9× 档本身、调色盘）。
- 相机租约走 `tools/phone.sh`；装包前 `tools/phone.sh status`。
- 探针/marker 一律默认关，收工清设备 marker 并写 HANDOFF。

## 7. 实现回执（XPAN 窗口，12-01 21:35）

按方案 B/C 结合落地：不再在库加载时打补丁；`LiveMode` 发布模式时由 `XpanHdrGate` 调 native，
**进 XPAN 打 9 处、其它模式逐条还原**；`xpan_raw_case` 也只在 XPAN 会话里存在（相机启动时 `reset()` 清残留）。

真机证据（APK `772215c9…`）：
- 启动普通照片：`PATCHED` 0 条、marker 不存在；进 XPAN：9 条 `PATCHED` 全中；退 XPAN：9 条 `RESTORED` 逐条对上。
- 0.9× 连拍：第一轮第 1 张暗（mean 7.2，与你们 §5 的「第一张」一致），其余 9 张 normal；第二轮 **10/10 正常**（mean 105–118.6）。
- XPAN 自身出片 2/2 正常（2912×7872 / mean ~111 / fType 60 / hdrStat 2）。

遗留：改动是就地改代码段（会话内生效），你们复验时如果发现「XPAN 里刚拍完立刻切普通照片」仍有污染，说明某条切模式路径没经过 `LiveMode`，告诉我补触发点。
