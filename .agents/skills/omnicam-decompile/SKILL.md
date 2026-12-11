---
name: omnicam-decompile
description: OmniCam 的反编译与取证流程：优先用 REA MCP 看真 APK/DEX/so，symbols_work 文本索引只做快速定位、确证必须回 REA；REA 不可用时的退路与记录要求。触发场景包括 反编译、查代码、找方法、伪代码、jadx、smali、baksmali、APK 分析、so 分析、符号表、调用关系、REA、Ghidra、内存不够、WSL 崩溃。
---

# OmniCam：反编译先 REA

## 顺序

1. **先加载技能 `reverse-engineer-anything`**，按它的流程操作。
2. 用 REA 看真文件：`inspect_android_package`（包结构/组件）、`open_binary`（so/ELF）、`analyze_function`（函数），按需 `procedure_pseudo_code` / `procedure_assembly`。
3. `symbols_work/`（3.6G baksmali 文本）**只用来快速定位**：`cam_txt/` 搜相机、`gal_txt/` 搜相册；只读、别改。
4. **要确证方法体、调用关系、符号，回到 REA 看真文件**；文本索引里的命中只是线索。

## 铁律：REA 一次只跑一个重任务（并发会搞崩 WSL）

**这条是血债**：过去多次用 REA 时并发跑多个分析，内存吃光，**整个 WSL 崩掉**，会话、编译、手机状态全丢。

### 什么算「重任务」

`open_binary`（尤其大 so / APK）、`analyze_function`、`decompile_all`、`batch_decompile`、`inspect_android_package`、
`inspect_managed_members`、`analyze_javascript_application`、`extract_artifact`/`extract_firmware`、`capture_browser_scenario`。

**规律**：只要底层会拉起 Ghidra / JADX / Java 堆的，都算。一个 Ghidra 实例动辄 1–2 GB，10 个并发反编译实测约 1.35 GB + Java 238 MB，再叠加 DSH 自身（本机 node 主进程常驻约 1.6 GB）就到底了。

### 硬规矩

1. **串行**：`await` 一个、拿到结果、再发下一个。**不要 `Promise.all` / 并行发多个 `mcp__rea__*`**。
2. **一次最多 1 个**重任务在跑。轻查询（`binary_session`、`list_procedures` 之类）可以连着发，但也别几十个。
3. **批量用工具自带的批量接口**（`batch_decompile` 一次传一批符号，由 REA 内部串行），而不是自己并发发 N 个 `procedure_pseudo_code`。
4. **大库先想清楚再开**：79 MB 的 so、整包 APK，开一次就慢且吃内存；能先用 `symbols_work/` 定位到函数再开，就别整包开。
5. **开完就收**：`close_binary` 释放引擎；长时间不用别挂着。

### 现在的环境（2026-11-28 实测，别以为是宽裕的）

| 项 | 值 |
|---|---|
| WSL 内存上限 | **10.18 GB**（`.wslconfig` memory=10GB） |
| swap | **8 GB**（`/dev/sdc`，2026-11-28 18:17 修好；此前因 swapFile 指向 `C:\` 根目录无写权限而一直是 0） |
| DSH 主进程常驻 | 约 1.6 GB |

**swap 只是缓冲，不是额度**：8 GB swap 在内存满时会让系统变慢而不是立刻杀进程，但被换出去的 Ghidra/Java 页面读回来极慢，
**串行这条规矩不因此放松**。swap 用光照样 OOM。

### 崩之前的征兆（看到就停）

```bash
grep -E 'MemAvailable|SwapFree' /proc/meminfo   # MemAvailable < 1 GB 就该收手
ps -eo pid,rss,comm --sort=-rss | head -8       # 看 java/ghidra 有没有堆起来
```

### 已经崩了的症状

- DSH 提示内核反复崩溃/重启，重启后连不上；
- `journalctl -k` 里有 `Out of memory: Killed process`、`Free swap = 0kB`；
- Windows 侧报 `Wsl/Service/E_UNEXPECTED`、interop `Broken pipe`。

**恢复**：在 **Windows PowerShell** 里 `wsl --shutdown`，等几秒再开。
**别在 WSL 里直接执行 `wsl --shutdown`** —— 会当场杀掉自己这个会话，命令都返回不了。

## 不要做

- 不要先用 `strings`、`aapt2 dump`、grep 文本碰运气——那是 REA 不可用时的退路。
- 不要把文本索引里的方法体当最终证据。
- **不要并发跑 REA 重任务**（见上一节）。

## REA 不可用时

MCP 没连上 / 引擎缺失，才退回文本索引和命令行工具；**在 HANDOFF 记一句**（什么时候、为什么、用什么替代）。

## 结果落盘

伪代码/汇编太长先写到 `artifacts/<主题>/` 再分段读，别一次性灌满上下文；结论回写 HANDOFF。
