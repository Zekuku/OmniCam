# 大师 RAW（普通 RAW）复刻任务书 v1（交接新窗口）

> **目标机**：realme GT8 Pro（RMX5200 / lafa），相机 7.006.120，Android 17
> **参考机**：OPPO Find X9 Ultra（PMA110）、Find X10 Pro Max（PMX110）
> **建立**：2026-11-26 21:05，作者：上一窗口（第 168 轮）
> **本任务只做一件事**：让**大师模式的普通 RAW** 按参照机的链路出片。**RAW MAX 不在本任务内**（下一本任务书）。

---

## 0. 目标与验收

| 项 | 标准 |
|---|---|
| 代号 | 大师在 APS 里保持原厂 `master`（**禁止**改写成 professional，见 §5） |
| 出片 | 大师 1× 普通 RAW 出 4096×3072 真 DNG，可解码，含 ColorMatrix / AsShotNeutral，不偏粉 |
| 决策 | 探针里 `featureType` 不再是 **1（none）**；落到参照机同款的那个功能族 |
| 回归 | 不崩、不黑屏；大师 JPG 保持原样可用 |

---

## 1. 现状（第 168 轮实测，别重复踩）

1. **代号已恢复原厂**：`ApsDataConvert.getApsModeName` 的 master→professional 映射**已从代码删除**（`wt/maxv3` 提交 `ba38e16`）。当前手机装的就是这个包（`caa6717e…`）。
2. **结果就是拍不出**：大师普通 RAW 0 字节——这是 Zeku 明确接受的起点（"推倒重来"）。
3. **探针实测**（`MasterMaxProbe`，marker `master_max_probe`）：

| 场景 | capMode | featureType | 说明 |
|---|---|---|---|
| 大师 RAW（代号 master） | `master` | **1 = none** | 没有任何节点命中 |
| 大师 RAW MAX（代号 master） | `master` | **1 = none** | 同上，且按快门会 HAL abort |
| GR RAW MAX（对照组，能出 50MP） | `grmode` | **60** + bracket 35 | 说明本机传感器/链路有能力 |

4. **为什么是 none（关键线索）**：
   - lafa 决策表的 `raw_value` 词汇只有 **`none` / `hq_raw` / `jpg_max`——根本没有 `raw`**。App 在大师选 RAW 时发的值是 `raw`，**没有任何节点认这个词**。
   - 第 82 轮的解法是把 `raw` 改答 `super_raw`（专业模式的词）再把代号改 professional，才借到 `ALGO_SUPER_RAW_NOLINT`。这就是被 Zeku 否掉的嫁接。
   - 本机唯一认 master 代号的节点只有三个：`ALGO_MFNR`(7)、`ALGO_HYBRIDRAW_MFNR`(19)、`ALGO_HYBRIDRAW_MASTER_MODE`(30)。而 30 的条件是
     `(captureMode==MASTER||GRMODE) && (turboRawNightLimiter==true || exposure_time_from_app!=-1 || iso_value_from_app!=-1)`
     → **自动曝光时三个全假 → 不命中 → 掉到 `ALGO_NONE` → 0 字节**。

---

## 2. 核心假设（先证伪/证实再动手）

- **H1（最可能）**：参照机的**大师 RAW 就是发 `hq_raw`**，没有 `raw` 这个词。
  证据：PMA110 / PMX110 两张表里 `raw_value` 只出现 `hq_raw` / `jpg_max` / `none`；PMA110 的 master 节点
  `ALGO_HR_MASTER_HQRAW`(84) 条件是 `raw_value ∈ {hq_raw, jpg_max} && exposure≤66ms && hqRawIsoLimiter && hqRawLuxLimiter`，
  50MP 是 **defaultResult**（RAW10 / QUADBAYER / 2DOL / HR_PSL_QBC），12MP 降档由 limiter 决定。
  ⇒ 也就是说：**参照机上「大师 RAW」与「大师 RAW MAX」是同一条链路**，档位由 ISO/lux 自己降。
- **H2**：lafa 的 master 分支不仅少词，还缺 `algo_switch_config` 的 master 节与特性表绑定（本机大师是我们解锁出来的，ROM 里对应节可能是空的）。
- **验证 H1 的第一步不用上机**：反编译参照机相机 APK，看大师格式菜单里 RAW / RAW MAX 分别发什么 `raw_value`；再看 `BaseMode.la()` 的等价实现。

---

## 3. 执行顺序（一次只动一个变量）

### Stage A：离线取证（不碰手机）
1. 参照机 APK（`artifacts/x10pro/camera_7.013.51.apk`）里找大师格式的 raw_value 出口（`la()` 等价方法 / `mRawValue` 赋值点），确认 H1。
2. 比对 `algo_switch_config`：`artifacts/pma110/rom/oplus_camera_algo_switch_config.plain.json`、`artifacts/x10pro/rom/config/lafa_algo_switch_config.plain.json` 的 **master 拍照/预览节** vs 我们注入的 `MasterModeUnlock.MASTER_CAPTURE`（来自一加 15）。
3. 比对 `camera_unit_feature_config.protobuf`：master 模式绑定了哪些 usecase（`artifacts/pma110/rom/camera_unit_feature_config.protobuf`、`artifacts/x10pro/rom/config/camera_unit_feature_config.protobuf` vs 设备上那份）。
4. **产出**：一份"缺什么"的清单，每一条注明参照机出处（文件+行/字段）与本机现状。

### Stage B：最小补丁（marker 门控，默认关）
- 依 Stage A 清单，**整块搬**参照机的节点/配置节，不自己编条件、不改代号。
- 若 H1 成立，最小改动可能只是：大师选 RAW 时让 `BaseMode.la()` 的返回值跟参照机一致（发 `hq_raw`），并复用已备好的 `ALGO_HYBRIDRAW_MASTER_HQRAW` 块（本窗口已在 `natural_mode.cpp` 写好 `patchMasterMaxHqraw`，marker `master_max_hqraw_case`，可直接复用）。
- 门控 marker 建议：`master_raw_native`。

### Stage C：上机判据

| 探针看到 | 结论 |
|---|---|
| `featureType` 从 1 变成 60 族（QUADBAYER）或参照机同族 | 决策通了 → 按快门看 DNG |
| 仍是 1 | 词/节点都不对 → 回 Stage A 查 raw_value 出口 |
| 崩（SIGABRT in `vendor.qti.camera.provider-service_64`） | 决策与流不匹配 → 见 §4 的 abort 语义 |

---

## 4. 已知坑（每一条都真踩过）

1. **手写 bind mount 必须 `chcon u:object_r:vendor_configs_file:s0`**。漏了这一步相机直接打不开：
   `CameraUnitImpl: checkAuthenticationPermission, config file not exist` → `CameraUnitClient` 为 null → 启动 NPE 连崩。
2. **marker 必须在相机进程启动前存在**：决策表只在启动时解密一次，装完包再补 marker 等于没开。
3. **改配置/挂载前先 `umount` 旧层**：目标已是 mount point 时再 bind 会静默失败。
4. **取证明器**：marker `files/jiege/natural/dump` → 相机启动后把**解密后的决策表**写成 `natural/dec_*.bin`（最多 16 份）。
   这是判断"补丁到底进没进决策表"的唯一可靠手段，**取证完记得删 marker 和 dec_*.bin**。
5. **logcat 默认只有 256 KiB**，一转眼就滚掉；抓崩溃要立刻 `adb logcat -b crash -d`，或先调大缓冲。
6. **HAL abort 语义**：`ChiMetadatamanagerImpl::GetFreeHolder` ← `ChxOfflineMetaOps::OfflineMetadataCreateWithUsage` ← `OemLayer::OUsecaseDefault::CreateCaptureRequestInputMeta`
   = **决策要的流和请求里实际给的流不一致**（例如决策要 QBC/2DOL，请求只有 12MP），不是算法崩。
7. **不要连续重启**：HAL abort 后 provider 会自己重启，等它起来再操作。

---

## 5. 纪律与红线

1. **不许改大师代号**（master→professional 或任何别名），不许借 GR / 专业模式的链路。缺什么就搬什么。
2. **不碰**已验收路径：`calculateFinalSize`、`PopPreviewSplit`、SAT 开关、大师 JPG 的实现。
3. **一次一个变量**，每个变量一个 marker，默认关；验收后删干净并写 HANDOFF。
4. 只走 `/data/adb/pop/` + bind mount，**不写系统分区实体文件**。
5. 上机必须 `tools/phone.sh acquire`，相机一停立刻 `release`。
6. 装包前先 `tools/phone.sh status`：手机上现在是我的实验包 `caa6717e…`，覆盖前记下 sha256。

---

## 6. 设备现状（2026-11-26 21:05）

| 项 | 值 |
|---|---|
| 已装 APK | `caa6717e20d98a2c…`（代号映射已删；有 MAX 探针与 50MP 决策块补丁，均 marker 门控） |
| 用例挂载 | `1cbda986…`（参照机单摄 4 流版，来自 `/data/adb/pop/camera_unit_config_max_ref_min`） |
| marker | 仅 `master_max_probe` |
| 相机 | 已停，租约已还 |
| 回滚 | `artifacts/max-v3/rollback/local.jiege.camera.ea22daad-rollback.apk` + `artifacts/max-v3/rollback.sh` |

> 注：当前用例是给 RAW MAX 用的 4 流版。做大 师普通 RAW 时如果它干扰判断，可先 `umount` 回原厂（`master_sat.sh on` 恢复模块版），**一次只改一处**。

---

## 7. 命令与文件索引

```bash
tools/phone.sh status | acquire --purpose "..." | release
tools/wt.sh add rawv1 && tools/wt.sh build rawv1 && tools/wt.sh install rawv1
# 探针：读 LSPosed 日志里的 MasterMaxProbe 行
ADB=/mnt/c/Windows/system32/adb.exe
LOG=$($ADB shell "su -c 'ls -t /data/adb/lspd/log/modules_*.log | head -1'" | tr -d '\r')
$ADB shell "su -c 'grep -a MasterMaxProbe $LOG'" | sed 's/.*MasterMaxProbe: //' | tail -14
```

| 内容 | 路径 |
|---|---|
| 本轮交接与结论 | `docs/HANDOFF.md` §第 168 轮；`docs/max-formats-task-v3.md`（MAX 三步，含 GR 对照数据） |
| 只读探针 | `lafa-port/.../mastermode/MasterMaxProbe.java`（marker `master_max_probe`） |
| 决策块补丁（可复用） | `lafa-port/app/src/main/cpp/natural_mode.cpp` → `patchMasterMaxHqraw`（marker `master_max_hqraw_case`） |
| 解密后决策表 dump | marker `files/jiege/natural/dump` → `natural/dec_*.bin` |
| lafa 决策表（明文） | `artifacts/x10pro/rom/config/lafa_preview_decision_config.plain.json` |
| PMA110 决策表 | `artifacts/pma110/rom/oplus_camera_preview_decision_config.plain.json` |
| PMX110 决策表 | `artifacts/x10pro/rom/config/oplus_camera_preview_decision_config.plain.json` |
| 参照机用例 | `artifacts/x10pro/rom/config/camera_unit_config`、`artifacts/pma110/rom/camera_unit_config` |
| 本机用例（原厂） | `artifacts/halcompare/lafa_camera_unit_config.json` |
| 大师开关代码 | `lafa-port/.../mastermode/MasterModeUnlock.java` |
| 第 168 轮证据 | `artifacts/max-v3/stage1-findings.md`、`artifacts/max-v3/stage2/dec/` |

---

## 8. 交接第一步 checklist

1. 读 `AGENTS.md` → 本文件 → `docs/HANDOFF.md` 第 168 轮（含"已作废结论"）。
2. `git status --short` + `tools/phone.sh status`（确认手机装的是谁、相机是否被占）。
3. **先离线做 Stage A**，产出"缺什么"清单再谈改代码；不要一上来就装包试。
4. 每步结论写进 HANDOFF（失败也要写：排除了什么）。
5. 收工：撤 marker、删 `natural/dec_*.bin`、还租约、写 HANDOFF、commit。

**如果只能做一件事**：先把 Stage A 的第 1 条做掉——**确认参照机大师 RAW 发的到底是不是 `hq_raw`**。这一条决定后面是"补一个词"还是"搬一整条链"。
