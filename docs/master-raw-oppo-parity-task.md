# 复刻 OPPO 同款「大师 RAW」任务书

> **交接对象**：新窗口的 AI 助手
> **目标机**：realme GT8 Pro（RMX5200 / lafa），相机 7.006.120
> **参考机**：OPPO Find X9 Ultra（PMA110 / ColorOS 17.0.1.200）、Find X10 Pro Max（PMX110 / 17.0.1.202 / 相机 7.013.51）
> **建立时间**：2026-11-23
> **上一轮结论**：见 [PMA110 ROM 对照取证](../artifacts/pma110/pma110-rom-findings.md)

---

## 0. 一句话目标

让 **大师模式选 RAW 时**，和 OPPO 参考机一样：**焦段能选、取景跟着镜头变、出有效 DNG**，同时 **JPG 的 SAT 多摄不被破坏**。

验收时必须分清四件事，别混为一谈：

| 维度 | 判据 |
|---|---|
| SAT 会话 | 日志里 `CameraEntry.k` 选的是多摄逻辑相机（大师 JPG 实测返回 **12**）还是物理镜头（专业模式实测 **0/2/6**） |
| 实际镜头 | 挡镜头看画面变不变；或 EXIF 的 focal / focal35 |
| DNG 有效性 | 文件非 0 字节、可解析为 TIFF/DNG、有 ColorMatrix 与 AsShotNeutral、画面不偏粉 |
| JPG 回归 | 大师 JPG 仍能 0.9×/2.7× 切镜出片（已验收，不能弄坏） |

---

## 1. 已经查清的现状（**不要重复验证**）

### 1.1 四组真机对照（2026-11-18，只读探针，已归档）

证据：`artifacts/master-sat-max/raw-route-probe.log`、`artifacts/master-sat-max/raw-route-four-way-findings.md`

| 组 | 现象 | 日志事实 |
|---|---|---|
| 大师 JPG | 正常，能切镜 | `master.mode.sat.support=true`；`CameraEntry.m: professional→camera_main`；`k→12` |
| 大师 RAW | **焦段不可选** | `DataKey.changed: pref_raw_control_key`；`BaseMode.la: um.n → super_raw`；**此后 CameraEntry.m/k 完全不再被调用** |
| 原厂专业 JPG | 能点，取景不变 | `sat.support=false`、`func_sat_camera=false`；`k→0/2/6`（物理镜头） |
| 原厂专业 RAW | 能点，2.7× 与 1× 同宽 | 同上，`la: um.n→raw` |

**关键结论**：两个断点互相独立
1. 大师 RAW 的焦段消失 = 切 RAW 后 App 不再走选镜头的路径（不是"SAT 把它关了"）
2. 原厂专业"能点但取景不变" = SAT 关着，选了物理镜头但预览流没跟着切

### 1.2 参考机到底怎么做的（**上一轮的结论要纠正**）

| 项 | PMA110 | PMX110 | lafa（模块当前挂载） |
|---|---|---|---|
| `professional_case` preview | `var_camera` | `rear_sat` | `var_camera` |
| `professional_case` RAW 流 | **每颗镜头各一个 `raw_output`**（main/wide/tele/ultra_tele） | 三摄 `raw_output` + `tuning_data_raw` | `raw16_output: rear_sat` + `raw_output: rear_sat` |
| `professional_hqraw_case` | 四摄 `capture_raw10_fullsize` + `raw_output` + 2dol/3dol | 三摄 fullsize + raw_output + dol | **三摄 `raw16_output`（照抄 PMX110 的结构）** |
| 处理普通 RAW 的决策节点 | 无裸 `raw` 节点；走 `ALGO_HR_MASTER_HQRAW`（hq_raw） | `ALGO_SUPER_RAW`（rawValue != none） | `ALGO_SUPER_RAW_NOLINT`（仅 super_raw） |

**由此得出三条硬结论**：

1. **OPPO 同款的大师 RAW 不是"三摄融合出一张 RAW"**。参考机的专业 RAW 是"按当前镜头出 RAW"，融合只出现在 HQ RAW 节点，且需要每颗镜头的 fullsize RAW10 读出。
2. lafa 原厂（未改）的 `professional_hqraw_case` 只有 **1 个** `raw16_output: rear_main`；**模块现在挂的版本是 3 个**（照抄 PMX110）——这正是历史上 RAW MAX 一按就 SIGABRT 的原因。
3. 两台参考机的决策表里**都没有**匹配裸 `raw` 的 professional 节点（PMA110 和 lafa 都没有；PMX110 只有 singleAlgo 的 `SINGLE_ALGO_RAW2YUV`）。所以"给 lafa 补一个 raw 分支"不是照抄，而是**新造**。

### 1.3 HAL 是同一代（**别再说"库没有这个能力"**）

`camera.oemlayer.v2.so` 关键符号数量完全一致：SATProfessionalMode 3 / SensorAggregations 21 / luxThreshs 8 / afThreshs 5 / RAWInPort 2 / rawalgo 86。

→ 能力差异来自**配置与传感器读出**，不是库缺少代码。
→ 但库**不能热替换**：依赖 OPPO 厂商 HAL 服务、sensor bridge、adapter/uilayer/logger、`/vendor/persist/camera` 标定。换库 = 换整条相机栈（红线，别做）。

### 1.4 已知的配置矛盾（**优先修**）

lafa 的 `com.oplus.raw10.high.picture.size = 8192x6144`，但本机 `dumpsys media.camera` 显示 RAW_SENSOR 上限只有 **4096x3072**（第 82 轮实测）。

→ App 按配置要 50MP，底层给不出 → `ForwardDeterminConfigInfo` 找不到 deterministic config → `SIGABRT`。

---

## 2. 我们缺什么（差距清单）

| # | 缺的东西 | lafa 现状 | 参考机 | 影响 |
|---|---|---|---|---|
| 1 | 能命中 `captureMode=PROFESSIONAL + raw` 的决策节点 | **完全没有**（multiAlgo/singleAlgo 都没有裸 `raw` 条件） | PMX110 用 `rawValue != none` 覆盖 | 普通 RAW 无分支 → captureMode 33 + ALGO_NONE → BasicTone/CFR 拒收 format 32 → 0B |
| 2 | `capture_raw16_cs` 流类型 | 无 | 两机都有（`capture_raw16_cs: rear_sat`） | 疑似"SAT 逻辑相机出 RAW16"的通道 |
| 3 | `capture_raw10_3dol` 流类型 | 无 | PMA110 有 | 3 帧 DOL，影响 HQ RAW 的动态范围 |
| 4 | `com.oplus.sat.stream.use.target.camera.type.size.support` | 缺省（false） | PMA110 = 1 | SAT 流是否按目标镜头类型取尺寸 |
| 5 | fullsize RAW10 读出能力 | 只有 4096×3072 | 8192×6144 / 200MP | 决定 HQ RAW 能不能做 |
| 6 | 大师 RAW 的引警：切 RAW 后选镜头路径被整体跳过 | — | — | 焦段轮盘消失的根因，**尚未定位到具体判据** |

---

## 3. 建议路线（分阶段，每阶段单变量、可回滚）

> **铁律**：一次只改一个变量；改完必须上机看日志；失败立刻回滚并把"排除了什么"写进 HANDOFF。

### Stage 0：取证（只读，不改任何行为）

目的：把"焦段为什么消失"和"传感器能出多大 RAW"这两件事钉死。

**0.1 传感器能力**
- `tools/phone.sh adb shell "su -c 'dumpsys media.camera'"` → 抓 `RAW_SENSOR` 的 `android.scaler.availableStreamConfigurations` 与 `availableRawSizes`
- 对比 `com.oplus.raw10.high.picture.size`（8192x6144）
- 产出：lafa 到底能不能出 8192×6144 的 RAW10

**0.2 焦段消失的断点**（关键实验）

写一个**默认关闭**的只读探针（marker 控制），在**大师模式切到 RAW 的那一秒**抓：
- `CameraManager` 的 DataKey 写入（尤其 zoom 相关：`pref_zoom_key`、`currentZoomValue`）
- 变焦视图的 `setVisibility / setEnabled / setAlpha`（`com.oplus.camera.feature.zoom` 下的类）
- CaptureParams 面板重建（`kf.n` / `um.n` 的菜单回调）
- 所有 `getSupportFunction` 调用（**这次要抓全量，不要只按关键字过滤**——上一轮按 raw/sat 过滤，结果什么都没抓到，说明真正原因不在这些 key 上）

产出：一份"切 RAW 前后做了什么"的调用序列，找出第一个把轮盘藏起来的调用点。

**0.3 当前挂载状态**
- `sh /data/adb/modules/lafa_look/bin/status.sh` 确认 master_sat 挂的是哪一版
- 确认 `hq.raw.support` 现在被模块强制为 0（RAW MAX 菜单不出现）

> Stage 0 全程只读，除了装探针 APK。做完写结论进 HANDOFF。

### Stage 1：用配置开关试探（不改决策表，最容易回滚）

按优先级逐个单测，每个测完删 marker 回滚：

1. **`com.oplus.sat.stream.use.target.camera.type.size.support = 1`**
   - 通道：`MasterModeUnlock` 的 vendor tag 注入（`TAGS_15` 那套）
   - 观测：大师 RAW 下轮盘是否出现、CameraEntry 是否被调用
2. **修 `raw10.high.picture.size` → `4096x3072`**
   - 目的：消除"配置骗 HAL"的隐患；这个改动本身也可能让 RAW MAX 不再崩
   - 观测：RAW MAX 是否还崩（这条可选，先只做 1）
3. **`pref_switch_dual_camera_key` / `raw.camera.type.support` 判据**
   - 参考机 `em.b0.Tb()` 对 `pref_raw_control_key` 的判断会查这两个
   - 但上一轮探针显示大师 RAW 下没查过这些 key → 先看 Stage 0.2 的结论再决定要不要试

**成功标准**：大师 RAW 下轮盘出现且点了画面会变。
**失败处理**：记录"哪个开关无效"，转 Stage 2。

### Stage 2：给决策表补分支（用现成的重映射机制）

**前提**：Stage 1 证明"轮盘消失"不是支持判据的问题，而是决策/会话层。

机制（已有，照抄）：
- `lafa-port/tools/patch_25mp.py`：解密 stock 配置 → 改 JSON → **用同一密钥重新加密**
- `lafa-port/app/src/main/cpp/unlock25mp.cpp` 的 `unlock25mpRemapPath`：marker 存在时把 `/odm/etc/camera/config/oplus_camera_preview_decision_config.json` 的读取重定向到 `files/jiege/unlock25mp/`
- 关闭 = 删 marker，`/odm` 一点没动

**要补的节点（建议先照抄再改）**：

参考 PMX110 的 `ALGO_SUPER_RAW`：
```json
{"mode":"ALGO_SUPER_RAW","condition":{"and":{
  "eq":["captureMode","APS_CAPMODE_PROFESSIONAL"],
  "not_eq":["rawValue","none"],
  "elt":["paramsHolder->exposure_time_from_app->-1->int64",66666666]}},
 "algoResult":[{"defaultResult":{
   "ApsRequestFormat":"APS_IMAGE_FORMAT_RAW16",
   "bracketMode":"APS_BRACKET_AUTO_NIGHT",
   "featureType":"APS_FEATURE_SUPER_RAW",
   "sceneMode":"APS_SCENE_SUPERRAW",
   "sensorMode":"APS_SENSOR_MODE_BINNING",
   "algoList":["APS_ALGO_SUPER_RAW"]}}],
 "nextMode":"ALGO_SINGLE_RAW","childMode":"ALGO_PARAM_SUPER_RAW"}
```

lafa 已有 `ALGO_SINGLE_RAW`（RAW16 / `APS_FEATURE_ZSL` / `APS_ALGO_RAW2YUV`），所以补这个节点后 `raw` 应该能走到 `ALGO_SINGLE_RAW`。

**注意**：lafa 的 `ALGO_SUPER_RAW_NOLINT` 只认 `super_raw`；新节点要放在它**前面**或改成覆盖 `raw`，避免两个节点打架。

**观测点**：`captureMode`、`rawValue`、命中的 `ALGO_*`、输出格式是否 RAW16、`writeDataByUri` 是否有 size。

### Stage 3：HQ RAW（可选，取决于 Stage 0.1 结论）

只有当 Stage 0.1 证明 lafa 能出 fullsize RAW10 才做。否则**不做**，并在 HANDOFF 写明"物理不可行"。

要照抄的：`professional_hqraw_case` 改回"每颗镜头一个 `capture_raw10_fullsize`"，并补 `com.oplus.200mp.raw10.support`（如果读得出）。

**风险**：三摄同时开 fullsize RAW10 = 历史崩机点。第一次只开**一颗**（`rear_main`）验证。

---

## 4. 红线（碰了要出事）

1. **不要换 `camera.oemlayer*.so` 或任何 /odm、/vendor 原生库**（=换整条相机栈，变砖风险）。
2. **不要直接把 3 摄 fullsize RAW16 打开**——这是已证实会 SIGABRT 的组合。
3. **不要动已验收的 JPG 路径**：`Wide21Stop`、`MasterModeUnlock.tagValue` 里 JPG 相关的部分。
4. **不要改 `/odm` 实体文件**，一律走 bind mount 或路径重映射；改完必须能一键退回。
5. **装 APK / 点屏 / 重启相机必须先借租约**（`tools/phone.sh`），用完立刻还。
6. 调试探针**默认关**（marker 控制），验收后删干净，HANDOFF 记"清了什么"。

---

## 5. 工具与命令速查

```bash
# 租约
tools/phone.sh status
tools/phone.sh acquire --purpose "大师 RAW 实验"
tools/phone.sh release

# 装 APK（先编译）
tools/wt.sh build <工作树名>
tools/wt.sh install <工作树名>

# 日志
LOG=$(tools/phone.sh adb shell "su -c 'ls -t /data/adb/lspd/log/modules_*.log | head -1'" | tr -d '\r\n')
tools/phone.sh adb shell "su -c 'grep -E \"MasterRawRoute|MasterMode|CameraEntry\" $LOG | tail -100'"

# 解密 ROM 相机配置（离线）
python3 tools/rom/oplus_decrypt.py <该ROM的libOplusSecurity.so> <加密配置> <输出>

# 当前挂载状态
tools/phone.sh adb shell "su -c 'sh /data/adb/modules/lafa_look/bin/status.sh'"
```

**现成的工作树**：`~/OmniCam-wt/satmax`（分支 `wt/satmax`，含 SAT 恢复 + 只读探针 `MasterRawRouteProbe`）。
注意：它基于 `da18fd9`，**落后 main 很多**；建议 `tools/wt.sh sync satmax` 或新建工作树从当前 main 起。

---

## 6. 关键文件索引

| 内容 | 路径 |
|---|---|
| 大师开关与 vendor tag 注入 | `lafa-port/app/src/main/java/local/jiege/hook/mastermode/MasterModeUnlock.java` |
| 只读探针（可复用/扩展） | `.../mastermode/MasterRawRouteProbe.java` |
| 变焦档位与 SAT 判据 | `lafa-port/app/src/main/java/local/jiege/hook/wide/Wide21Stop.java` |
| 决策表补丁（解密→改→重新加密） | `lafa-port/tools/patch_25mp.py` |
| 决策表路径重映射 | `lafa-port/app/src/main/cpp/unlock25mp.cpp` |
| 模块挂载的相机用例 | `module/lafa_look/payload/master_sat/camera_unit_config` |
| lafa 原厂用例（对照） | `artifacts/halcompare/lafa_camera_unit_config.json` |
| PMA110 配置（已解密） | `artifacts/pma110/rom/*.plain.json` |
| PMX110 配置（已解密） | `artifacts/x10pro/rom/config/*.plain.json` |
| 四组对照日志与结论 | `artifacts/master-sat-max/raw-route-probe.log`、`raw-route-four-way-findings.md` |
| ROM 对照报告 | `artifacts/pma110/pma110-rom-findings.md` |

---

## 7. 交接第一步要做什么

1. 读 `AGENTS.md`（项目铁律）+ `docs/HANDOFF.md` 最后一轮。
2. `git status --short` + `tools/phone.sh status`。
3. **从 Stage 0.2 开始**：写全量只读探针，抓"切 RAW 那一刻到底谁把轮盘藏了"。
   不要先改配置——上一轮的教训就是没定位就猜开关。
4. 每完成一个 Stage，把结论（尤其是**排除了什么**）写回 `docs/HANDOFF.md`。

**如果你只能做一件事**：做 Stage 0.2。把断点定位出来，比试十个开关都有价值。
