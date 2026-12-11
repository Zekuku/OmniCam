# 给新窗口的提示词 · 上机验证 XPAN「放宽真 50MP」四阈值滑块是否生效

> 交接时间：2026-12-05 16:2x　|　main `7984fb2`　|　手机装的包 `main-tri-d5bc1020.apk`（sha256 `d5bc1020…`）
> 本文是**验证任务书**，不是开发任务书。目标是拿到"滑块到底进没进判决"的证据，不是改功能。

## 一句话

XPAN 的四阈值滑块是今天从 `wt/xpanmerge` 合进 main 的（合并时 `decision_cond.cpp`、`ModuleSettings.java`
有冲突，按"并集"处理，**合并后还没上机验证过**）。请把「界面滑块 → marker 文件 → native 改写决策表 → 成片 fType」
这条链跑通并留下证据。

## 要回答的三个问题（可证伪）

1. **开关关着**：marker 文件不存在，成片 **63/28**；**打开开关**后 marker 出现，四个值等于界面上的值。
2. **滑块真的进判决**：同一亮场，默认值（1650 / 420 / 380 / 1.5）应出 **60/35**；把 ISO 拖到 **400** 后应掉回 **63/28**。
   如果拖到 400 仍然 60/35，说明滑块没生效（或没进 native），这就是要抓的 bug。
3. **关掉开关**后 marker 被删除，成片回到 **63/28**（原厂行为），不是"关不掉"。

## 已知事实（不用重查）

### UI 在哪

模块 App → 设置 → **拍摄** → **XPAN** 分区：

- 开关：**「放宽真 50MP 成片限制」**，key `xpan_limits_relax`，默认 **关**。
- 打开后出现四个滑块（`lafa-port/app/src/main/kotlin/local/jiege/ui/XpanLimitSettings.kt`）：

| 滑块标题 | key | 范围 | 步进 | 默认 |
|---|---|---|---|---|
| ISO | `xpan_limit_iso` | 400–12800 | 50 | 1650 |
| 亮度 | `xpan_limit_lux` | 100–1200 | 10 | 420 |
| 夜景亮度 | `xpan_limit_night` | 100–1200 | 10 | 380 |
| 反差 | `xpan_limit_drc`（存 ×10） | 0.5–8.0 | 0.1 | 1.5 |

### 数据通路（这是本功能最容易误判的地方）

- App 在**相机进程启动早期**（`XpanPort.installCamera`）把设置写成 marker：
  `/data/user/0/com.oplus.camera/files/jiege/xpan_limits`
- 格式纯文本：`iso=1650\nlux=420\nnight=380\ndrc=1.5\n`（drc 是小数）
- 写入前提：`xpan_mode` 开 **且** 放宽开关开；任一不满足就删掉文件。
- **改完滑块/开关必须 force-stop 相机再打开**，否则 marker 还是上一次的——不重启就测，结论一定是错的。
- native：`natural_mode.cpp` 的 `patchXpanSkipHqraw` 在相机解密 APS 决策表时读 marker，
  把 `ALGO_HYBRIDRAW_MASTER_HQRAW` 的 XPAN 分支上按用户值改过门槛的 plan[6] 条件装回去；
  **文件不存在 = 原厂行为（63/28）**，一个字节都不改。
- 日志（LSPosed 模块日志）：`XpanPort` 会打
  `xpan limits marker written (true 50MP): iso=… lux=… night=… drc=…` 或 `xpan limits marker removed (default 63)`；
  native 打 `xpan HQRAW patched (...)`。

### 判据

- 真 50MP：**fType 60 / bkMode 35**（HQRAW/QBC 计划，4 帧）
- 分箱假 50MP：**fType 63 / bkMode 28**（8 帧 + aps_algo_upscale）
- 读法：`python3 tools/hp_verdict.py <文件>` 或 `python3 tools/hp_verdict.py --pull`；看 MakerNote 37500。
- **尺寸不作判据**（两条路都写大尺寸）；XPAN 成片是 2912×7872 画幅，别拿哈苏的 6144×8192 去对。

### 可选：先跑离线校验

`tools/xpan_limits_test/run.sh` + `verify.py` 可以在不碰手机的情况下确认合并后的 native 改表逻辑还正确
（它检查"只改 HQRAW 的 XPAN 分支与 plan[6]，其它节点/计划/结果深度相等"）。离线不过就别上机。

## 开工 60 秒

1. `git status --short`（应为空）、`git log --oneline -3`（头应是第 316 轮的记录提交）
2. `tools/phone.sh status` —— 确认手机装的是 `main-tri-d5bc1020.apk`，不是别窗口的包
3. 读 `docs/HANDOFF.md` §0 的「XPAN」相关几条 + 第 316 轮

## 验证矩阵（每步只变一个变量，改完都要 force-stop 相机）

| # | 开关 | 滑块 | 场景 | 期望 |
|---|---|---|---|---|
| T0 | 关 | — | 亮场（白天窗边） | marker **不存在**；成片 **63/28** |
| T1 | 开 | 默认 1650 / 420 / 380 / 1.5 | 同一亮场、同一机位 | marker 四值 = 默认；成片 **60/35** |
| T2 | 开 | **只把 ISO 拖到 400**，其余不动 | 同一亮场、同一机位 | marker `iso=400`；成片应掉回 **63/28** ← 关键一步 |
| T3 | 开 | ISO 12800、亮度 100、夜景 100、反差 8.0 | 暗场（拉窗帘/挡光，或夜间室内） | 比默认更容易出 **60/35**（原厂暗场是 63） |
| T4 | 关 | — | 亮场 | marker 被删除；成片 **63/28** |

- T2 若仍是 60/35：先 `cat` marker 看值变没变；变了就是 native 没吃到（查 `xpan HQRAW patched` 日志与是否重启过相机）。
- 每张照片拍完等 3–5 秒再下一张；XPAN 60 是 4 帧、63 是 8 帧，连拍太快容易混。
- 同一场景/机位很重要：亮场和暗场的判决输入本来就不同，跨场景对比没有意义。

## 操作约定（照 AGENTS.md）

- **点屏、切模式、拖滑块交给 Zeku**；你只做 adb 只读、`force-stop`、拉片、判读。写清楚让他按哪几步做。
- 装包/force-stop 前 `tools/phone.sh acquire --purpose "..."`，做完立刻 `release`；只读命令不用租约。
- 相机别长时间前台，一次拍几十秒就够。
- **不要动哈苏超清**：同名 limiter 哈苏也在用，本次只应改 `ALGO_HYBRIDRAW_MASTER_HQRAW` 的 XPAN 分支；
  如果发现哈苏成片行为变了，那是合并带出来的 bug，立刻停手记录。

## 证据要求

每一步都留：

1. marker 内容：`tools/phone.sh adb shell "su -c 'cat /data/user/0/com.oplus.camera/files/jiege/xpan_limits'"`
2. LSPosed 日志里对应那行（`xpan limits marker written/removed`）
3. 照片文件名 + `tools/hp_verdict.py` 输出的 fType / bkMode 表格

照片与表格放 `artifacts/xpan-limits-verify-1205/`，README 里贴**矩阵表**（哪一步、marker 值、fType/bkMode、结论）。

## 交付与收工

- 结论三选一写进 HANDOFF：**滑块生效** / **只部分生效（写明哪条断了）** / **完全没进 native**。
- 按 skill `omnicam-wrapup` 写 HANDOFF 第 317 轮（§8 六要素 + 时间线），并更新 §0 的「XPAN 四阈值」一条。
- 调试注入清零、租约归还、`/data/local/tmp` 不留新东西；`artifacts/` 只留证据。
