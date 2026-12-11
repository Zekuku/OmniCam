# 任务书：1× 的「真 25MP」（50MP 采集 → 缩到 5888×4416）

> 交给新窗口执行。开工三步：读 `AGENTS.md` → `git status --short` → `docs/HANDOFF.md` §0 与第 214 / 259 轮。
> 标「已查实」的都是当轮用真机照片或 smali 验过的，可直接引用；标「未知」的必须自己验。

## 0. 一句话

现在 1× 的 25MP 是 **12.5MP 采集 + `aps_algo_upscale` 放大**（fType 77、算法链里有 45）。
主摄**能**走真 50MP 读出（有反证照片）。本任务把 1× 也做成「真 50MP 采集 → 缩到 5888×4416」，
并且**不能弄坏现在已验收的 1× 25MP**（留 A/B 开关）。

## 1. 已查实（不要重做）

- **判真假三个指标，缺一不可**：MakerNote `fType`、算法链里有没有 `45`（upscale）、边缘能量 / 高频比。
  - 真图：`fType=60` 且 algo 列表**不含 45**；
  - 放大图：`fType=77`（或 63）且 algo 含 45。
  - 11-30 实测：1× 25MP = `77 / 含 45 / 边缘能量 29.6 / 高频 −5.78 dB`；3× 50MP = `60 / 无 45 / 46.7 / −1.37`。
- **主摄确实能出真 50MP**：`artifacts/25mp-decision/tmp/a1.jpg`（11-30 14:33，1×，24mm，DZ 1.1429）是 6144×8192、`fType 60`、无 45。
  当时的状态是**决策节点里的焦段窗口被整条删掉**（副作用、不可控）——这正是要复现的东西。
- **长焦已经有同款实现，照抄**：`lafa-port/app/src/main/java/local/jiege/hook/unlock25mp/Tele25Mp.java`
  1. 覆写 `Util.getHighPixelPictureSize(cameraType, pipeline)`；长焦是 `pipeline == 2`；
  2. 落盘尺寸由 `ApsProcessor.setCropSize` 定，ROM 缺 `com.oplus.down.scale.*` 尺寸表时**硬编码 ÷2**
     （两个候选分支都挂了运行时探针，拍一次全程零调用），所以给值要给 **2×**：11776×8832 → 5888×4416；
  3. 还要在 `ApsProcessor.createMetaItemInfo` 里对 `mApsDecisionFeatureType == 60` 打开 `mbOutputSizeDownScaleEnable`；
  4. 三重门控：25MP 开关 + marker `files/jiege/unlock25mp/tele25` + `files/jiege/live_mode == common`。
  5. 结果：3× 出 4416×5888、fType 60、无 45、边缘能量 69.6，8.7 MB。
- **APS 判决在另一个进程**（第 232 轮）：App 侧 hook 不到判决入参，只能读返回值（`mApsDecisionFeatureType` 在请求 tag 上）。
- **相机进程 logcat 看不到**：诊断用 `Log.i`（进 LSPosed 日志）或 native 的 `hookProbe`。

## 2. 未知（本任务的核心）

**Q1：什么条件让 1× 选中 `featureType 60`（50MP 计划）？** 现在 1× 固定 77。可用线索：
1. 11-30 14:33 那次 = 焦段窗口被删。把窗口改成几种写法，各拍一张 1×，看 fType 变不变：
   （a）现状 0.9999–1.05（77）；（b）整条删掉；（c）只留 1× 很窄的窗口。**一次只改一个变量**。
2. 对照**哈苏超清 50MP**同一焦段：那个模式一定走 60，比对请求 tag 差异：
   `mCaptureMode` / `mFullQBCOutputSizeType` / `mHighPictureSize` 相关字段 / `mbScaleEnable`。
3. 看 1× 时 `Util.getHighPixelPictureSize` 返回什么、`ApsRequestTag.mbHighPictureSizeEnable` 是否为 true。

> **Q1 决定成败**：如果 1× 根本无法进入 50MP 计划（受 sensor mode / 会话流限制），就此打住、写结论，不要硬凑。

**Q2：进得去之后，怎么只影响 1×？**
- 长焦用 `pipeline == 2` 区分；主摄大概是 `pipeline == 1`（**必须用日志确认，别照抄猜测**）。
- 门控照抄 `Tele25Mp`：新 marker（建议 `files/jiege/unlock25mp/main25`）+ `live_mode == common`；删 marker 即回到现在的放大 25MP。

## 3. 验收

| 项 | 期望 |
|---|---|
| 1× 尺寸 | 4416×5888 |
| 1× fType | **60** |
| 1× 算法链 | **不含 45** |
| 1× 边缘能量 | 明显高于 29.6（真 50MP 量级应在 60 以上） |
| 1× 体积 | 约 4–9 MB（不是 15 MB 的 50MP） |
| 回归 | 2×、3×（4416×5888）、哈苏超清 50MP、录像 各一张正常 |
| A/B | 删 marker → 回到放大 25MP；两侧都能出图 |

## 4. 红线

- 不动第 259 轮的长焦方案 `Tele25Mp`，也不动第 214 轮的决策配置放宽与焦段窗口。
- 不写 `/odm`、不重建 palette 挂载；所有投放走 `files/jiege/`。
- 能出 5888×4416 ≠ 真 25MP：必须 `fType=60` 且无 45。拿不到就停，写清试了什么、排除了什么，**不要用放大图冒充**。

## 5. 工具与证据

| 内容 | 路径 |
|---|---|
| 长焦实现（照抄模板） | `lafa-port/app/src/main/java/local/jiege/hook/unlock25mp/Tele25Mp.java` |
| 决策配置放宽（第 214 轮） | `lafa-port/app/src/main/java/local/jiege/hook/unlock25mp/Unlock25mp.java`、`tools/patch_25mp_decision.py` |
| 读 fType / algo | `artifacts/25mp-decision/tmp/ftype.py` |
| 读 JPEG 尺寸 | `artifacts/25mp-decision/tmp/jsize.py` |
| 边缘能量 / 高频比 | `artifacts/25mp-decision/tmp/compare3.py` |
| 1× 真 50MP 反证 | `artifacts/25mp-decision/tmp/a1.jpg` |
| 1× 放大 25MP 对照 | `artifacts/25mp-decision/tmp/a.jpg` |
| 3× 真 25MP 对照 | `artifacts/25mp-decision/tmp/tele25.jpg` |

## 6. 工程约定

- 相机 UI（切模式 / 点快门 / 改设置）交给 Zeku；租约走 `tools/phone.sh`（`acquire` / `run` / `release`），只读 adb 免租约。
- 装包前 `tools/phone.sh status`：手机现在装的是第 259 轮包 `59052625…`；另一窗口可能要回滚到 `b9ce9234…`。
- 探针一律 marker 化、默认关；收工删干净并写 HANDOFF 新的一轮。
