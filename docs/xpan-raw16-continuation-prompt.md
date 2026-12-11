# 给新窗口的提示词 · OmniCam XPAN 真 50MP 偏紫

请接手 OmniCam 的 XPAN 偏紫专项。目标是在 realme GT8 Pro（RMX5200 / lafa）上修好 XPAN 的 fType 60。默认继续走 fType 63，只有实验开关才开启 60。沿用原厂采集、合成和成片链路。先做证据支持的单变量实验，确认有效后再把修复缩到最小范围。

## 从这里接手

- 实验工作树在 `~/OmniCam-wt/xpanbisect`，分支 `wt/xpanbisect`。启动后先看 `git status --short`、`git log -3 --oneline` 和 `tools/phone.sh status`。不要把这个实验直接写进共享主树。
- **当前事实**见实验树的 [HANDOFF](HANDOFF.md) 的第 30 轮，并读 §0、最近两轮。可直接搜索 `会话操作模式定因果`。
- **验收标准**见主树 `~/OmniCam/docs/xpan-raw16-handoff-prompt.md` §6。该文件的 APK、旧分支位置和阶段性诊断属于历史记录。
- 手机在第 29 轮结束时恢复录像实况包 `~/OmniCam-wt/_builds/videolp-f2e1dfb-dirty.apk`，实机 APK SHA-256 为 `ace8458b237343b91dddeead1b43601f17cbb97b93f21d83aa0558518c244895`。当时相机已停、租约已还、实验标志已清。接手时以重新读到的实际状态为准，保存开测前真实 APK 以便恢复。
- 最近的只读取样包名 `xpanbisect-raw16-aps-pixels.apk`，在同一 `_builds` 目录，SHA-256 `74471a4080466588bc5412826b73817569fae5b4c70e012d94a577f619bc54d1`。取样依赖相机数据目录 `files/jiege` 下现有 `xpan_raw16_probe`、`xpan_raw16_compare_hp`、`xpan_keep_hqraw`，收工清除自己新增的实验标志。

## 已证实的定位

- XPAN 60 和哈苏超清 60 都拿到四张 8192×6144 原始帧，实机走原厂 Quad Bayer Case 68。各自首张 RAW10 在 ImageReader 交给 APS 之前取样，与解包后首槽同九个位置的 144 项相位均值逐项相符，最大误差 0.05 码，落在日志舍入范围内。
- 偏紫对应的暗部通道差已经出现在原始 RAW10。最新一组十二对暗块的四个相位中位差为 +1.070、−1.102、−0.688、+1.273 码。配准成片的 XPAN 60 相对哈苏 60 全局 R/G、G/B 中位差为 +0.0919、−0.0893，参考灰度 40–60 的两差为 +0.3778、−0.3040。这组是定位用，最后验收仍要和 XPAN 63 对比。
- 两路动态黑白位、RAW10、在线坏点校正开关、quad2binning 标志、读出结果首项均相同。单改 XPAN 请求里的传感器编号 0→5 已验证无改善。两路原厂拍摄会话编号为 XPAN `0x80AC`、哈苏 `0x8001`。编号差异是待检的线索，尚未证实因果。
- 比较原厂主摄校准树时，lafa 的 XPAN HybridRaw 多处链接普通拍照档。PMA110 的部分 XPAN 分支链接 Profession。现有记录没有证明这台手机的实拍选中了哪条表项，也没有证明能跨机型移植校准值。
- 复算入口为 `artifacts/xpan-purple/round-raw16-29/compare-raw-stage.py`。同目录含原片、Camera2 与两侧原始帧证据以及配准报告。原始读数点是 `XpanApsRawProbe.java`，原厂会话与数据入口的对应证据见本轮 `aps-handoff-source.log`。

## 下一步（第 30 轮已推进）

第 30 轮已把因果锁到 HAL 的会话操作模式：只把 XPAN 真 60 路径的 `SessionConfiguration` sessionType 从 0x80AC 换成 0x8001，RAW10 暗部差与成片偏紫都收敛；只改应用层配置参数无效。修复在 `XpanHalOperationMode`，由 `xpan_keep_hqraw` + 当前模式 xpan 门控。

剩下的是验收收口：

1. 补同场景哈苏 60 交叉基准；同场景 60 修复 vs 63 的 R/G 目前 −0.031，压在 0.03 门槛上，需要判断是 63 自身偏差还是 60 残留。
2. 回归 XPAN 相框、显影实况、全焦段出片，以及普通照片 1×/0.9×/3× 颜色与默认 63。
3. 决定 `xpan_keep_hqraw` 是否升级为正式开关/默认策略，并把回滚方式写进 HANDOFF。如果能定位一个更窄的原厂采集参数，优先用它做对照。不要把会话号替换直接当正式修法。
3. 固定手机、灯光、机位和焦点，核对 RAW 暗部差是否随该变量收敛，并对照拍摄原本能复现的场景。不要用成片 LUT、全局颜色乘数、硬扣黑位或整份跨机型标定掩盖现象。
4. 若确认因果，移植原厂处理并真机验证。验收需同时满足**同场景 XPAN 60 仍是真 60，R/G、G/B 各与 XPAN 63 相差 ≤0.03，gx/gy/lap 边缘能量均不低于 63**。还要回归 XPAN 相框、显影实况、全焦段，以及普通照片 1×/0.9×/3× 颜色和默认 63。核对通过后留证、更新 HANDOFF、提交实验树、恢复手机和租约。

设备操作前读项目 AGENTS.md，使用 `tools/phone.sh` 管理相机租约。自行推进证据读取、编译和回滚，只有需要手动快门或必须做取舍时找 Zeku。未达到上述实机证据前，保持目标未完成。