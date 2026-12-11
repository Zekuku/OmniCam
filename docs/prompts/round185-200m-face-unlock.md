# 交接 Prompt · 第 185 轮：哈苏超清 200MP「有脸也能拍」——把已接好的链路证伪/证实

> 把这一整段发给新窗口即可开工。称呼用户为「Zeku」，每条回复第一句以「Zeku，」开头，中文短句、先结论后原因，不贴大段日志。

## 1. 你的任务（一句话）

代码已经写好但**从没被证明生效过**：证明或推翻「打开开关后，画面里有脸也能出 200MP」，并把这条链路真正验完（含回退边界）。

## 2. 背景

- 项目：`~/OmniCam`（本地 git，无远端）。LSPosed 模块 `local.jiege.camera` 挂进 `com.oplus.camera`；root 模块 `lafa_look` 做 bind mount。
- 设备：realme GT8 Pro（RMX5200 / RMX5200_17.0.0.106(CN01)），相机 **7.006.120**，已 root + LSPosed + ADB。
- 相机 APK 本地副本：`artifacts/OplusCamera_7.006.120.apk`；反编译文本索引（只读）`symbols_work/cam_txt/`。
- 相关工作树：`../OmniCam-wt/hp`（分支 `wt/hp`，本功能提交 `f7763a0`）、`../OmniCam-wt/hpbuild`（测试用合并树，含调色盘代码）、`../OmniCam-wt/palette`（调色盘链路）。**不要在主树直接改**，用 `tools/wt.sh add <名字>`。

## 3. 用户要的效果（口径）

「解除人脸门禁」= **有脸也能 200M**。不是「无脸才给 200M」（那个原厂本来就会）。

## 4. 已经确证的事实（别重复验证）

1. **本机哈苏超清顶栏本来就有「2 亿像素」档**；无脸场景原厂就能出 200MP：`IMG20261127172305.jpg` = **16,384×12,288（201,326,592 px，37 MB）**，请求 `pictureSize=16384x12288 highPictureSize=true aiHighPixel=true`。
2. 这个 200MP **不是 4× 双三次插值**：把 12MP 图 4× 放大做对照，period=4 相位调制系数 放大图 cv=0.756、200M 原图 cv=0.062。
3. **门在决策树里**，节点 `ALGO_HYBRIDRAW_MASTER_HQRAW_200M`（现挂的 `/odm/etc/camera/config/oplus_camera_preview_decision_config.json`，355,421 B），条件是一个 AND 组：
   - `logicCameraId == 4`
   - `paramsHolder->high_pixel_200mp_enable == true`
   - `captureMode == APS_CAPMODE_AI_HIGH_PIXEL` 且 `zoomRatio < 1.01`
   - **`elt: oplusMeta->com.qti.stats_control.aec_face_num == 0`（要求零人脸）**
   - `fwkLuxIdx < remosaicMFNRLuxIdxThresh`、`currentdrcGain < remosaicMFNRDrcThresh`、`currentdarkBoostGain < remosaicMFNRdarkBoostThresh`
   结果：`APS_IMAGE_FORMAT_RAW16`、`bracketMode=APS_BRACKET_HR_HP_200M_PSL_QBC`、`featureType=APS_FEATURE_HYBRIDRAW_QUADBAYER_200M`、`sensorMode=APS_SENSOR_MODE_BINNING`。
   参考机 Muse（PMA110）的门是 `isBigFaceScene == true`（**有大人脸才给**），本机方向相反——所以脚本按「算子 + 字段名」定位，不假设方向。
4. **本机相机进程内确实会读这个文件**：`native_entry.cpp` 在 lafa 分支对 `libAlgoInterface.so` / `libAlgoProcess.so` 直接补装（`dlopen(RTLD_NOLOAD)`），并有 `installMasterTreeProbe`；即 libc `open/openat/fopen` 的路径重映射有机会命中。
5. 设备上 `files/jiege/unlock25mp/enabled` 存在（11-12 创建），但**它的决策副本不存在**（`payload/` 里没有 `unlock25mp/` 目录）；`face200m.cpp` 因此在两者之间回退到基础副本（`kBase`）。另外 lafa 的 natural-only 链**没有**调用 `unlock25mpRemapPath`——25MP 开关本身不靠这条决策重映射，别把它当成本轮的依赖。

## 5. 现在已经存在的实现（`wt/hp`，提交 `f7763a0`）

- Java：`lafa-port/app/src/main/java/local/jiege/hook/highpixel/HighPixel200mFace.java`
  - `MarkerSwitch` 绑定设置项 `high_pixel_200m_no_face`（**默认关**），开关只加/删 `files/jiege/face200m/enabled`；
  - `stage()` 在相机进程启动时，从**当前实际生效**的 `/odm/.../oplus_camera_preview_decision_config.json` 读文本，只删掉那一条 `elt` 条件（`dropFaceTerm`：定位 `"ALGO_HYBRIDRAW_MASTER_HQRAW_200M"` 后 4000 字节内的 `"oplusMeta->com.qti.stats_control.aec_face_num"`，整条连逗号一起删），其余字节不动，写到 `/data/user/0/com.oplus.camera/files/jiege/face200m/oplus_camera_preview_decision_config.json`。
  - **为什么不预先做一份 payload 再 bind**：这份决策文件也会被「调色盘」开关整文件挂载，预生成副本会把它盖掉。
- 原生：`lafa-port/app/src/main/cpp/face200m.cpp` — `face200mRemapPath()`：当 `enabled` 标记在、且读的是那个 stock 路径时，返回私有副本（优先 25MP 变体，读完不在则回退基础副本）。
- 接线：`pop_path_remap.cpp` 的 **naturalOnly 分支**里已补 `face200mRemapPath`（此前 lafa 这条链提前 return，face200m 永远不生效）。
- 离线工具：`wt/hp/tools/patch_200m_face.py`（同一套删除逻辑的 Python 版，`--node/--field` 可覆盖；找不到就报错，不产出半成品）。

## 6. 还没验证的事（本轮的全部工作量）

1. **`face200mRemapPath` 有没有真的被调用过**：整条链是「接好线」，从来没有证据。仓库里有现成的原生探针设施：`native_entry.cpp` 的 `hookProbe()` 写 `/data/user/0/com.oplus.camera/files/jiege/native_probe.log`（0600，超 512 KB 自动清）。建议在 `face200mRemapPath` 命中时**一次性**写一行（marker 门控，默认关）。
2. **有脸时到底会不会掉回 12MP**：开关关 → 有脸拍，预期不出 200MP；开关开 → 有脸拍，预期出 16,384×12,288。这两张是本轮的核心证据。
3. **副本内容对不对**：`stage()` 有没有真的只删一条、JSON 还合法、长度差正好等于删掉的那段。设备上的副本可以 `adb pull` 下来跟线上文件做逐字节 diff。
4. **边界回退**：暗光（lux 阈值）、`zoomRatio ≥ 1.01`、非主摄（`logicCameraId != 4`）时应当**照原厂回退**，不能因为删了人脸项就硬出 200MP。
5. **「真读出 vs AI 超分」**：节点要的是 `RAW16 + QUADBAYER_200M remosaic + APS_BRACKET_HR_HP_200M_PSL_QBC`，看起来是真 remosaic；要坐实需要打开 APS 全量日志（`CameraUnitLog.sbLogOn`，方法见 HANDOFF §8.8）看 bracket / sensorMode，或用 §4.2 的相位法对照。
6. **有脸出 200M 之后下游会不会崩/糊**：人脸相关的 `aps_algo_face_beauty / face_rectify / facebase_retouch` 是按 12MP 假设的，200M 下可能报错或出瑕疵——这属于要观察的风险，不是预期结果。

## 7. 判定标准（做完什么算过）

- 有脸 + 开关开：成片 **16,384×12,288**（不是请求里写着 16384 但实际落 4096×3072）；
- 有脸 + 开关关：**不出 200MP**（对照组，证明差异来自开关而不是场景变化）；
- `native_probe.log` 有一行证明重映射命中（或等价证据，例如把副本临时改名后行为随之变化）；
- 暗光 / 2× 变焦各拍一张：仍按原厂回退，不崩、不出全黑；
- 相机不崩、成片不是全黑、不是 36 MB 裸缓冲误写成 .jpg。

## 8. 步骤

### 8.1 离线（不占手机）

1. 用同一份逻辑把离线核对跑一遍：`python3 wt/hp/tools/patch_200m_face.py <线上决策文件> /tmp/x`，确认只删一条、`json.loads` 通过、长度差与预期一致；再与 Java 的 `dropFaceTerm` 逐字节比对（Java 的删除区间是「该 key 的行首 → 项尾逗号 + 一个换行」）。
2. 拉设备上的「线上文件」：`/odm/etc/camera/config/oplus_camera_preview_decision_config.json`（注意它可能被调色盘开关挂载过，md5 会变；以实际拉的为准）。
3. 给 `face200m.cpp` 加**一次性**探针（marker `files/jiege/face200m/probe` 门控），编译。

### 8.2 上机（先看租约！）

1. `tools/phone.sh status` 确认相机租约没被别人拿着 → `tools/phone.sh acquire --purpose "200M 人脸门禁 A/B"`；干完立刻 `release`。
2. 装包：`tools/phone.sh adb install -r -d <apk>`；`tools/phone.sh force-stop` 后再开相机（设置与原生副本都在进程启动时读）。
3. 打开设置页的「200MP 解除人脸门禁」开关（推荐走设置页；若手改镜像 XML，**只改内容，权限保持 664**，改完必须重启相机）。
4. 确认三件事：`files/jiege/face200m/enabled` 在、私有副本在且比线上文件短、`native_probe.log` 有命中行。
5. 拍三组（每组都从「哈苏超清 → 顶栏 2 亿像素」开始）：
   - A：**有脸 + 开关关**（对照，预期 12MP）
   - B：**有脸 + 开关开**（核心，预期 200MP）
   - C：**无脸 + 开关开**（回归，预期仍 200MP）
   有脸场景建议 Zeku 本人入镜（取景里能看到他的人脸框最稳）；屏幕照片检测不一定稳，别当唯一手段。
6. 取片量测：`adb pull` + PIL 读尺寸/字节数/meanRGB；请求侧看 `hp_request_log` 打的 `HighPixelRequest`（`pictureSize` / `highPictureSize` / `aiHighPixel`）。
7. 再补两张边界：暗光、2× 变焦，确认回退。

### 8.3 收尾

清掉探针与 marker（`files/jiege/face200m/probe`、`hp_request_log`、`native_probe.log`）、必要时把开关恢复原状、`release` 租约、写 HANDOFF。

## 9. 红线

- 不改 `OmniCam-Muse/`（只读）；不删 `payload/pop_lut/`；不重建 POP 三件套挂载与模式库。
- 不在相机 App 里自建 UI。
- 设置镜像 `/data/misc/apexdata/<uuid>/prefs/local.jiege.camera/module_settings.xml` **权限必须保持 664**（660 会让相机读不到 → 所有开关回落默认，哈苏超清直接消失）。
- 调色盘开关只写 `config/palette_on` 后等守护进程自己 apply，**不要手动 `palette.sh apply` 与它并发**（曾把 `/odm/etc/camera/basictone` 挂成空目录）。
- `android.util.Log` 的日志**不会**进 LSPosed 的 `modules_*.log`；模块日志要用 `local.jiege.hook.common.Log`。原生侧用 `hookProbe()`。
- 调试注入验收后必须清，并在 HANDOFF 记明。
- 同包名 APK 只能存在一份：装包前看 `tools/phone.sh status` 的 `by_short`。

## 10. 现状快照（交接时刻）

- 主树 `main`，HANDOFF 已写到「第 183 轮 · 续十一」；本功能的实现提交在 `wt/hp` 的 `f7763a0`。
- 已构建包：`../OmniCam-wt/_builds/hp-safe-1946.apk`（sha256 `bab9386949453f84…`，含 HP 效果 + 200M 人脸门禁 + 调色盘代码）；回滚基线 `palette-e14401b.apk`（`6802fb2f…`）。
- 设备：`files/jiege/face200m` 目录**不存在**（开关默认关）；`files/jiege/unlock25mp/enabled` 存在但没有对应副本；调色盘链路「开」，线上决策文件来自调色盘 payload（md5 `a9236079…` 那一份）。
- 相机可能被别的窗口占着，开工先 `tools/phone.sh status`。

## 11. 交付物

1. 代码：探针（默认关）+ 必要修正；提交到 `wt/hp` 或新工作树。
2. 证据：`artifacts/hp/round185/`（README + A/B/C 三张成片的尺寸与量测 + 请求日志 + `native_probe.log` 摘录 + 副本 vs 线上文件的 diff）。
3. `docs/HANDOFF.md` 追加「第 185 轮」：现象 / 根因 / 改法 / 验证 / 设备状态 / 调试注入是否已清。
4. 给 Zeku 的回复：结论 → 白话原因（≤2 句）→ 他怎么验证（具体到「对着自己脸拍一张，看相册那张的像素数」）→ 下一步 → 状态。

## 12. 一句话提醒

**这一轮不是「写功能」，是「证伪」。** 代码已经在仓库里躺了一个提交，一次都没被验证过；先把「重映射真的被调用」和「有脸也能出 200M」这两条证出来，再谈优化。
