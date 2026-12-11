---
name: omnicam-git
description: OmniCam 的 Git 存档与多窗口工作树流程：判断这次改动该不该提交、commit 备注怎么写、收工 save.sh 怎么用、两个窗口如何各用一棵 worktree 编译/装机/合并、看不懂仓库状态时怎么办。触发场景包括 git status、git diff、commit、存档、收工提交、save.sh、worktree、wt.sh、开分支、merge 合并、两个窗口同时改。
---

# OmniCam：Git 与多窗口

## 一句话

Git 是电脑上代码/文档的快照，**不是备份**；**手机上的 APK 和挂载它管不了**（手机回滚用 `tools/pop_rollback.sh` + 重装）。

## 判断：这次改动值得"退回来"吗？

| 时机 | 动作 |
|---|---|
| 开工 | `git status --short` + `git log --oneline -5`；有并行窗口时别 `add -A` |
| 动 §9"不要碰"前 | 先 `git diff`；必要时 commit 或 `git stash` |
| 一次假设验证完 | 只 `git add` 本次文件 → commit（失败也存）；备注写"现象/根因/改法/验证" |
| 查旧改动 | `git log --oneline -- <文件>` / `git diff HEAD -- <文件>` |
| 试两条互斥方案 | 开分支或 `tools/wt.sh add <名字>`；手机租约照样要拿 |
| 收工 | 单窗口 `./save.sh "第 XX 轮：…"`；多窗口只 add 自己的文件 |

## 不要做

每行都 commit；无脑 `add -A` / `save.sh`；提交大文件；`reset --hard` 清掉不认识的改动；`push`（无远端；公开涉及 GPL 连带开源，先问 Zeku）。

## 两个窗口：一人一棵工作树

同一个目录里 `assembleDebug` 会把两个人所有未提交改动一起编进 APK；同一包名 `local.jiege.camera` 手机只能装一份，B 一装 A 的测试就被顶掉。

```bash
tools/wt.sh add A            # 建 ../OmniCam-wt/A（分支 wt/A，从 main 起）
cd ../OmniCam-wt/A && ...改代码...
tools/wt.sh build A          # 产物存 ../OmniCam-wt/_builds/A-<commit>.apk
tools/wt.sh install A        # 编译 + 装手机（借相机租约，记录装的是谁）
tools/wt.sh list             # 每棵树：分支、未提交项、最近产物、手机上装的是谁
tools/wt.sh merge A          # 合回 main（主树要干净）
```

- 源码在各自分支，互不覆盖；`symbols_work/`、`OmniCam-Muse/` 是软链，不复制。
- 手机同一时刻只跑一个 APK；上机排队，`tools/phone.sh status` 看装的是哪棵树、哪个提交。
- 两个功能要同时在手机上：先 `merge` 出合并提交再装。
- 主树未提交的改动不会自动进新工作树：先在主树提交，再 `tools/wt.sh sync A`。

## 看不懂仓库状态时

先 `git status` 看清；把输出和判断写进 HANDOFF，用白话告诉 Zeku 风险，别猜着 `reset`。

## 细节

- [`docs/git-guide.md`](../../../docs/git-guide.md)
- [`docs/agent-playbook.md`](../../../docs/agent-playbook.md)
- 并行窗口约定：`artifacts/pop/parallel-work.md`
