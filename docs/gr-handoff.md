# 理光 GR 接手说明

> 给接下理光模式这条线的合作者。最后更新：2026-11-20。
> 目的：说清**现在理光是什么状态**、**我们已经建了哪些专属目录（怎么用、怎么别弄坏）**、
> **全焦段这一路踩过哪些坑（别再重复试）**。工作纪律与红线以 `AGENTS.md` 和 `docs/HANDOFF.md` 为准。

---

## 0. 一句话现状

- 本机（realme GT8 Pro / lafa）的理光 GR 是**原厂模式**：主摄 28/35/40/50mm、风格面板（Std / Posi / Nega / BW / Hi-BW）都是原厂，不是我们造的；GR 水印也走原厂那套（第 105 轮明确不要去解锁）。
- 我们在它上面只加了两处补丁：**专属 LMT 目录（颜色表解耦，第 81/82 轮）** 和 **风格面板守卫（第 90 轮）**。
  `hook/gr/` 里其它代码是 PMA110（Find X9 Ultra）方向的移植层，**在本机不安装**。
- **全焦段（0.6× 超广角 / 3× 长焦）没打通**：B3/B6 已经把会话切到 `rear_tele` / `rear_wide`，但超广角成片**全白**；
  倍率、滤镜节点、BasicTone 设置路径都已被实验排除，问题指向 sensor/HAL/APS 上游。**下一刀是抓 RAW/DNG**（§3.4）。
- 五按钮九档 UI **还没做**（需求已定，见 §5）。

---

## 1. 现在到底装了什么（lafa 分支）

| 组件 | 位置 | 本机生效？ | 说明 |
|---|---|---|---|
| GR 模式本体（入口/风格/焦段/水印/快门声） | 原厂 `com.oplus.camera` | ✅ 原厂 | 不经过我们的代码 |
| 专属 LMT **预览**重定向 | `hook/gr/GrLmtRedirect.java` | ✅ | `ModuleEntry` 的 `isLafa()` 分支安装 |
| 专属 LMT **成片**重定向 | `cpp/pop_path_remap.cpp`（+ `cpp/gr_basictone.cpp`） | ✅（marker 门控） | 见 §2.2 |
| GR 风格面板守卫 | `hook/gr/GrStylePanelGuard.java` | ✅ | 第 90 轮；让风格按钮开 GR 自己的 `gr_style_layout` |
| `GrPort` 全家桶：mm 焦段显示 / snap focus / GR 快门声 / 相机+相册水印 / 3:2 比例守卫 / 模式排列 / 效果传输 / SDK 兼容层 | `hook/gr/` | ❌ **不安装** | 只在非 lafa 分支安装（`ModuleEntry` 里 `GrPort.installCamera`） |
| 相册 GR 水印解锁 | `GrGalleryWatermark` | ❌ 不装 | 第 105 轮定过：lafa 原厂自带，别解锁 |

**怎么确认**：看 LSPosed 模块日志（`/data/adb/lspd/log/modules_*.log`）grep `RicohGrPort|GrLmt`。
lafa 上应看到 `GR preview LMT redirect installed`，以及进 GR 点风格时的 `GR style panel nf.r`；**不应**看到 `GR mode hooks installed`、
`GR zoom stops`、`zoom relabel` 这类（那是 `GrPort` 的，本机没装）。

---

## 2. 专属目录（重点）

### 2.1 代码专属目录：`lafa-port/app/src/main/java/local/jiege/hook/gr/`

14 个文件、约 2150 行，**理光的代码都放这里，不要再散到别的 hook 包里**。

| 文件 | 行 | 干什么 | lafa 装吗 |
|---|---|---|---|
| `GrLmtRedirect.java` | 68 | 预览 LMT 读取重定向到私有目录 + 进出 GR 时失效缓存 | ✅ |
| `GrStylePanelGuard.java` | 97 | 让风格按钮走 GR 的 `gr_style_layout`，不被大师的全局 tag 顶掉 | ✅ |
| `GrPort.java` | 41 | 装配入口（非 lafa）；有一处失败就整体降级 | — |
| `GrModeHooks.java` | 232 | PMA110 兼容层：把原厂 GR 的 App/SDK 行为借到 professional 上 | — |
| `GrFocalLength.java` | 231 | 焦段条显示 mm（**只改显示，不换镜头**） | — |
| `GrSnapFocus.java` | 249 | snap focus（`pref_snap_switch_key`：off/1m/2.5m/5m/∞） | — |
| `GrEffectTransport.java` | 147 | 把 GR 风格参数送进预览/成片（capStage + SDK request） | — |
| `GrCameraWatermark.java` | 453 | GR 水印（相机端） | — |
| `GrGalleryWatermark.java` | 336 | GR 水印（相册端） | — |
| `GrShutterSound.java` | 75 | GR 快门声（PMA110 把 ogg 裁成 0 字节的兜底） | — |
| `GrRatioGuard.java` | 85 | 去掉 3:2（PMA110 拍不了这个比例；lafa 未验证） | — |
| `GrModeArrange.java` | 47 | 模式栏里 GR 的顺序/文字颜色 | — |
| `GrMasterEffectEntry.java` | 41 | GR 存在时大师效果按钮的刷新修正 | — |
| `GrState.java` | 48 | 共享状态：`isGrMode()`（带递归保护）、snap 设置、水印样式 | — |

**两条硬规则**

1. 让钩子在 lafa 真正生效，必须在 `ModuleEntry.java` 的 `isLafa()` 分支里**显式** `installCamera(...)`。
   写在 `gr/` 里但没在 lafa 分支调用的类，**一行都不会跑**（第 88 轮就踩过：现场日志 `RicohGrPort` 0 行）。
   `ModuleEntry` 行号会随并行改动漂移，按控制流找 `if (isLafa())`，别按行号。
2. 现有安装顺序：`GrLmtRedirect` → `GrStylePanelGuard`。新增钩子若依赖"当前是 GR 模式"，用 `GrState.isGrMode()`，
   但要清楚它靠 `GrSupport.isGrMode`（SDK 侧）判断，**在 `GrPort` 未安装时它是否能正确工作要先验证**（本机 GR 是原厂，SDK 侧仍会答真）。

### 2.2 设备专属目录：`/data/user/0/com.oplus.camera/files/ricoh_gr/lmt`

**是什么**：原厂 `/odm/etc/camera/basictone/lmt` 整棵树的**逐字节拷贝**（41 MB，约 75 项；照 Muse 的规则跳过
`LMTPhotoLut*`、`SCLut*`）。根 6 张表是 `LMTLut0..5`（64³，planar BGR float32）。

**谁建**：`module/lafa_look/bin/gr_lmt.sh`。

- 由 `service.sh` 在 `apply.sh` / `pop.sh` **之前**调用 —— 那之前 `/odm` 还是原厂 erofs（没被 LOOK 挂载、POP 整目录 bind、大师表盖住），
  抄出来的树才干净。顺序改了就会抄到脏表。
- 根 6 张表优先用 `/data/adb/lafa_stock_lmt/LMTLut0..5`（从只读分区抄的出厂副本；md5 前缀
  `ad7cd9e7 / 33c771b7 / f5254c6a / 12fc9bde / 5ef47059 / e705b5d0`）。
- 权限：`chown 10195`（相机 uid）、文件 644 / 目录 755、`restorecon`（`opuscamera_app_data_file`）。
- 幂等：已 stage 且 `LMTLut0` md5 对就直接跳过，省 41 MB 拷贝。

**谁读**（三处，别只改一处）：

| 端 | 代码 | 生效条件 |
|---|---|---|
| 预览 | `GrLmtRedirect`：hook `Lut3d.load`（第 3 参 = 模式名，命中 `"gr"` 时打 ThreadLocal 标记）→ `CombineLutHelper.init` 的目录参数换成私有目录；进出 GR 时把 `Lut3d.index` 置 −1 让缓存失效 | 目录里有 `LMTLut0` 才装；**目录不在就整体跳过**（宁可退回原厂，也不黑屏） |
| 成片（路径重映射） | `cpp/pop_path_remap.cpp`：读到 `/odm/etc/camera/basictone/lmt/` 前缀 → 换私有目录（250 ms 缓存） | marker `files/jiege/gr_lmt_redirect` 存在 **且** `files/jiege/live_mode` 以 `gr` 开头 |
| 成片（BasicTone） | `cpp/gr_basictone.cpp`（`kGrLmtPath`），按下发的 `gr_effect_size=63` 识别 GR 帧 | 同上 |

**为什么非要有这个目录（第 81 轮的血）**

- 原厂 GR 的预览和成片都读**共享**的 `/odm/.../lmt/LMTLut0..5`，而这 6 张表同时被大师取景器借用，两边需求相反。
- 装大师补偿表后 GR 直接被压灰：成片 mean **49.3**（正常 91.2；10-25 同一套算法的旧 GR 片 113.9）。
  卸表后回 91.2 —— 根因就是"两张表挤一个槽"。
- 当时的救火方案是"**表跟着模式走**"：`LiveMode` 在切模式前写 `files/jiege/live_mode`，`service.sh` 0.05 s 轮询切表/盖回原厂表。
  能用，但**相机只在进入模式那一刻读一次表**，换表晚于模式初始化就白干（同一会话里 on/off 预览几乎不变）。
- 专属目录是 Muse 的做法，我们从根上解耦：目录 + 预览重定向（第 82 轮 C 步）+ 成片重定向。
  现在 GR 不再看 `/odm` 的当前状态，大师表挂着也不影响它。

**运维注意**

- `uninstall.sh` 会删掉这个 41 MB 目录；重刷模块后 `service.sh` 会自动重 stage。
- `files/jiege/gr_lmt_redirect` 这个 marker **仓库里没有任何脚本自动创建**（11-14 16:44 手工建的，属主还是 root）。
  换机 / 清相机数据 / 重装后要手动补，否则**成片侧完全不接管**（而预览仍在用私有目录，两边就不一致）。
  建完要确认相机进程读得到：`chown u0_a195:u0_a195` + `chmod 600`（XPAN 轮踩过：root 建在 0700 的 `files/jiege/` 下，相机读不到，日志报 `marker absent`）。
  验证办法：进 GR 拍一张，看 `pop_path_remap` 是否把路径改成私有目录；不放心就临时把 marker 删了对照。
- 同时：`GrLmtRedirect` 的日志 `GR preview LMT -> ...` 只在真的命中 GR 时打印；没打印先查目录在不在。

### 2.3 相关但不在本机生效的目录

| 目录 | 用途 | 现状 |
|---|---|---|
| `lafa-port/app/src/main/assets/gr_sounds/` | 3 个 ogg（`camera_gr_shutter` / `_start` / `_stop`） | PMA110 的相机把同名资源裁成 0 字节，`GrShutterSound` 从模块 APK 兜底；lafa 不装 |
| `files/mode_limit_watermark`、`files/ricoh_gr_styles` | GR 水印样式 JSON + logo | `GrCameraWatermark` / `GrGalleryWatermark` 用，本机不装（原厂水印自带） |
| `files/jiege/master_style_ui` | 给**大师**开原厂新版效果 UI 的 marker | **全局生效**，会把 GR 的风格按钮顶成大师面板 → 由 `GrStylePanelGuard` 挡住（第 90 轮） |

---

## 3. 全焦段理光：踩过的坑

> 全部实验在分支 `wt/gr-lenses`（17 个提交，基线 `5d95577`，工作树 `artifacts/gr-all-cameras/worktrees/gr-lenses`），
> **没有合进 main**。每轮结束都是：marker `.disabled` + 装回基线 APK + force-stop + 还租约。
> 基线包：`artifacts/gr-all-cameras/rollback/baseline-5d95577.apk`（sha256 `ae94caac…`）。

### 3.1 实验时间线（照这个顺序读，别跳）

| 实验 | 提交 | 只改了什么 | 结果 | 结论 |
|---|---|---|---|---|
| 基线/探针 | `7b271ac` | debug-only 只读镜头探针 | 收齐 28/35/40/50 四张基线 | 四档全是主摄（物理 5.0 mm，DZ 1.44/1.8/2.2857/2.8571） |
| A | `943e6bd` | GR 实例 `switch_camera=true` | 没新入口，仍 `rear_main` | 单独开能力位不够 |
| 分组诊断 | `131fbb0` | 只读 click points / 图标循环 | `Ic` 实参、循环表 | UI 只有两个按钮 |
| B1 | `1e1ff48` | 往 GR 焦段列表加合法三镜头档 | 标签 16，物理仍 5.0 mm | **只改 UI 列表没用** |
| B2 | `21178b0` | 只关 `zoomConfig.t0` | 按钮变 22/24/48、视野一样、`focalStops=[]` | `t0` 还管 UI，**不能全局关** |
| 路由 trace | `9c3fe2a` | 只读 trace `CameraEntry.m/k` | m(gr) = `camera_main` | 定位到选镜层 |
| B3 | `2e1bd03` | 仅让 `CameraEntry.m` 对 gr 返回 `camera_tele` | ✅ **真实 `rear_tele` 会话**（k 输出 6，GRCapMode 80BE） | 物理长焦会话可以建 |
| B4 | `96010bb` | 同一入口请求 `camera_ultra_wide` | m=ultra_wide，但 k 输出 0 → `rear_main` | 选镜层没选中 |
| B5 | `bb7efb3` | 放开 `o(gr, back_wide)` 资格判断 | 仍 k=0 | 只放资格也不够 |
| 入口观察 | `717e631` | 记录 `entry.a` / macro / wide | **`k()` 里 macro 分支在 wide 之前且直接 return** | 找到真断点 |
| B6 | `c7d5777` | 仅 GR+wide 时 `back_macro=false` | ✅ **真实 `rear_wide` 会话**（id=2，4096×3072） | 超广角会话可以建 |
| 白片取证 | — | 同机位对比普通 0.6× vs GR 超广角 | 普通正常；GR 98.5% 近白、标 28mm、DZ 8.73 | 只换镜头不换倍率必白 |
| B7 | `05da173` | 16 mm 成对重定基 | 只改到轮盘；`CameraConfig` 钩子装失败 | classLoader = null |
| B7b | `2d12b89` | 修 classLoader | 进 GR 连崩 4 次 `ClassCastException` | 返回类型契约错 |
| B7c | `d261d74` | 改回返回原始 `List<String>` | EXIF 16 mm / HAL zoom=1.0 全幅，**仍白** | **倍率不是根因** |
| 色调链取证 | — | 只读 A/B 日志 | BasicTone 设置完全一致；唯一差异 `aps_algo_filter` | 收窄到滤镜节点 |
| C1 | `1939e4d` | 旁路 GR 滤镜节点 | 条件太严，没命中 | 无效实验 |
| C2 | `0038bbe` | 放宽判定 + truth 日志 | 确认移除节点，仍近白 98.6% | **滤镜也不是根因** |
| 收束 | — | 全部回滚 | 停在 sensor/HAL/APS 上游 | 下一步 RAW/DNG |

### 3.2 九个反复咬人的坑（下次怎么避开）

1. **镜头和倍率必须成对改；但"倍率对了仍白"说明这条线到头了。**
   只换镜头：DZ 8.73、标 28 mm、98.5% 近白。成对改到 16 mm（B7c）：物理 2.31 mm / 等效 16 mm / DZ 6.9264 /
   HAL `setZoomRatio zoom=1.0 crop=Rect(0,0-4096,3072)` —— **仍白**（mean 253.8 / std **2.3** / 99.4% 近白）。
2. **`CameraConfig.u()` 的真实契约是返回 `List<String>`**（`"1.26(28)"` 这种原始文本），由调用方自己解析。
   B7b 返回了解析后的对象 → 进 GR 立刻 `ClassCastException: vl.g cannot be cast to String`
   （栈 `yl.g.n(ZoomHelpUtil.java:29) → um.h.D7(GRCapMode.java:68)`）。`ZoomValues.forMode` 才是返回解析对象的那一层。
3. **装 `CameraConfig` 钩子必须传对的 classLoader。** B7 传 `null` → `ClassNotFoundError: com.oplus.camera.configure.CameraConfig`，
   钩子根本没装上，日志里只有 `focalStops` 变了，`M0` 和原始配置仍是 1.26。
4. **`zoomConfig.t0` 不能全局关。** 它不只管"点击旁路"，还参与 GR 焦距列表构建：B2 关掉后 `focalStops=[]`、
   按钮变 22/24/48、三档视野一样。要动就只在"点击期间"局部动。
5. **`k()` 里 macro 分支在 wide 之前且直接 `return`。** GR 请求超广角会被当成微距吃掉（`back_macro=true` → k 输出 0）；
   B6 只对 GR+wide 把 `back_macro` 答 false 才建出 `rear_wide`。
6. **`CameraEntry.m()` 返回什么 ≠ 最终 session。** B4/B5 里 m 已经是 `camera_ultra_wide`，`k` 仍输出 0 → 实际 `rear_main`。
   必须看 `k` 的输出 **加** 厂商 session。
7. **验收三件套，缺一个都不算数**：
   ① 厂商 session（`cameraType` / `targetCameraId` / `GRCapMode 80BE`）；
   ② EXIF（物理焦距、**`FocalLengthIn35mm`**、`DigitalZoomRatio`；别读 `FocalLength` 判断倍率）；
   ③ 画面统计（mean / std / 近白比例）。B1 就是"标签写 16、物理 5.0 mm"，只信 UI 必然误判。

后两个是通用红线（跟具体实验无关，但一样容易踩）：

8. **`GrFocalLength` 不是换镜头**：它只把倍率标签改成 mm、重画刻度。用它改数字不能当"全焦段已通"的证据。
9. **别在 lafa 启动整个 `GrPort`**：它是 PMA110 的兼容层（把 GR 的 App/SDK 行为借到 professional），
   范围远大于 GR 功能，可能破坏当前原厂 GR（第 88 轮结论）。要在 lafa 加 GR 功能，就在 `gr/` 里新写一个类、单独 install。

### 3.3 已排除的清单（别再重复）

| 曾经怀疑 | 怎么排除的 |
|---|---|
| 倍率没送到 HAL | B7c：EXIF 2.31 mm/16 mm/DZ 6.9264，HAL zoom=1.0 全幅 —— 仍白 |
| `CameraConfig` 钩子没装上 | B7 定位 classLoader=null；B7b/B7c 修好后结论不变 |
| `upscale` / `hdr_transform` 节点 | 普通 0.6× 正常片同样带这两个节点 |
| BasicTone 设置路径 | GR 主摄正常片 与 GR 超广角白片 的设置逐项一致：`currCameMode=0`、`SimTool_Master.ini`、`only odt`、`fScale(0.061584)`、`fValScale(0.000978)` |
| GR 滤镜节点 `aps_algo_filter` / `gr.hi.bw.rgba.bin` | C2：hook 命中、算法清单里确实删掉，成片仍近白 98.6% |
| ⚠️ 旧结论"`CombineLut iLumaRatio=871` 证明过曝" | **证据不成立**：对应时刻的厂商日志里没有这行；HANDOFF 里已降级为"当时的推测"，别再引用 |

### 3.4 下一步（唯一正确的方向）

抓一张 **GR + 超广角的 RAW/DNG**（或 native capture dump），看 APS 之前像素是否已经溢出：

- RAW 已白 → 问题在 sensor/HAL 层，App 侧无解，先停这条线，把能做的（UI/风格）做完；
- RAW 正常 → 问题在 APS/hybridraw 的某个前级节点，从后往前二分。

**不要**继续叠改后处理滤镜/色调表 —— C2 之后那条路已经被证明是死的。

---

## 4. 实验纪律（这台手机的规矩）

- 一台手机只能装一份 `local.jiege.camera`。装包前 `tools/phone.sh acquire --purpose "..."`，装完 `force-stop` 立刻 `release`。
  只读命令（ls/logcat/pull/md5sum）不用租约。
- 每个实验一个 marker：`/data/user/0/com.oplus.camera/files/jiege/<名字>`（root 建完要 `chown u0_a195`、`600`），
  **默认关闭**；实验结束改名 `.disabled`，装回基线 APK。
- 一次只改一个变量；先离线把前提证明清楚，再上机。**"编译通过 / 装了没崩"都不算成功。**
- 分支与工作树：`wt/gr-lenses`，工作在 `artifacts/gr-all-cameras/worktrees/gr-lenses`；**未合 main**，别在主树继续叠。
- 证据放 `artifacts/gr-all-cameras/<实验>/report.md`；结论回写 `docs/HANDOFF.md`（现象/根因/改法/验证/设备状态）。
  **结论不写进 HANDOFF 就等于没发生。**

---

## 5. 需求（Zeku 定的，还没实现）

**五按钮九档**：`16 | 21↔24 | 28↔35 | 40↔50 | 65↔72`（16 固定，其余每个按钮内两档循环）。

- 原厂当前：两个按钮，第一个循环 16/24/28/35，第二个循环 40/50/72（B1 实测）。
- 机制线索（都在文本索引里，行号会变）：
  - `e2.G` 用 `e2.i(float)` 生成点击锚点（`b` 列表、`P` 计数，**上限 6**，五按钮数量上放得下）；
  - `ZoomSeekBar.Ic` 的 args[4]/args[5] 分别喂焦点列表和点击值；实测 args[4]=`[1.26,1.575,2.0,2.5,3.0,5.0]`、args[5]=`[0.6,2.0]`，
    `H1=[0.6,2.0]`、`O1={WIDE=0.6, DUAL=2.0}`、`Q1={}`；
  - `ZoomSeekBar.Bg(IconType,float)` 从 Q1 取列表循环到下一项。
- **顺序**：先让 16 mm 成片正常，再做 UI。21/65 必须真满幅，**禁止假标签/假数字**。
- 详见 `artifacts/gr-all-cameras/ui-requirements.md`。

---

## 6. 怎么验证 / 怎么回滚

```bash
# 0) 只读：专属目录在不在、根表是不是原厂内容
tools/phone.sh adb shell "su -c 'ls /data/user/0/com.oplus.camera/files/ricoh_gr/lmt | wc -l; \
  md5sum /data/user/0/com.oplus.camera/files/ricoh_gr/lmt/LMTLut0'"

# 1) 重跑 stage（先删再抄；service 重启也会跑）
tools/phone.sh adb shell "su -c 'sh /data/adb/modules/lafa_look/bin/gr_lmt.sh'"

# 2) 看补丁有没有装上（LSPosed 模块日志；先 pull 最新那份再 grep）
LOG=$(tools/phone.sh adb shell "su -c 'ls -t /data/adb/lspd/log/modules_*.log | head -1'" | tr -d '\r')
tools/phone.sh adb pull "$LOG" /tmp/modules.log && grep -nE 'RicohGrPort|GrLmt' /tmp/modules.log | tail -30
#   应该只有 GrLmtRedirect / GR style panel；
#   出现 GR mode hooks installed / GR zoom stops -> 说明 GrPort 被启动了（本机不该有）

# 3) 看厂商会话（判断物理镜头）
tools/phone.sh adb logcat -d | grep -E "cameraType|targetCameraId|GRCapMode|80BE"

# 4) 看 EXIF（等效焦距读 FocalLengthIn35mm，别读 FocalLength）
exiftool IMG_xxx.jpg | grep -iE "FocalLength|DigitalZoom"   # 没装 exiftool 就用 python 读 tag 0xA405
```

**回滚**

| 想退什么 | 怎么做 |
|---|---|
| 让风格按钮恢复成大师面板（对照用） | `touch files/jiege/gr_style_panel_off`（守卫的关闭 marker） |
| 成片侧不再重定向（退回原厂路径） | 删 `files/jiege/gr_lmt_redirect` |
| 私有 LMT 目录整个不要 | `sh /data/adb/modules/lafa_look/uninstall.sh` 或 `rm -rf .../files/ricoh_gr`（GrLmtRedirect 会自动跳过） |
| 实验 APK 全部回滚 | 装 `artifacts/gr-all-cameras/rollback/baseline-5d95577.apk`，所有 GR marker 改 `.disabled` |

---

## 7. 资料索引

- **HANDOFF**：第 81 轮（GR 发灰 / 专属目录 B 步）、第 82 轮（预览+成片重定向 C 步）、第 88 轮（只读定位"仅主摄"+任务书）、
  第 89/90 轮（B1–B7c 全过程）、C1/C2、11-18 第 90 轮（风格面板）。全文 `docs/HANDOFF.md`，老轮次另有 archive。
- **实验证据**：`artifacts/gr-all-cameras/`
  - `progress.md`（进度与当前状态）、`routing-findings.md`（路由数据流：D7/e2.Y/CameraEntry.m/o/k）、
    `ui-requirements.md`（五按钮需求）、`evidence-manifest.md`（六份证据源 + sha256，可 `sha256sum -c` 复核）
  - `tone-chain/report.md`（白片深挖）、`experiment-a…c2/report.md`（逐轮证据与原始日志/白片样张）
  - `prompt-unlock-all-cameras.md`、`prompt-gr-lens-zoom-rebase.md`（两份任务书，含边界与禁止事项）
  - `rollback/baseline-5d95577.apk`（实验前基线包）
- **代码**：`hook/gr/`、`cpp/gr_basictone.cpp`、`cpp/pop_path_remap.cpp`、`ModuleEntry.java`（`isLafa()` 分支）、
  `module/lafa_look/bin/gr_lmt.sh`、`module/lafa_look/service.sh`
- **本机事实**：相机 7.006.120；模式库 22 个（含 `gr`；`GrModeArrange` 里的 `GR_MODE_ID=39` 是 PMA110 移植层的常量，别直接当本机 mode id 用）；GR 的 CAP mode = `80BE`；
  原厂 GR 变焦表 `1.26(28),1.575(35),2.0(40),2.50(50)`、标记档 `1.26(28),2.0(40)`（全是主摄倍率，没有超广角/长焦物理档）。

---

## 8. 第一周建议顺序

1. 跑通现状：GR 28/35/40/50 能拍、风格面板是 Std/Posi/Nega/BW/Hi-BW、专属目录 41 MB 且根表 md5 对。
2. 读 §3 和两份任务书（尤其 `prompt-gr-lens-zoom-rebase.md` 的边界）。
3. 抓一张 GR + 超广角 RAW/DNG，判定白片层级（§3.4）。
4. 白片有答案后再决定要不要碰 UI（§5）—— UI 必须在 16 mm 成片正常之后。
