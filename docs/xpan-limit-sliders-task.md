# 给新窗口的提示词 · XPAN「放宽真 50MP 成片限制」开关 + 四个阈值滑块

> **历史任务书（第 36–37 轮已执行）。** 文中提到的「真 50MP 采集（实验）」开关、
> `xpan_keep_hqraw`、`kXpanBranchTo` 门控与 `tools/xpan_dark_patch_test/` 都已在第 37 轮删除；
> 现行口径以 [`xpan-60-63-decision-tree.md`](xpan-60-63-decision-tree.md) §6 / §12 为准。
> 保留本文只为追溯需求来源。

请接手 OmniCam 的 XPAN 采集专项。目标：在模块设置里加一个开关「放宽真 50MP 成片限制」，
打开后出现四个滑块，让用户自定义真 50MP（fType 60）的四条门限——ISO、亮度、夜景亮度、反差（drcGain）。
默认关，关着时行为必须与现在完全一致（默认 63；开关「真 50MP 采集」打开后的 60/63 规则也不变）。

## 从这里接手

- 实验工作树 `~/OmniCam-wt/xpanmerge`，分支 `wt/xpanmerge`。开工先看
  `git status --short`、`git log -3 --oneline`、`tools/phone.sh status`。**不要动主树**。
- 这个树就是手机当前安装的包（干净包 `f6670a24…`，35,890,304 B）。手机状态以重新读到的为准。
- 先读：`docs/HANDOFF.md` 的 §0、`XPAN-31·32`/`XPAN-33`/`XPAN-34` 三段；
  `docs/xpan-60-63-decision-tree.md`（判定树 + 阈值实测 + 开关形态）。
- 证据：`artifacts/xpan-purple/round-raw16-31/`（判定树离线）、`-32/`（开关与暗场兜底上机）、
  `-34/`（四阈值插桩实测）。

## 已完成的事实（不用重查）

1. **默认 63**：`patchXpanSkipHqraw`（`lafa-port/app/src/main/cpp/natural_mode.cpp`）在相机解密决策表时，
   把 `ALGO_HYBRIDRAW_MASTER_HQRAW`（`multiAlgo.algo[34]`）条件里 XPAN 那一支删掉，XPAN 落到链尾
   `ALGO_HYBRIDRAW_NIGHT`（`algo[25]`）→ fType 63 / bkMode 28 / 8 帧。
2. **开关「真 50MP 采集（实验）」**（key `xpan_true_50mp`，默认关）已经存在：`XpanPort.installCamera`
   把它镜像成 marker `files/jiege/xpan_keep_hqraw`。marker 在时，native 改为把 XPAN 分支
   **AND 上 plan[6] 的四门**（`and3`，见 `kXpanBranchTo`）；四门不过就整条落回默认 63（第 33 轮 v2）。
3. **四门的实际判定**在 `ApsPreviewDecision24624::hqRawParameters`（本机实测用的就是 24624 变体），
   判断的是 `currentIsoWithoutDrc` / `fwkLuxIdx` / `currentdrcGain` 与四个阈值。
   第 34 轮实测值（本机）：

   | 阈值 | 当前值 | 用途 |
   |---|---|---|
   | `hqRawIsoThr` | [1550, 1650] | ISO（去 DRC）上限，成对 = 迟滞 |
   | `hqRawLuxThr` | [400, 420] | 亮度指数下限 |
   | `hqRawNightLuxThr` | [360, 380] | 夜景亮度下限 |
   | `hqRawDrcGainTrrigger` | 1.5 | 反差（drcGain）上限 |

   判读：真 50MP ≈（ISO ≲1650）且（lux ≳420）且（lux ≳380 或 drcGain ≲1.5）。
   暗场实测样本：ISO 4633 / lux 372 / drcGain 2.16 → 全不过 → 63。
4. **判定树里用到四门的地方**是 `multiAlgo.algo[34]` 的 plan[6]：
   `{"and":{"eq":["hqRawIsoLimiter",true],"eq1":["hqRawLuxLimiter",true],"or":{"eq":["hqRawNightLuxLimiter",true],"eq1":["hqRawDrcGainLimiter",true]}}}`。
   `ALGO_HYBRIDRAW_MASTER_MODE`（algo[30]）和哈苏分支也用同名 limiter，**不要连带改哈苏的行为**。

## 要做的功能

### UI

- 模块设置「拍摄 → XPAN」里，开关「**放宽真 50MP 成片限制**」（key 建议 `xpan_limits_relax`，**默认关**）。
- 打开后在同区域出现四个滑块：

  | 滑块 | 范围建议 | 默认 | 说明文案（给用户看） |
  |---|---|---|---|
  | ISO | 400–12800，步进 100 | 1650 | 允许真 50MP 的最高 ISO |
  | 亮度 | 100–1200 | 420 | 环境亮度达到多少才给真 50MP |
  | 夜景亮度 | 100–1200 | 380 | 夜景场景的亮度下限 |
  | 反差 | 0.5–8.0，步进 0.1 | 1.5 | 画面光比的上限（越小越严格） |

- **成对阈值简化**：用户只填一个数 X，native 侧按 [X, X+100]（ISO）/ [X, X+20]（亮度、夜景亮度）。
  反差不配对，直接一个数。
- 关开关时：四滑块隐藏、marker 删除、行为回到现状（默认 63 + 现有 v2 门控）。

### 数据通路（native 读不到 SharedPreferences）

- 沿用现有写法：App/模块设置写入数值 → 相机进程启动时由 hook 把数值写成 marker 文件，
  例如 `files/jiege/xpan_limits`（纯文本，如 `iso=6400\nlux=500\nnight=450\ndrc=2.0`）。
- native 在 `patchXpanSkipHqraw`（解密决策表的时机）读这个文件；文件不存在或开关关 → 完全不改。

### 实现方式（推荐 A，B 作为备选）

**A. 配置文本改写（推荐，和现有补丁同一套）**：把 plan[6] 的条件从"四个 limiter 布尔"换成
用户数值的直接比较，例如：

```
"and":{"lt":["currentIsoWithoutDrc",6400],"gt":["fwkLuxIdx",500],
       "or":{"gt":["fwkLuxIdx",450],"lt":["currentdrcGain",2.0]}}
```

- 好处：不用碰 APS 内部逻辑，直接落在已有的决策表补丁框架里（`replaceInModeBody`/`replaceInModeCondition`）。
- **必须先验证**：`currentIsoWithoutDrc` 是否是决策树可用的条件变量名（现有配置里只见过
  `fwkDrcIso`/`fwkLuxIdx`/`currentdrcGain`）。若不可用，用 `fwkDrcIso` 并与用户解释口径差异。
- 只改 plan[6] 与（marker 在时）`and3` 的对应片段；哈苏分支与其它节点逐字节不变（离线可验）。

**B. 运行时插桩（备选，重）**：hook `hqRawParameters`（8 个变体，本机走 24624），在函数返回前
把四个 limiter 标志按用户阈值重算并写回。需要先定位这 4 个布尔写到哪里（第 34 轮的探针可复用：
marker `files/jiege/hqraw_probe` + `llvm-objdump` 反汇编 + 把日志守卫 `tbz` 改 `nop` 看打印）。

## 约束与验收

- **默认必须仍是 63**；开关关着时：`xpan_true_50mp` 关 → 63/28；开 → 亮场 60/35、暗场 63/28（现状）。
- 打开「放宽…」并把 ISO 调到 6400 后，暗场（实测 ISO≈4600）应能出 **fType 60 / bkMode 35**
  （其余三条也要同时放宽才会真的 60）。判据：成片 MakerNote `fType=60`、`bkMode=35`，日志
  `doProcessImages` 显示 `case_algo_name: ALGO_HYBRIDRAW_MASTER_HQRAW`、`frameNum 4`。
- 放宽后可能出现高光爆、噪点、甚至黑片：**必须写明风险**，默认值保持原厂，改动仅由用户滑块产生。
- 上机：`tools/phone.sh acquire` → 装包 → `force-stop` → `release`；改设置后要重开相机
  （决策表启动时解一次）。收工恢复干净包、删实验 marker、清 `/data/local/tmp`。
- 离线先验：新增/复用 `tools/xpan_tree.py`（判定树模拟）与 `tools/xpan_dark_patch_test/`
  （编译真的 `decision_cond.cpp`，对真决策表做结构比对）。任何文本编辑都要证明"只改目标一处、其余逐字节不变"。

## 交付

- 代码提交（`wt/xpanmerge`）+ APK + 上机证据（改前/改后各一张，fType/bkMode/节点名）+ HANDOFF 新轮次。
- 文档更新：`docs/xpan-60-63-decision-tree.md` 补"用户自定义阈值"一节；说明"成对阈值只填一个数"的规则。
- 给 Zeku 的结论要能一句话说清："把 ISO 放到 6400 后，多暗还能出真 50MP"。
