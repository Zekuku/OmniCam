# 受控任务：定位 XPAN 开时专业 RAW 变暗/raw-only DNG 的原因

- 建立时间：2026-12-06 15:00（+08:00）
- 背景：M1.0b 中「大师关 + XPAN 开（最小变体）」时，专业 1× RAW 出 25.5MB 无预览 raw-only DNG（CRFU，相册暗）；XPAN 关后恢复 9.76MB 标准 DNG（预览+SubIFD 16bit CFA compression 7）。旧 XPAN+SAT 路径拍专业 RAW 直接快门不落盘、相机卡死。M1.0b 因此不通过。
- 本任务目标：在**不改 professional_case/SAT、不把旧 XPAN payload 整套搬回、不真写分区**的前提下，单变量定位到底是下面哪一个因素导致专业 RAW 走 raw-only/暗路：
  - H1：APK `MasterModeUnlock.patch()` 在 xpan-only 时写的 `com.oplus.feature.professional.super.raw.force=0`（下称 force_super_raw）；
  - H2：APK `MasterModeUnlock.patchAlgoSwitch()` 在 xpan-only 时补的 master capture/preview 算法节；
  - H3：native XPAN `xpan_limits`（放宽真 50MP 的 native 决策表改写）。
- 本任务**不是** M1.0b 的补做，不改变 M1.0b「不通过」结论；产出是归因和下一步建议。

## 1. 已确认事实

| 场景 | 结果 | 证据 |
|---|---|---|
| M1.0a：XPAN 关，master off，stock professional_case | 10.1MB 标准 DNG（JPEG 预览 + SubIFD 16bit CFA compression 7） | artifacts/master-x10/round1-m10a/after/samples/IMG20261206134422.dng |
| M1.0b：XPAN 开，最小变体，relax 开 | 25.5MB raw-only DNG（IFD0 16bit CFA compression 1，无 strip/SubIFD/预览，payload 372632 起 CRFU），暗 | artifacts/master-x10/round2-m10b/after-first/samples/IMG20261206144421.dng、…144517.dng |
| M1.0b：XPAN 关，stock | 9.76MB 标准 DNG（预览+SubIFD compression 7） | artifacts/master-x10/round2-m10b/after-off/samples/IMG20261206145241.dng |
| 旧 XPAN+SAT：XPAN 开 | 专业 RAW 快门不落盘、相机卡死 | artifacts/master-x10/round2-m10b/professional-raw-analysis.md |
| professional_case | 最小变体和 M1.0a 都是 5 项全 var_camera | after-first/after-off check_xpan_variant 20/20、17/17 |

## 2. 单变量测试矩阵

所有拍摄统一：大师关；专业模式；1×；RAW（不选 JPG+RAW）；每次改配置后 force-stop 重开相机；同一室内场景/光线；拍完立刻拉文件，等 2 秒确认 size 稳定。判据：

- **标准 DNG**：有 273/279 strip、330 SubIFD、JPEG 预览、IFD0 compression 7，大小约 9–11MB；
- **异常 raw-only**：IFD0 compression 1、无 strip/SubIFD/预览、payload 372632 起 CRFU，大小约 25.5MB；
- 同时记录 LSPosed 日志（MasterMode/patched vendor tags/algo_switch）、native_probe（xpan limits / HDR patches）、相机日志（mOperationMode/mModeName/mCameraType）。

| # | XPAN | relax（xpan_limits_relax） | APK 诊断 marker | 期望/判据 |
|---|---|---|---|---|
| T0 | 关 | — | 无 | 已测：标准 DNG（基线） |
| T1 | 开（最小变体） | 开 | 无 | 已测：raw-only 暗（基线异常） |
| T2 | 开（最小变体） | **关** | 无 | 若标准 DNG → H3 成立；若仍 raw-only → H3 排除 |
| T3 | 开（最小变体） | 开 | `master_diag_skip_force_super_raw` | 若标准 DNG → H1 成立 |
| T4 | 开（最小变体） | 开 | `master_diag_skip_algo_master` | 若标准 DNG → H2 成立 |
| T5 | 开（最小变体） | 开 | 两个 marker 同时 | 仅当 T3/T4 都不单独成立时做组合确认 |

顺序：T2（零编译）→ T3 → T4 → 必要时 T5。每个测试只改一个变量；失败/异常立即回滚到 T0 等价状态。

## 3. 诊断 APK 的范围（仅 T3/T4）

- 新建独立工作树 `wt/xpan-raw-diag`（从 main 起），**不碰** wt/master-x10 的 M1.0b 代码，不合并 main。
- 只改 `lafa-port/.../hook/mastermode/MasterModeUnlock.java`，且必须 marker-gated、默认行为与 M1.0a 完全一致：
  - `master_diag_skip_force_super_raw`：存在时不写 `KEY_FORCE_SUPER_RAW`（或写 1，二选一；先做“不写”）；
  - `master_diag_skip_algo_master`：存在时 `patch()` 不调用 `patchAlgoSwitch()`（保留其它 vendor tag 行为）。
- 不修改 `MasterX10Controller`/`MasterStockFilters`/M1.0b 脚本；不改 native；不改 unit config。
- 编译一次、安装一次；测试完删除 marker、重装 M1.0a/M1.0b 生产 APK（6ce65dcc… 或最新等价包），force-stop 后 release。
- 诊断代码不提交 main；工作树可保留或删除，证据留 artifacts。

## 4. 回滚与安全

- 每个测试前：记录当前 applied/XPAN/relax/marker；相机停、租约借还。
- T2 结束：把 relax 开关恢复为开（如果用户平时是开）。
- T3/T4 结束：删 marker；重装生产 APK；确认 LSPosed 无 diag marker 日志；相机可正常进 XPAN/专业。
- 任何一步相机卡死/黑屏/RAW 不落盘：立即 force-stop，恢复上一个已验证状态，不连续重启。
- 不真写分区，不重建 mode_data.db（除正常 XPAN 开关），不调用 restore.sh。

## 5. 判读与产出

- 每个测试保存：DNG、samples.json、设备快照（mount/hash/settings）、LSPosed/native/相机日志、mOperationMode/mModeName。
- 结论写成 `artifacts/master-x10/diag-raw/README.md`，并在 HANDOFF 追加第 325 轮。
- 如果 H3 成立：下一步讨论把 xpan_limits 的 native 改写限定在 XPAN 会话/模式内，避免影响 professional；如果 H1/H2 成立：下一步讨论把这些 vendor tag/算法节限定在 XPAN 模式，或调整 xpan-only 补丁的最小集。
- 本任务不直接改生产行为；任何修复另开任务并重新评审。

## 6. 执行结果（2026-12-06 15:15）

- **T2（relax 关）**：仍 25.5MB raw-only CRFU，且 RAW 后相机卡死一次 → **H3（xpan_limits）排除**。证据 `artifacts/master-x10/diag-raw/t2/IMG20261206150325.dng`。
- **T3（marker 跳过 force_super_raw=0）**：专业 1× RAW **9.74MB 标准 DNG**（JPEG 预览 + SubIFD 16bit CFA compression 7）；LSPosed 日志 `DIAG: skip force_super_raw=0` + `patched 1 vendor tags` → **H1 成立**。证据 `artifacts/master-x10/diag-raw/t3/IMG20261206150923.dng`、`t3/lsposed-diag.txt`。
- **T3-XPAN**：Zeku 实测 XPAN 能进、滤镜轮在、1× 出片正常 → 跳过该 tag 不会破坏 XPAN；Hasselblad 与 master algo 节保留。
- **H2（master 算法节）**：未单独测试；T3 已能恢复标准 DNG，按最小改动优先 H1 修复。
- **结论**：根因是 `MasterModeUnlock.patch()` 在 xpan-only 时写 `com.oplus.feature.professional.super.raw.force=0`。建议把该 `putTag` 移进 `if (on)`，只在 master 真开时写。补丁 `artifacts/master-x10/diag-raw/fix/force-super-raw-only-master.patch`。
- **收尾**：诊断 APK 已卸回生产 6ce65dcc…；marker 已删；XPAN 关/stock；relax 恢复开；相机停、租约还。详见 `artifacts/master-x10/diag-raw/README.md`。
- **后续（2026-12-06 15:40，第 326 轮）**：修复已应用到生产（提交 `6bbf480`），真机两态回归通过——XPAN 开时专业 1× RAW 9,647,162 B 标准 DNG、XPAN 关回 stock、回滚可用；**M1.0b 重评为「修复后通过」**（见 HANDOFF 第 326 轮、`artifacts/master-x10/round2b-fix/README.md`）。
