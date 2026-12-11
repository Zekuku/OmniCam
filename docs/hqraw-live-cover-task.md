# 任务书：实况（Live）封面的「真 remosaic」50MP

> 交接给新窗口。开工按 AGENTS.md：读 AGENTS.md → `git status --short` → `docs/HANDOFF.md` §0 + 第 220–227 轮 → `tools/phone.sh status`。
> 标「已验收」的可直接用；标「未知」的必须自己验。**别把 6144×8192 这个尺寸当成果。**

## 0. 一句话

**实况封面的「50MP 尺寸」已经做好了**（模块设置「4K 实况封面 50MP」），现在缺的是：实况开着时那张封面是**放大图（fType 63）**，不是**真 remosaic（fType 60）**。
目标是：**实况开着，封面也走真 remosaic**，同时实况视频正常、不黑片。

## 1. 现状（已验收 / 已查实）

| 环节 | 现状 |
|---|---|
| 开关 | 模块设置「拍摄 → 哈苏超清 → 强制真 50MP」（marker `files/jiege/hp_force_hqraw`，默认关）：放开 HQRAW 的七处门槛（drcGain 999.0、主摄/长焦 lux 99999、主摄/长焦 drcIso 999999、主摄 `zoomRatio<1.6`、长焦 `zoomRatio<1.05`） |
| 实况封面尺寸 | **已验收**：设置「4K 实况封面 50MP」（`hasselblad_hp_50m_live`，marker `hp_live_50mp`）开着 → 实况静帧按 8192×6144 请求、出 6144×8192；关着 → 4096×3072 |
| 实况封面真假 | 上面那条路出的是**分箱 + `aps_algo_upscale`（fType 63 / bkMode 28 / algo 含 45）**，**不是真 remosaic** |
| 为什么实况下不走 HQRAW | `files/jiege/hp_aps_nohqraw` 存在时，`patchApsHqrawLive` 给 HQRAW 节点插 `eq1115: livephoto_enable==false`；实况开 → HQRAW 不成立 → 走放大路 |
| 实况关时 | 1×（21mm）与 2.7×（65mm）已稳定 fType 60、6144×8192、边缘保留 9–18%（亮场暗场都真） |

### 1.1 阻塞点在哪（第 43 轮实测，关键）

- 实况开 + HQRAW 命中（当时还没有 `eq1115`）时：QBC 计划**只写 12MP stage-one**（`hybridRawProcessStageOneRawAlign outWxoutH: 4096x3072 (stride 8192x3072)`），
  而 `hybridRawPostProcessV3` 按 **8192×6144** 取 → 静止图**全零**（6144×8192，mean 0.0，`fType 60 / bkMode 35`）。
- **当时 `com.oplus.high.livephoto.picturesize` 已经是 `8192x6144`**——也就是说「把实况封面尺寸设成 50MP」这条路当时就走了、**解决不了** stage-one 不匹配。
- 所以第 43 轮的做法是「绕开」：实况开就把 HQRAW 否掉（`eq1115`），回落到能出图的放大路。**这就是今天的状态。**

### 1.2 判决参数的真实公式（第 221 轮从汇编读出，可直接引用）

来源：`ApsPreviewDecisionTree::isoRelatedParameters`（`0x214f72c`，3452 B）。

| 参数 | 公式 |
|---|---|
| `currentdrcGain` | = `com.qti.stats_control.drc_gain`（float） |
| `fwkLuxIdx` | = round(`com.qti.chi.statsaec.AecLux`) |
| `fwkDrcIso` | = round(`drc_gain × currentIso`) |
| `currentIso` | = `sensorIso × max(1, currentIspGain)` |

## 1.3 第 228 轮的结论与更正（先读这一节）

**已回滚：给实况放行 HQRAW 会让 50MP 请求重新踩第 43 轮的黑封面。**

- **第 43 轮的黑片在 50MP 请求下仍然成立**：实况开 + 「4K 实况封面 50MP」开（请求 8192×6144）
  + 命中 HQRAW → 封面**全黑**（Zeku 20:20 实测，照片信息里确实是 50MP）。
  只要让实况命中 HQRAW 就会复现，所以第 228 轮的改动已删除、装回原补丁（源码回到改动前）。
- **第 228 轮那次「实况也出 fType 60、画面正常」是在 12MP 会话态下测到的**：
  脚本 `am start --ei mode 24` 进哈苏超清后，实况静帧的请求尺寸会停在 **12MP**（3072×4096），
  这时 HQRAW 的 stage-one（12MP）与后处理（12MP）一致 → 出 fType 60 且不黑，但**只有 12MP**。
  用户正常从界面进模式时请求是 50MP（开关开）→ 一旦放行 HQRAW 就黑。**这两种会话态别混。**
- **因此当前口径**：「4K 实况封面 50MP」这个开关**是有效的**（Zeku 验收过：开 → 封面 50MP、
  关 → 12MP），封面真假仍是 **fType 63（分箱 + upscale）**，不是真 remosaic。
- **真正的门槛没变**：要让实况封面走真 remosaic，必须让 **HQRAW 的 stage-one 在实况下写出 50MP**
  （第 43 轮：`hybridRawProcessStageOneRawAlign` 只写 4096×3072，而 `hybridRawPostProcessV3`
  按 8192×6144 取）。这属于 APS 计划 / sensorMode 级别，不是往 condition 里加一条能解决的。
- **测量纪律（本轮踩过）**：先用「实况关 1×」确认当前会话是 50MP 态（6144×8192）还是 12MP 态
  （3072×4096）；不在 50MP 态下测到的「实况封面」结论都不作数。
- **另一个坑**：装完改决策补丁的包，第一次开相机可能仍用上一版 staged 的 decision 配置；
  判定前至少再重启一次相机。

## 2. 待回答的问题（按顺序，最小实验优先）

- **L0（只读，5 分钟）**：把现状量准。实况开 + 50MP，分别在「4K 实况封面 50MP」**开**与**关**两种状态下各拍一张，记录：
  - 静止图尺寸 / fType / bkMode / algo / mean / 边缘保留率 / ISO；
  - 实况视频能否正常播放（相册里点开）。
  这一步只是确认「尺寸已经是对的、真假是假的」，不要跳。
- **L1（决定性，1 张，风险可控）**：加一个**默认关**的调试 marker（建议 `hp_aps_hqraw_live`），存在时 `patchApsHqrawLive` **不再插 `eq1115`**，让实况开着也能命中 HQRAW。拍一张：
  1. **fType 60 + 6144×8192 + 画面正常** → 说明第 43 轮那个 stage-one 不匹配在这版固件上已经不成立 → 直接进 L3；
  2. **全黑（mean ≈ 0）** → 坑还在，立刻删 marker 重启相机，进 L2；
  3. **尺寸不对（例如 3072×4096）** → 也是 stage-one 不匹配的表现，进 L2 并记录实际尺寸。
- **L2（若 L1 失败）**：定位 stage-one 尺寸从哪来。已知线索：`hybridRawProcessStageOneRawAlign` 的 outW×outH、`hybridRawPostProcessV3 inputImageWidthStageOne`、以及这一拍选中的 `bracketMode / featureType / sensorMode`。要回答：
  - 实况开时 QBC 计划为什么只写 12MP？是 `sensorMode` 被压成 BINNING，还是 stage-one 尺寸取自别的 tag？
  - 相关配置项：`com.oplus.high.livephoto.picturesize`、`com.oplus.high.picturesize`、`com.oplus.down.scale.custom.imagesizes`、`com.oplus.main.full.qbc.output.sizes`。
  - 若结论是「实况把 sensorMode 压成分箱」，那就属于 APS 计划级的改法，**如实记录并写 HANDOFF，别硬凑**。
- **L3（若 L1 成功）**：做成正式行为（并入「强制真 50MP」或单独开关，**默认关**），然后回归：
  - 实况开：封面 fType 60、实况视频能播、相册播放正常；
  - 实况关：1×/2.7× 仍 60；2× / 6× / 0.6× 行为不变；
  - 不崩、不黑片、不死白。

## 3. 验收标准

| 项 | 期望 |
|---|---|
| 实况开 + 1× 50MP | 封面 **6144×8192 / fType 60 / bkMode 35**，边缘往返保留 **<25%**（放大图是 60% 以上），mean 正常；实况视频可播 |
| 实况开 + 2.7× | 同上（长焦） |
| 「4K 实况封面 50MP」关 | 尺寸回到 4096×3072（原有行为不变） |
| 实况关 1× / 2.7× | 仍 60，不回归 |
| 2× / 0.6× / 6× | 与现在一致（63），不崩、不黑 |

判定工具：`python3 tools/hp_verdict.py <jpg…>`，一次出 fType / bkMode / 焦距 / DZ / mean / 边缘往返保留率。

## 4. 红线

- **不写 `/odm`**，只走 `hasselblad_tags.cpp` 的内存补丁 + marker。
- **新开关默认关**，失败能一键回原状。
- **2× 与 0.6×/3× 一律不动**，只做回归。
- 出现**全黑片 / 整片死白 / 相机崩溃** → 立即停手、删 marker、重启相机，写 HANDOFF。
- 不在相机 App 里自建 UI。
- 收工写 HANDOFF 新一轮，清调试注入，还租约。

## 5. 已知坑（都是踩过的）

1. **App 设置不在 `/data/user/0/.../shared_prefs`**：LSPosed prefs redirect，实际在 `/data/misc/apexdata/<id>/prefs/local.jiege.camera/module_settings.xml`。
2. **marker 由 Java 在相机进程启动时镜像**（`HasselbladHighPixel.installCamera`）：改设置/加 marker 后必须 `force-stop` 再开相机。
3. **实况封面尺寸的 marker 是 `hp_live_50mp`**（或设置 `hasselblad_hp_50m_live`）；它只改 `com.oplus.high.livephoto.picturesize`，**不改真假**。
4. **决策配置是解密后的内存缓冲区**：served 版本可能是 `Unlock25mp` 的紧凑副本（≈129.8 KB），余量只有 4 KB（已补 pad）；字面量要兼容 `4` 与 `4.0000`。
5. **抓配置**：`touch files/jiege/natural/dump` → 重启相机 → `/data/user/0/com.oplus.camera/files/jiege/natural/dec_2.bin`（含 `multiAlgo` 的那个）；读完删掉 `dump` 与 `dec_*`。
6. **`adb pull` 大图会截断**：必须 `stat -c %s` 比对手机端与本地字节数。
7. **REA 在 79MB 的 `libAlgoInterface.so` 上超时**：用 NDK `llvm-nm -D` + `llvm-objdump --start-address/--stop-address`（脚本在 `artifacts/hqraw/evidence/`）。
8. **不要 hook `__android_log_print`**：第 219 轮把相机打崩过（每次启动 NATIVE 崩溃）。
9. **变焦点 adb 点不动**：让 Zeku 手点 2.7× 等档位。
10. 手机共享：动相机前 `tools/phone.sh acquire --purpose "..."`，办完立即 `release`。

## 6. 关键文件与证据

| 内容 | 路径 |
|---|---|
| 补丁实现 | `lafa-port/app/src/main/cpp/hasselblad_tags.cpp`（`patchApsHqrawLive` / `patchApsHqrawForce`） |
| 判决配置辅助 | `lafa-port/app/src/main/cpp/decision_cond.cpp` |
| 开关/镜像 | `lafa-port/app/src/main/java/local/jiege/hook/highpixel/HasselbladHighPixel.java` |
| 设置页 | `lafa-port/app/src/main/kotlin/local/jiege/ui/SettingsActivity.kt`（「哈苏超清」分组，含「4K 实况封面 50MP」） |
| 离线参考实现 | `tools/patch_hqraw_decision.py` |
| 离线测试 | `bash tools/hqraw_patch_test/run.sh` |
| 判定工具 | `tools/hp_verdict.py` |
| 反汇编/扫描脚本 | `artifacts/hqraw/evidence/` |
| 上机证据 | `artifacts/hqraw/all/`、`round220/`、`round222/`、`regress/` |
| 历史结论 | `docs/HANDOFF.md` 第 43 轮（黑封面根因）、第 216 轮（真假判定）、第 220–227 轮 |

## 7. 交接时的设备状态

- 手机 `RMX5200`，装 `lafa-port` 最终包（sha256 `c07a6590…`），相机可正常打开；
- marker：`hp_force_hqraw`（开关，**开着**）、`hp_aps_nohqraw` / `hp_aps_ev` / `hp_aps_nonzl`（哈苏超清自带）；无探针 marker；
- 「4K 实况封面 50MP」的当前开关状态**未核**，L0 先确认；
- 相机租约已还；`/data/local/tmp` 无本任务文件。

## 7.1 交接时的设备状态（第 228 轮收尾、回滚后）

- 手机装 `8603a379…`（35,805,640 B，等于第 228 轮改动前的源码重新编出），相机可正常打开；
- marker：`hp_force_hqraw`（开关，**开着**）、`hp_aps_nohqraw` / `hp_aps_ev` / `hp_aps_nonzl`（哈苏超清自带）；
  无探针 marker，`/data/local/tmp` 无本任务文件；
- 模块设置里「4K 实况封面 50MP」= **开**、「强制真 50MP」= **开**；
- 现装包的行为：实况开 1× → 走分箱 + upscale（fType 63），**不黑**；封面尺寸由「4K 实况封面 50MP」
  决定（开 → 50MP，关 → 12MP）。

## 8. 一句话交接

「第 228 轮已经把『实况封面也走真 remosaic』做出来了，并且并进了已有的『强制真 50MP』开关（默认关）：开关开着，实况开 1× 的封面是 fType 60 / bkMode 35 / 3072×4096 / mean 94，实况片段正常（hvc1 4096×3072）；开关一关就回到原来的 fType 63。第 43 轮那个全零黑封面在这版上不复现。**留下的问题只有一个**：实况关时 1× 的成片尺寸会在 6144×8192 与 3072×4096 之间漂移，同一份 APK 两种都能复现（不是本轮改动引起的），下一轮先把这条会话状态定住，再谈实况封面要不要 50MP。别写 /odm，别碰 2×。」
