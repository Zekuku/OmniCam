# 大师模式 JPG MAX / RAW MAX 任务书（v2）

> **交接对象**：新窗口 AI 助手
> **目标机**：realme GT8 Pro（RMX5200 / lafa），相机 7.006.120
> **参考机**：OPPO Find X9 Ultra（PMA110）、Find X10 Pro Max（PMX110）
> **建立**：2026-11-24　**v2 更新**：2026-11-24（大师 RAW 验收后补充前置约束）

---

## 0. 目标与验收

| 格式 | 菜单值 | 期望 | 验收标准 |
|---|---|---|---|
| JPG MAX | `jpg_max` | 大师「格式」里出现 **JPG MAX** | 能拍、出约 50MP JPG、颜色正常、相机不崩 |
| RAW MAX | `hq_raw` | 「格式」里出现 **RAW MAX** | 能拍、出有效 DNG（非 0、TIFF 可解析、有 ColorMatrix/AsShotNeutral、不偏粉）、不崩 |

**硬性回归要求（v2 新增，最高优先级）**
大师 RAW 已验收，以下三件事**必须保持不变**：
1. 大师 RAW 能选焦段
2. 大师 RAW 出有效 DNG
3. 大师 JPG 的 SAT 多摄（0.9× / 2.7× 切镜）照旧

---

## 1. 前置状态：大师 RAW 现在是怎么实现的（**动 MAX 前必须看懂**）

源码：`lafa-port/app/src/main/java/local/jiege/hook/mastermode/MasterModeUnlock.java`

| 机制 | 现状 |
|---|---|
| 版本号 `VERSION` | `"2.0"` → **JPG MAX 不出现** |
| `tagValue()` | `com.oplus.feature.master.hq.raw.support` 强制返回 `"0"` → **RAW MAX 不出现** |
| SAT | `TAGS_15` 里 `master.mode.sat.support = "1"`，不再被覆盖 |
| 大师 RAW | hook `BaseMode.la()`：只在 `um.n` 实例上把 `"raw"` 改答 `"super_raw"` |
| capMode | hook `ApsDataConvert.getApsModeName`：`"master"` → `"professional"` |

### 1.1 三种格式在决策表里是**互斥的三条路**（v2 关键认识）

| 格式 | `raw_value` | 命中节点 | 关键前提 |
|---|---|---|---|
| 普通 RAW | `super_raw` | `ALGO_SUPER_RAW_NOLINT` → `ALGO_SINGLE_RAW` | `captureMode == PROFESSIONAL`（模块已改写保证） |
| RAW MAX | `hq_raw` | `ALGO_HYBRIDRAW_MASTER_HQRAW` | 50MP 级 RAW 读出 + `hqRawIsoLimiter`/`hqRawLuxLimiter` |
| JPG MAX | `jpg_max` | 同上 | 同上 |

**好消息**：因为三条路互斥，**做 MAX 不需要动 `la()` 的 super_raw 映射**。
**纪律**：任何情况下都不要为了 MAX 去改 `la()` 或 `ApsModeName` 的 hook——那会直接影响已验收的 RAW。

---

## 2. 已查清的事实（**不要重复验证**）

### 2.1 两个菜单的门控（精确到字节码）

| 格式 | 门控 | 位置 |
|---|---|---|
| RAW MAX | `CameraConfig.getConfigBooleanValue("com.oplus.feature.master.hq.raw.support")` | `em.n0.ek()` |
| JPG MAX | `CommonUtil.isMasterModeSupportJpegMax()` = `isSupportMasterModeV21()`（`master.mode.version` **精确 == 2.1f**） && `CameraConfig.d("com.oplus.feature.master.jpg.max.support", true, false)` | 同上 |

证据：`artifacts/x10pro/master-routing/max-gates.txt`、`format-branches.txt#L1097`

**lafa 实测配置值**（`artifacts/plk110/config/lafa_oplus_camera_config.json`）：

| tag | lafa | 说明 |
|---|---|---|
| `master.jpg.max.support` | **缺失** | 代码默认 true → **JPG MAX 实际只卡版本号** |
| `master.mode.version` | 缺失（模块注入 2.0） | |
| `master.hq.raw.support` | 0（模块注入后被 `tagValue` 压回 "0"） | |
| `raw10.high.picture.size` | **8192x6144** | 与实际能力矛盾，见 2.3 |
| `high.picturesize` | 8192x6144 | |
| `200m.supported.picturesize` | 16384x12288 | |
| `200mp.raw10.support` | **缺失**（PMA110 = 1） | |
| `high.pixel.support.hybridraw` | 1 | |

### 2.2 历史失败（第 82 轮，有日志）

| 现象 | 根因 |
|---|---|
| 选 RAW MAX 按快门 → 相机闪退 | App 请求 `professional_hqraw_case` + **三摄** `8192×6144` RAW16 → `ForwardDeterminConfigInfo` 找不到 deterministic config → SIGABRT |
| 压到 12MP 硬跑 | 出 7488×5616（≈42MP）但**惨白偏粉**：缺 `HYBRID_RAW_IPE_GAMMAY` / `com.oplus.gamma.info` / LTM 锚点 |
| JPG MAX | 同样 42MP 偏粉（同一条链） |

### 2.3 配置与硬件的矛盾（**整件事的总闸**）

lafa 配置写 `8192x6144`（50MP），但第 82 轮 `dumpsys media.camera` 实测 `RAW_SENSOR` 上限只有 **4096×3072**。

两种可能，必须先分辨：
- **配置吹牛**：HAL 只给 binned RAW → fullsize 物理不可行 → 两个 MAX 都做不了
- **当时抓取状态特殊**：实际支持 fullsize → 有希望

### 2.4 参考机基线

| 项 | PMA110 | PMX110 | lafa（模块挂载版） | lafa（原厂） |
|---|---|---|---|---|
| `professional_hqraw_case` | 四摄 fullsize + raw_output + 2dol/3dol | 三摄 fullsize + raw_output + dol | **三摄 `raw16_output`** | **只有一个 `raw16_output: rear_main`** |

**v2 新增判断**：历史上唯一崩机的组合是「**三摄 × 8192**」；「**单摄 × 8192**」从未被单独验证过。这是本轮最有价值的第一个实验（见 Stage 0.2）。

### 2.5 HAL 同源（别再怀疑"库没能力"）

`camera.oemlayer.v2.so` 关键符号数量与 PMA110 完全一致（SATProfessionalMode 3 / SensorAggregations 21 / rawalgo 86）。
→ 差异来自配置与传感器读出，不是库缺代码。**但库不能换**：依赖整条相机栈与标定。

---

## 3. Stage 0：只读取证（**必须先做**）

### 0.1 传感器到底能出多大 RAW

```bash
tools/phone.sh adb shell "su -c 'dumpsys media.camera'" > /tmp/camcap.txt
```
抓三处：`android.sensor.info.pixelArraySize`、`android.sensor.info.activeArraySize`、`availableStreamConfigurations` 里 `RAW_SENSOR/RAW10/RAW16` 的尺寸列表。

**判读**：
- pixelArraySize = 8192×6144 **且** RAW 支持 8192×6144 → fullsize 可用，有希望
- pixelArraySize = 8192×6144 但 RAW 最大 4096×3072 → HAL 只给 binned RAW，**直接停手写结论**
- pixelArraySize 只有 4096×3072 → 传感器就是 12MP 级，同样做不了

### 0.2 ★ 单摄 fullsize RAW 可行性（v2 新增，**本轮最关键的一步**）

历史崩机是「三摄 × 8192」。单摄从没测过。所以：

1. 把 `professional_hqraw_case` 改成**只有一颗镜头**、**只有一条 raw16**（照抄 lafa 原厂那版）
2. 开菜单门控（`hq.raw.support=1`）
3. 拍一张，看三件事：**崩不崩 / 文件多大 / 相机给的是什么尺寸**

**这一步的判据**：
- 不崩且出非 0 文件 → 单摄 fullsize 链路通，MAX 有希望，继续 Stage 2/3
- 崩 → 记录崩溃栈，说明 fullsize RAW 真的不可用，MAX 只能锁 12MP 或放弃

### 0.3 确认当前挂载的用例

```bash
tools/phone.sh adb shell "su -c 'md5sum /odm/etc/camera/config/camera_unit_config'"
md5sum module/lafa_look/payload/master_sat/camera_unit_config
```
一致 = 挂的是模块版（**三摄 raw16，开 RAW MAX 必崩**）→ 必须先改用例再开菜单。

### 0.4 只读探针（照抄现成的）

`MasterRawRouteProbe` 已有骨架（`.../mastermode/MasterRawRouteProbe.java`），扩展记录：
- `ProfessionalMode.isFullSizeEnable()` → 决定用哪个 case
- `buildStreamSurface` 的 caseName、`surfaceSizeList`（几条流、每条多大）
- `writeDataByUri` 的 size

---

## 4. 分阶段路线

> **铁律**：一次只改一个变量；改完立刻上机看日志；崩了立刻回滚。
> **顺序**：**先改用例，再开菜单**。反过来菜单一出现、一选就崩（第 82 轮已证）。

### Stage 1：JPG MAX（先做，风险最低）

**v2 推荐方案 A（更安全）**：hook 门控，不动版本号
- 在 `MasterModeUnlock` 里加一个 marker 控制的 hook：`CommonUtil.isMasterModeSupportJpegMax()` → `true`
- 理由：`master.jpg.max.support` 在 lafa 缺失、代码默认 true，所以 **JPG MAX 实际只卡版本号**；直接答 true 就能绕开 2.1
- 好处：**不牵动大师 UI 资源**（lafa 的大师资源只做到 2.0）

**方案 B（原方案，风险高）**：`VERSION` 改成 `"2.1"`
- 会牵动整套大师 UI / 预设 / 影调
- 只在方案 A 失败后再试

**验证**：菜单出现 JPG MAX → 拍一张 → 看尺寸/颜色/是否崩。

**可证伪假设**：如果 A 方案菜单不出现，说明还有别的门（资源缺失/列表白名单），记录下来转 B。

### Stage 2：RAW MAX 单摄最小可用

前提：Stage 0.2 已证明单摄 fullsize 可行（或已明确只能 12MP）。

步骤：
1. `professional_hqraw_case` 改成**单摄**（只有 `rear_main`，照 lafa 原厂）
2. 去掉 `tagValue()` 里 `hq.raw.support → "0"`
3. 装机 → 菜单出现 RAW MAX → 拍一张
4. 记录：崩不崩、文件大小、尺寸、颜色

**判据**：不崩 + 非 0 文件 = 链路打通；颜色属 Stage 3。

### Stage 3：尺寸与颜色

- **尺寸**：能出 fullsize → 每次只加一颗镜头（先 wide，再 tele），每步都测；不能 → 锁 12MP 并写明物理上限
- **颜色（42MP 偏粉）**：根因是缺 `HYBRID_RAW_IPE_GAMMAY` / `com.oplus.gamma.info` / LTM 锚点
  - 先抓 `ApsCaptureResult` 的 metadata key 列表，确认这些到底有没有
  - 有但没被用 → 查决策节点的 `algoList` 缺哪个算法
  - 根本没有 → 这条路走不通，写结论收工

### Stage 4（可选）：对照参考机补配置

PMA110 独有、lafa 缺失的：`capture_raw16_cs`、`capture_raw10_3dol`、`com.oplus.200mp.raw10.support`、`sat.stream.use.target.camera.type.size.support`
**注意**：这些是"参考机能用"的前提，不是"补上就能用"的充分条件（还要求传感器读得出）。

---

## 5. 红线

1. **不要动大师 RAW 的现有实现**：`BaseMode.la()` 的 `super_raw` 映射、`ApsDataConvert.getApsModeName` 的 master→professional、SAT 开关。这些已验收。
2. **不要一次改多个**：门控、用例、尺寸，三样分开测。
3. **不要开着三摄 RAW16 上机**：已证实 SIGABRT。第一次只开一颗。
4. **不要换 HAL 库**（`camera.oemlayer*.so`）：换库=变砖风险。
5. **不要直接改 `/odm` 实体文件**：走 bind mount 或路径重映射，必须能一键退回。
6. **相机崩了先回滚再看日志**，别连续重启。
7. 装 APK / 点屏 / 重启相机必须借 `tools/phone.sh` 租约，**用完立刻还**。
8. 调试探针默认关（marker），验收后删干净并写进 HANDOFF。

---

## 6. 工具与命令

```bash
tools/phone.sh status
tools/phone.sh acquire --purpose "MAX 实验"
tools/phone.sh release

tools/wt.sh add maxfmt        # 独立工作树，避免和别的窗口抢
tools/wt.sh build maxfmt
tools/wt.sh install maxfmt

LOG=$(tools/phone.sh adb shell "su -c 'ls -t /data/adb/lspd/log/modules_*.log | head -1'" | tr -d '\r\n')
tools/phone.sh adb shell "su -c 'grep -E \"MasterMode|MasterCapMode|hq_raw|jpg_max|buildStreamSurface\" $LOG | tail -120'"

tools/phone.sh adb shell "su -c 'dumpsys media.camera'" | grep -A3 -i raw
tools/phone.sh adb shell "su -c 'sh /data/adb/modules/lafa_look/bin/status.sh'"
```

---

## 7. 关键文件索引

| 内容 | 路径 |
|---|---|
| 版本号 / vendor tag / `tagValue()` | `lafa-port/.../mastermode/MasterModeUnlock.java` |
| 只读探针（可扩展） | `lafa-port/.../mastermode/MasterRawRouteProbe.java` |
| 相机用例（模块挂载版） | `module/lafa_look/payload/master_sat/camera_unit_config` → `professional_hqraw_case` |
| 用例挂载 | `module/lafa_look/bin/master_sat.sh` |
| lafa 原厂用例（**单摄基准**） | `artifacts/halcompare/lafa_camera_unit_config.json` |
| 菜单门控字节码 | `artifacts/x10pro/master-routing/max-gates.txt`、`format-branches.txt` |
| 决策节点 | `artifacts/x10pro/rom/config/lafa_preview_decision_config.plain.json`（搜 `ALGO_HYBRIDRAW_MASTER_HQRAW`） |
| 参考机配置 | `artifacts/pma110/rom/*.plain.json`、`artifacts/x10pro/rom/config/*.plain.json` |
| 决策表可回滚修改 | `lafa-port/tools/patch_25mp.py` + `lafa-port/app/src/main/cpp/unlock25mp.cpp` |
| 第 82 轮失败记录 | `docs/HANDOFF.md` 搜「第 82 轮」 |
| ROM 对照报告 | `artifacts/pma110/pma110-rom-findings.md` |

---

## 8. 交接第一步

1. 读 `AGENTS.md` + `docs/HANDOFF.md` §0 与最后两轮。
2. `git status --short` + `tools/phone.sh status`。
3. **先做 Stage 0.1 和 0.2**（两个数字决定一切）：
   - 传感器 RAW 尺寸上限
   - **单摄 8192 到底崩不崩**
4. 结论写进 HANDOFF 再动代码。

**如果只能做一件事**：做 Stage 0.2。花几分钟就能知道这条路是"有希望"还是"物理不可能"，比盲目改开关有价值得多。
