# 给新窗口的提示词 · XPAN 走 fType 60 还是 63 的判定条件

请接手 OmniCam 的 XPAN 采集路径专项。目标：查清 XPAN 在什么条件下走真 50MP（`fType 60`）、什么条件下走分箱 + 放大（`fType 63`），把判定树（节点 → 条件 → 运行时输入值）和证据写清楚；暂时不改默认行为，只回答"是什么、在哪、怎么验"。默认继续走 63。

## 从这里接手

- 实验工作树 `~/OmniCam-wt/xpanbisect`，分支 `wt/xpanbisect`。开工先看 `git status --short`、`git log -3 --oneline`、`tools/phone.sh status`。不要把这个实验直接写进共享主树。
- 当前事实见实验树 [HANDOFF](HANDOFF.md) 的第 30 轮，并读 §0 与最近两轮；直接搜 `会话操作模式定因果`。
- 第 30 轮取证：`artifacts/xpan-purple/round-raw16-30/findings.md`（含 60/63 同场对照与偏紫修复的门控方式）。
- 手机在第 30 轮收工时装的是录像实况包 `~/OmniCam-wt/_builds/videolp-f2e1dfb-dirty.apk`，实机 SHA-256 `ace8458b237343b91dddeead1b43601f17cbb97b93f21d83aa0558518c244895`；相机已停、租约已还、实验标记已清。接手时以重新读到的实际状态为准。
- 第 30 轮验收包在 `_builds/xpanbisect-opmode-hp.apk`（SHA-256 `e5d5bb6419394806c49c8c15a84b2c1dcee707cf7dfc80ab668ba94259f850af`），包含 RAW10 取样探针与偏紫门控修复；需要重编时先看 `git log` 对应关系。

## 要回答的问题

1. `fType 60` 与 `fType 63` 分别由哪条 APS 决策节点/条件产生；节点与条件长什么样（节点名、字段、阈值）。
2. 两次拍摄里这些条件的运行时输入值分别是什么（`captureMode`、`logicCameraId`、`zoomRatio`、`fwkLuxIdx`、`fwkDrcIso`、`currentdrcGain` 等），到底哪一条翻转。
3. 模块当前的 `patchXpanSkipHqraw`（`lafa-port/app/src/main/cpp/natural_mode.cpp`）在 lafa 上从 `ALGO_HYBRIDRAW_MASTER_HQRAW` 的 condition 删掉 `"eq2":["captureMode","APS_CAPMODE_XPAN_PARALLEL"],`；而 marker `xpan_keep_hqraw` 存在时跳过该补丁（保留原厂条件）实测仍出 60。两条路各自的树分别是什么、为什么都得到 60。
4. `63` 的签名「Case 95、8 帧 fmt11 4096×3072、bkMode 28、算法 45」和 `60` 的「Case 68、4 帧 fmt31 8192×6144、参考槽 3」分别由哪条判决给出。
5. 如果要给用户一个正式开关（默认 63、打开才 60），最窄、可回滚、不碰默认行为的做法是什么。

## 已知事实（不用重查）

- `60`：成片 fType 60、四帧 8192×6144 fmt31、原厂 Case 68、参考槽 3、hdrStat 2、成片 2912×7872。
- `63`：成片 fType 63、八帧 fmt11 4096×3072、Case 95、bkMode 28、算法链带 45、成片 2912×7872（第 22 轮 `ref63-native.log`）。
- 决策配置在 APS 解密后可见：native 的 `hookDecryptBuff`；marker `files/jiege/natural/dump` 会把明文落 `files/jiege/natural/scan/dec_*.bin`，索引在 `scan.txt`。
- 节点编辑可离线复核：`tools/patch_hqraw_decision.py --check <plain.json>`（HQRAW 节点条件涉及 `logicCameraId` / `zoomRatio` / `fwkLuxIdx` / `fwkDrcIso` / `currentdrcGain`）。注意 ODM 原文写 `4.0000`，设备上被 App 重新序列化成紧凑 JSON 后是 `4`。
- 模块现状：`XpanRawPipeline` 把 `com.oplus.xpan.mode.aps.parallel.support` 答成 true，XPAN 的 captureMode 走 `APS_CAPMODE_XPAN_PARALLEL`；第 30 轮的偏紫修复 `XpanHalOperationMode` 绑同一个 `xpan_keep_hqraw` marker（真 60 路径把 HAL 会话类型 0x80AC 换成 0x8001）。
- 第 30 轮 60 修复 vs 63 同场配准：全图 R/G −0.031、G/B +0.024，R/G 压在 0.03 门槛上；边缘能量高于 63。

## 建议起步

1. 读 HANDOFF 第 22/29/30 轮与上述证据目录，先确认 60/63 的日志签名没变。
2. 开 dump marker，固定机位：先拍 XPAN 63（不带 `xpan_keep_hqraw`），再拍 XPAN 60（带该 marker），各取一份解密配置。
3. 用 `patch_hqraw_decision.py --check` 加自写 diff，对比两次树里与 HQRAW / 63 相关的节点，整理「节点 → 条件 → 输入值 → 结果」。
4. 确认 `APS_CAPMODE_XPAN_PARALLEL` 在两条路上是被补丁删掉、还是被路径满足；顺带确认 63 的判决节点是哪一条。
5. 需要额外探针时用 marker 门控、只读、默认关；不要改默认行为。

## 约束与验收

- 默认必须仍是 63；任何 60 入口要 marker/开关门控且可回滚，写进 HANDOFF。
- 若动 60 路径：真 60 保持（fType 60、Case 68、四帧 8192×6144），颜色与 63 的 R/G、G/B 差 ≤0.03（现在 R/G 压线，别变差），gx/gy/lap 边缘能量不低于 63。
- 设备：装包借租约、装完 `force-stop` 再 `release`；收工恢复 `_builds/videolp-f2e1dfb-dirty.apk`、清实验 marker、不往 `/data/local/tmp` 留文件。
- REA 一次只跑一个重任务；证据落 `artifacts/xpan-purple/round-raw16-31/`，结论写 HANDOFF 第 31 轮。

## 交付

一份判定树文档（节点/条件/输入值/证据来源），加上建议的开关形态；如果做了真机 A/B，附上测量与结论。
