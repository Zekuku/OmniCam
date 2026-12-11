# 任务书：6× 真高像素（长焦 200MP 读出 → 裁成 6×）

> 交接给新窗口。开工按 AGENTS.md：读 AGENTS.md → `git status --short` → `docs/HANDOFF.md` §0 + 第 220–225 轮 → `tools/phone.sh status`。
> 标「已查实」的可直接引用；标「未知」的必须自己验。**别把 6144×9216 这个尺寸当成果。**

## 0. 一句话与思路来源

哈苏超清 6×（144mm）现在只有 **10.2MP 真实像素**（长焦按 8192×6144 分箱读出，再裁 2.2187×），输出 6144×9216 是放大出来的。
**Zeku 的方案**：借用哈苏超清的 **200MP 链路**，在长焦原生焦段（3× 那一档）拍 **16384×12288**，再按 6× 的取景裁切，做成 6× 的真高像素（理论 **40.9MP**）。

## 1. 已查实的事实（可直接引用）

### 1.1 硬件与尺寸

| 项 | 值 |
|---|---|
| 长焦满幅读出 | **16384×12288 = 201.3MP**（`SensorModeTable`，第 215 轮） |
| 长焦分箱读出 | 8192×6144 = 50.3MP（现在 6× 用的就是它） |
| 6× 数码变焦系数 | **2.2187**（EXIF DigitalZoomRatio，11-29 样张 `artifacts/zoom5/round10/IMG20261129154637.jpg`） |
| 6× 现在真实像素 | 8192/2.2187 × 6144/2.2187 ≈ **3692×2769 ≈ 10.2MP** |
| 6× 若用 200MP 读出 | 16384/2.2187 × 12288/2.2187 ≈ **7384×5539 ≈ 40.9MP** |
| 现在 6× 输出 | 6144×9216（**注意：2:3，不是 4:3**） |

> ⚠️ 6144×9216 的宽高比是 2:3，跟 4:3 传感器对不上，说明它不是「按传感器面积直接裁」的结果，而是重采样/放大来的。**开做之前先把这件事量清楚**（见 S0）。

### 1.2 厂商配置里已经有 3×/6× 的 RAW 尺寸声明（重要线索）

`artifacts/popframe/decrypted/lafa/oplus_camera_config.json.plain` 里：

```
com.oplus.high.pixel.mode.raw3x.picturesize = 16384x12288   ← 3× 的 200MP
com.oplus.high.pixel.mode.raw6x.picturesize = 8192x6144     ← 6× 的 50MP（输出尺寸）
com.oplus.200m.supported.picturesize       = 16384x12288   ← 200MP 硬件支持
com.oplus.rm.200mp.support                 = 1
com.oplus.high.pixel.mode.200m.high.picture.support = 0     ← 200MP 模式开关被关
com.oplus.camera.high_pixel.200m.support            = 0
com.oplus.tele.high.supported.picturesize  = 8192x6144
```

也就是说：**ROM 自己就声明了「3× 走 200MP、6× 走 50MP」这两档 RAW 尺寸**，Zeku 的思路和厂商设计是一致的；只是 200MP 那条被两个 `support=0` 关着。

### 1.3 决策树里的 200M 节点（`artifacts/hqraw/evidence/200m-node.txt`）

节点 `ALGO_HYBRIDRAW_MASTER_HQRAW_200M`（`multiAlgo.algo[33]`）条件：

```
logicCameraId == 4                                （长焦）
paramsHolder->high_pixel_200mp_enable == true
captureMode == AI_HIGH_PIXEL  且  zoomRatio < 1.01   ← 数码变焦≈1.0，即长焦原生焦段
aec_face_num <= 0                                   （本机人脸门）
fwkLuxIdx < remosaicMFNRLuxIdxThresh
currentdrcGain < remosaicMFNRDrcThresh
currentdarkBoostGain < remosaicMFNRdarkBoostThresh
```

- **`zoomRatio` 是「相对当前摄像头的数码变焦」**（第 217 轮实测：长焦 2.7× 报 1.0、6× 报 2.2187、2× 报 2.2857），所以 `zoomRatio < 1.01` 正是「长焦原生、不裁切」——和 Zeku 说的「3× 拍两亿」对得上。
- 200MP 是 **7fps 单帧路径**（第 183 轮），APS 计划、bracketMode、输出尺寸都要跟着。

### 1.4 200MP 在本机的历史验证（别重复踩坑）

- 第 183 轮：**本机原厂无脸就能出 16384×12288**（127 MB），存在人脸时当时的判断是「出不来」；
- 第 185 轮：**证伪**——有脸也能出 200M，于是那个「解除人脸门禁」的开关被 Zeku 要求整条删除（提交 `00e290b`、`4973d4d`）。
- 结论：**200MP 本身在本机是通的**，缺的是「怎么在 6× 这条路上把它请出来 + 裁成 6×」。
  - 被删代码里有两个可复用的手法：① 决策配置副本 + marker 门控（`files/jiege/face200m/enabled`，把节点里某一项删掉再 remap）；② native 侧按路径重定向（`face200m.cpp`、`pop_path_remap.cpp` 的 natural-only 链）。

### 1.5 现在 6× 的真实情况（第 224 轮回归实测）

| 项 | 值 |
|---|---|
| 输出 | 6144×9216 |
| fType / bkMode | **63 / 28**（分箱 + `aps_algo_upscale`） |
| 边缘往返保留率 | 64.5%（真 remosaic 一般 9–19%） |
| 真实像素 | ≈10.2MP |

## 2. 方案拆解（Zeku 的思路）

```
A. 采集：长焦原生焦段（数码变焦≈1.0）请求 200MP 读出  → 16384×12288
B. 裁切：中心裁 1/2.2187                          → ≈7384×5539（40.9MP 真实像素）
C. 输出：写成 6× 的成片                           → 尺寸/取景要和现在 6× 一致
```

落地位置有三种，**按优先级**：

1. **管线内（首选）**：让 6× 这一拍直接请求 200MP 读出，由 APS/管线裁切后落盘。符合「移植优先、不在相机里自建 UI」；但要改决策计划/尺寸链，难度最高。
2. **模块侧后处理**：相机先按现有链路拍一张 200MP（用户在 3×/2.7× 档选 200MP），再由模块 App 读原图、按 6× FOV 裁切+缩放、另存为新照片。**不碰相机管线**，实现风险最低，但需要想清楚「怎么把两张照片正确配对」和「6× 取景和裁切框怎么对齐」。
3. **先离线证明可行**：拿一张现成 200MP 样张，在 PC 上按 2.2187 裁切，和现在 6× 的成片比细节/边缘保留率。**这一步不用手机**，应该第一个做。

## 3. 必须先回答的问题（按顺序，最小实验优先）

- **S0（只读，离线即可，最优先）**：6× 的 6144×9216 到底代表多少 FOV、多少真实像素？
  - 拿 11-29 的 6× 样张和同场景 50MP 长焦样张比：像素位移、DZ、等效焦距、画面内容是否对齐；
  - 结论要能回答：6× 的输出宽高比为什么是 2:3（4:3 传感器怎么变成 2:3 的）。
- **S1（只读，离线）**：现有样张里有没有 16384×12288 的 200MP 成片？有就直接做 S3；没有就在设备上确认「200MP 的入口在哪」：
  - 哈苏超清里画质档位/菜单有没有 200MP（或「2 亿」）选项？在哪个焦段可点？
  - 拍一张 200MP，记录：输出尺寸、EXIF 焦距/DZ/等效焦距、文件大小、拍摄耗时。
- **S2（离线）**：**裁切可行性**。把 200MP 成片按中心 1/2.2187 裁到 ≈7384×5539，
  - 与「现在 6× 的 6144×9216」同视场比较：边缘往返保留率、细节（放大看文字/发丝）、噪点；
  - 判据：**200MP 裁切版的边缘保留率应明显低于 63 那张（即真有更多高频）**，且细节肉眼可辨。
- **S3（上机，小步）**：若 S2 成立，决定落地位置：
  - 走管线：先只读量 6× 这一拍请求的读出档位与裁切系数（用什么读出面、`zoomRatio`、`pictureSize`），再谈改计划；
  - 走模块后处理：先在模块 App 里做「读最新 200MP → 裁 → 另存」，不改相机。
- **S4**：做成开关（**默认关**）+ 回归：6× 之外的焦段（0.6×/1×/2×/2.7×）一律不变；2× 不许动。

## 4. 验收标准

| 项 | 期望 |
|---|---|
| 6× 真实像素 | ≥ **40MP**（= 200MP 裁 2.2187²），**不是** 6144×9216 这个输出尺寸 |
| 6× 判定 | fType 说明它走了 QBC/remosaic 路径；边缘往返保留率与「10.2MP 放大」那张明显不同（更高频、更低保留率） |
| 6× 取景 | 与现在 6× 一致（144mm），不能因为换读出而改取景 |
| 回归 | 0.6×/1×/2×/2.7× 行为不变；2× 尤其不许动（Zeku 已拍板保留 9.6MP 源放大 + 48mm） |
| 稳定性 | 不崩、不黑片、不死白；单张拍摄耗时与文件大小如实记录 |

判定工具：`python3 tools/hp_verdict.py <jpg…>`；真实像素一律用 **传感器满幅像素 ÷ DZ²** 算，别用输出尺寸。

## 5. 红线

- 不写 `/odm`；只走 `hasselblad_tags.cpp` 内存补丁 / 决策配置副本 / 模块侧后处理。
- **新开关默认关**，失败能一键回现状。
- **2× 一律不动**（Zeku 2026-11-30 拍板：保留 9.6MP 源放大 + 48mm 取景）。0.6×/3× 只做回归。
- 出现全黑/死白/崩溃立即停手回滚并写 HANDOFF。
- 不在相机 App 里自建 UI（AGENTS §6）。

## 6. 已知坑（都是踩过的）

1. **`zoomRatio` 是数码变焦**，不是 App 倍数（长焦 2.7× 报 1.0）。判断某个条件卡不卡，先换算。
2. **200MP 是 7fps 单帧**：耗时、文件大（127 MB 内部 buffer），别按连续拍摄的心智模型设计。
3. **`support=0` 的两个 tag**：`com.oplus.high.pixel.mode.200m.high.picture.support`、`com.oplus.camera.high_pixel.200m.support`；改它们要经 `injectHasselbladTags` 那类的 vendor tag 通道，注意 buffer 长度不变。
4. **决策配置是解密后的内存缓冲区**：served 版本可能是 `Unlock25mp` 的紧凑副本（≈129.8 KB），余量只有 4 KB；字面量要兼容 `4` 与 `4.0000`。
5. **`adb pull` 大图会截断**：必须 `stat -c %s` 比对手机端与本地字节数（曾因此误判）。
6. **REA 在 79MB 的 `libAlgoInterface.so` 上超时**：用 NDK `llvm-nm -D` + `llvm-objdump --start-address/--stop-address`（脚本在 `artifacts/hqraw/evidence/`）。
7. **不要 hook `__android_log_print`**：第 219 轮把相机打崩过。
8. **变焦点 adb 点不动**：让 Zeku 手点 6× / 200MP 档。
9. **App 设置**在 `/data/misc/apexdata/<id>/prefs/local.jiege.camera/module_settings.xml`（LSPosed prefs redirect），不是 `shared_prefs`。
10. **marker 由 Java 在相机启动时镜像**：改设置/加 marker 后必须 force-stop 再开相机。

## 7. 证据与文件

| 内容 | 路径 |
|---|---|
| 200M 决策节点原文 | `artifacts/hqraw/evidence/200m-node.txt` |
| 传感器读出表 | `artifacts/25mp-zoom-q0/round215/sensor-modes.txt` |
| 6× / 2× 样张（11-29） | `artifacts/zoom5/round10/IMG20261129154637.jpg` 等 |
| 6× 回归样张（11-30） | `artifacts/hqraw/regress/IMG20261130192745.jpg` |
| 判定工具 | `tools/hp_verdict.py` |
| 补丁实现 | `lafa-port/app/src/main/cpp/hasselblad_tags.cpp`、`decision_cond.cpp` |
| 被删的 200MP 实现（可参考手法） | `git show 70f5e64`、`git show f7763a0`（删除见 `00e290b`） |
| 历史结论 | `docs/HANDOFF.md` 第 183、185 轮（200MP）、第 215 轮（读出表）、第 216 轮（真假判定）、第 220–225 轮 |

## 8. 交接时的设备状态

- 手机 `RMX5200`，装 `lafa-port` 最终包（sha256 `c07a6590…`），相机可正常打开；
- 开关「强制真 50MP」**开着**（marker `files/jiege/hp_force_hqraw`）；1× / 2.7× 已能出真 50MP，6× 仍是 10.2MP 放大；
- 相机租约已还；`/data/local/tmp` 无本任务文件。

## 9. 一句话交接

「6× 现在是 10.2MP 放大。厂商配置里本来就声明了 raw3x=16384×12288、raw6x=8192×6144，Zeku 的思路是拍 3×（长焦原生）的 200MP，再按 2.2187 裁成 6×，理论 40.9MP。先离线用现成 200MP 样张验证裁切后的细节/边缘保留率，再决定是改管线还是模块后处理。别碰 2×。」
