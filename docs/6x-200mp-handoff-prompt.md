# 交接 Prompt：6× 长焦复用 200MP 采集（**已叫停，保留作历史**）

> **2026-12-01 Zeku 决定不做这个功能**：6× 维持 APS 分箱 + 放大的 50MP（`fType 63`、6144×8192、等效 144mm），
> 不再追求 200MP 复用。**本文档只作实验记录，不要再照着执行**；叫停理由见 `docs/HANDOFF.md` §0
> 「6× 长焦复用 200MP 采集：已叫停」与第 256/257 轮。
>
> 以下为当时的交接原文（历史）。开工先读 `AGENTS.md`、`docs/HANDOFF.md` 第 229–255 轮。

## 0. 你的身份与规矩

你是 Zeku 的协作 agent，项目在 `~/OmniCam`（主工作树）+ `../OmniCam-wt/6x`（实验工作树，分支 `wt/6x`）。
每条回复首句「Zeku，」，先结论、再白话原因、最后下一步。设备是 realme GT8 Pro（lafa），root + LSPosed 已就绪。

**硬规矩（违反即回滚）**
1. 所有实验代码必须 marker 文件门控、默认关闭。
2. 每次上机必须 `trap` 回滚：清 marker → `adb install -r` 主树 APK → `force-stop` → 归还租约。改过 `/odm` 挂载的必须 `umount` 并回读 md5 核对恢复原厂值。
3. 不真写 `/odm`、`/system`；只能 bind mount 覆盖，用完立刻卸。
4. 实拍只能由 Zeku 按快门；且只有当前 6× 长焦判决 `60/5` 连续稳定 ≥3 秒才允许请他拍。
5. 相机别长时间留前台（发热）。每次实验结束确认 `Active Camera Clients` 为空。
6. 每轮结束在 `docs/HANDOFF.md` §8 追加「第 N 轮」并提交；实验代码提交到 `wt/6x`。

## 1. 任务目标（用户原话的落地版）

在**哈苏超清 50MP 界面**、**「2 亿像素」开关保持关闭**、点**现有 6× 入口**、用**原厂快门**，让这一档在后台复用**原厂长焦 200MP 采集**，最终验收：
- 成片等效 **144mm**、**4:3**、真实采样约 **40.9MP**（不是分箱后放大）
- 取景构图与成片一致（都是 144mm 视野）
- 其他焦段（0.6×/1×/2.7×）不受影响

## 2. 已经证实的事实（别重复验证）

| 结论 | 证据 |
|---|---|
| 6× 默认请求倍率 `2.0` → APS 判决 `featureType=63 / sensorMode=0`（分箱+放大，假高像素） | 第 235 轮 |
| 把请求倍率改成 `1.0` → 判决 `60/5`（真高像素） | 第 235、246 轮 |
| `60/5` 时 HAL 层确实满幅：`CamX Sensor[3] lafatele SensorMode:0 (16384x12288, QUADCFA)` | 第 252 轮 `artifacts/6x-200mp/evidence/acquisition-hal-253.txt` |
| 但请求 `1.0` 有两个副作用：① 取景变宽约 2 倍 ② **按快门静默不落盘** | 第 247、253 轮 |
| 200MP 节点是 `/multiAlgo/algo/33`（`ALGO_HYBRIDRAW_MASTER_HQRAW_200M`），有**两道**倍率门槛：外层 condition `lt zoomRatio 1.01`，内层 planCondition `0.999999 < zoomRatio < 1.6` → 所以 `2.0` 两处都不满足 | 第 254 轮 |
| 设备配置路径 `/odm/etc/camera/config/oplus_camera_preview_decision_config.json`；正常生效的是**调色盘模块 bind 的明文副本**（355421 B，md5 `a92360799612db5f01660f5ee410c6e4`），底层原厂文件是 352344 B（AES 包裹） | 第 256 轮 |
| **bind mount 必须 `chcon u:object_r:vendor_configs_file:s0`，否则相机 app 读不到（EACCES）→ 决策配置为空 → 判决一律 `0/-1`** | 第 256 轮 `artifacts/6x-200mp/evidence/selinux-mount-256.txt` |
| 生效的决策配置是 app 每次启动时从 `/odm` 读出、打 25MP 补丁后写到 `files/jiege/unlock25mp/` 的副本（native `apsDecryptBuff` 重定向）；**必须先挂载后启动相机** | 第 256 轮 |
| **外层单独放宽 / 两处都放宽，6× 判决都还是 `63/0`（与出厂一致）**——200M 节点不在 6× 判决路径上 | 第 256 轮 `artifacts/6x-200mp/evidence/gate-relax-256.txt` |
| 节点 33 的 `defaultResult`/`planResult` 是 `HYBRIDRAW_QUADBAYER_200M / SENSOR_MODE_BINNING`（枚举 **0x5b=91 / 0**），**不是 60**；60 = `HYBRIDRAW_QUADBAYER`(0x3c)，来自节点 34 的 plan A（zoom 0.999999–1.6） | 第 256 轮 |
| ~~第 255 轮「两处放到 2.3 → 0/-1，说明放宽会破坏匹配」~~ → **作废**：那是挂载文件读不到的仪器故障 | 第 256 轮推翻 |

## 3. 只放宽外层门槛（**第 256 轮已执行，结论：这条路线作废**）

> **第 256 轮结果**：外层单独放宽、两处都放宽，6× 判决都还是 `63/0`；前提是先把挂载文件的
> SELinux 标签修成 `vendor_configs_file`（否则 app 读不到 → 假的 `0/-1`，第 255 轮就是这样）。
> 也就是说 200M 节点 `/multiAlgo/algo/33` **不在 6× 的判决路径上**，放开它的倍率门槛不改变任何东西。
> 下面的推断与步骤保留作历史，**不要再照着做**。

**（原）假设**：内层 `planCondition` 是「选哪条 plan」的开关，一起放宽会破坏 plan 匹配导致节点无输出；只放开外层（`1.01 → 2.3`）、内层保持 `1.6`，节点能进，plan 不匹配时会走节点内的 `defaultResult`——那里很可能就是 `featureType 60`。

**为什么这条路最优**：请求倍率不必再改，**取景构图天然就是 144mm**（不需要 GL 裁切那一堆），快门不落盘的副作用也可能一起消失。

**执行清单**
1. 读 `artifacts/6x-200mp/decision/preview_decision_config.json`（原厂副本）与 `preview_decision_config_6x230.json`（上轮补丁，仅作参考）。
2. 用**节点区间替换法**（skill `patch-decision-config-node-range`）：定位 `"mode": "ALGO_HYBRIDRAW_MASTER_HQRAW_200M"`，取到下一个 `"mode": "` 之前；在区间内把外层 `1.01` 换成 `2.300000`，**内层 1.6 不要动**；`JSON.parse` 验证；确认相邻节点 `ALGO_HYBRIDRAW_MASTER_HQRAW` 仍是 1.6。
3. bind mount 到设备（skill `bind-mount-camera-decision-config`）：`adb push` 到 `/data/local/tmp/` **根目录**（别推进 su 建的子目录，会 Permission denied）→ `su -c 'chmod 644 ... && mount --bind ...'` → `md5sum` 回读确认。
4. 装实验包，**只开** `hp_6x_200m_fields` + `hp_6x_200m_session_flag_test` + `hp_6x_200m_session_size_test`；**不要**开 `hp_6x_200m_full_frame_test`（那会把请求倍率改成 1.0）。
5. 相机 → 哈苏超清 → 点 6× → 等 8~10 秒 → 采样 `featureType` 直方图（见 §5 命令）。
6. 判定：
   - 出现稳定 `60/5` → 成功，进入成片验证（见 §4）。
   - 仍是 `63/0` → 说明外层没生效或另有门槛，记录后回滚。
   - 又是 `0/-1` → 说明外层单独放开也会破坏匹配，回滚并换思路（例如只改内层、或查 `defaultResult` 是否真是 60）。
7. **无论成败都完整回滚**：`umount` → 回读 md5 = `a9236079…` → 删 marker → 回装主树 APK → force-stop。

## 3.5 下一步（第 256 轮之后：先定位「谁在 6× 截住了判决」）

现在的问题不是「门槛放宽失败」，而是 **6× `zoomRatio=2.0` 时判决在节点 34 之前就被别的分支截住，落到 `63/0`（`HYBRIDRAW_HDR_SR_BINNING`）**。要 60/5，证据链指向两条：

1. **先测出来是哪个节点给的 63**（一轮、只读为主）：
   - 现有探针只能看到最终 `featureType`，看不到命中节点。最省的办法是在 `ALGO_HYBRIDRAW_MASTER_HQRAW_200M` / `ALGO_HYBRIDRAW_MASTER_HQRAW`（节点 33/34）**区间内改一个无害数字**（例如把它们的 `planCondition` 下限改成 `0.000001`），看判决是否变化——变了说明节点进得去、只是被更早的节点截住；没变说明 6× 根本走不到这两个节点。
   - 同时把 `zoomRatio` 在条件里的真实取值测准（现有证据：请求倍率 2.0、显示倍率 6.0；第 253 轮把请求压到 1.0 就能拿 60/5，说明条件比的是**请求倍率**）。
2. **再决定动哪一刀**（候选，按代价排序）：
   - 让 6× 的请求倍率落在节点 34 的 plan A（0.999999–1.6）→ 等于第 253 轮的满幅路线，代价是取景变宽 2 倍 + 快门静默不落盘（已证），除非同时解决裁切与 capture；
   - 或者把节点 34 的 plan B（1.6–2.7 → `IZOOM_4X4_QBC_QUARTER_FOV`）改成 60/5 那套结果——先确认该 feature 在 HAL 上到底给的是不是满幅读出；
   - 200M 节点（91/0）这条路**暂时搁置**：它给的是 `HYBRIDRAW_QUADBAYER_200M / BINNING`，与「60/5」不是同一个东西，除非先确认 91 才是真 200M 读出的正确判决。

**每轮仍然必须**：`chcon` + 挂载 → 重启相机 → 采样 → 回滚（含调色盘 bind 复原）。

## 4. 若判决变 60/5 后要做的（成片验收）

1. 保持环境，确认 `60/5` 连续 ≥3 秒（同一 PID、`PHYSICAL_CAMERA_ID=3`、`android.control.zoomRatio=2.0`）。
2. 请 Zeku 按**一次**快门（不要自己点，除非他明确说「你点」）。
3. 收片：`ls -lt /sdcard/DCIM/Camera/IMG*.jpg | head -3`，确认新文件；`tools/phone.sh adb pull` 到 `artifacts/6x-200mp/samples/`。
4. 用 `python3 tools/hp_verdict.py <jpg>` 读尺寸 / `fType` / `bkMode` / `DZ` / 算法：
   - 期望：真高像素路径（`fType 60`、不含算法 45）、`DZ ≈ 2.2187`、等效 144mm、4:3；
   - 若成片是满幅 12288×16384，则再按 DZ 中心裁到约 7384×5539（≈40.9MP）作为交付形态。
5. 其他焦段回归：0.6×/1×/2.7× 各看一眼 + 各拍一张，确认未受影响。

## 5. 常用命令与位置

```bash
# 相机租约 + 装包 + 回滚模板：见 skill phone-sh-run-probe-with-rollback
tools/phone.sh status                       # 看装的是哪棵树/租约
tools/phone.sh run --purpose '...' -- bash -ec '<脚本>'   # 自动借还租约
tools/uiflow.py run --steps 'assertpkg:com.oplus.camera;tapx:975,2249;sleep:8'
tools/ui.py --grep 快门                      # 找 shutter_button 坐标

# 6× 判决采样（注意：su -c 用单引号时 $PID 不展开，要先把 PID 拼进字符串）
tools/phone.sh adb shell su -c "grep -h HighPixel200mFieldDiff /data/adb/lspd/log/modules_*.log | grep ' <PID>:' | grep -oE 'featureType=[0-9]+' | sort | uniq -c"

# 编译（实验树）
cd ../OmniCam-wt/6x/lafa-port
export JAVA_HOME=$HOME/tools/jdk17 ANDROID_HOME=$HOME/tools/android-sdk PATH=$HOME/tools/jdk17/bin:$PATH
flock -w 900 /tmp/omnicam_build.lock ./gradlew :app:assembleDebug --no-daemon --console=plain
```

- 主树基线 APK：`lafa-port/app/build/outputs/apk/debug/app-debug.apk`，sha256 `d416a8858910d2d0ec4ef5e4a56c6aa5e65fcf06c17d974b58a4ed91e2dc9176`
- 实验包：`../OmniCam-wt/6x/lafa-port/app/build/outputs/apk/debug/app-debug.apk`
- 探针源码：`../OmniCam-wt/6x/lafa-port/app/src/main/java/local/jiege/hook/highpixel/HighPixel200mFieldDiff.java`
- 判决配置副本：`artifacts/6x-200mp/decision/`
- 历史证据：`artifacts/6x-200mp/evidence/`

## 6. 已验证**无效**的路线（别再试，会浪费轮次）

| 路线 | 结论 |
|---|---|
| hook `bo.h1#getTransformMatrix` 改预览矩阵做中心裁切 | 代码命中但画面比例恒为 1.000，不是实际送屏链路 |
| hook `zf.u#B` → `com.oplus.camera.common.gl.j#k`（`gl.o`） | 同上，未命中实际绘制 |
| 会话 `KEY_DISPLAY_ZOOM_RATIO_VALUE` 6.0→12.0 | 同场景 A/B scale 1.0007（579 内点），只影响 UI 标签 |
| 会话尺寸改 16384×12288 + 请求倍率 1.0（得 60/5） | 取景变宽 2 倍，且**快门静默不落盘**（无新文件、无崩溃、无 capture 日志） |
| 只放宽 200M 节点外层门槛（1.01→2.3，内层 keep 1.6） | 6× 判决仍 `63/0`，与出厂一致（第 256 轮，17 帧） |
| 两处倍率门槛同时放到 2.3（配置读得到的前提下重做） | 6× 判决仍 `63/0`（第 256 轮，15 帧/10 秒）——节点 33 不在 6× 判决路径上 |
| ~~第 255 轮「两处放到 2.3 → 0/-1」~~ | 作废：那是 bind mount 文件被 SELinux 挡住、决策配置为空导致的假判决 |

**注意**：APS 判决 `60/5` 只代表**取景**判决，不代表拍摄链路可用（第 253 轮已证）。

## 7. 已知坑

- **bind mount 后必须改 SELinux 标签**：`chcon u:object_r:vendor_configs_file:s0 <源文件>`，否则相机 app 读不到、`Unlock25mp.stage` 报 `EACCES`、决策配置变空、判决一律 `0/-1`。模块 `palette.sh` 的 `bind_file` 一直这么做，抄它。
- **改完挂载必须重启相机**：生效的是 app 启动时从 `/odm` 复制并打补丁的 staged 副本（`files/jiege/unlock25mp/oplus_camera_preview_decision_config.json`），不重启就还是旧配置。验证继承：`ls -l` 该副本的 mtime 变新，解析它的 node33 看数值。
- **`umount` 前先看挂载栈**：`grep preview_decision /proc/self/mountinfo`，底下可能还有模块的调色盘 bind；误卸后用 `sh /data/adb/modules/lafa_look/bin/palette.sh apply` 复原（三个 config + basictone + libs），回读 md5 应为 `a9236079…`。
- `adb push` 到 `su -c mkdir` 建的 `/data/local/tmp` 子目录会 `Permission denied` → push 到根目录。
- `mount | grep` 会匹配到 `/odm` 本身的块设备挂载 → 用 `md5sum` 回读判断 bind mount 是否生效。
- `su -c '...'` 单引号里 `$PID` 不展开 → 在宿主侧把 PID 拼进命令字符串。
- 改判决配置是**全局**的（cameraserver 读），改错会影响所有焦段；必须节点区间替换 + 立刻回滚。
- REA 对本机原厂 APK 做类分析常常 `Java heap space`，用 `symbols_work/cam_txt` 文本索引定位，确证再回 REA。

## 8. 验收口径（用户已确认）

- 入口：哈苏超清 50MP 界面、现有 6× 按钮、2 亿像素开关**关闭**、原厂快门。
- 成片：等效 144mm、4:3、约 40.9MP 真实采样（`fType 60`、不含算法 45、`DZ≈2.2187`）。
- 取景与成片构图一致。
- 其他焦段不受影响。
