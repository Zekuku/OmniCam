# 已删除分支存档（2026-12-05）

按 Zeku 要求清理：19 个未合入 main 的分支，都是 11 月的失败实验、已叫停功能、已删除功能，或已被后续提交/保留分支覆盖。

**想找回某个分支**：`git branch <名字> <SHA>`。提交对象在 git 运行 gc 之前都还在（默认自动 gc 约两周后才可能被清），尽量两周内找回；确定以后还要，请先建回分支再 gc。

`wt/qbc2x` 删除前有 6 个文件未提交（124+/188-），已存进 `git stash`（stash@{0}）并导出为 [qbc2x-wip-uncommitted.patch](branch-archive/qbc2x-wip-uncommitted.patch)。

| 分支 | 备份 SHA | 最后提交 | 删除原因 |
|---|---|---|---|
| `wt/6x` | `bcdd7bb793aed8e5f9d3476211d33f28370c205d` | 2026-12-01 12:24 | 6× 复用 200MP 采集；Zeku 2026-12-01 叫停，HANDOFF 写明「保持不合」 |
| `wt/hp` | `00e290b1db954f3be306871b7cb93d579f30113f` | 2026-11-27 23:10 | 哈苏超清 200MP 人脸门禁开关；第 185 轮证伪后按 Zeku 要求整条删除 |
| `wt/oghdr` | `f7f72233d4fce46f803d377ccdfd6a2933d5f454` | 2026-11-17 14:19 | 片门全开 round7：VideoConfig.cameraType 反向验证失败，实验无效 |
| `wt/oghdr2` | `625a21eb497dfd8347f37e39c890e8725bee8909` | 2026-11-17 14:46 | 片门全开 round9：getCameraType sat→main 让相机卡死，反向验证失败 |
| `zoom5-exp2-failed` | `f6e462bca1bbcd7ab0ca8e158636bef6903d9c12` | 2026-11-29 13:10 | 哈苏超清补登记 2×：显示成功但点按未通过，实验失败 |
| `zoom5-exp3-failed` | `5730312f5d936b7f17247ca57b027115f38e14af` | 2026-11-29 13:16 | 全量表登记 2× 后点按仍未到达变焦入口，实验失败 |
| `zoom5-2x-crop-candidate` | `d518385b6a140dd21a1248c73119c54660c94c5d` | 2026-11-29 14:03 | 主摄 2× 出片通过但轮盘显示待修，已被后续 QBC/分箱方案取代 |
| `wt/satprobe` | `b8cf1474fc77f14ae4df110d0fdd4940028093b7` | 2026-11-17 15:56 | SAT 决策只读探针（11-17），取证完成，无源码价值 |
| `wt/satmax` | `2b17ebc24f16bc69aaed1fd3cab9185d023962d9` | 2026-11-18 15:00 | 恢复大师 SAT + RAW 路由只读探针（11-18），实验性 |
| `wt/maxv3` | `c70bab5b249a772a1839383fca588e8e16de0c12` | 2026-11-26 23:09 | master_vendor_log marker 注入实验（默认关），未采用 |
| `wt/gr-lenses` | `0038bbe4d4d0886039df5d30234a9832390216c9` | 2026-11-17 16:56 | GR 滤镜旁路放宽实验（11-17），已被后续 GR 实现取代 |
| `wt/hpcap` | `f2be96d100b4d69b65d1f984c9b53b65c30d4131` | 2026-11-27 22:43 | 哈苏超清调色盘接入 createMetaItemInfo；第 184 轮已合入 main（0240e3e） |
| `codex/maxfmt` | `b916b989a822f0954ac425475116b1ebd977d301` | 2026-11-24 14:50 | JPG MAX / RAW MAX 暂停实验（11-24），主树已回基线并隐藏入口 |
| `codex/master-raw-parity` | `5a570431e9969c7e291a3118096562ba123143f8` | 2026-11-23 23:05 | 大师 RAW 竖拍缩略图方向修复（第 140 轮）；相关类已在 main |
| `merge/hp54` | `5840366ecc74786df35d05c09916b57154aa0bb4` | 2026-12-05 14:56 | wt/hp54 的合并草稿，内容与 wt/hp54 相同，无独有提交 |
| `wt/hp54good` | `dc34033fc005ff62f0764832e381e879c439610e` | 2026-12-04 19:47 | 哈苏超清 1.7/5.4 焦段实验链中段；已被 wt/ft60 → wt/gate 覆盖 |
| `wt/qbc2x` | `029337d7b452d7d8a9d1e5a02eeb883c70dd66c2` | 2026-12-04 16:57 | 哈苏超清 5.4× 分箱实验；已被 wt/ft60 → wt/gate 覆盖 |
| `wt/ft60` | `8c955af147e23e510a625ca9a2c31652e6432cea` | 2026-12-05 13:00 | 哈苏超清 5.4× 走 fType60 判决实验；内容已包含在 wt/gate（本分支保留） |
| `wt/xpanbisect` | `0ec1dbb51cfaf910320740bc4a22b7d100eec4c4` | 2026-12-04 10:02 | XPAN 判定树取证（第 31–32 轮）；开关代码在 wt/xpanmerge（保留） |

## 保留的分支

| 分支 | 说明 |
|---|---|
| `main` | 主干 |
| `wt/hp54` | 删掉 APK 内事后改 EXIF 的代码（待合） |
| `wt/xpanmerge` | XPAN 四阈值放宽（待合/待验） |
| `wt/liveprobe` | 实况状态探针 + 进模式后重新求值实况（Zeku 报的 bug，未复现） |

## 本次一并清掉的已合入分支（2026-12-05）

这 4 个分支早已合进 main（`git branch --merged main` 可验证），删掉不影响任何提交，SHA 留档备查：

| 分支 | SHA | 最后提交 | 说明 |
|---|---|---|---|
| `wt/iso287` | `15ef0e9cbe46f2cd3c041fd36b071ba23a467510` | 2026-12-03 11:33 | 大师/XPAN 身份 tag 隔离（第 287 轮，已验收） |
| `wt/ogdesc` | `4f9e4b17c4b84007042d5052ead25af41179f3c5` | 2026-12-02 15:13 | 片门全开开关文案 |
| `wt/ogremove` | `f443dbcfc04761416ad48c7ede6028471b63ec03` | 2026-12-02 15:28 | 撤掉和光物理胶片、改名「物理柔光」 |
| `wt/release120` | `caf23591c226647c89b592b7fa6f39a09dfecf4a` | 2026-12-02 15:36 | Hydrogen 1.2.0 版本号 |

### wt/gate（第 313 轮合入 main 后删除）

第 313 轮已合入 main（`20cbbf9`），2026-12-05 16:20 删除分支与工作树；分支自己的 HANDOFF 记录已转入 main 第 313 轮。

### 三条合并线（2026-12-05 第 313/316 轮合入 main 后删除）

| 分支 | 合入提交 | 删除时间 | 说明 |
|---|---|---|---|
| `wt/gate` | `20cbbf9`（第 313 轮） | 16:20 | 哈苏超清「放宽真 50MP」五滑块 + ft60 判决 |
| `wt/hp54` | `0982e60`（第 316 轮） | 16:45 | EXIF 改写下线（HeicFocal/JpegExifPatcher 删除）、0.9/1.8/2.7 统一关裁切、1.8 显示 |
| `wt/xpanmerge` | `7984fb2`（第 316 轮） | 16:45 | XPAN 四阈值滑块 + native 改写 XPAN 门 + 删旧 50MP 实验开关 |
| `merge/tri` | — | 16:45 | 本轮临时合并工作树（分支保留至验证完成） |

分支 tip SHA：`wt/hp54` = `d2d9b61`，`wt/xpanmerge` = `8f8a8fe`。需要时可 `git branch <名字> <SHA>` 恢复（gc 前有效）。
