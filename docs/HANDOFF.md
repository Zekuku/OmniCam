# OmniCam Muse → realme GT8 Pro（RMX5200 / lafa）移植交接

> **本文件结构**：§0–§9 是现状与专题（开工读这里）；§10 是索引指针；**末尾是最近 30 轮全文**。
> 历史全文在 [HANDOFF-archive.md](HANDOFF-archive.md)，轮次索引在 [HANDOFF-index.md](HANDOFF-index.md)。

最后更新：2026-12-11（第 348 轮，25MP marker 自同步 / 解密缓冲回收 / 实况子片段接回）


## 0. 一句话现状

**目标**：把 OPPO OmniCam Muse（Find X9 Ultra / PMA110）原样复刻到 realme GT8 Pro（RMX5200 / lafa）。
**工作基调**：移植优先——OPPO 原厂 ROM → `OmniCam-Muse/` → 自研；禁止在相机 App 里自建 UI（见 §6）。

- **相册 17.24.84 水印（第 336 轮）**：哈苏、LUMO 已在相册恢复，标签按无 → 哈苏 → 理光 GR → LUMO 排列。真机日志相册 37/0、相机 316/0。
- **相册调色盘（第 345 轮，真机验收）**：滤镜恢复渲染。相册桥接代码重新按字段名传参，真机相册 37/0，滤镜处理返回成功，Zeku 确认恢复。
- **调色盘与批量水印（第 342 轮）**：真机恢复 Hydrogen 1.2.1 统一开关。批量水印已用两张照片复现，首张保存后第二张编辑器成功打开，但等了 20 秒仍未收到保存结果。
- **设备命令红线（第 334 轮）**：AI 接触手机只能经 `tools/device_gateway.py`（默认拒绝）。`chcon -R` / `restorecon -R` 在工具层没有入口；标签修复只走 `tools/phone.sh relabel-file`（精确单文件清单 + `chcon -h`）。事故与证据见 [`artifacts/device-safety-20261207/README.md`](../artifacts/device-safety-20261207/README.md)。
- **包名（第 258 轮起）**：APK 安装包名改为 `local.zk.camera`（源码包名仍是 `local.jiege.*`，namespace 未动）；provider authority、XSharedPreferences 的模块包名、模块脚本 prefs 路径都已同步。LSPosed 里这是**新模块**，要重新勾选作用域（系统框架/相机/相册）；旧包 `local.jiege.camera` 仍装着且启用，**两个都开会重复 hook**，新包生效后卸掉旧包。

- **哈苏超清 0.9× 满幅（第 300 轮，已真机验证）**：按第 78 轮的老路，点主摄那格时把倍率从 1.0 换成 **0.875** 直接请求满幅（配 HAL 换镜头点 0.875），成片 **21mm / DZ 1.0000**（`artifacts/hp-54x/verify/IMG20261204201536.heic`）。
- **哈苏超清焦距表（第 310 轮，已实测）**：哈苏超清成片的 `FocalLengthIn35mmFilm`/`DigitalZoomRatio`
  来自 **`[EquivalentFocalLengthIn35mmNonSAT]` 里 opmode=-1 的两行**（Mode[4] 主摄 / Mode[5] 长焦）；普通拍照仍走
  `[EquivalentFocalLengthIn35mmSAT]`——两张表各管一边，0x8009（professional）两行原样不动。
  HAL 的算法是 `eq = 表里的 base × 请求倍率`、`DZ = eq ÷ 镜头原生等效焦距`（主摄 21、长焦 64.9），
  所以把 NonSAT 改成两点 `1.0→21 / 第二点→42`、长焦 `1.0→65 / 1.8→129.6` 后，四档 EXIF **原生**就是
  21/1.0、42/2.0、65/1.0、130/1.9968，且**四张都是 6144×8192 真 50MP**（fType 60 / hdrStat 2）。
  第二点 x 按包选：queue 包请求 2.0；ft60 实验包实测请求 1.75（可用 `files/jiege/hp_wide2` 显式指定）。
  **已固化进 KSU 模块 Hydrogen 1.2.1**（开机 post-fs-data 自动挂）。工具：`artifacts/wide21/rebase_config.py --hp21`
  + `artifacts/wide21/hp21.sh`。证据 `artifacts/hp-zoom-hal/`。
  注意哈苏超清是**延迟落盘**：先 12MP 临时帧，几十秒~几分钟后才换成 50MP，**中途重启相机会打断替换**。

- **哈苏超清 HEIC EXIF（第 302 轮，已真机验证）**：2.7× 成片现在如实写 **65mm / DZ 1.0**（此前画面已经是 65mm，只是 HEIC 里写 72mm）；5.4× 仍是 130mm / DZ 1.9968。做法是复用 `HeicModelPatcher` 的 iinf/iloc 定位，在 Exif item 里原地改两个标签。
- **哈苏超清焦段（第 299 轮）**：哈苏超清里轮盘是 **0.6 / 0.9 / 1.7 / 2.7 / 5.4**（拓展开）或 **0.6 / 0.9 / 2.7**（拓展关），两态都真机截图确认，且不再依赖全局两个满画幅开关。成片：5.4× = **130mm / DZ 1.9968 / 63-28 / hdrStat 2**，1.7× = **42mm / DZ 2.0**，样片在 `artifacts/hp-54x/verify/`。**未达成**：0.9×（要 21mm）与 2.7×（要 65mm）仍出 24mm / 72mm，`DisableZoomCrop` 在哈苏超清 HEIC 这条路上没生效，是下一轮的入口。代码在 `wt/hp54`（`dc34033`），未合 main。
- **哈苏超清实况用户回传（第 297 轮）**：上一版刷新在故障机已调用，拍照请求仍全部为 `live=false`。需追原厂开关事件与会话启用条件，不能将之前健康机出片视作用户故障已修复。
- **哈苏超清实况（第 312 轮，未上机）**：进模式后重新求值实况状态的修法 + 状态探针已挪到分支 `wt/liveprobe`（未合入 main、未真机验收）；用户机 12-04 报的「进模式后再开实况不生效」仍未复现，结论待日志。
- **哈苏超清「放宽真50MP」五滑块（第 313 轮，已合入 main `20cbbf9`，待真机复验）**：设置页把「强制真 50MP」改成单开关「放宽真50MP成片限制」+ 增益/主摄亮度/ISO/长焦亮度/ISO 五个滑块，写 `files/jiege/hp_gates`；1.7× 跟随主摄门槛、5.4× 跟随长焦。分支上 1.7× EXIF 出 **37mm**（请求 1.75 在 HAL 表里插值，不是 42mm），（第 314 轮已改回请求 2.0、把表重排成 1.0→21 / 2.0→42，待真机确认 42mm。）
- **已验收**：相机滤镜条、柔光三档、自然化、25MP（走 APS 放大，非 remosaic）、POP 胶片五滤镜、流光「灼影」、实况视野与封面一致、大师模式三档满幅 16/21/65mm（JPG）、片门全开隐藏 HDR/LOG、快捷焦段文字 0.9、快门声（响铃/静音/震动，含独立音量；第 102 轮）；XPAN 模式全焦段出片 + 切后台防黑屏 + 原厂相框与显影实况稳定共存（第120–121轮）；**哈苏超清成片柔光（第 187 轮）**。
- **快门声审查修复（第 309、311 轮）**：响铃首拍等待音效就绪，加载失败或超时后可重试。首轮真机暴露关闭后仍有声，改用原厂 DataManager 后，响铃下真机确认打开有声、关后立即拍无声。静音、震动也均由 Zeku 实测对应补播开关打开有声、关闭无声。补播仍用闹钟音轨，快门功能移除系统框架强制音频策略。
- **XPAN 与大师的隔离（第 287 轮，已修、真机验收）**：大师与专业是同一个模式（mode id 4 `professional`），相机靠 vendor tag `com.oplus.feature.master.mode.version` 决定叫「大师」还是「专业」。第 268 轮为救 XPAN 崩溃把**整套** master 配置（含这条身份 tag）塞进「大师关、XPAN 开」的路径，只用 `la.l0.W()` 假答案按住界面 → 界面写「专业」但相机内部仍是大师（专业模式照片在相册里带「📷 大师」角标）。现改为身份 tag **只在 `master_mode_unlock` 真开时写**，XPAN 单开只补 `patchAlgoSwitch` 的算法/采集节；真机 A/B：修前 11:01 照片有「大师」角标、修后 11:43 专业模式照片无角标，模式名仍是「专业」，XPAN 取景/滤镜轮正常。提交 `15ef0e9`，详见第 287 轮。
- **6× 长焦复用 200MP 采集：已叫停（Zeku 2026-12-01）**。第 235–256 轮已证这条路不通：6× 的请求倍率是 `2.0`，200M 节点（`/multiAlgo/algo/33`）不在判决路径上（第 256 轮把外层、内外两层门槛都放宽，6× 判决都还是 `63/0`；且该节点的结果是 `91/0`、不是 `60`），节点 34 在 1.6–2.7 的 plan B 也没被选中。**现状口径：6× 就是 APS 分箱 + 放大的 50MP（`fType 63`、6144×8192、等效 144mm），已接受，不再追求真高像素。** 实验代码只在分支 `wt/6x`（**未合入 main**，保持不合），主树与手机都是原厂逻辑；任务书见 [`docs/6x-200mp-handoff-prompt.md`](6x-200mp-handoff-prompt.md)（文首已标历史）。
- **25MP 全焦段项目已叫停（Zeku 2026-11-30）**：Q0 证伪 + 决定必须在普通拍照里做、太困难，先不做；现有 1×/3× 的放大 25MP 保持不动，任务书已标注历史。新方向：哈苏超清强制真 50MP（fType 60），见第 216 轮。
- **实况（Live）封面真 remosaic：第 228 轮的改动已回滚（20:25）**。给实况放行 HQRAW 会让「实况 + 50MP 请求」重新踩第 43 轮的黑封面（Zeku 实测封面全黑），已删掉该改动、装回原补丁；**现状**：实况开着 → 走分箱 + upscale（fType 63，非黑），开关「4K 实况封面 50MP」开着时封面 50MP、关着时 12MP（Zeku 验收过，属实）。第 228 轮那次「实况也出 fType 60 且不黑」是在**12MP 会话态**下测到的（脚本 `am start` 进模式后实况静帧停在 12MP），不代表 50MP 请求；第 43 轮的 stage-one 不匹配在 50MP 请求下**仍然成立**。详见第 228 轮＋文末更正。
- **哈苏超清「强制真 50MP」（第 217–224 轮上机、第 275 轮复核满画幅关闭态）**：模块设置「拍摄 → 哈苏超清 → 强制真 50MP」，默认关。native 把 HQRAW 节点的 `currentdrcGain`→999.0、`fwkLuxIdx`→99999、`fwkDrcIso`→999999 全放开，并把影响钉在主摄 `zoomRatio<1.6`、长焦 `zoomRatio<1.05`；实况开仍走 `eq1115` 回退（否则 50MP 实况黑封面）。**判据**：fType 60 / bkMode 35 / algo 无 45 / 往返保留 9–20% = 真；fType 63 / bkMode 28 / algo 含 45 / 保留 60–74% = 分箱+放大（尺寸都写 6144×8192，不作判据）。**已验真**：1×（24mm / DZ 1.1429）、0.9×（21mm 满幅）、2.7×（65mm 满幅）、3×（72mm / DZ 1.1093）都出真 50MP；2×（48mm）、6×（144mm）、0.6× 仍 63。证据 [`artifacts/hqraw/`](../artifacts/hqraw/hqraw.md)、[`artifacts/hp50-check-1202/`](../artifacts/hp50-check-1202/README.md)。
- **普通照片 0.6×–6×「真 25M 读出」：硬件没有 ~26MP 读出面（第 215 轮 Q0）**：三颗后摄的 sensor mode 表里没有 ~26MP 档（主摄最大 8192×6144=50M、长焦最大 16384×12288=200M、超广只到 4096×3072=12.6M）。写第 215 轮的窗口按 [`docs/25mp-zoom-task.md`](25mp-zoom-task.md) §4 停在 Q0、未改代码；**同一时间还有另一窗口在跑 25MP 的 0.9×/2.7× 尺寸探针（16:03 装了新包）**，最终口径等 Zeku 定，见第 215 轮。
- **大师色彩移植（第 161 轮）**：普通拍照 8 个替代滤镜已撤下。GT8 Pro 大师 1× 沿用桌面灰阶补偿（取景 −3.69 EV、JPG −2.99 EV）试拍室内，两路保持黑白和亮部纹理，JPG 有一块阴影近乎全黑。此组数仍是实验参数，日光待拍，优先测 JPG 进色表前的实际亮度。手机已恢复取景 APK。
- **Find X8 三摄 Adobe Standard（第 308 轮）**：从 Adobe Camera Raw 19.0 官包提取主摄 23mm、超广角 15mm、长焦 73mm 的 DCP，已放入 Windows 下载目录的 `OPPO Find X8 Adobe Standard` 文件夹。
- **普通照片 1× 取景偏暖（第 202 轮已定位）**：同一相机会话的原始色度变化小，固定同一帧只换表可复现明显红蓝比差，主要偏暖来自取景查表阶段。重置时暂留另一张 0/0 表。哈苏超清偶发实际入参 100 独立追踪。**第 272 轮：XPAN 进模式建出的也是同一张 694d6982 暖表（`table mode=xpan type=1 camera=2 hash=694d6982`），已把 xpan 纳入同一替换并真机验收；现覆盖 common/highPixel/xpan。** 设备 12-02 11:11 起装 `4cc49121…`（含本修复）。
- **XPAN 从设置页返回预览闪绿（第 211 轮，已修、真机验证）**：设置页返回会重建相机会话，`SurfaceTextureScreenNail`（`bo.h1`）新建的 `ExtTexture` 在相机线程拿到 `glGenTextures=0`，GL 线程 `drawNormalPreview`（`bo.h1.s`）把这一帧 `PreviewShow.process(..., id=0, ...)` 上传丢了，随后绑定时才补出的空 P010 纹理被 HDR 变换当成零值 YUV，渲染成整块绿；现在在 `s`/`R` 入口、上传前补齐纹理名，3 次「设置→返回」0 绿帧。提交 `b313763`（main `193998f`），详见第 211 轮。
- **已知未修**：大师 RAW 的 EXIF 仍写 24/72（画面已满幅）；实况播放开头一秒「割裂感」（复现不了，暂不修）；哈苏超清非 1× / 50MP 实况封面、其他水印样式尚未实拍覆盖（第 210 轮只验了普通 1× 与 HP 1× 12MP）。**普通照片水印实况 1.11 裁切（第 210 轮，已验收）**：保留原厂带水印画布（普通 2160×1440、HP 4608×3072），只把会话 crop preview 答成整幅预览；两次冷启动抽帧 FOV 1.0002/1.0003，相册播放白带 240 px 全宽。第 209 轮「编码画布=预览」会把白带区域变黑，已废弃。**哈苏超清 + Live + 关 EIS + 水印**的编码崩溃与水印裁切已在第 32 批修复，1×／实况封面 12MP 真机通过。
- **录像时拍实况照片：功能已删除（Zeku 2026-12-03）**。原厂实现（`il.i` / `il.m` / `GenerateVideoThread`）在本机是残的：Java 侧能被特性表唤醒、能建线程、能把照片归属写进 `.videolive`、也能把参数递给延迟作业，但底层回调 `qf.o.generateVideoFrame` 从不触发，片段永远切不出来；开着原厂「实况照片」快门类型时快门照片还会被一直扣住不落盘。模块侧自研封装方案 Zeku 不采纳 → 代码、设置开关、特性表补丁工具、marker 全部移除。详见第 293 轮与 [`artifacts/video-live-1203/README.md`](../artifacts/video-live-1203/README.md)。
- **在推进**：**大师 RAW / RAW MAX / JPG MAX（第 82、83、141–145、166–175 轮）**——全史与**12 条已作废结论**见 [`docs/master-format-full-history.md`](master-format-full-history.md)，任务书见 [`docs/master-raw-v2-task.md`](master-raw-v2-task.md)。当前卡点：master 拍摄模式下 HAL 节点图走不完 RAW（9 条流被框架拒收、6/3 条流节点队列溢出），已排除「补配置 / 改用例 / 换 raw 值」；唯一有成功先例的是第 82 轮「RAW 这一拍走 professional 拍摄模式」（红线，待 Zeku 定）。大师 RAW 真多摄仍不可行。
- **大师 X10 复刻（第 321 轮，只做调查与方案，未实施）**：只读调查 + 1:1 复刻 L3 方案已定稿，**待 Zeku 拍板**（A1 纯净原厂 1:1 / B1 原生 RAW 走不通就暂停）；当前**大师仍关闭**（`master_mode_unlock=false`）、未改代码、未装包、未上机。规格见 [docs/master-x10-pro-max-replica-plan.md](master-x10-pro-max-replica-plan.md)。
- **大师 X10 M0 基线（第 322 轮，2026-12-06，完成（POP 例外））**：A1/B1 已批准；M0.1 矩阵 + M0.2 只读快照 + M0.3 两态 9 张样张已回收；专业 RAW 实测为 1.86MB 的 .dng 文件（内容 JPEG，不是有效 DNG）；GR/哈苏超清/25MP/普通拍照 12MP 已拍。POP 入口暂时关闭、功能未完工，记 N/A；**M0 完成（POP 例外），可进入 M1**。当前大师仍关，未改 RAW 路由、未装包、未改挂载、未 commit。结果见 [round0/README.md](../artifacts/master-x10/round0/README.md)。
- **大师 X10 M1.0a（第 323 轮，2026-12-06，通过）**：大师关 + XPAN 关时专业模式恢复原厂 stock camera_unit_config（professional_case 5 项全 var_camera，sha256 3280dc06…），停掉无条件 master_sat 常挂；MasterStockFilters 在 stock 不注入（LSPosed stock state），入口显示「专业」、无大师角标。专业 JPG 与 M0 元数据一致（3072×4096、24mm/DZ1.1429、fType3）；专业 RAW 从 M0 的 1.86MB JPEG-in-.dng 变成 10.1MB 真 DNG（DNG 1.4、CFA 16bit RGGB），Zeku 拍板接受（归因原厂 professional_case，未加 RAW 路由/alias）。回滚 master_x10.sh off 验证通过（回 SAT 哈希、mode_data.db 未动），enable 回 stock。XPAN 开仍走旧路径，M1.0b 待做。证据 [round1-m10a/README.md](../artifacts/master-x10/round1-m10a/README.md)；代码已提交 wt/master-x10 @ 1949dbd（8 files），HANDOFF/证据未提交。
- **XPAN 开时专业 RAW 根因（第 325 轮，2026-12-06，受控诊断完成）**：根因是 `MasterModeUnlock.patch()` 在 master off + xpan on（xpan-only）时写入 `com.oplus.feature.professional.super.raw.force=0`；该 tag 让专业 RAW 走 25.5MB 无预览 raw-only（CRFU）DNG、相册暗。用 marker 跳过该 tag 后，专业 1× RAW 恢复 **9.74MB 标准 DNG**（预览+SubIFD 16bit CFA），且 XPAN 入口/滤镜轮/1× 出片正常；`xpan_limits` 已通过关 relax 排除（仍 raw-only）。建议把 `putTag(KEY_FORCE_SUPER_RAW...)` 移进 `if (on)`，补丁 `artifacts/master-x10/diag-raw/fix/force-super-raw-only-master.patch`；**生产未应用**（第 326 轮已应用并回归通过）。证据 `artifacts/master-x10/diag-raw/README.md`、任务书 `docs/xpan-prof-raw-diag-task.md`。诊断 APK 已卸回生产 6ce65dcc…，marker 已删，XPAN 关/stock，relax 恢复开。
- **大师 X10 M1.0b（第 324 轮实现，第 326 轮修复后通过）**：（本条是第 324 轮历史记录；其中「专业 RAW 未过 / 不标通过 / 不进入 M1.1」已被第 326 轮的修复与真机回归推翻，最终状态见下条。）大师关 + XPAN 开改用独立最小变体（stock + 4 项 XPAN 注册：xpan_mode 80AC、rear_main/rear_wide 注册、xpan_case；professional_case/hqraw 保持 stock，feature 仍 HP）；XPAN 入口/本轮实际可用档 0.6/1/2.7/65:24/水印相框/实况显影/切后台全部通过；无大师身份 tag（日志），角标待 Zeku 相册复核；旧 master_sat 未再常挂。**但 XPAN 开时专业 RAW 未过**：出 25.5MB 无预览 raw-only DNG（CRFU，相册暗），0.9× RAW 回退 JPEG；XPAN 关后专业 RAW 恢复 9.76MB 标准 DNG。旧 SAT 路径 A/B 拍专业 RAW 直接快门不落盘、相机卡死，故不能回全 SAT。0.9×/1× 取景一样在 XPAN 关也复现，属既有 Wide21 链路。按 §十 通过标准，M1.0b **不标通过、不进入 M1.1**；下一步需 Zeku 决定是否接受该限制或另开受控任务查 force_super_raw/xpan_limits。证据 [round2-m10b/README.md](../artifacts/master-x10/round2-m10b/README.md)、[professional-raw-analysis.md](../artifacts/master-x10/round2-m10b/professional-raw-analysis.md)。
- **大师 X10 M1.0b 修复（第 326 轮，2026-12-06）· 状态：修复后通过**：六项判据（专业 RAW 标准 DNG、XPAN 全部回归、XPAN 关回 stock、无大师身份、单最后写者、回滚可用）全满足，M1.0b 已重评为「修复后通过」（Zeku 2026-12-06 拍板标记）。唯一改动是把 `MasterModeUnlock.patch()` 里的 `force_super_raw=0` 写进 `if (on)`（大师真开才写）。修复后 XPAN 开时专业 1× RAW = **9,647,162 B 标准 DNG**（JPEG 预览 + 330 SubIFD 16bit CFA compression 7），不再是 25.5MB raw-only CRFU；LSPosed `patched 1 vendor tags … no identity tags`（修前 2）。XPAN 0.6/1/2.7/65:24/水印/实况显影/切后台正常；XPAN 关回 stock（3072×4096/24mm/DZ1.1429 + 10,449,042 B 标准 DNG）；回滚 off/enable 可用且 mode_data.db 未变。APK `867d5b78…`（35,123,948 B，设备同哈希），回滚包 `6ce65dcc…`。已提交：`wt/master-x10` `1237b4e`（M1.0b）+ `6bbf480`（修复）。证据 [round2b-fix/README.md](../artifacts/master-x10/round2b-fix/README.md)。
- **大师 X10 M1.1a（第 327 轮，2026-12-06，通过）**：为未来大师拍照准备好独立 master 配置候选并**封存不挂载**——`payload/master_x10/master/oplus_camera_algo_switch_config`（163,821 B / md5 `a4801915…` / sha256 `d023bcdb…`）= 设备现有 algo 配置 + 两个 `mode=master` 节（捕获/预览与 lafa professional 逐字段相同，预览 `preview_rectify` 1440×1080，不是旧的 `preview_default`）；白名单只 `super_raw/raw2yuv/basic_tone/cfr/mfnr`，不含 `hybridraw`（留 M3）/ `dcg_fusion` / `mfll` / RAW·MAX 门控 / 身份 tag / TAGS_15 / SAT。`master_x10.sh` 认识四组合但 master 请求一律记 `not-enabled`（不挂候选、不回 `master_sat`/alias）；设置页大师开关仍 disabled、相机「更多」面板无「大师」。master=false 两态：stock `3280dc06…`、xpan `c4c0ceb2…` 与 M1.0a/b 逐字节一致；专业 JPG（3072×4096/24mm/DZ1.1429/fType3）与专业 RAW（标准 DNG，CFA RGGB 16bit）与基线同层；XPAN 21mm 2912×7872（65:24）+ 实况、切后台正常。回滚 `off`/`enable` 通过（mode_data.db 未动）。证据 [round3-m11a/README.md](../artifacts/master-x10/round3-m11a/README.md)。
- **大师 X10 M1.1b（第 328 轮，2026-12-06，通过；MF-1/MF-2 已修 + boot #2 验证，独立复审 PASS）**：设置页大师开关改为可用的「原生复刻实验」测试开关（默认 false）；master-only + 候选已挂时只写 `com.oplus.feature.master.mode.version=2.0` 并挂 M1.1a 候选，入口显示「大师」、可进、JPG 可拍；**JPG 实际仍走 professional 旧路**（capmode=professional、raw_value=none、fType 3/algo 74,45,16,19 与 M1.0a 同层），本阶段允许并如实记录，不宣称原生链已通。关闭后身份/候选撤、专业 JPG/RAW 回 M1.0a/b 基线、LMT stock 6/6、无大师角标；XPAN 仍走 M1.0b 最小变体（65:24）。`off`/`enable` 回滚通过；无新增 mode_data master 行。**MF-1 已修**：`service.sh` 在 palette 后补 `master_x10 apply`；`palette.sh` master enabled 时跳过 algo bind；`master_x10.sh` `clear_src` 清候选源 bind-on-bind、`restore_palette_algo` 在 master 关时恢复 palette 配置、`status` 候选未挂时警告。boot #2 验证候选 mounted、入口大师、身份只写 2.0；关闭回 palette algo `bcb546da…`。**MF-2 已修**：最终 zip 覆盖并断言 `bin/palette.sh`（`674b4bfc…` 内 `da1febde…`）。**独立复审 PASS（Must Fix 0），已具备进入 M1.2 条件。** APK `5afe6cd8…`；证据 [round4-m11b/README.md](../artifacts/master-x10/round4-m11b/README.md)。
- **大师 X10 M1.2（第 329 轮，2026-12-06，未通过/阻塞）**：旧的两层 alias（`BaseMode.la()` raw→super_raw + `ApsDataConvert.getApsModeName` master→professional）**整套删除**，静态 38/38、独立审查 PASS 无 Must Fix；上机大师 JPG 两张可解码（4.09MB / 3072×4096 / 24mm / fType 3 / algo 74,45,16,19），但探针实测 `getApsModeName(professional_mode) -> professional`、`BaseMode.la() -> none`，**没有任何原生 master 节点命中**。根因：SDK `isSupportMasterModeV1` 只认 `master.mode.version` 精确 1.1/2.1，当前 2.0 且 `master.mode.aps.parallel.support=false` → 原生就是 professional；删 alias 不会改变输入。按 §九 已回滚 M1.1b（设备 `5afe6cd8…`），专业 JPG/普通 25MP/XPAN（JPEG + MotionPhoto=6）/GR 回归正常，POP 入口不在记 N/A。未 commit，M1.2 源码（含默认关探针）留在工作树。下一步二选一：version→2.1（M2.0 独立变量，需带 `jpg.max=0` 保护位）或只写 `parallel.support=1`（2.0 下即可返回 master，变量更小），由 Zeku 拍板；**不进入 M2**。证据 [round5-m12/README.md](../artifacts/master-x10/round5-m12/README.md)。
- **大师 X10 M1.2a（第 330 轮，2026-12-06，未通过）**：唯一变量 = 大师身份 `master.mode.version` 2.0→**2.1** + 保护位 `com.oplus.feature.master.jpg.max.support=0`（键名精确，Byte/1/0）。上机全部成立：`patched identity only … 2.1 + jpg.max.support=0`、`isSupportMasterModeV1: true`、`getApsModeName(professional_mode,0) -> master`、APS `captureMode: 33`；格式菜单只有 JPG/RAW（**JPG MAX 没出现**）；2.1 无 UI 崩坏。但 Auto 下 `case_algo_name: ALGO_NONE`（basic_tone/cfr/rotate/upscale），**没有任何原生 master 节点** → 按 §7.B 停。根因是配置层两层缺口：① M1.1a 候选 master 捕获白名单没有 `aps_algo_hybridraw`；② `ALGO_HYBRIDRAW_MASTER_MODE` 要 `turboRawNightLimiter` 或手动 ISO/曝光，Auto 不满足。已回滚 M1.1b；专业 JPG(fType 3)/专业 RAW(标准 DNG1.4)/普通/GR/XPAN(65:24+MotionPhoto) 回归正常。独立审查 PASS、Must Fix 0。证据 [round5b-m12a/README.md](../artifacts/master-x10/round5b-m12a/README.md)。
- **大师 X10 M1.2b（第 331 轮，2026-12-06，未通过 → 封档）**：唯一配置变量 = master **捕获**节 `entity id 0` 增加 `aps_algo_hybridraw: 1`（新候选 163,866 B / `876c1063…` / `1f43052b…`，相对老候选 diff 只有 1 删 2 增；生成器同步加白名单并校验「逐字段等于 professional + 唯一 extra」）。**要证明的第一层成立**：Auto 与 Pro 手动 ISO 800 都命中 `ALGO_HYBRIDRAW_MASTER_MODE`（featureType 61、frameNum 12、`iso_value_from_app=800`），`found algo` 首项就是 `69: aps_algo_hybridraw`。**但输出不可用且不稳定**：Auto 那张严重过曝灰雾（mean 200.8/极值到 255）；手动 4 次快门 = 1 张未落盘 + 3 张纯灰白片（RGB 三通道均值完全相同 219.6）；**三拍三崩**——`tid=RefFrameProc` 的 `SIGABRT`，`Abort message: 'Invalid address 0x… passed to free: value not allocated'`，栈在 `libAlgoInterface.so rtoyRefProcess` → `libAlgoProcess.so APSRefFrameProcessor`。即 HybridRAW 2EXP 参考帧合并在本机 HAL 内踩坏堆，与历史 W12 同一堵墙。按 §8.3 封档：不追加 dcg/mfll/hdr、不改节点条件、不进 M1.2c；已回滚 M1.1b + 老候选 `d023bcdb…` + 老脚本 `d3a4accf…`。`mode_info` 22 行仍只有 professional(4)/masterVideo(36)。证据 [round6-m12b/README.md](../artifacts/master-x10/round6-m12b/README.md)、[crash-summary.md](../artifacts/master-x10/round6-m12b/after/crash-summary.md)。
- **大师 X10 M1.2-HAL-R1（第 333 轮，2026-12-07，未执行/阻断）**：R1a 指针追踪 + R1b 单次 skip-free 均**未执行**——设备离线（Linux/Windows adb 均空，REA Frida 只有 local/socket/barebone），按任务书第十节 D 停止运行时实验；Zeku 选择先交付离线部分。离线完成：地址核实 **PASS**（7 个入口/大小、free 点 `0x643de8 → PLT 0x6c25d8 → 实现 0x3f09d0`，与三张 tombstone 的 `36e4ff86…`/`ec79188d…` 逐条吻合）；Frida R1a/R1b 脚本、预检、回滚资产、运行手册已备。**地址图更正**：`initOfflineRequestByB2YHDR` 只写 `this+0x98` vector，不访问 `this+0x180` list，double-free 的“同帧双写”触发链无静态证据，待 R1a 动态确认。设备未动、未写分区、未 commit；证据 [hal-r1/README.md](../artifacts/master-x10/hal-r1/README.md)。
- **大师 X10 M1.1b 已合入 main（第 346 轮，2026-12-11，代码合并）**：把 `wt/master-x10` 到 `d86c5ea` 的 5 个提交（M1.0a/b 配置隔离、M1.1a master 候选、M1.1b 身份隔离）合入 main，合并提交 `ba8700c`，备份分支 `backup/pre-master-m11b` @ `9a115d1`。main 现在有 `MasterX10Controller`、`master_x10.sh` 和 `payload/master_x10/*`；master-only + 候选已挂载时只写 `com.oplus.feature.master.mode.version=2.0`，TAGS_15/hq.raw/force_super_raw/哈苏/铭牌/风格 UI 不再随身份写；设置开关默认关。**未合** M1.2/M1.2a/M1.2b（失败、工作树未提交）与分支上的网关重复提交。`assembleDebug` 通过（APK sha256 `48469ac5…`），模块/设备安全回归 PASS；未上机（设备当前无 LSPosed/OmniCam 模块）。生效前必须重打模块 zip 并装 `payload/master_x10`，否则开关只保存设置、大师不激活。
- **主树分批代码审查（第 347 轮，2026-12-11，只改电脑端）**：7 个只读子代理按功能分批审完非 POP/大师代码（POP、大师模式、大师色彩、大师滤镜按 Zeku 要求跳过），共修 **38 个文件 / +407−171**。重点：`Diagnostics` 日志改按 256KB 截断（原来按行数限 600 行，带堆栈时可超 Binder 上限，正好在出错时拿不到诊断）；`ModelSpoof` 不再用 `ParcelFileDescriptor.fromFd` 接管 native fd（改 `Os.dup` 自持，避免关掉/写进被复用的 fd）；`BatchWatermark` 批量选片的 `openFileDescriptor` 移出主线程；`PaletteCaptureAlgorithms` 与 `PaletteCaptureMeta` 合并成一份 `include`（Muse 路径漏了 `hdr_transform` 边界）；`GrEffectTransport` 复用带目录检查的 `GrLmtRedirect`；`livephoto/LiveColorEncode` 修最后一档线程不覆盖末尾 6 行、每帧线程池异常不回收、改名后保留 mtime；`XpanLivePhoto` 早退不再漏 92MB 位图，`XpanAssets` 图标加缓存；native 侧 `soft_light.cpp` 加 60MP 上限 + `try/catch`（超 50MP 的帧不再冒 `bad_alloc`）、`gr_basictone.cpp` 在 GR V1 符号缺失时不装 V2 hook、`crash_trace.cpp` 只遍历落在本线程栈内的帧指针、`hasselblad_tags.cpp` 修 1 字节越界读。脚本侧：`wt.sh` 用 `--absolute-git-dir`、`action.sh`/`restore.sh` 的 MODDIR 兜底、`uninstall.sh` 停用失败不再中断清理、`wide21.sh` 不再写死 0.875、`hp.sh` 改 `cmp`、`pack_module.py` 补收 `webroot/`、`ui.py`/`uiflow.py` 参数与坐标防护。**未修（需 Zeku 决定或需进一步取证）**：`tele25`/`main25` 两个真 25MP marker 全仓无人创建（换机/重装后 1×/长焦静默退回放大 25MP，打开等于改变已交付行为）；`apsDecryptBuff` 链式替换的旧缓冲由谁释放未知（需 REA 确认所有权）；`LiveColorEncode.convertSubVideo` 等约 220 行无调用点（EIS 子轨未转码）。
- **25MP marker 自同步（第 348 轮）**：`tele25`/`main25` 现在跟着模块「25MP」开关自动建/删（[Unlock25mp.java](../lafa-port/app/src/main/java/local/jiege/hook/unlock25mp/Unlock25mp.java)），相机启动对齐一次、之后挂在 `CaptureRequest.Builder.build`（500ms 节流）持续校准，手删会被补回。换机/重装/清相机数据后 1× 与长焦不再静默退回「放大 25MP」。**副作用：删 marker 做 A/B 的老手法失效**，A/B 请改拨开关（两份任务书已加注记）。
- **解密缓冲回收（第 348 轮）**：REA 查实 `apsDecryptBuff`（`0x7b71a4`）只写不回收，唯一调用点 `json_object_from_fd_ex`（`0x7b69e8`）只在最后 `printbuf_free` 一次——即每次补丁替换都漏一块。现于 `hookDecryptBuff` 内只回收「我们自己上一次 malloc 的块」，入口原块与原厂 decode 块不碰、最后一块留给调用方，把「n 次替换漏 n 块」压到「最多漏原厂一块」。
- **实况子片段转码（第 348 轮，已真机验证）**：`LiveColorEncode.process()` 在 `splice` 后、`patchXmp` 前调用 `convertSubVideo`（等长替换、失败保留原字节）。真机 `IMG20261211125743.jpg`：主片段 4096×3072（67 帧）+ 子片段 1920×1440（23 帧）都转码成功，子片段仍占 **3,519,321 B**（与转码前一致），落盘后 `ftyp+motion == 文件长度`、`MotionPhoto=1` 自洽。注意**前置开关**：模块设置「拍摄 → 哈苏超清 → 实况色彩标准」必须是「BT.2020 + HLG（拍完转码）」；选「BT.709 + SDR（不转码）」时整条链路（主+子）都按设计跳过，日志 `skip: off=false sdr709=true mode=highPixel`。
- **XPAN 6×（第 11 轮，已验收）**：XPAN 轮盘 `0.6 / 0.9 / 2 / 2.7 / 6`；6× 走原厂长焦数码（成片 144mm / 15.38mm / DigitalZoomRatio 2.2187）。做法：XPAN 点档表补 6.0，并把 XPAN 的模式倍率上限从 3.0 抬到 6.0（仅 XPAN +「开启长焦满画幅」）；副作用是捏合上限也到 6×。**第 12 轮起 2×/6× 由 XPAN 专区开关「焦段拓展」控制（第 206 轮起默认关）**：关掉后两档消失、上限回 3.0。
- **实验功能**：XPAN取景净化（关小/大取景框遮罩、关显影动画）第 150 轮才接进 lafa 分支并上机验证；三个开关默认关，在「拍摄 → XPAN」里开。
- **XPAN「放宽真 50MP」四阈值滑块（第 317 轮，已上机验证生效）**：设置 → 拍摄 → XPAN「放宽真 50MP 成片限制」（默认关）+ 四个滑块（ISO / 亮度 / 夜景亮度 / 反差），开启后由 `XpanPort` 写成 marker `files/jiege/xpan_limits`，native 在解密 APS 决策表时按用户值改 `ALGO_HYBRIDRAW_MASTER_HQRAW` 的 XPAN 分支与 plan[6]。实测（16:22 傍晚窗边）：关＝**63/28** → 默认值＝**61/28**（场景亮度低于默认门槛，没进真 50MP）→ 只放松亮度/夜景/反差＝**60/35** → 再把 ISO 拖到 400＝**61/28**；关掉开关 marker 删除、回 63/28。**四个滑块统一「往右=更宽松」**：亮度/夜景亮度两条是反向刻度（UI 数字 = 1300 − marker 值），存储与 marker 仍是 native 的门槛值。默认四值偏严（傍晚室内默认出 61/28）。证据 `artifacts/xpan-limits-verify-1205/`，细节见第 317、318 轮。当前包 `a2cb02d1…`（开关描述换新、四个滑块只显示数值、亮度两条反向显示）。
- **调色盘（第 177–180 轮，已验收；第 181 轮加设置开关）**：默认关闭，设置页「拍摄 → 照片 → 调色盘」开关（第 181 轮起）写/删 `config/palette_on`；也可手动写该文件。开启后普通拍照 1×：预览实时跟手（app 侧 CombineLut）；**成片也套用调色盘**（第 180 轮实测，Zeku 验收通过）。提交 `693f33b`（palette 插到 `hdr_transform` 前）保留：quick JPEG 是正常 JPEG、成片约 3–4 s。**第 189 轮**：palette 功能开着时，取景在 0/0 也会带一层基础影调（更暗/更艳，饱和 +15%），已排除面板值/根 LMT/SC16Lut 选择；Zeku 要求 0/0 = 关闭态，修法待定（详见第 189 轮）。**第 212 轮**：关闭开关弹「无法应用」已修——`/odm/lib64/libAlgoInterface.so` 被常驻的 cameraserver 占用、普通 umount 报 EBUSY，`unmount_owned` 改为懒卸载兜底；关闭后彻底换回原厂库要重启一次。
- **相册调色盘（第 195 轮，已验收）**：相册 → 编辑 → **色彩风格**已有调色盘面板（X10 SDK jar 投放 + ModuleEntry 接线）；调色盘照片和普通照片走 palette 编辑（可拖影调/饱和度、保存后重开还原），v4 滤镜照片仍走原厂「滤镜」。A/B：写 `files/jiege/no_gallery_palette` 跳过接线，删 `files/jiege_ipu` 回原厂；palette off 时 service.sh 自动撤。开机已实测生效。详见第 195 轮。
- **哈苏超清两项（第 183 轮，分支 `wt/hp` 提交 `70f5e64`/`f7763a0`，未合 main）**：模块设置里那两个死开关已接通——滤镜入口+成片真机验成（A/B 见 `artifacts/hp/round182/`）；**200MP 实测原厂无脸就能出 16384×12288**（本机人脸条件 `aec_face_num<=0`，与参考机 `isBigFaceScene==true` 方向相反），开关只在「有脸也想 200M」时有意义。**第 185 轮证伪**：有脸（相机认到脸，请求算法表带 `aps_algo_face_info`）时原厂**同样出 200M**（16384×12288/127 MB），开关没有可观测效果；但重映射与副本链路已实证（原生探针 hit + Java 副本与离线版逐字节相同），并修掉 `stage()` 自引用（副本永远不跟原厂更新）。**按 Zeku 要求，这个开关及相关代码已整条删除**（`wt/hp` 提交 `00e290b`）。细节见第 185 轮。调色盘要等 palette 分支合并后再验；柔光入口未定位。手机已装回 Hydrogen 1.1.1。
- **大师 RAW 回看**：修复分支已验收竖拍小图首次朝上、首开大图无闪动，横 RAW 和竖 JPG 均正常（第 140 轮）。
- **哈苏超清调色盘（第 184 轮，已验收并固化）**：真入口是 ApsProcessor.startCapture -> createMetaItemInfo；本机 lafa 的 ModuleEntry 在 X10FilterPort 之前 return，**正确入口的注入从来没装过**（照片模式一直靠 PaletteCaptureAlgo(BaseMode.pi)）。新增 PaletteCaptureMeta 并装进 lafa 分支后，**HP 请求出现 aps_algo_color_palette 且在 hdr_transform 之前**（kill switch 可退回原厂 7 项）；配置 aiHighPixel 补上 palette（bcb546da…）。**Zeku 实测：哈苏超清调色盘预览与成片都生效**。已固化：代码合入 main（合并提交 0240e3e）、调色盘 payload 进模块树并重打 module/OmniCam Hydrogen.zip（sha256 65425c31…，262.1 MB；.gitignore:64 忽略 payload/palette/，重打模块前务必确认该目录在位）。**柔光成片（第 187 轮，已验收）**：哈苏超清成片柔光已通——入口同一条 `createMetaItemInfo`，只把 `mbSoftLightOpen` 置 true、类型沿用 App 自己的值（第 183 轮改类型导致黑片/stoi 崩溃，已证伪）；Muse 也是只写这个布尔。见 artifacts/hp/round187/。
- **设备（2026-12-10 更新，覆盖下面 11-30 的记录）**：手机 12-07 事故后已线刷回原厂，12-10 重新 root：管理器 `io.github.itos.usk`（第三方 KSU，LKM 模式），`su` 在 `/system/bin/su`（已完成 Shell 授权）；已装 `lafa_guard` 1.0.0 守卫模块（开机自检 + 备份/还原，已上机验证 clean）。**LSPosed 与 OmniCam 模块 App 尚未重装**，相机/相册是原厂。下一轮开工先确认这两项是否恢复。
- **设备（2026-11-30 23:00 更新，已过期）**：root + LSPosed 已装；手机现装的是**主树当前 `app-debug.apk`**（sha256 `d416a885…`，35,805,592 B，22:04 重装并核对设备内 base.apk 同哈希）；模块开关未动（`hp_force_hqraw` marker 仍在）；6× 实验 marker（`hp_6x_200m*`、`hp_request_log`、`hp_req_dump`）已全清；相机已停、租约已还、无新 tombstone。上一段（20:30）是第 228 轮记录，已过期：
- ~~**设备（2026-11-30 16:15 更新）**：root + LSPosed 已装；手机现装的是**第 214 轮 25MP 放宽包**~~（`lafa-port/app/build/outputs/apk/debug/app-debug.apk`，sha256 `cd3d2662f310ad61…`，16:14 装），模块开关开着（ISO 12800 / 快门 1000 / 强制关），相机停在照片模式。上一包是第 211 轮 `xpangreen`（`e2a738a0…`）。模块为 **Hydrogen 1.1.2（ZIP sha256 `6dafedd9…`）**。相机租约已还。
- **25MP（第 214 轮，已验收）**：设置页「放宽 25MP 成片限制」现在真的生效——开「超清优先」+ 开关开，1× 出 4416×5888；滑块（ISO / 快门）拉到最严就退回 3072×4096，证明是放宽换来的。**它是 12.5MP 经 `aps_algo_upscale` 放大，不是真读出**（频谱实测：放大图高频是平的），第 215 轮又用 `SensorModeTable` 证明三颗后摄都没有 ~26MP 读出面，所以"全焦段真 25M"在本机不成立。焦段窗口只放宽不删：1× 0.9999–1.05、3× 2.95–3.05（整条删掉会让 2× 出 50MP 且取景错位，已复现）。0.9×（12.5MP）与 2.7×（50MP）的挪窗口实验**没成功**，详见第 214 轮。
- **长焦 3× 真 25MP（第 259 轮，新增）**：3× 不再出 50MP，改成「真 50MP 采集（fType 60、链里无放大）→ 缩到 4416×5888」。做法是覆盖长焦的 `getHighPixelPictureSize`（11776×8832，让 SDK 固定的 ÷2 落回 25MP）+ 给 fType 60 打开 `mbOutputSizeDownScaleEnable`；门控是 25MP 开关 + marker `files/jiege/unlock25mp/tele25` + 普通照片模式，删 marker 即回 50MP。细节是 1× 那版 25MP 的 2.6 倍（边缘能量 69.6 vs 29.6）。**1× 的 25MP 仍是放大图**；要真 25MP 得先让 1× 选 50MP 采集计划（未解决）。详见第 259 轮。
- **普通照片 1× 真 25MP（第 260 轮，已上机验证）**：1× 的采集判决本来就是 fType 60（不是 77）；覆写 `Util.getHighPixelPictureSize`（主摄 pipeline 1 → 11776×8832，让 SDK 固定的 ÷2 落回 5888×4416）+ 对 featureType 60 开 `mbOutputSizeDownScaleEnable`，1× 出 **4416×5888 / fType 60 / 算法链无 45**。门控 = 25MP 开关 + marker `files/jiege/unlock25mp/main25` + 普通照片模式；删 marker 回到改动前（本轮场景是 12.5MP，旧的放大 25MP 没复现）。2×/3×/哈苏超清 50MP 回归通过；**77 路径的条件仍未定位**。详见第 260 轮。
- **「配置层补下采样尺寸表」已排除（第 261 轮，代码已回滚）**：把 `com.oplus.down.scale.custom.imagesizes`（Size[]，`"w x h x ..."`）写进 `oplus_camera_config` 并由第 214 轮的 open() 重定向投放（staged 自检通过、md5 一致）后，3× 落盘仍是 **3072×4096**；运行时探针实测一次 3× 拍摄里 `com.oplus.down.scale.*` 被读 **0 次**（`sat.stream.*` 被读 34 次）。原因：落盘尺寸由 `ApsProcessor.updateUpscaleSize` 写 `KEY_OUTPUT_WIDTH/HEIGHT`，是**硬编码「高像素尺寸 ÷ 2」**；`setCropSize` 的表只改 crop，且 fType 60 被 `isBinningSizeWhenHighPictureSizeEnable()` 排除在表分支外。→ **11776 覆写保留**，配置层没有等价写法。详见第 261 轮。
- **长焦 2.7× 真 25MP（第 264 轮，已验收）**：开「长焦满画幅」后轮盘出现的 **2.7×（长焦原生 15.38mm / 等效 65mm）** 现在也出真 25MP——把 25MP 决策节点的长焦窗口从 2.95–3.05 放宽到 **2.69–3.05**，2.7× 的采集计划从 fType 61（分箱）变成 fType 60（真 50MP），再由 `Tele25Mp` 的 downscale 落 **4416×5888**；2× 仍在窗口外、行为不变。**判读铁律：拍完立刻拉文件读到的是临时 12MP**（fType 60、algo 长链、hdrStat -1），等 **10–15 秒** 相机才替换成最终 25MP（短链、hdrStat 2）——第 263 轮前后那些「只出 12.5MP」的结论都是读太早造成的误判。详见第 264 轮。
- **哈苏超清 50MP 2×（第 10 轮，已验收并合入 main）**：轮盘 2× 稳定、取景真实放大、主摄裁切出 6144×9216（5.0mm / 等效 48mm / 数码 2.2857）；6× 回归正常（15.38mm / 等效 144mm）；点档瞬间整排小字闪回原厂比例的问题一并修掉。代码在 `Wide21Stop` 的 `installTwoXRestore` / `installHighPixelWheelSync` 与 `installUnitLabelHook` 两处映射里，详见 第 10 轮（见 HANDOFF-archive.md）。
- **25MP 只随相机「超清优先」生效（第 274 轮，已上机：开=4416×5888、关=3072×4096）**：相机里没开「超清优先」时，设置页「放宽 25MP 成片限制」现在**完全不生效**（此前会硬出 25MP：`createMetaItemInfo` 无条件强制 `mbScaleEnable`，主摄/长焦还覆写了 `Util.getHighPixelPictureSize`）。三条干预统一读相机自己的 `pref_capture_resolution_list`（`high`/`standard`，就是 `BaseMode.P8()` 读的那个键），关着就保持原厂 12.5MP；「强制 25MP（运动/大光比）」已改名「去除25MP运动和HDR场景检测 / 在运动和HDR场景也强制出25MP成片」。详见第 274 轮。
- **「快捷焦段圆圈」点档焦距显示：已全部撤回（11-30）**：Zeku 要求把本窗口对该功能的改动撤回（效果不满意，暂不做）。撤回提交 `5d37d37`，撤回内容为 `cc8c486`（点档后短暂显示等效焦距，p0 单位切换）与 `93a6d74`（哈苏超清轮盘单位对齐 + 单位守卫）。`Wide21Stop` 里已无 `showFocalBriefly` / `installUnitGuard` / `briefFocal` / `FOCAL_HINTS` 残留，轮盘文字恢复原厂逻辑（倍数）。**保留**：2×/6× 档位、轮盘回弹修复、点档瞬间小字闪回原厂比例的修复、两个「焦段拓展」开关。装机 APK `d416a885…`，设备内哈希已核对；探针标记已清空。
  - 定位过程中确认的原厂机制（供以后重做参考）：轮盘每格的文字由 `ZoomSeekBar.s8(x,y,canvas,paint,text)` 决定走哪条绘制分支 —— 当 `w5`（单位片段，由 `pc(v5,false)` 从文字里切出来）等于 `"mm"` 时调用 `J8` 画焦距、否则调用 `V8` 画倍数；只有「当前选中那格」用 `v5`，其余圈用列表里的档位串，所以原厂只有被点的圈会变毫米。单位来源是 `e2.p0(unit, refresh)` → `ZoomSeekBar.q6/A5`，而 `T3(Z)` 按模式决定单位（street/gr 用 `×`，其余用 `mm`）。之前失败的根因：直接改 `A5`/`w5` 会让整排一起变，且 `p0` 不触发文字重算。
- **「焦段拓展」开关（第 11 轮，已实现、装机验证被推迟）**：设置 →「哈苏超清」专区新增开关 `hp_zoom_extend`（标题「焦段拓展」，描述「为哈苏超清模式添加2x和6x两个快捷焦段」，**第 206 轮起默认关**）。关掉时 50MP 轮盘不再补 2×、并把 6× 从点档表收回，恢复原厂四档；1 秒内生效。提交 `7b213d4`。**真机开关验证待做**：Zeku 说手机前台被另一个窗口的构建占用（当前装的是 `a99d1404…`，另一会话 `ac9b6f43`），等那个窗口合并后再验；验证时要确认 ①开关出现在哈苏超清专区 ②关掉后 2×/6× 从轮盘消失 ③再打开恢复。
- **点档时不再短暂显示「48mm」（机制已定位，待手机空闲后处理）**：Zeku 反映点任意快捷档时，那一格以前会短暂显示焦距（0.6→16mm、0.9→21mm、2→48mm、2.7→65mm、6→144mm），现在只显示倍数。静态定位：
  - 单位由 `wl.i0.T3(Z)` 决定：`getCameraMode()` 是 `street` / `gr` 时单位写 `"×"`，其他模式写 `"mm"`；它通过 `e2.p0(String unit, boolean refresh)` 写进 `ZoomSeekBar.q6`。
  - `ZoomSeekBar.Og()` 把 `q6` 拷到 `A5`；`setCurrentDisplayText(F)` 在 `A5=="mm"` 时用 `e6(F)` 出焦距串（查 `available.sat.all.zoomvalues` 的比例→焦距表），否则走 `c6`→`e6` 出倍数串。
  - 也就是说「短暂 mm」属于原厂**单位切换**那条路径（T3/p0 + e6），旧回弹过程里被顺带触发；第 10 轮去掉回弹后它不再发生。**不是改字层（`installUnitLabelHook` 对含 mm 的串直接放行）。**
  - **Zeku 选“短暂”（约 0.5 s）**，已实现：`installTapHook` 里只在点按链（`zoom.ui.u1`）触发，点按后 250 ms 调 `e2.p0("mm", true)`，900 ms 再调 `p0("×", true)`；不写字、不画层。提交 `83a0372`（构建 `83a0372e…`）。
  - **待真机验证**（手机当时被另一窗口占着，未安装）：确认点 0.6/0.9/2/2.7/6 每档都会短暂显示焦距（16/21/48/65/144mm）且随后回到倍数，并且**不**带回 0.9→1 的闪动。若时长不合适，只调那两个延迟值。
- **未合并分支审计（2026-11-28）**：10 个本地分支 + 5 个游离 worktree 逐个核对，全部是 11/17–11/24 的实验、探针或已被 main 取代的旧版本；验收成果都已在 main（RAW 回看两文件与 main 逐字节相同、200MP 开关已删、调色盘已被 hpcap2 版本取代），MAX（第 159 轮已叫停）与 GR 三镜头（失败）保持不合。明细见文末「未合并分支审计与统一出包」。

- **普通照片 0.9× 真 25MP（第 270 轮，已上机验证）**：0.9×（主摄满画幅 21mm，APS zoomRatio 0.875）现在能出 **4416×5888 / fType 60 / 算法链无 45**，与 1× 同规格。三件事：① 卡点**不是焦段窗口**——`ZOOM_MAIN` 放宽到 0.85–1.05（无条件，含 0.875）只是"让它有资格"，单独放宽仍是 61；② 真正的门是 25M 节点里两条**场景检测** `eq1112 motion_detected`/`eq11113 hdr_detected`——0.9× 画面比 1× 多进一块高光，被判成「要 HDR」，**同一机位 1× 判 60、0.9× 判 61**；③ 这两条的解除**归模块设置「强制 25MP（运动/大光比）」开关**（Zeku 拍板：这个开关本来就负责"HDR 也走单帧 50MP"），开关关 = 按场景判（大光比退回 12.5MP），开关开 = 0.9× 出 4416×5888，**不设按倍率的例外**。回归 1×/2×/2.7×/3×/哈苏超清全过。残留：最终片偶发停在临时帧（同第 266 轮融合问题），判读等 15–20 s、认 `hdrStat 2` + 短链。详见第 270 轮。
- **普通照片 0.9× 暗片专项（第 266 轮）**：修掉 **APS 与 HAL 的 SAT 边界错配**（APS 解密配置 0.875 判超广角、HAL 表判主摄；根因是 native/Java 的 SAT 补丁只认旧开关 `wide_21mm`，0.9× 用的 `wide_21mm_stop` 没接上）。修后 dump 复核 APS = `ultrawide 0.6,0.8 / main 0.8,3.5`，与 HAL 的 0.875 一致；0.6×–3× 六档回归正常。同轮给 **25MP × 实况** 加了护栏（`eq111` 门控不再删，实况开时 1× 退回 12MP，不出黑片）。**暗片本身仍未在干净包上复现**：探针抓到的一次现场是「hybridraw 等不到 EV12 帧 → 融合放弃 → 线性帧落盘」，但样本出自另一窗口的实验包，需复验。探针 `tools/dark_probe.sh` 仍装在设备上（命中即存证据包）。

**⚠️ 已作废结论（别再照做）**
- POP 成片 LUT「按相册显示校准」（第 23 轮）→ **已被第 33 轮撤销**；成片表已还原原版，颜色基准以**取景器**为准。
- POP 早期「multibyte varint 按大端」与第 46 轮「MediaFormat 不影响 VUI」→ 均被后续实测推翻。
- 第 26 轮「实况开关只去 EIS 移动裁切」的口径 → **已作废**；现口径为取景整幅 4:3（1728×1296）。
- 片门全开隐藏 HDR/LOG 的前三次改法（`sq.k.K()` / `vo.c.c()` / `sq.k.L0`）→ 无效，别再试；正解在 `vo.b.getVisibleItemList()`。
- **「本机主摄 RAW 最大只有 4096×3072、出不了 50MP RAW」（第 82 轮）→ 第 169 轮作废**：
  `dumpsys media.camera` 的 `android.scaler.availableRawSizes`（主摄）里最大一项是 **8192×6144**；
  2026-11-26 18:16 GR 模式 RAW MAX 实拍 `IMG20261126181633.dng` 读头就是 **8192×6144**（75.5 MB）。
  大师 RAW MAX 出 42MP 白图是「**这次拍摄传感器按 12MP 读出、被 CHI 放大到 7488×5616**」，不是硬件上限。
  **仍未证实**：那张 8192×6144 是传感器真 50MP（remosaic）读出，还是 12MP 上采样（`HANDOFF-archive.md` 里记过「哈苏超清 post 4096×3072 → `aps_algo_upscale` 放大到 8192×6144」）。别再把「尺寸 = 真读出」当结论。

**在哪找**：历史全文（§8.9 POP 预研、第七十九～八十四轮、原 §0 明细）→ [`docs/HANDOFF-archive.md`](HANDOFF-archive.md)；编译/安装/抓日志/回滚命令 → [`docs/commands.md`](commands.md)。开工只读本节 + 最后两轮。

## 1. 构建环境（这台机器上已就绪）

| 项 | 路径 / 值 |
|---|---|
| JDK | `~/tools/jdk17`（Temurin 17.0.21） |
| Android SDK | `~/tools/android-sdk`：platform 37.0、build-tools 37.0.0 + 36.0.0、NDK 29.0.14206865、CMake 3.22.1 |
| Gradle | 9.7.1（wrapper 已缓存；zip 手动放在 `~/.gradle/wrapper/dists/gradle-9.7.1-bin/<hash>/`） |
| 代理 | `~/.gradle/gradle.properties`：`systemProp.http(s).proxyHost=127.0.0.1` `port=7897` |
| adb | `/mnt/c/Windows/system32/adb.exe`（设备 `3B15AF00R3900000`） |

**两个环境坑**
1. 仓库 `.gitattributes` 是 `* -text`，`gradlew` / 模块脚本下来带 CRLF → `sed -i 's/\r$//'`，否则 `bad interpreter`。
2. Java 不认 `https_proxy` 环境变量，Gradle wrapper 下载要手动放 zip 并写 `gradle.properties` 代理。

## 2. 手机

`RMX5200 / Android 17 / RMX5200_17.0.0.106(CN01)`；相机 **7.006.120**，相册 **17.10.7**；
BL 已解（`verifiedbootstate=orange`），LSPosed 作用域已勾选：系统框架、相机、相册。

## 3. 目录地图

```
OmniCam/
├── OmniCam-Muse/        原项目克隆（只读参考，771MB，含 tools/symbols 与 mastercolor）
├── lafa-port/           我们的分支（app/tools/docs/inputs，无 module/ 与 .git）
├── module/lafa_look/    KSU 模块源码；module/lafa_look.zip 为打包产物
├── tools/               lmt32.py apply_cube.py lookmgr.py engine_lafa.py rederive.py replay_lafa.py spec_lafa.py
├── looks/               6 张 32³ LMT + identity（md5 见 §5）
├── symbols_work/        idx_lafa_cam.pkl (235MB) idx_lafa_gal.pkl (442MB) cam_txt/ replay_lafa.json
├── artifacts/           相机/相册 APK、dex、测试照片、对比截图
└── docs/                lafa-features.md（功能总表）lafa-lmt-findings.md（LMT）lafa-port-plan.md（计划）
                         symbols-lafa.md（符号映射）mslut-format.md（滤镜 LUT）本文件
```

> `tools/spec_lafa.py` 是 symbols.json 的**唯一入口**（Muse 资产 + 叠加补丁 → lafa-port assets）。
> 不要跑 `OmniCam-Muse/tools/symbols/sym.py`：它的源码比随包资产少 65 个 camera 符号，会把滤镜条一族删掉。
> 映射与证据见 [`docs/symbols-lafa.md`](symbols-lafa.md)。

## 4. 关键技术结论（都带实测）

### 4.1 相机栈与原生库
- 与 Muse 目标只差一个小版本（119 → 120），相机符号直接命中 **279/309**，相册 **31/31**；补齐结构指纹后为 **312/312**（§8.1）。
- `libAlgoInterface.so` 与 PMA110 **同一构建**（79,298,968 B，仅差 Muse 的补丁点 2,204 B ≈ 0.003%）。
- `libBasicTonePhoto.so` 538,784 B，导出 `MergeLutTet_resize` / `MergeLutTet` / `load3DLut<half>`（可按符号名 hook）。
- `libmsnativefilter.so` 8.66 MB vs PMA110 10.96 MB → 柔光（ProMist）不能复用，需要重新逆向。

### 4.2 色彩槽位（本项目的核心适配）
- 普通拍照只有 LMT 一级：`SimTool_Photo_Normal.ini` 里 `LMT=1`，SC/CWCM/ODT/Vig/Merge 全为 0。
- 表：`/odm/etc/camera/basictone/lmt/Photo/Sensor{0..3}/LMTLut{0..7}`，**393,216 B = 32³ × 3 × float32**。
- 布局：三个平面 R/G/B，`index = (b*32 + g)*32 + r`，值域 0..1（r 最内、b 最外，与 .cube 一致）。
- 原厂这些表是**恒等映射**（最大偏差 1e-5）→ 等于一个空插槽。
- 编码是**显示域（Rec.709）**：相机套 LUT 与本地套同一 .cube 的 MAE = 4.6/2.9/4.4，小于两次原厂互拍的 8.2/7.7/9.1。
- **预览不走 LMT**，只有成片。
- 相机运行中换表，**下一张即生效**（红蓝互换后 MAE 29/17/15）→ 不需要重启相机。

### 4.3 三个挂载坑（都踩过）
1. **卸载顺序**：相机 mmap 着 LMT 时 `umount` 报 EBUSY → 必须先 `am force-stop com.oplus.camera`，再 umount，再 mount。
2. **KernelSU 挂载命名空间隔离**：App 内 `su -c mount --bind` 只落在该 App 私有命名空间，相机/全局都看不到（文件写入不受影响，所以 config 会“看起来成功”）。
   解法：App 只写请求文件；模块 `service.sh` 启动的 root 守护进程在全局命名空间执行挂载。
   验证：`nsenter -t <camera_pid> -m -- md5sum /odm/.../LMTLut0`。
3. **bind 不能叠挂**：目标已是 mount point 时再 bind 会静默失败 → 必须先 umount（apply.sh 里最多重试 4 次）。

### 4.4 相机窗口坐标系（自绘浮层不可见的原因）
- 相机视图树是**竖屏 1440×3136**（`ScreenRelativeLayout`），而截图输出是**横屏 3136×1440**（内容旋转 90° 渲染）。
- 因此把列表加到 `DecorView` 会落到屏幕外：日志显示“panel shown”，屏幕上看不到。
- 结论：要么把视图放进旋转容器并按 -90° 旋转布局，要么走相机原生菜单（推荐后者）。

### 4.5 原版相机内 UI 的依赖
| 原版相机内 UI | 挂载点 | lafa 情况 |
|---|---|---|
| 调节栏「颗粒 / 对比度」条目 | `EffectMenu`（字符串 `MasterEffectMenuV2`）、`EffectItemView`、`EffectMenuBase.items` | **大师模式专用菜单**，lafa 没有大师模式，不会创建 |
| 上滑调出的滤镜条 | `MenuRightButton` → `FilterPresenter` / `FilterMenuHolder` / `BottomEffectContainer` | `MenuRightButton`、`BottomEffectContainer` **存在**；`FilterPresenter` 一组符号在 7.006.120 上**已全部补齐**（§8.1，见 [`symbols-lafa.md`](symbols-lafa.md)） |

## 5. 已实现

### 5.1 KSU 模块 `lafa_look`
- `module.prop`：id `lafa_look`，名称 `lafa Look`，v1.0.0。
- `service.sh`：等 `/odm` 就绪 + `sys.boot_completed` → 应用 `config/current` → 起守护循环（每 1 s 轮询两个请求源）：
  - `/data/adb/modules/lafa_look/config/request`（App 用）
  - `/data/user/0/com.oplus.camera/files/lafa_request`（相机内 UI 用，相机进程可写）
  命中变化 → `bin/apply.sh <look>` → 写 `config/applied` 与相机目录 `lafa_applied`。
  - **相机内请求延迟生效**：相机自己写的 `lafa_request`（滤镜条里选 look）要等相机不再是
    `topResumedActivity` 才执行 apply——LMT 被 mmap 时 umount 会 EBUSY，而在用户手里强杀相机更糟。
    所以条里选中 → 相机不动 → 离开相机后自动换表 → 下次打开生效。
  - 两个请求源用完都同步成 `applied`（相机那份直接删掉），否则它们会互相看着像新请求，来回重挂。
- `bin/apply.sh`：force-stop 相机 → 循环 umount 32 个目标 → bind 选中的表 → 校验 md5（输出 `verify ok` / `verify FAIL`）→ 写 current/applied → 再 force-stop；参数 `stock` 表示不挂载。
- `looks/`：6 张表（md5 见下）。
- `webroot/index.html`：KSU WebUI 兜底（列表 + 写请求）。

### 5.2 LSPosed 应用 `lafa-port`（包 `local.jiege.camera`，Muse 4.4.4 debug）
- `ModuleEntry.java`：`isLafa()` = `Build.MODEL=="RMX5200" || Build.DEVICE=="RE6030L1"`；lafa 分支只装 Java 侧安全子集：
  - 相机：`InCameraEntry`、`KeyLaunchMode`、`ShutterSound`、`ModeStateSplit`、`ModelSpoof`、**`LegacyFilterPanel`（looks 模式）**
  - 相册：`AddressNavigation`、`WatermarkSeriesUnlock`、`BatchWatermark`
  - 不加载 `jiege_native`（那边全是 PMA110 库偏移）。
- `entry/InCameraEntry.java`：hook `Camera.onResume/onCreate`，在 `oplus_setting_bar_right` 末尾插入白色矢量图标 `ic_lafa_color`（从模块 APK 的 `createPackageContext` 取资源）；点击目前是**跳 App 兜底**（带 `lafa_color` extra）。
- `ui/LafaLookScreen.kt`：大师色彩页，按原版结构：`大师模式色彩` 家族卡（OPPO/胶片/HNCS/Leica M9）→ `模式选择`（Portra 400/Gold 200/C200/GR 正片/标准）→ `状态` → `恢复默认`；切换走 request → 轮询 applied。
- `ui/Diagnostics.kt`：lafa 上把符号缺失显示为「未适配本机（对应功能未启用）」；补符号后应为 `已注入`（无后缀）。
- `filterpanel/LegacyFilterPanel.java`（lafa 复用，见 §8.2）：
  - **强开调色盘**：本机 `key_support_palette` 为 false，`FilterPresenter.palette` 在开条/条打开期间被答为 true
    （`forcePalette`，`stripOnly` 时仍答 false），相机其余时刻不受影响。
  - **looks 模式**：`setLooks(true)` 后条里是 `原厂 + 6 个 look`（7 页），卡片沿用原厂卡的类型（预览图照旧），
    名字用 `InCameraEntry.LABELS`；`styleCount` 跟着答 7。
  - **选中**：写相机目录的 `lafa_request`，机身滤镜回 `0`（原图），并记一页；开条后的 600 ms 内不响应选中
    （开条的上滑手势会继续滑过条面）。

### 5.3 色彩引擎与工具
| look id | 说明 | md5 |
|---|---|---|
| film_portra400 | Kodak Portra 400（.cube 烘） | `2db74e502ce7f78fcd78eafd2a1bc89d` |
| film_gold200 | Kodak Gold 200 | `acf82447ecae49f80e9f1d3058f0965e` |
| film_fuji_c200 | Fujifilm C200 | `c696d3c4f4d94b2ebaebb1d308174565` |
| film_gr_posi | 理光 GR 正片 | `8b9af3ef7998c61b973c84e9a38cbba6` |
| hncs_5550 | 哈苏 HNCS（PhotonCamera 资产） | `651b3fcb2231871cdfb0763cb974c63f` |
| leica_m9_5550 | Leica M9（固件 DSP 表） | `af528bb2fadae98234486b75c49ac840` |

- `tools/lmt32.py`：identity / cube→LMT / 读写平面。
- `tools/apply_cube.py`：本地预览套 .cube。
- `tools/engine_lafa.py`：HNCS / M9 从 PhotonCamera 资产烘成显示域 LMT（灰轴锚定 0.18）。
- `tools/lookmgr.py`：bake / push / stock / start / stop / shot（adb 开发用）。
- `tools/rederive.py`：给定符号列出同签名候选（补符号用）。
- `tools/spec_lafa.py`：**symbols.json 的唯一入口**——Muse 资产 + 20 条结构叠加补丁 → lafa-port assets，并做四项离线校验。
- `tools/replay_lafa.py`：回放 symbols.json 到 lafa 索引（默认随包资产，`--muse` 回放基线）。

## 6. 验证状态

**已验证**
- 构建：`./gradlew :app:assembleDebug` 通过（增量 15 s，全量 1–6 分钟）；APK 内 `assets/symbols.json` 与源资产 md5 一致（`19901b16…`）。
- 运行：五 tab 与原版一致；识别相机 7.006.120 / 设备 realme RMX5200。
- 注入：相机/相册均注入成功。
- 水印机型伪装：**用户实测可用**。
- 色彩切换：request → 守护进程 → 32 个挂载点 → 下一张生效（多次实测）。
- 原厂恢复：0 挂载，md5 `d59070d72348e38eb245fe5ada6aca80`。
- 符号：camera 312 键 **miss=0**（ok 297 / multi 15），gallery 31/31，无回归。
- 相机内滤镜条（18:37 实测）：上滑右侧滤镜入口 → `strip opened (palette filters, …)`；选中后取景器变色。
- **8 个 look 作为真滤镜**（21:39 实测）：`mslut merged: 120 luts, 8 looks`、
  `LafaLooks: sFilterGroup/sPortraitFilterGroup/sNightFilterGroup: +8 looks`；条尾是
  `标准 / 胶片·Portra 400 / Gold 200 / C200 / GR 正片 / 哈苏 HNCS / Leica M9 / 清透 / 琥珀`，
  卡片预览由相机按各自 LUT 渲染，选中后 `filter_type=lafa_*.bin` 进 IPU 处理流水线。
- **look 成片与快门**（10-25 用户实测）：补上 capture ID 后（`LafaLooks: 8 looks have capture ids 125..132`），
  选 look 可正常拍、连拍，成片颜色正确。
- **移轴成片**（用户实测）：横屏成片方向已正确（`tilt angle 90.0 -> 0.0 (landscape, sensor space)`）。
- **移轴横屏预览**（10-25 用户实测）：预览模糊带方向与成片一致。
- **柔光**（10-25 用户实测）：三挡替换可用，预览与成片效果一致（见 §8.6）。
- **自然化的关 AI 细节**（10-25 用户实测）：`configEnhanceNetParamsEnable` 置 0 后成片恢复正常自然观感（见 §8.7）。
- **25MP（10-27 用户配合实测）**：开「超清优先」后多张成片为 **4416×5888 / 5888×4416（≈26.0MP）**，
  普通照 3072×4096（12.5MP）；12:29（当天改动前）与 14:27 也有 26MP，说明是原厂能力。
  机制见 §8.8：`ApsProcessor.updateUpscaleSize` + `CameraRequestTag.mbScaleEnable`，由 APS 决定是否给放大尺寸。
- **决策日志**（10-25 新增，诊断用）：hook `APSClient.fillDecisionResult`，变化时打一行
  `NaturalMode: decision mode=… condition=… remosaic=… triggerHD=… algos=[…]`；实测普通拍照是
  `mode=common`、没有 remosaic（见 §8.8）。
- **4K60 视频滤镜**（用户实测）：设置「拍摄 → 视频 → 4K/60 滤镜」打开后可用；此前失败是开关没开。
- **相机内入口图标已删**：右上角回原厂形态，日志 `InCameraEntry` 0 条。
- 符号（真机，17:59 装上 `19901b16…` 的 APK 后）：`Symbols: camera: 312 resolved, 0 missing (search, 724 ms)`、
  `Symbols: gallery: 31 resolved, 0 missing (cache, 5 ms)`——`python3 tools/verify_symbols.py` 返回 0。
- **POP 胶片滤镜（10-28 实测，用户逐个验收）**：Inst / CCD / 流光 / Portra / 正片 **预览都有画面、快门都出正常照片**；
  「基础」档与「照」模式不受影响。三条修复见 §8.9 第十一～十四轮；LUT 修法固化在
  [`artifacts/pop/fix_luts.py`](../artifacts/pop/fix_luts.py)（幂等，留 `.v3`/`.v4` 备份）。
- **POP livephoto（10-31 修好，第 18 轮）**：CCD / 流光 / Portra / 正片 / Inst **都能出实况**。
  卡了两个多月的真实原因是**相机水印**：水印开 → 视频走 8:7 画布（1920×1680，编码器 `orientation=1`），
  而 `mh.b0.v8()` 恒返回 0（`v8`/`u8` 对 `U0` 的判断互斥），`oh.e2.m` 的
  `v8(sub) == message.d` 闸门就把格式消息丢掉了（vendor 日志
  `updateOutputFormat, orientation: 0, eventMessage.orientation: 1`）。
  之前「只有 Inst 坏」是测试时水印开关不同：全日志里唯一成功的一次是
  `mbIsWatermarkOpen: false`。修法见 §8.9 第 18 轮，入口
  [`artifacts/pop/inst-livephoto-next.md`](../artifacts/pop/inst-livephoto-next.md)。
  留了两个观感问题：封面与 live 颜色不一致、live 比照片「小一圈」（8:7 画布）。
- **POP / retroCamera（10-27 17:48 实测）**：模式栏最左出现 POP；进入不闪退（`RetroCameraUI` 创建成功）、
  取景器出画、快门出 3072×4096 成片；预览均值 118.6/113.9/111.5 与成片 122.6/113.8/109.0 一致，
  过曝像素 0.4 %。日志侧：`retro_camera` 在 `supported featureList` 内、0 次 `Stream configuration failed`、
  `setting_Retro/SimTool_Master.ini` 的 LUT 数量读到 64×6 / 32×9 / 64 / 60。详见 §8.9 第 8 轮。

**未验证 / 未做**
- **25MP 触发率**：25MP 本身已实测（§8.8），但它是原厂按光照自适应；想连暗光也出 25M 需要改 APS 内部判定，
  目前没找到可编辑的配置入口。XPAN；哈苏超清滤镜；0.6x/3x 覆盖；HDR。
- **POP 色调**：`setting_Retro` 目前只是关掉 LMT/ODT/Merge，没有 POP 专属 BasicTone 表；POP 滑杆（`SINGLE_ALGO_BASIC_TONE` 的 SDR 分支）未接。
- **POP livephoto**：实况已能出（§8.9 第 18 轮），但**封面与 live 的颜色不一致**（Inst 尤其明显：静态成片走
  `polaroid_sdr.mslut` 单表、预览/live 走 `Polaroid_normal,Polaroid_flash` 两串表），且 live 用 8:7 画布、
  比照片「小一圈」；各档滤镜（基础 / Inst 胶片 / CCD / NH / NC / CC）成片颜色未逐一验。
- **POP 相框水印**：静态方案已实现并实测（第 20 轮，`PopFrame`：POP 静态强制 JPEG、成片 3450×5658、
  白框/纸纹/内阴影、MediaStore 同步），但**已按用户要求关闭**（12:56 删除 `pop_polaroid`，POP 静态回到
  默认 HEIC、无框）；实况视频轨的框经 vendor PLD / 重编码 / GL 三种尝试均未成（见 §8.9 第 20 轮）。
  12:57 已做干净构建：`PopFrame`/`PopVideo` 源码与 `assets/pop_frame` 移到
  `artifacts/pop/disabled_src/`，`NaturalMode` 的 install 调用删除，APK 内无相关类/资产；
  POP 静态回到默认 HEIC、无框。要重新启用需把文件放回并恢复 install（不是只 touch marker）。

## 7. 已知问题

1. 自然化的「关 LCE」与「进一步柔化」在 lafa 上不可用（json 无 `lceStrength` 键、HDRTransform 无 eps 站点），
   设置页已隐藏；「关 AI 细节」可用。
2. 「关闭对比度增强」在 lafa 上不可用：lafa 的 `libOPAlgoCamHDRTransform*.so` 没有 Muse 那套
   `TmcDownTransEF::odtFusionPro`（native 探针 `fusion: ... hooked=0`），设置页在 lafa 上已隐藏该开关。
   当前成片与预览已同源，不影响柔光效果。
3. 4K60 视频滤镜依赖设置开关（`video_filter_high_spec`，默认关），需要用户在设置里打开。
4. 应用是 debug 签名；版本号仍是 Muse 4.4.4；模块 zip 需重新打包分发。
5. 滤镜条的预览缩略图仍是原厂滤镜的（卡面还带着原图烘死的 `Film·C200/E100` 小标），名字已换成我们的；
   要做成自己的缩略图得另出图并替换卡面。
6. 相机刚启动时第一次上滑可能不响应（入口按钮还没挂上），再滑一次即可。
7. 14 个 `multi` 符号（`FilterModes.isFilterMode`、`Keys.*`、`SoundPlayer.pools` 等）本来就有多个命中，hook 按 `all()`/首个取用，属正常，不是失配。
8. **25MP 是原厂自适应能力，不是解锁项**：开「超清优先」后，光照/场景合适才出 25M（26MP），
   暗光仍是 12.5M。强制 `mbScaleEnable` 不够（APS 不给放大尺寸，日志 `upscaleInputArray is null`）；
   强制 `mForceUpScaleSize` 会让成片退回 12.5M（已撤）。详见 §8.8。
9. 10-25 的 remosaic 门槛放宽（`fwkLuxIdx`/`currentdrcGain`/`currentdarkBoostGain` → 100000）作用在
   `ALGO_REMOSAIC`，即**50MP 高像素**链路，与 25MP 无关；现已改为独立标记 `files/jiege/unlock25mp/remosaic`
   （默认不启用），不随 25MP 开关生效。
10. **相机水印 + livephoto 是 vendor 自己的死逻辑**（第 18 轮）：`mh.b0.v8()` 与 `u8()` 对 `U0`（水印）的判断
    互斥，导致 `v8()` 恒返回 0，而水印开着时视频编码器的 orientation 是 1，`oh.e2.m` 的派发闸门
    （`v8(sub) == message.d`）必然不通过。我们是在 `oh.e2.m` 之后补发被丢掉的消息绕过去的；
    副作用是 live 走 8:7 画布（比照片小一圈）。若将来要「完全原厂」，只能指望 OPPO 修这条逻辑。
11. **封面与 live 颜色不一致**（第 18 轮遗留）：**11-05 第 33 轮已定位到方向**——不是 LUT，
    是成片 JPEG 的色彩标签（快速 JPEG 是 sRGB 像素 + P3 标签）和实况播放时显示侧的固定色彩偏移。
    LUT 校准已撤销；剩下「改标签 / 反向补偿」两步见 §8.9 第 33 轮。
    第 20 轮把 POP 静态成片改成 3450×5658 的 Polaroid 框（JPEG，P3 ICC 保留），但**实况视频轨仍无框**，
    且颜色仍未逐滤镜复核；二期见 §8.9 第 20 轮第 8 条。
12. **实况视频有 EIS 裁切**（11-04，已被开关解决，第 25 轮）：应用侧（`OCAM_LivePhoto.EISWrapper`）
    做的防抖，运动时裁切窗口移动。副作用：POP 流光的「灼影」光带烘在传感器帧上，实况播放时会被裁得
    忽宽忽窄（实测 40→120 px）；另外用户觉得播放时“放大裁切”难受。模块设置「实况关闭防抖(EIS)」
    打开后不再置 `FLAG_ENABLE_EIS`，实况变稳（静态底裁切不变，见第 25 轮第 4 条）。

13. **实况 60 帧在本机不可行**（11-05 第 30 轮）：拍照模式固定带 4096×3072（4:3）照片流，
    4096×3072 只有 30fps；传感器唯一的 60fps 模式是 4096×2304（16:9）。把 AE 目标帧率提到 60
    会让 HAL 每帧 `MCTFE fence` 超时，1 秒～1 分钟后 `forceSigAbort`、相机进程自杀。
    实验代码与设置开关已撤，详见 §8.9 第 30 轮 / `artifacts/pop/livephoto-60fps-findings.md`。

## 8. 专题附录与待办（8.1–8.10，被其它文档直接引用，编号不要改）

### 待办：大师 1× Canon 单色日光补拍（第 161 轮续测）

- 有日光时用同一参数补拍日光默认／Canon 配对。保持大师 1× 普通 JPG、机位、快门、ISO 和曝光；场景内找中灰、亮部纹理和可读阴影。现场先采取景与 JPG，再比对同一位置。
- 优先诊断 JPG。固定成像设置，用同一块中性阶梯覆盖暗部到亮部，采集 4096×3072 主图进入 BasicTone/LMT 前的采样值，核对格式、范围和编码。取景独立取样。先保持 −2.99 / −3.69 EV，待实测确定输入曲线后，单独改一条路径的输入解释并和原实验包做 A/B。
- 正式接入前复测两种光照和取景／缩图／主 JPG 的一致性。覆盖自动白平衡、不同亮度触发区间、重复拍摄及冷启动和退出大师后的普通 JPG 回归。其他焦段和风格维持原配置。


### 8.1 补那 16 个符号（✅ 已完成 2026-10-24）

结果：camera **312 键 / ok 297 / multi 15 / miss 0**，gallery 31/31，原 279 个 ok 无回归；APK 内资产已核。
（第 24 轮为成片合成加了 `StillWriter` / `StillWriter.e0` 两个键，现为 **314 键**，校验同样全绿。）

做法（与旧计划不同的关键一点）：**不改 `sym_camera.py`、不跑 `sym.py`**。Muse 的 spec 源码比随包资产
少 65 个 camera 符号（`FilterMenu*`/`FilterStrip*`/`StylePager`/`FilterPresenter` 的 style 一族），
重建会把这次要补的符号直接删掉。改为「Muse 资产 + 20 条结构叠加补丁」：

1. 索引：`symbols_work/idx_lafa_cam.pkl`（31,570 类）、`idx_lafa_gal.pkl`、`cam_txt/`（dexdump 文本）。
2. 生成/校验：`python3 tools/spec_lafa.py [--write|--check|--diff]`（四项校验：键数 / miss 归零 / 无回归 / 21 个落点）。
3. 回放：`python3 tools/replay_lafa.py`（随包资产，`--muse` 看基线 279/14/16）。
4. 映射与反汇编证据、升级后重找方法：见 [`docs/symbols-lafa.md`](symbols-lafa.md)。
5. **真机已复验（17:59）**：`python3 tools/verify_symbols.py` → `camera: 312 resolved, 0 missing (search, 724 ms)`、
   `gallery: 31 resolved, 0 missing (cache, 5 ms)`，退出码 0。

三个锚点（细节见 `symbols-lafa.md` §2）：页码指示器 Handler `…filter.view.h.handleMessage`（消息 3 的
clamp→store→apply→syncPalette 序列）、唯一返回 `FilterMenu` 的 `ig.k`（holder）、`gg.p` 里唯一 `Lig/k;` 字段（menus）。

### 8.2 接通后复用原版 UI（✅ 已打通 2026-10-24 18:45）
- 入口：右侧滤镜入口**上滑**（默认；`ModuleSettings.FILTER_PANEL_TRIGGER` 可改长按/关闭）→ 原厂滤镜条。
- 关键事实：本机没有调色盘（`key_support_palette=false`），Muse 那条路被 `palette()` 挡住；lafa 里在开条期间
  把 `FilterPresenter.palette` 答为 true，原厂菜单路径即通（`open: mode=common … strip opened`）。
- 条里是 `原厂 + 6 个 look`（`LegacyFilterPanel.setLooks(true)`），选中写 `lafa_request`；模块守护进程等相机
  离开前台后再换表，**不再强杀正在用的相机**（service.sh 的 `cam_foreground` 判断）。
- 还没做：自己的预览缩略图；把触发方式接到 lafa 设置页（现在默认上滑）；`InCameraEntry` 的图标先保留
  （条是手势入口，图标是可见入口，等缩略图做完再决定去留）。

### 8.4 look 做成真滤镜（A 路线，格式已验通）

Muse 的滤镜条卡片不是图标，是**相机自己按滤镜 LUT 渲染的实时预览**（模块只带 LUT + 名字，`payload/meishe_lut` 42 个）。
lafa 的 look 是 BasicTone LMT（成片链路、预览不走），所以条里只能借原厂卡。A 路线 = 把 look 烘成 lafa 的滤镜 LUT，
卡片与实时预览就都白送。

**已验证（19:14）**：`tools/mslut.py` 解出 `/odm/etc/camera/meishe_lut` 的 MS-LUT 格式（17³/14,855 B、32³/98,480 B，
头 48 B + 域表），把 `looks/film_portra400.lmt` 烘成 17³ 绑到「山野」槽位后：卡片变成 Portra 预览、选中后取景器整体变色。
两个必踩的坑：绑定要用 `su -M`（全局 mount namespace，否则相机看不到 → `Failed to open lut` → 黑卡）、
文件要 `u:object_r:vendor_configs_file:s0`。细节见 [`docs/mslut-format.md`](mslut-format.md)。

**接线已实现（目录合并法，待上机验证）**：
- 模块 `service.sh`：开机把原厂 LUT 复制进 `$MODDIR/meishe_lut` + 放入 `looks_mslut/*.bin`，`chcon` 后整目录 bind 回 `/odm/etc/camera/meishe_lut`；
- 应用 `filters/LafaFilterLooks`：`FilterGroupManager.initFromIpu` 之后把 6 个类型 `addFrontAndBack` 进照片/人像/夜景组，类型即 LUT 文件名；
- 滤镜条：lafa 上关掉列表替换（looks 模式），卡片由相机按类型渲染、名字由 `cardNames` 从目录取；选中走原生路径；
- 共存：开条时若已挂 LMT，写 `lafa_request=stock`，离开相机后回原厂，避免叠色。
- 烘表规格：17³（与原厂一致），实测与 LMT 的 MAE 0.37/255（32³ 是 0.12），肉眼无差别，见 `mslut-format.md`。
- 一键验收：`python3 tools/verify_looks.py`（推文件 → `su -M` 合并 → 装 APK → 开条 → 查 `LafaLooks` 日志 + 截图）。
- **真机已验证（21:39，`tools/verify_looks.py` 退出码 0）**：
  `mslut merged: 118 luts, 6 looks`；`LafaLooks: sFilterGroup/sPortraitFilterGroup/sNightFilterGroup: +6 looks`；
  滤镜条尾部出现 `标准 / … / 哈苏 HNCS / Leica M9`（名字、卡片预览都是我们的），选中后取景器整体变色；
  logcat 里滤镜处理单元收到 `filter_type = lafa_film_gold200.bin`。
- 成片实拍尚未验证（当时相机对着桌面、提示「移远一点」，快门被拒）；预览链路已证明滤镜在流水线里。
- **滤镜扩到 8 个**：X10 的清透/琥珀（`tools/mslut.py convert` 从 Muse 的 33³/version 4 重采样成 17³）
  也作为 `lafa_x10_*` 接进同一条链路，条尾可见。
- **成片与快门（10-25 修好）**：选中 look 后按快门没反应，实为 `takePicture` 里
  `BaseMode.updateStageParameterBuilder` 对 null 的 capture ID 抛 NPE：
  `java.lang.Integer.intValue() on a null object reference`。原因是我们只把类型加进了滤镜组列表，
  没进 `FilterHelper.sFilterPathConvertMap`（滤镜类型 → 整型 capture ID，`gg.p.buildPreview` 读它）。
  修法：`LafaFilterLooks.hookCaptureIds` 给 8 个类型分配 ID **125..132**（123/124 是 X10 的），
  并补 `…,morning.dream.cube.rgb.bin` / `…,nostalgic.scene.cube.rgb.bin` 组合键（+1000/+2000）。
  请求作废后 `mbApsFinishAddFrame` 卡在 false，之后所有快门都被 `not allow take picture` 挡掉——
  这也是「完全没反应」的原因。用户实测：可拍、可连拍、成片颜色正确。
- 另接入三个纯 Java 功能（待模式实测）：`TiltShiftCapture`（本机决策配置确实缺 `aps_algo_tilt_shift` 节点）、
  `SeamlessBlurGuard`、`VideoFilterHighSpec`（设置项默认关）。

### 8.5 相机内入口、移轴与 4K60（10-25 收尾状态）

- **入口图标已删**：lafa 分支不再装 `InCameraEntry`（右上角那个跳设置应用的按钮），相机回到原厂形态；
  色彩引擎改从滤镜条选 look。已验证：右上角只剩闪光灯/宫格，日志里 `InCameraEntry` 0 条。
- **4K60 滤镜（已解决）**：结论是**开关没开**——设置「拍摄 → 视频 → 4K/60 滤镜」打开后即可在 4K60 下选滤镜。
  期间做的排查仍值得保留：特性冲突方法 `getConflictFeatureList` 在本机声明在 4 个类里（用 dex 解析器数出来的），
  建特性图的是 `ProtobufFeatureConfigureImpl`，之前只挂 `...InfoImpl` 所以钩子从未触发；现在两个 Impl 都挂，
  另有一层 `DataManager` 写监控（`video spec write …` + 调用栈）作为下次排查的探针。
- **移轴方向（成片 + 预览都已修）**：dump 拿到了实据——横屏那张的 request tag 是
  `mTiltShiftPreviewSize=[1920,1440]`、`mTiltShiftRotateAngle=90.0`、`mTiltShiftBlurValue=70`、
  `mTiltShiftClearDistance=300.0`，预览参数对象 `tiltshift.e` 里角度 `e=-4.712389`（≡ -270°）。
  角度是 `TiltShiftManager` 按**预览方向**算的，成片算法跑在传感器缓冲上，于是差 90°。
  成片修法：`createMetaItemInfo` 里按**屏幕旋转**（`DisplayManager.getDisplay(DEFAULT_DISPLAY).getRotation()`，
  只有 90/270）把 `mTiltShiftRotateAngle` 减 90（条带 180° 对称，符号不影响），日志
  `tilt angle X -> Y (landscape, sensor space)`。用户已确认横屏成片正确。
  预览修法（10-25）：预览的 band 角度读的是参数对象的 float `e`（弧度），把它交给预览前减 π/2。
  实现改为 hook `TexturePreviewRequest.getTiltShiftParam()`（全工程只有 `TiltShiftTexturePreview.d` 读它），
  横屏时返回一份副本（其余字段照抄），manager 自己的对象不动（`onPrepareRequestTag` 用它的 b/c/d/f 建 capture bundle）。
  日志：`preview angle -4.712389 -> … (landscape, display rotation 1)`。用户已确认预览方向与成片一致。

### 8.6 柔光（10-25 完成）

lafa 没有大师模式，但它的柔光是**滤镜类型**：`portrait.softlight.roumei`（弱/柔美 → GR HDF）、
`portrait.softlight.menglong`（中/朦胧 → 1/4 黑柔）、`portrait.softlight.menghuan`（强/梦幻 → 白柔），
由 Meishe 的 ProMist 渲染。Muse 的物理散射因此可以整段复用，只要把「档位」从大师模式换成滤镜类型，
并把渲染入口换成 lafa 实际调用的两个函数：

- **库与结构体**：`/odm/lib64/libmsnativefilter.so`（8.66 MB，PMA110 10.96 MB）不是同一构建，但导出相同：
  `MsRenderHDRTexture`（预览，GL 纹理）、`MsRenderHDRHostBuffer`（成片，host P010）；
  `SMsEffectParam` 的 ProMist 字段偏移一致（`0x48` 开关 / `0x4c` 类型，`MsConvertEffectParam` 反汇编核实）。
  `MsRenderHardwareBuffer` 在 lafa 上**从不被调用**（Muse 的成片入口在这里换成了 host buffer）。
- **档位来源**：Java 侧 hook `TexturePreviewRequest.setCurrSoftLightType`，把
  `roumei/menglong/menghuan` 映射为 level 1/0/2，经 `nativeSetSoftLightLevel` 下发；设置页三个开关仍按
  `soft_light_*` 读入，`pushLevels()` 每次类型变化时重读。
- **预览**：`MsRenderHDRTexture` 里先把 `param[0x48]` 置 0（关原厂 ProMist），调原渲染后在 GL
  上下文做物理散射（Muse 原实现）。
- **成片**：`MsRenderHDRHostBuffer` 的输出是 host P010（Y/UV 两个平面指针 + 行宽 + 宽高 + 色彩描述）。
  `scatterHostBuffer` 按描述符组装 `P010` 交给同一套 `scatterLocked` 做 CPU 散射，同样先关原厂 ProMist。
  描述符布局：`+0x00 Y / +0x08 UV / +0x20 strideY / +0x24 strideUV / +0x30 w / +0x34 h /
  +0x40 transfer(2=HLG) / +0x44 matrix / +0x48 range`。
- **native 入口按机型分流**：`native_entry.cpp` 在 lafa 上只把库加载回调路由到柔光（其余 PMA110 的
  native 钩子不装，避免库偏移崩溃）；`ModuleEntry` 的 lafa 分支负责 `System.loadLibrary("jiege_native")`。
- **未做**：「关闭对比度增强」在 lafa 上无对应符号（见 §7 第 1 条），lafa 设置页已隐藏该开关。
- 调试探针：native 侧 `hookProbe` 只走 logcat（tag `MuseSoftLight`），不写文件；上一版写文件把
  128 字节缓冲区按 `snprintf` 返回长度 `write()` 导致过 FORTIFY abort，已修。
- **用户验收**：预览与成片效果一致；连拍正常。

### 8.7 拍照模式自然化（10-25，关 AI 细节已实测）

Muse 的自然化分三块：关 AI 细节（EnhanceNet）、关 LCE（`TMCParamsSet.lceStrength*`）、进一步柔化
（HDRTransform 的 guided-filter eps）。lafa 上的结论：

- **json 会被读，但每个相机会话只读一次**：拍照时会打开
  `/odm/etc/camera/conf_tuning_params.json`，且只在会话启动（算法初始化）时读一次。改开关后必须
  **重启相机**才生效，同一个会话里后续拍照不会重读。
- **关 AI 细节可用（用户实测正常）**：lafa 的 json 有 `EnhanceNetParamsSet`（8 组场景）。
  关键坑：**不能清零 `*BlendWeight`**——lafa 上这些权重是「原图占比」，清零等于把画面全交给网络，
  成片会明显发脏、画质下降（用户实测）。正确做法是把这一节的开关
  `EnhanceNetParamsSet.configEnhanceNetParamsEnable` 置 0，权重保持原值。
  编辑副本由 `NaturalMode.java` 写出，native 的 libc 路径重映射把它顶给算法；`status` 会写
  `tuning json: edited copy`。
- **关 LCE 不可用**：lafa 的 `TMCParamsSet` 里没有 `lceStrength`/`usmStrength` 键（全盘 grep
  `/odm/etc/camera` 也没有），设置页在 lafa 上隐藏该开关。
- **进一步柔化不可用**：`libOPAlgoCamHDRTransformCamera.so` 没有 Muse 的
  `TmcDownTransModule::mergedGdfUpsampleAndCalOutput` 符号，找不到 eps 的 mov/movk 站点
  （`status` 里 `eps site not located`）；lafa 的 guided filter 是以参数传 eps 的
  `imgproc::FastGuidedFilter*`，要另找挂点。设置页在 lafa 上隐藏柔化滑块。
- **native 路径重映射**：lafa 上 `installNaturalPathRemap` 只把 tuning json 重定向到
  `files/jiege/natural/conf_tuning_params.json`（POP/LUT 等 PMA110 路径不动）。
- 注意：LSPosed 给相机进程读的是它缓存的设置副本，**脚本直接改 `module_settings.xml` 不生效**，
  必须从设置应用里写一次（否则相机读到旧值）。

### 8.3 其它
- 大师滤镜页：用 LMT 做滤镜列表。
- 参数（对比度/强度）：identity 与 look 按权重混合生成新表（离线或模块内算）。
- 柔光：已完成（见 §8.6），`libmsnativefilter.so` 的导出与结构体偏移已核实与 PMA110 同源。
- 正式化：改包名/版本、换 keystore、重打模块 zip、更新 README。

### 8.8 25MP（10-27 验清：原厂就有，走 APS 放大，不走 remosaic）

**结论（10-27 真机实测）**
- lafa 的 25MP 是**原厂能力**：相机设置里开「超清优先」后，条件合适时成片是 **4416×5888 / 5888×4416 ≈ 26.0MP**
  （普通照 3072×4096 ≈ 12.5MP）。10-27 当天多张实拍为 26MP，12:29（改动前）、14:27（仅装决策日志时）也有，
  **不需要任何解锁**。
- 25MP **不是 remosaic**。25M 是 12.5M 的 1.5× AI 放大（`aps_algo_upscale`），remosaic 是哈苏超清/50MP 链路。
  10-25 把 `multiAlgo.algo[9]`（`ALGO_REMOSAIC`）的三道 `lt` 放宽到 100000，**作用对象是 50MP 高像素，与 25MP 无关**。

**链路（实测日志）**
- 决策：`ApsProcessor.updateUpscaleSize(...)`（SDK，`com.oplus.ocs.camera.consumer`）决定输出尺寸。
  它读 `CameraRequestTag.mbScaleEnable`（由预览参数 `com.oplus.preview.zoom.scale.enable` 来），
  尺寸来自 APS 结果 `com.oplus.capture.upscale_input_size / upscale_out_size`（`ApsCaptureResult.mUpscaleInputSize/OutputSize`）。
- 光照不够时 APS 不给放大尺寸，日志是 `updateUpscaleSize, upscaleInputArray is null` → 输出保持 12.5M。
- 实测环境光（sensor-hal `wise_rgb` 的 lux）：26MP 那批约 138–148 lux；12.5MP 那批约 57 lux。
- 用 Xposed 强制 `CameraRequestTag.mbScaleEnable=true`（`ApsProcessor.createMetaItemInfo` 之后）**不能**在暗光下变出 25M，
  因为尺寸仍是 APS 给的；强制 `mForceUpScaleSize=[5888,4416]` 反而让成片退回 12.5M（已撤）。

**旧实现（审查-11移入 `Unlock25mp`，改为按当前设置判断）**
- `NaturalMode.hookScaleEnable`：`UNLOCK_25MP` 开关打开时（标记 `files/jiege/unlock25mp/enabled`，默认开），
  在 `createMetaItemInfo` 之后把 `photo_mode`/`super_text_mode` 请求的 `mbScaleEnable` 置 true。
  实测对触发率**没有可见改善**，保留仅为不破坏既有开关语义；真正让 25MP 生效的是「超清优先」+ 光照。
- `natural_mode.cpp` 的 remosaic 门槛放宽改为**独立标记** `files/jiege/unlock25mp/remosaic`（默认不存在 = 不改写），
  不再跟 25MP 开关联动；它影响的是高像素（50MP）链路，如需继续研究 50MP 再用。
- 设置页开关文案已改为「25MP 直出」，说明里写明 lafa 上是强制放大开关、且要配合「超清优先」。

**还没做到**
- 想提高 25MP 触发率（暗光也出 25M），要改的是 APS 内部的 25M 判定（照度/ISO/运动），
  目前没在可编辑配置里找到（`conf_tuning_params.json` 只有 25M 缩略图尺寸 `heightSmall25M/widthSmall25M`），
  估计在 native 里；下一步要么逆向 `updateUpscaleSize` 的上游，要么在 app 侧把
  `com.oplus.preview.zoom.scale.enable` 连同 capture surface 一起伪造（风险较高）。

**调试方法（有用，留着）**
- 想看清 APS 决策：Xposed 里 `CameraUnitLog.sbLogOn = true`（`CameraUnitLog.initLog` 之后钩一次）
  + `ALog.setALogEnable(true)`，logcat 会出现 `CameraUnit Unit, ApsProcessor:` 全量日志（每帧都打，非常吵，用完关）。
- 成片尺寸**以 MediaStore 为准**（`content query --uri content://media/external/images/media`）；
  直接解析文件头会误判——lafa 的 .heic 里可能先是内嵌 JPEG/缩略图，SOF 读出来是 3072×4096。
- 决策日志：`NaturalMode: decision mode=… apsMode=… remosaic=… algos=[…]`。


### 8.9 POP（retroCamera）预研（10-27）—— 全文已归档

完整实验记录（第一～三十几轮，2891 行）原样移到 [`docs/HANDOFF-archive.md`](HANDOFF-archive.md) §8.9。

**结论速览**：POP 已跑通并验收——进模式不闪退、预览正常、快门出片、预览与成片曝光一致；Inst / CCD / 流光 / Portra / 正片 五个滤镜预览与成片一致；四个配置层开机会自动恢复（`module/lafa_look/bin/pop.sh`）。
**踩坑根因**（详见归档）：7 张 MS-LUT 是 v3 而本机 meicam 只读 v1；并发建引擎请求被丢弃；Inst 成片直接拿 `polaroid_sdr.mslut` 当文件名。
**查历史**：`grep -n '第X轮' docs/HANDOFF-archive.md`；正文里所有「§8.9 第X轮」的引用均指归档。

### 8.10 和光物理胶片（**已删除，2026-12-02**）

> **2026-12-02 按 Zeku 决定删除**：大师模式暂缓，和光物理胶片不做。已撤掉设置入口（`master_portra_physical`）、
> `MasterPortraPhysical.java`、`portra_physical.cpp`、`MasterFilterCompletion.installPortra()` 与 `ModuleEntry` 的装配；
> `MasterPortraHalation` 只保留「和光大师滤镜的 halation 阈值补全」，不再记录每张的滤镜。
> 提交 `f443dbc`，装机包 `7fe71e74…`。下面内容是删除前的存档。

1. **是什么**：Muse「设置 → 光学模拟 → 和光物理胶片」——按柯达实测锐度模拟 Portra 400 的
   乳剂散射、光晕（halation）与边缘效应（DIR edge），**只作用于成片**。
   「和光」不是普通滤镜，是**大师模式（lafa 上就是「专业」，mode id 4）**的滤镜
   `portra400_master.bin`。
2. **lafa 上为什么原本是空的**：
   - Muse 的实现是 meicam 2.0 的 `CNvPortra400` 节点（`libmsnativefilter.so` 2.0.0.35，
     含 `/shaders/pt400/PT400Yuv.frag` 与 `Portra400 Highlight/Shadow Opacity/Thresh`、
     `Blur Radius` 参数）；
   - lafa 的 meicam 是 **1.5.0-GR.2，导出表里没有 `CNvPortra400`**，`Portra400 *` 参数被忽略；
     旧开关 `master_portra_physical` 只是把 `mfFilterHighlightOpacity` 写成 0（给 Muse 的原生
     节点用的），在 lafa 上**没有任何像素变化**；
   - 另：lafa 分支的 `ModuleEntry` 从不调用 `MasterFilterCompletion.installCamera`，
     所以 `MasterPortraHalation` 的记录/改字段钩子以前在 lafa 上**根本没装**。
3. **本轮实现（复刻 Muse 的行为，改在成片 JPEG 上）**：
   - 新增 `hook/masterfilter/MasterPortraPhysical.java`：`takePicture` 时记录该张的滤镜
     （`BaseMode.setPortraFilterGrain` 的 tag 优先，3 s 内；否则 `FilterNames.types` +
     `CaptureParams.filterIndex`），文件名时间戳匹配（`IMGyyyyMMddHHmmss` /
     `IMG_yyyyMMdd_HHmmss`）；只有 **master 和光 + 开关开** 才处理。
   - 新增 `cpp/portra_physical.cpp`：`StillWriter.e0` 写完后解码 JPEG → 原地改像素
     （3×3 亮度均值回混=散射，暗部更强；高光阈值的大半径模糊以暖色加回=光晕；更宽的反锐化=DIR
     边缘）→ 重编码 q98 → `PopGlowStill.rewriteStill` 把相机自己的 APPn（EXIF/XMP/**ICC 保留**）
     与 Ultra-HDR trailer 拼回，文件长度/MPF 偏移不变。
   - 参数默认 scatter 0.40 / halation 0.55 / edge 0.45；marker（相机 files/jiege）：
     `portra_physical_off` 关，`portra_scatter` / `portra_halation` / `portra_edge` 调参。
   - 开关：模块设置「拍摄 → 实验性功能 → 和光物理胶片」（`master_portra_physical`，默认关）。
     拍照瞬间读取，不需重启相机。
   - 改动文件：新增 `MasterPortraPhysical.java`、`portra_physical.cpp`；
     改 `ModuleEntry.java`（lafa 分支加 `MasterFilterCompletion.installPortra`）、
     `MasterFilterCompletion.java`（新增 `installPortra`）、`MasterPortraHalation.java`
     （记录最近一次 tag 的滤镜 + `filterAtCapture()`）、`CMakeLists.txt`（新源文件 + `jnigraphics`）、
     `PopGlowStill.java`（抽出 `rewriteStill(...)` 公共方法，POP 漏光仍 97/丢 ICC；
     和光 98/留 ICC）。
4. **已验证 / 未验证**：
   - ✅ 编译通过；装机后每个相机进程日志一行 `PortraPhysical: installed`，
     `takePicture` 与 `StillWriter.e0` 钩子都装上（`am start` 后确认）。
   - ⛔ **还没拍过「大师 + 和光」**：成片是否真的变、相册能否正常显示、Ultra HDR 是否完好，
     全部未验。Zeku 说大师模式还在构建中，先搁置。
   - 离线模拟（同一套数学）见 `artifacts/portra/`：`physical_sim.py` + `compare_bright.png`
     （白墙/高光前后对比）+ `compare_lamp.png`（合成点光源，光晕最明显）。平均变化 1–2 级。
5. **下次上机步骤**：
   1) 设置里打开「和光物理胶片」；
   2) 相机 → 模式条滑到「大师」→ 滤镜选「和光」→ 对着有灯/窗/高光、且有纹理的静物拍一张；
   3) 日志期望：`PortraPhysical: capture ... filter=portra400_master.bin portra=true` →
      `still IMG….jpg ... capture=portra -> true` → `portra: film WxH ... ms`；
   4) 关开关、同场景再拍一张做 A/B；相册检查显示/方向/HDR；
   5) 若 `wanted=true` 但**没有** `portra: film` → 大师成片没走 `StillWriter.e0`，要另找写入口
      （参考 §8.9 的 `xn.n.e0` / HEIF writer 经验）。
6. **回退**：关开关（默认即关）→ 完全不动照片；临时可 `touch …/portra_physical_off`；
   彻底移除只删 `ModuleEntry.java` lafa 分支那行 `installPortra(...)` 即可（钩子不装即不生效）。
7. **风险提醒**：
   - 大师成片若改走 HEIF（本机当前是 JPG）或别的 writer，本钩子不生效；
   - `PopGlowStill` 的拼接被抽成公共方法，POP 漏光的验收路径建议顺手复测一次（逻辑等价，
     但属于已验收路径的改动）；
   - 和光改动很含蓄；若 Zeku 觉得"看不出"，先把 `portra_scatter/halation/edge` 调到
     0.6/0.8/0.6 再试。

## 9. 常用命令

已拆分到 [`docs/commands.md`](commands.md)，按「编译 / 安装 / 日志 / 开关 POP / 回滚 / 模式库」分节，原文一字未改。最常用的三条：

```bash
flock -w 900 /tmp/omnicam_build.lock -c './gradlew :app:assembleDebug --no-daemon --console=plain'
tools/phone.sh acquire --purpose "装 APK" && tools/phone.sh adb install -r <apk> && tools/phone.sh force-stop && tools/phone.sh release
tools/pop_rollback.sh          # POP 挂载回滚预案
```

## 10. 索引与历史（历史轮次已迁出）

- **轮次索引**（自动生成，别手改）：[`HANDOFF-index.md`](HANDOFF-index.md)——轮次 / 日期 / 一句话，找某轮先看这张表。
- **历史全文**：已迁出的轮次在 [`HANDOFF-archive.md`](HANDOFF-archive.md)。
- **本文件末尾只保留最近 30 轮全文**。本文件里提到的旧轮次，全文都在 archive。

**收工怎么写**：在**文件末尾**追加 `## 第 N 轮（MM-DD HH:MM，标签）· 一句话`，写清时间 / 现象 / 根因 / 改法 / 验证 / 设备状态，再更新 §0。轮数超过 30 时跑 `python3 tools/handoff_index.py --rotate`（把最旧的一轮搬进 archive 并重生成索引）。

## 11. 许可与来源

- 本分支沿用 **GPL-3.0**（源自 OmniCam Muse）。
- HNCS / Leica M9 数据来自 [PhotonCamera](https://github.com/bjzhou/PhotonCamera)（Apache-2.0）；胶片 LUT 来自 Muse 的 `inputs/master_luts`。
- 不要随包分发 OPPO/哈苏/徕卡的厂商二进制；lafa 版只带我们自己烘的 32³ 表。

### POP 美颜：前置预览无效已定位到渲染层（2026-11-15 续）

- Zeku 确认：**后置 POP 取景器有效，前置 POP 取景器无变化**；普通照片前置有效。范围=仅 POP 前置。
- 只读请求探针（`pop_beauty_front_probe`，前后摄同探）实测：`rear` 与 `front` 的 `UpdatePreviewRequestTag` 状态**完全相同**——`beauty=true/false` 都随面板切换，`mFaceBeautyParam` 为 null、`mPreviewFaceBeautyLevel=-1` 两边都是。结论：**开关确实送进了预览请求，断点不在参数传递，而在预览渲染**。探针日志存于 `artifacts/pop/beauty/`。
- 预览决策表线索（X10 Pro 解密副本 `artifacts/x10pro/rom/config/lafa_preview_decision_config.plain.json`）：全表只有一处 `faceBeautyEnable` 判定，条件是 `captureMode == APS_CAPMODE_FRONT_NORMAL`。即**前置美颜计划绑定在前置普通拍摄模式上**，POP 的 captureMode 不满足 → 前置美颜计划不命中；后置 POP 的美颜不依赖这条计划，所以后置正常。此为**待验证假设**，未在 lafa 实机证实，也未改任何配置。
- 探针已关闭（marker off），`pop_high_pixel` 已恢复 `true`。未改挂载/模式库/feature pb。
- 下一步（未做）：① 实测 retro 前置的 APS captureMode 与预览 algo 清单，证实或推翻上面假设；② 若成立，优先考虑给 retro 前置补一条预览决策（bind 变体，参照 wide21/master 的配置挂载做法），**不要**整体改名 captureMode；③ 后置成片 12.5MP/26MP 与逐项回归仍未验。

#### 成片尺寸实测（16:22，POP 后置，无脸桌面）
- `IMG20261115162200.jpg`（美颜关）3072×4096 = 12.6MP；`IMG20261115162206.jpg`（美颜开）同尺寸。两张 ISO 4000 / 1-50s → **场景太暗**，25M 的照度门槛没过（对照第 73 轮 26MP 那次 ISO160）。
- 模块日志（关键证据）：`16:22:00.806 asking APS for the upscale (face=false)` 正好对应美颜关那张；**美颜开那张没有任何 asking 记录** → **美颜/高像素互斥按设计生效**（美颜开→不请求放大）。APS 侧 fType=61（普通计划）说明放大没被采纳是因为暗，不是钩子没发。
- 结论：互斥逻辑成立；但"美颜关→26MP"仍需**亮光**复测才能验收。未改任何配置。
- **亮光复测通过（16:25）**：`IMG20261115162547.jpg` = **4416×5888 = 26.0MP**，16.9MB，ISO 320，APS `fType=77`（放大计划），algo 含 45(upscale)。同一张前后有两条 `asking APS for the upscale` 记录。→ **美颜关 + 亮光 = 26MP，第 73 轮回归保住**。
- 至此尺寸口径：美颜关→请求/取得 26MP（亮光）；美颜开→不请求放大（日志无 asking）→ 12.5MP。仍缺一张"亮光 + 美颜开"的同场景 A/B 才能把两条并排钉死。

#### 高像素互斥：实测**没挡住**（Zeku 指示暂缓，先做美颜）
- 16:28 同亮光场景、**美颜开**（经典+磨皮）实拍 `IMG20261115162838.jpg` = **4416×5888 = 26.0MP**，ISO 320，`fType=77`，algo 含 `45`（upscale）。
- 关键：这次**日志里没有** `asking APS for the upscale`（16:22/16:25/16:28 三条里，16:28 缺失）→ 我们主动置的 `mbScaleEnable` 确实被互斥挡住了，但 **APS 自己在亮光下仍然给了放大计划**。
- 结论：现有互斥只挡住"我们主动请求"，挡不住 APS 原生放大。要真正做到"美颜开=12.5MP"，需要另外压制 `aps_algo_upscale`（参照 `dropFaceRetouch` 从 algo 清单剔除）或压 `updateUpscaleSize` 的尺寸应用。
- Zeku 2026-11-15 明确：**这块先放着，等美颜做好再处理**。勿在半成品上继续加锁。

### POP 美颜根因（16:31—16:36 实测，关键结论）

用厂商 logcat（不是模块日志）直接看预览美颜节点收到的参数：

| 观察 | 后置 POP（脸在画面） | 前置 POP（脸在画面） |
|---|---|---|
| `PREVIEW_FB_JNI: faceBeautyPreview_setPreviewParams` | **每帧在调** | **每帧在调** |
| `IPU_BaseProcessUnitSDK: detect_face_rects` | **null**（16:36:15 连续多帧） | **null**（16:33:34 连续多帧） |
| `detect_face_data` | **null** | **null** |

结论（**推翻了"只有前置坏"的判断**）：
1. 预览美颜 JNI 在 POP 下**前后摄都在跑**，说明入口/支持判断没问题；
2. 但**两个摄都没拿到人脸矩形**（`FilterProcessKey.DETECT_FACE_RECTS` 为空，见 `classes13.txt:309567` 的 key 定义），所以**没有任何按脸区的磨皮**；
3. 因此 Zeku 在后置看到的"变化"很可能不是人脸磨皮，而是**全局色调/亮度**变化（美白、或经典/原生档换了整套参数）。→ 待 Zeku 目视确认这一条。
4. 真正缺口：POP 预览链路上**没有人把检测到的脸位置写进 IPU 滤镜**（照片模式有）。写入方在 `FilterProcessUnitSDK`（sdk_txt 785291 drawP… / 786011 fillR… / 787433 parse…），需要找到"谁在普通模式下 setProcessParameter(DETECT_FACE_RECTS, …)"，再看 POP 为什么没有这一步。
5. 这也解释了 Zeku 最早说的"前置连预览框都不生效"——POP 前置确实没有人脸检测结果，不是他看错。

下一步（未做）：定位 DETECT_FACE_RECTS 的写入调用点，确认是「POP 不跑人脸检测」还是「跑了但没转发」；前者要在 POP 打开 FD，后者只补转发。**这一步决定工作量，先查清再动手。**

#### ⚠️ 上面的"根因"已作废（同轮更正）
Zeku 说明：他一直是**对着显示器上的人脸照片**做测试，镜头前没有真人脸。
因此 `detect_face_rects = null` **不能**作为"POP 不做人脸磨皮"的证据——很可能只是屏中人脸检测不出来。
→ 上一节的第 2/3/4/5 条结论全部降级为**未证实**；"前置无人脸检测"同样未证实。
→ 唯一仍然成立的观察：`faceBeautyPreview_setPreviewParams` 在 POP 前后摄都在每帧调用（说明预览美颜节点确实挂上了）。
→ 要给这个方向定论，**必须用真人脸**（自拍或镜子），屏幕照片不行。

#### 本轮收工状态（2026-11-15 16:40，Zeku 要求搁置美颜深挖）
- **保留唯一标记**：`pop_beauty_force_support`（美颜入口实验，POP 图标/面板靠它）。其余探针标记已全部清除：`pop_beauty_probe` / `pop_beauty_as_common` / `pop_beauty_algo_switch` / `pop_beauty_keep_retouch` / `pop_beauty_front_probe`。
- `pop_high_pixel` 已恢复 `true`（11-13 临时改 false 的遗留已消除）。
- 相机前台空闲，无租约占用；未改挂载、模式库、feature pb。
- 已验收/已证实：POP 后置出现了原厂美颜图标与原厂面板（`美颜已关闭/已开启`、无美颜/原生/经典/重置 + 磨皮/美白）；`faceBeautyPreview_setPreviewParams` 在 POP 前后摄每帧调用（预览美颜节点确实挂上）。
- 未证实/待办：① 真人脸下 POP 是否做按脸区磨皮（屏幕照片不能测）；② 前置为何看不到变化；③ 成片是否与取景器一致；④ 美颜开=12.5MP（实测 APS 仍自行放大，互斥挡不住，已按 Zeku 指示暂缓）；⑤ 逐项参数与每滤镜记忆回归。
- **下一轮入口**：需要真人脸（自拍或镜子）才能继续查人脸检测；否则只能做离线代码分析（`FilterProcessUnitSDK` 里 `DETECT_FACE_RECTS` 的写入方，sdk_txt 785291/786011/787433）。

## 第 316 轮（12-05 16:20—16:45，补合 hp54 + xpanmerge）· Zeku 澄清本意是三条全合，补齐后 ff 到 main

- **背景**：Zeku 说上一条选项他选错了，本意是「三条全合」（gate + hp54 + xpanmerge）。gate 已在第 313 轮合入，本轮补 hp54 与 xpanmerge。
- **做法**：不动主树，在独立工作树 `../OmniCam-wt/tri`（分支 `merge/tri`，从 main 起）里先合 hp54、再合 xpanmerge，每次合完都编译验证；两条都通过后 `git merge --ff-only merge/tri` 把 main 快进到合并结果（`0982e60` → `7984fb2`）。
- **hp54 冲突（3 处，全取 hp54 侧）**：
  - `Wide21HiRes` 1 处：HP 1.8 档的请求/裁切分支。第 314 轮已让 main 请求保持 2.0，与 hp54 的 308 结论一致；hp54 侧多出 `hpOneSeven()` 与 `hp_zoom17` 对照路径，取之。
  - `Wide21Stop` 2 处：`hpWide17()`（marker 为 1.75 对照，默认关）与 `vl.f.g` 里 `TWO_SLOT → 1.75` 的分支，同样取 hp54 侧；主树自己的 1.8 显示与 314 注释保留在非冲突区。
  - 结果：`HeicFocal` / `JpegExifPatcher` 整类下线（APK 内已搜不到），焦距完全交给 HAL 的 NonSAT 表。
- **xpanmerge 冲突（3 处）**：
  - `decision_cond.cpp` 1 处：main 侧加了 `modeNodeRange/replaceInModeNode/replaceValueInModeNode/replaceNthValueInModeNode`，xpanmerge 侧加了 `replaceInModeBody`，两边互不依赖 → **取并集**。
  - `ModuleSettings.java` 1 处：默认值 switch 里 main 的 `hp_gate_*` 与 xpanmerge 的 `xpan_limit_*` 各自新增 → **取并集**。
  - `docs/HANDOFF.md`：取 main 侧（xpanmerge 的分支内轮次记录不进 main，本轮统一记在这里）。
  - 带进来的功能：XPAN「放宽真 50MP 成片限制」四阈值滑块（ISO 1650 / lux 420 / nightLux 380 / drcGain 15 为实测边界）+ native 按用户值改写 XPAN 门 + 删掉旧的「真 50MP 采集（实验）」开关 + 判定树取证工具（`tools/xpan_limits_test/`、`tools/xpan_tree.py`）。
- **编译**：`merge/tri` 与 ff 后的 main 各编一次都通过（39 tasks）。
- **包与装机**：`main-tri-d5bc1020.apk`（sha256 `d5bc1020…`，35,792,160 B），`adb install -r` 成功，设备内 base.apk 哈希一致；相机 force-stop、租约已还。
- **包内核对**：`hp_gate_gain`（五滑块）在、`xpan_limit_iso/lux/night/drc` 在、`JpegExifPatcher`/`HeicFocal` 已消失、无实况探针。
- **待验（Zeku）**：
  1. 哈苏超清四档：0.9 → 21mm、1.8（轮盘显示）→ 42mm / DZ 2.0、2.7 → 65mm、5.4 → 130mm；
  2. XPAN 新的四阈值滑块（设置 → 拍摄 → XPAN，或对应位置）开机默认值与开关行为；XPAN 亮场应 60/35、关掉放宽应回 63/28；
  3. hp54 把 0.9 / 1.8 / 2.7 三档统一成「关掉相机自带裁切」，四档的取景与成片幅宽都要看一眼有没有变。
- **清理**：删除已合入的 `wt/hp54`、`wt/xpanmerge`、`merge/tri` 三个分支与对应工作树（SHA 见 [branch-archive.md](branch-archive.md)）。
- **交接**：XPAN 四阈值滑块的上机验证任务书写在 [xpan-limits-verify-prompt.md](xpan-limits-verify-prompt.md)，交给新窗口执行（验证矩阵 T0–T4、判据 fType 60/35 vs 63/28、marker 通路与重启要求都在里面）。

## 第 317 轮（12-05 16:15—16:45，真机）· XPAN 四阈值滑块上机验证：链路通，默认值在傍晚室内不出真 50MP；开关文案按 Zeku 改

- **背景**：第 316 轮把 `wt/xpanmerge` 合进 main（`decision_cond.cpp`/ModuleSettings 取并集），装了 `main-tri-d5bc1020.apk`（sha256 `d5bc1020…`）但从没上机验证过。任务书 [xpan-limits-verify-prompt.md](xpan-limits-verify-prompt.md) 要求回答三问：开关关着是否 63/28、滑块是否真进判决、关掉是否回原厂。
- **离线**：`tools/xpan_limits_test/run.sh` 全过（只改 HQRAW 的 XPAN 入口分支 + plan[6] 的 XPAN 一臂，其它节点/计划逐字节不变；哈苏超清结果不变）。本轮没动 native。
- **上机矩阵**（Zeku 点屏切模式，我 force-stop/拉片/判读；改设置时设置 App 自己 force-stop 相机）：

| 步 | 开关 | marker（LSPosed 日志原值） | 场景 | 照片 | fType/bk | 结论 |
|---|---|---|---|---|---|---|
| T0 | 关 | 不存在 | 傍晚窗边 | 162219 | 63/28 | 原厂 ✓ |
| T1 | 开 | 1650/420/380/1.5 | 同机位 | 162248 | **61/28** | 默认门槛没触发 |
| T2 | 开 | 400/420/380/1.5 | 同机位 | 162308 | 61/28 | ISO 400 挡住 ✓ |
| T3 | 开 | 12800/100/100/8.0 | 暗场 | 162404 | **60/35** | 真 50MP ✓ |
| T4 | 关 | 被删除 | 同机位 | 162442 | 63/28 | 关掉即回原厂 ✓ |
| A | 开 | 12800/420/380/1.5 | 同机位 | 163012 | 61/28 | 只放松 ISO 不够 |
| B | 开 | 12800/100/100/8.0 | 同机位 | 163044 | **60/35** | 真 50MP ✓ |
| C | 开 | 400/100/100/8.0 | 同机位 | 163103 | 61/28 | 只改 ISO 就关门 ✓ |

- **结论：滑块生效**。① 界面值逐字进了 marker（三种组合各一行日志，值等于屏上数字）；② B↔C 只差 ISO（12800→400）：60/35→61/28，ISO 滑块直接参与判决；③ A↔B 只差亮度/夜景/反差：61/28→60/35，另外三条也参与；④ 暗场放松出 60/35（该场景原厂 63/28），关掉开关 marker 删除、成片回 63/28。
- **偏差（要记住的）**：任务书预期"默认值亮场应 60/35、ISO 400 应掉回 63/28"，实测两步都出 **61/28**（白天 2DOL 分箱，不是夜景 63）。原因是 16:22 这个场景的环境亮度低于默认 420/380 门槛 —— 只把 ISO 放到 12800 仍 61 已排除"只是 ISO 门的锅"。所以**默认四值偏严**：傍晚室内要开真 50MP，得把亮度/夜景亮度往左拉。判据仍看 fType 60/35；61 和 63 都是分箱。
- **文案（Zeku 要求）**：开关描述改成「自定义 50MP 采集的门槛，门槛越宽松越容易出真 50MP：ISO、反差往右放宽，亮度、夜景亮度往左放宽；重开相机生效」，四个滑块只显示数值（去掉各自说明）。**没照原话写"滑块越往右越宽松"**：亮度、夜景亮度两条往右是变严（`gt(fwkLuxIdx, lux)`），照原话会误导；已在回复里说明，要不要把这两条滑块的显示方向反过来待 Zeku 定。
- **包与设备**：文案包 `app-debug.apk` sha256 `d4c04bca…`（35,792,160 B），设备内 base.apk 同哈希；装完 force-stop、租约已还。截图 `artifacts/xpan-limits-verify-1205/settings-xpan-limits.png` 确认新文案与"只显示数值"都已渲染。
- **证据**：`artifacts/xpan-limits-verify-1205/`（README 里有矩阵与每步证据；`shots/` 8 张 2912×7872 成片、md5 与设备一致；`logs/` marker 日志 10 行 + verdict 原始输出 + patch 前决策配置 dump；`dec_cfg_T4.json` 里能看到 HQRAW 节点与 `"eq2":["captureMode","APS_CAPMODE_XPAN_PARALLEL"]` 锚点确实存在）。
- **遗留**：① 四个滑块现在是测试值 400/100/100/8.0（不是默认 1650/420/380/1.5），Zeku 用时拖一下或下轮重置；② 默认值是否该放宽（亮度 420→?）等 Zeku 定；③ 精密结论"哪一条亮度门槛挡住默认值"没做（Zeku 说不用下一轮）。


## 第 318 轮（12-05 16:42—16:47，真机）· XPAN 四个滑块统一「往右=宽松」：亮度/夜景亮度改反向显示

- **要求（Zeku）**：第 317 轮的文案里"亮度、夜景亮度往左放宽"不好记，要四个滑块都统一成"往右越宽松"。
- **改法**：`SettingRange` 加 `inverted` 参数 —— 显示/拖动位置用 `min + max - 存储值`，保存时反算回门槛值；
  「亮度」「夜景亮度」传 `inverted = true`（min 100 / max 1200 → 显示值 = 1300 − 门槛）。**存储与 marker 不变**，
  native 契约不动；开关描述按 Zeku 原话一字不改：「自定义50MP采集的门槛，滑块越往右，限制条件越宽松」（反向显示做完后这句话才成立）。
- **验证**：包 `a2cb02d1…`（35,792,160 B），设备 base.apk 同哈希。设置页里把「亮度」拖到最左 → 显示 **100**、
  prefs `xpan_limit_lux=1200`（最严）；拖回最右 → 显示 **1200**、prefs `xpan_limit_lux=100`（最松），往返一致；
  夜景亮度同样。截图 `artifacts/xpan-limits-verify-1205/settings-xpan-limits-inverted.png`（亮度/夜景亮度/反差都在右端，ISO 在左端）。
- **注意**：亮度类 UI 数字 = **1300 − marker 值**（UI 1200 ⇔ marker 100），以后核对日志别当成不一致。
- **状态**：`xpan_limits_relax=false`，四个值仍是测试值 400/100/100/8.0；相机已 force-stop，租约已还。

## 第 319 轮（12-05 18:00—18:25，用户日志定案）· 哈苏超清实况“开了又被自己关掉”，改为拦截关闭

- 证据 `OmniCam-Hydrogen-日志-20261205-175959(1).zip`（Windows 下载目录，SHA-256 `4a6c85113dbec4dfdb49bd37cb37a5834dc0c68e3b7e94e4b38421815191b888`）。模块仍是 1.2.0(1200)，探针 revision=2，说明用户装的是 v3 但内部还是 v3 之前的 gate（`HpLiveGate: attempt … no running presenter yet total=1/2`，14 轮全空转）。
- **真正因果链（用户机 17:59 实测）**：`17:59:05.468 w2 stage=4 state=5 → y1()` 实况开启、会话建立（`cameraLive=true hasSession=true`）；**1.07 s 后** `17:59:06.537 w2 stage=0 → u1()` 把实况关掉。即相机在预览阶段 4 时确实会自己开，但阶段回落 0 后再判一次就关；之后 presenter 转 11（暂停）。这与我自己手机不同（我机阶段长期停在 4，所以一直开着）。
- **v3 为何没用**：`alivePresenters()` 用 `D0==5` 过滤，用户机 HP 期间实例多为 11，被全部滤掉 → 一次 w2 都没发。日志里 `total=2` 但 alive 为空即为证。
- **改法（v4，分支 `wt/liveprobe`）**`HighPixelLiveGate`：
  1. 不再按状态过滤 presenter，全部纳入（对暂停实例调 w2 只会被其自身守卫挡掉，无副作用）；
  2. **新增拦截**：hook `oh.y1.u1(Z)`，当调用来自 `w2()` 内部（ThreadLocal 标记）、模式为 highPixel、模块「哈苏超清」开着、用户实况设为 on、`Y1()` 为真时 `setResult(null)` 跳过关闭，日志 `skip close: live stays on`；onPause/onDestroy 等非 w2 触发的关闭不受影响，用户主动关实况时 `liveWanted()=false` 也不拦。
- **产物**：`artifacts/live-state-debug/OmniCam-hp-live-fix-v4-20261205.apk`，SHA-256 `cdaa6b2d9c8fdb39f0690493a696ba5ee36ce1f04739df4484f5330b981ac314`，签名同官方。编译通过。
- **未验证**：`adb devices` 为空（12-05 18:20 复查仍无设备），本机没能冒烟；用户机效果待回传。**风险点**：拦截后若相机在阶段 0 仍要求关闭会话，可能出现「实况标记开着但视频轨不产出」；回滚 marker `hp_live_gate_off`。
- **分支提示**：本轮工作在 `wt/liveprobe`（`OmniCam-wt/liveprobe`），main 上没有 gate/probe；另一窗口正在 main 推进 XPAN（第 315–318 轮）。

## 第 320 轮（12-05 20:15—20:35，真机实验）· 25MP + 实况：请求抬到 25MP 能出图不黑，但采集流仍只有 12MP

- **假设**：25MP 挂的 50M 节点被 `eq111` 挡死后，APS 会落到 `ALGO_HYBRIDRAW_DAYTIME_2DOL` 的 2 曝光 `FULL_QBC`（lafa 原厂参数里本来就有 `livephoto_enable==true` 的帧序 plan，模式 `[3,3,3,3,3,6]`），从而拿到真 25MP。
- **探针**（`Unlock25mp.probeLive25`，marker `files/jiege/live25m_probe`）：`createMetaItemInfo` 之前把 `mApsRequestTag.mPictureSize` 改成 5888×4416，只认 `photo_mode` + `mbIsLivePhotoOn`。包 sha256 `26f5761b…`。marker 删掉 = 零副作用。
- **结果矩阵**（同一均匀场景，间隔 10 s）：

| 时间 | 实况 | 请求尺寸 | featureType | 落盘 | 判定 |
|---|---|---|---|---|---|
| 20:25:29 | 关（大光比） | 4096×3072 | 61 | 3072×4096 | 25M 节点被 HDR 判据挡掉 |
| 20:28:30 | 开 | 4096×3072 | 61 | 3072×4096 | 12MP |
| 20:28:41 | 关 | 4096×3072 | 60 | 4416×5888 | 真 25MP |
| 20:30:27 | 关 | 4096×3072 | 60 | 4416×5888 | 真 25MP（对照） |
| 20:30:30 | 开 | **5888×4416**（探针生效） | **77** | 4416×5888 JPG + 7.7 MB 实况片段 | **12.5MP 放大**，不黑 |

- **关键证据**：实况那一拍的请求里 `sensorSizes=[4096x3072, 4096x3072, 4096x3072, null]`——会话给 capture 的流全是 12MP，全幅 RAW 根本不在。探针只改了 APS 的请求尺寸，没改会话，所以 APS 只能选 77（分箱 + `aps_algo_upscale`）。
- **锐度**（统一缩到 1800 长边，edge/Lap）：真 25MP 3.01/3.48；实况 12MP 3.16/3.42；实况 25MP **2.41/2.29** → 放大版比原生 12MP 还软。
- **结论**：25MP 节点不是补决策配置能补出来的，缺的是实况会话里的全幅采集流（决策层可以补、采集层补不了）。真高像素 + 实况只剩「两次拍再合成」一条路；实况下要 25MP 只能接受放大版，而放大版细节不如原生 12MP，不建议做成正式开关。
- **状态**：marker `live25m_probe` / `hp_request_log` 已删；探针代码仍在 APK 里（marker 关着 = 零副作用），正式交付前清掉。证据 `artifacts/live25m-probe/`。

## 第 321 轮（12-06 11:45—12:15，文档收尾，未上机）· 大师 X10 Pro Max 只读调查 + 1:1 复刻 L3 方案定稿，结论：可提交拍板

- **任务**：Find X10 Pro Max 大师模式的**只读调查**与 **1:1 复刻 L3 方案**；不写代码、不装包、不上机。规格全文 [master-x10-pro-max-replica-plan.md](master-x10-pro-max-replica-plan.md)。
- **两端实现**：大师是 `professional` **专业族实现**（mode id 4 / opmode 8009），**两端都没有独立的 master 拍照模式行**（只有视频侧 `masterVideo` 行），所以不新增 `mode_data` 大师行。本机 7.006.120 的 **UI/资源完整**（`CaptureParamView`、`MasterSwitchButton`、`master_*` 布局、`PresetDataRepository`），原生 **`ALGO_HYBRIDRAW_MASTER_MODE / HQRAW / HQRAW_200M`** 节点在，**BasicTone 与 LMT 资产**（`SimTool_Master.ini`、`LMTLut0..5`、`SC32Lut0..8`、`gamma_masterMode_quick_hdr_conf.json`）也在——缺的是配置与门控，不是界面和算法。
- **参考 vs 本机**：参考 `algo_switch_config` 有 `mode=master` 的捕获节与预览节（白名单含 `hybridraw / hdr_transform / dcg_fusion / mfll`），**本机 lafa 缺这一节**；参考 `professional_case` 是 **`preview=rear_sat` + 主/广/长三摄分路的 `raw_output` / `tuning_data_raw`**，本机原厂全 `var_camera`，而当前模块挂的 SAT 版是**简化版**、且**大师关着也仍挂**（"关闭"不干净，A/B 不可信）。→ 不能"撤 SAT"，也不能"全 SAT"，要按角色拆 `preview` / `raw_output` / `tuning`。
- **格式对应**：普通 RAW 的 rawValue 是 **`raw`**；HQRAW 只认 **`hq_raw / jpg_max`**；旧的 `rawSuper`（`raw→super_raw`）+ `master→professional` alias 是**非 1:1**（历史只在第 82 轮出过一次 DNG，SAT 恢复后即失效），M1.2 整套禁用。**JPG MAX 门控 = 版本精确 2.1 `AND` `com.oplus.feature.master.jpg.max.support`**（键名不是 `camera.master...`）；RAW MAX 另看 `master.hq.raw.support`。菜单 `off/on` 不是 rawValue，三层不混。
- **方案**：**M0–M5** —— M0 基线（只读，三份 unit config 差异矩阵）→ M1 原生 JPG 入口（先把 XPAN/大师归零、再补 algo 节、最后才开身份 tag 并禁用 alias）→ M2 原厂 UI 与风格（2.1 单独变量 + `jpg.max=0` 保护位）→ M3 普通 RAW → M4 JPG MAX / RAW MAX → M5 实况/焦段/辅助。新增 `MasterX10Controller` 收口 **`stock / xpan / master / master+xpan` 四组合**，`master_x10.sh off` 一键回滚；**每步单变量**、编译通过不算验收；**MAX 封档**（队列溢出 / provider abort / 同层失败 3 次 / 白片偏粉 / 0 字节即封）；**A1（纯净原厂 1:1）/ B1（原生 RAW 走不通就暂停，不用 alias 绕路）待选**。
- **取证过程**：**REA JADX 全量反编译 OOM** 后改用**轻量 REA + androguard/DEX 逐类补证**（UI 资源、门控 tag、决策树、`camera_unit_config`）；**公开资料**（X10 焦段/画幅/18 款 LUMO/预设不可存）与**静态**、**设备**证据在文中分级标注（🟢 真机 / 🟡 静态 / 🔴 推断），不能确证的进 §9「仍未知」。
- **审查**：独立内审 + 两轮定向复核，发现的问题已修；最终 **verdict = 可提交拍板**，无阻断项。
- **设备状态**：相机 **7.006.120**，`master_mode_unlock=false`（**大师关**），`master lmt off (stock 6/6)`，无 `master_mode` marker；本轮**未装包、未开相机、未改挂载**；工作区原有未提交改动未碰。

## 第 322 轮（12-06 12:28—13:05，大师 M0 基线）· M0 完成（POP 例外）：矩阵 + 快照 + 9 张样张，普通拍照已补；POP 记 N/A

- **任务**：按已定稿的 [大师 X10 Pro Max 1:1 复刻方案](master-x10-pro-max-replica-plan.md) 只做 M0 基线；不写实现、不装包、不改挂载、不开大师、不改 RAW 路由、不 commit。A1（纯净原厂 1:1）/ B1（原生 RAW 不通即封档）已批准。本轮工作目录 [round0](../artifacts/master-x10/round0/README.md)。
- **工作树**：先核实 ~/OmniCam-wt/master-x10，分支 wt/master-x10 @ 1bd0a1b，git status 只有继承的 Unlock25mp.java 改动（+39 行），与主树同文件 sha256 34c8283a… 完全一致；没有重复 apply 继承补丁，没有新增大师源码改动，未新建/删除工作树。
- **主树现状**：有别人未提交的 HANDOFF、xpan-porting-guide 删除、Unlock25mp 等改动；本轮只新增 artifacts/master-x10/round0/** 和本段 HANDOFF，未 add/stash/reset/commit。
- **M0.1 配置矩阵（完成）**：比较本机原厂 / 模块 master_sat / 当前 XPAN / 参考 X10 四份 camera_unit_config，以及 stock / HP / master_sat / 参考四份 feature protobuf。产物 [config-diff.md](../artifacts/master-x10/round0/config-diff.md)、[config-matrix.json](../artifacts/master-x10/round0/config-matrix.json)、[compare_configs.py](../artifacts/master-x10/round0/scripts/compare_configs.py)。
  - 本机原厂 professional_case 是 5 项全 var_camera；模块 SAT 9 项（preview 仍 var_camera，raw16/raw_output/capture_raw_dol/preview_in_preview 走 rear_sat，capture_yuv 三摄分路）；参考 X10 11 项（preview=rear_sat，raw_output/tuning_data_raw/capture_raw10_dol 按主/广/长三路）。
  - 参考机 rear_sat 的 mode_type_list 不含 professional_mode；SAT 反而把 professional_mode 加进 rear_sat，所以 SAT 不是参考机等价物。
  - 当前 XPAN payload 与 master_sat 的 professional_case / professional_hqraw_case 完全相同；XPAN 只多 rear_main/rear_wide 的 xpan_mode 注册、mode_operation_mode.xpan_mode=80AC、xpan_case。静态只能证明“共用”，不能证明 XPAN 一定依赖 SAT professional_case，运行时依赖留给 M1.0b。
  - feature 表用 tools/feature_config.py 解码：SAT 相对 HP 只补 professional_mode/common 的 capture_defer、live_photo、filter 和 rear_sat 的 hdr_all_route；参考还多 pref_live_photo_key、各后摄 hdr_all_route、professional 三路用 pref_super_raw_control_key，XPAN/common 多 capture_defer/hdr_all_route/filter/beauty。feature 表没有独立的大师 still-photo key。
  - 重要口径：当前模块下状态 A（XPAN 关）会挂 master_sat payload，professional 仍是 SAT 版，不是原厂；原厂 professional_case 基线要等 M1.0a 撤 SAT 后才有。
- **M0.2 设备只读快照（完成）**：本轮 12:44:14—12:44:23 用只读 adb 采集到 [before/device](../artifacts/master-x10/round0/before/device/meta.json)；未写设备、未改挂载。相机 7.006.120，APK sha256 1158f9ab…，大小 203,780,542 B；模块 App Hydrogen 1.2.0，KSU 模块 Hydrogen 1.1.2（HANDOFF 原写 1.2.1，以本轮实测为准）；master_mode_unlock=false、master_applied=off、master lmt off (stock 6/6)，LSPosed 最近一次相机启动 MasterMode: installed, on=false, xpan=true, version=2.0；XPAN 开（xpan_mode=true、xpan_applied=on），挂载 unit config = xpan payload（md5 2c6e7002…），feature = master_sat（md5 8b7c9d75…），模式库 23 项含 xpan。挂载 bind_root→target、全部哈希、LSPosed 摘要见 [mounts.tsv](../artifacts/master-x10/round0/before/device/mounts.tsv)、[hashes.tsv](../artifacts/master-x10/round0/before/device/hashes.tsv)、[lsposed-summary.txt](../artifacts/master-x10/round0/before/device/lsposed-summary.txt)。
- **M0.3 两态真机基线（已回收 9 张）**：Zeku 按清单在 12:46:46—12:48:44 拍摄；代理只做只读拉取，未执行 am start/input/force-stop。状态 A（XPAN 关，日志 xpan=false）2 张：专业 JPG [IMG20261206124646.jpg](../artifacts/master-x10/round0/before/stock-xpan-off/IMG20261206124646.jpg)（3072×4096，24mm/DZ1.1429，fType3）与专业 RAW 尝试 [IMG20261206124656.dng](../artifacts/master-x10/round0/before/stock-xpan-off/IMG20261206124656.dng)。状态 B（XPAN 开）3 张：0.6× 16mm、1× 21mm、2.7× 65mm，均 2912×7872（比例 2.703，接近 65:24），日志三次 XpanLive: capture ... without watermark，画面无相框；12:47:50 日志出现 XpanPort: recreated HdrTransformTexturePreview textures on resume，切后台再回未见黑屏。回归：GR 2732×4096/28mm、哈苏超清 1× 3072×4096（实况开，12MP 封面，fType60/bkMode35）、25MP 4416×5888（fType77）、普通拍照 12MP 3072×4096/24mm（13:03 补拍，日志 HighResolution: 超清优先 off）。元数据在 [samples.json](../artifacts/master-x10/round0/samples.json) 与三个 manifest.tsv。
- **专业 RAW 基线（已实测，重要）**：不是 0B、也不是没有文件，但保存出来的不是 DNG——[IMG20261206124656.dng](../artifacts/master-x10/round0/before/stock-xpan-off/IMG20261206124656.dng) 大小 1,863,491 B，文件头 FFD8（JPEG），没有 TIFF/DNG 根、DNGVersion/CFA/ColorMatrix；PIL 按 JPEG 打开，3072×4096，24mm/DZ1.1429，MakerNote fType67/bkMode14/algo 22,40,45,16,19。结论：**专业 RAW 基线 = 1.86MB JPEG 内容命名为 .dng，不能当 DNG 用**；本轮只记录，不修、不改 super_raw。
- **POP / 普通拍照**：普通拍照 12MP 已于 13:03 补拍（3072×4096、24mm、fType61；日志 HighResolution: 超清优先 off，确认 25MP 是关的）。POP 入口被 Zeku 暂时关闭（POP 未完工），本轮不测，记 N/A，不算回归失败；POP 恢复后补测。
- **结论**：**M0 完成（POP 例外），可进入 M1.0a。** 两态 9 张样张、专业 RAW 真实结果、GR/哈苏超清/25MP/普通拍照 12MP、拍摄前/后快照都已齐；POP 因入口关闭未测，记 N/A，恢复后补测。保留限制：哈苏超清 1× 本次带实况只有 12MP 封面，50MP 静态未覆盖；状态 A 实时挂载哈希未抓到（xpan.log 被截断），M1.0a 补实测。M1.0a 要验证“大师关+XPAN 关”撤 SAT 后回到原厂 professional_case（含专业 RAW 真实基线）；M1.0b 要验证“大师关+XPAN 开”用独立 XPAN 变体（保留 xpan_mode/xpan_case/xpan opmode，professional 保持原厂），并用单变量回答 XPAN 是否依赖 SAT professional_case。详见 [round0/README.md](../artifacts/master-x10/round0/README.md) §8。
- **下一步（Zeku）**：M0 不再需要补拍。以后 POP 入口恢复后补一张已验收滤镜；可选关实况补哈苏超清 1× 50MP。补完说一声，代理按时间戳拉新文件、补 EXIF/哈希，不影响已完成的 M0。
- **设备状态**：相机 7.006.120；大师关；XPAN 开；本轮未装包、未开大师、未改挂载、未 commit、未开 REA；租约空闲（phone.sh status 无持有）。

## 第 323 轮（12-06 13:18—13:52，真机）· 大师 X10 M1.0a 通过：大师关+XPAN关恢复原厂 stock professional_case，专业 RAW 变真 DNG（Zeku 接受）

- **任务**：按已定稿 [大师 X10 Pro Max 1:1 复刻方案](master-x10-pro-max-replica-plan.md) 只做 M1.0a：大师关 + XPAN 关时专业模式恢复本机原厂 professional_case，停掉无条件 master_sat 常挂，大师滤镜/LMT/身份 tag/角标归零；专业 JPG 与 M0 一致；专业 RAW 保持 M0 真实基线、不借本任务修 RAW。不做 M1.0b/M1.1，不新增 master 模式行，不改 RAW 枚举/super_raw/alias，不真写分区。
- **工作树**：~/OmniCam-wt/master-x10，分支 wt/master-x10 @ 1bd0a1b；继承的 Unlock25mp.java +39 行原样保留（sha256 34c8283a…，主树/工作树一致，未重复 apply）。实施时未 add/stash/reset/commit；收工后按 Zeku 要求提交代码 1949dbd（8 files，+1131/-7），Unlock25mp 继承改动未纳入。
- **改动文件（全部在允许范围）**：
  - 新增 module/lafa_look/bin/master_x10.sh（stock 选择器 + off 回滚 + verify/status；不重建 mode_data.db）。
  - 新增 module/lafa_look/payload/master_x10/stock/{camera_unit_config,camera_unit_feature_config.protobuf,README.md}：unit 由 M0 原厂逐字节复制（21575 B / sha256 3280dc06…），feature 保留纯原厂（59641 B / 8c6240f6…）。运行时 HP 开挂 HP 表（67495 B / b4770215…，= 原厂 + 已验收 HP，无大师补丁），HP 关挂纯原厂表。
  - 最小改 module/lafa_look/service.sh（开机/HP 变化两处 master_sat → master_x10 apply；唯一最后写者）与 bin/xpan.sh（apply 改走 master_x10；verify 的 expected 由 unit-source 决定；off 不再盖回 SAT）。
  - 新增 lafa-port/.../mastermode/MasterX10Controller.java（只读解析 master/xpan，提供 stock 门控）；MasterStockFilters.java 在 stock 状态跳过注入；ModuleEntry.java 未改。
- **离线**：bash -n 三份脚本通过；check_stock_config.py 12 项全 PASS（professional_case 5 项全 var_camera、hqraw 原厂、rear_sat 无 professional_mode；SAT 相对 HP 只多 professional capture_defer/filter/live_photo + rear_sat hdr_all_route）；stock 与 M0 原厂哈希一致；service.sh/xpan.sh 无直接 master_sat.sh on；git diff --check 通过；未删除/跳过旧测试。
- **构建/安装**：只编译一次，APK sha256 6ce65dcc…（34,489,549 B，wt/master-x10-1bd0a1b-dirty）。模块 zip 存档 sha256 227ccc58…（276,770,727 B），未 ksud 刷、未重启。APK 安装一次（Success），设备内 base.apk 同哈希；装完 force-stop、租约已还。模块脚本/ payload 用 adb push 到 /data/adb/modules/lafa_look/ 即时验证（新 service.sh 已就位，下一次重启生效）。
- **上机（Zeku 关 XPAN、大师保持关）**：
  - 关 XPAN 后守护进程调新 xpan.sh off → master_x10 apply：unit 挂 payload/master_x10/stock（21575 B / md5 5f10a620… / sha256 3280dc06…），feature 挂 payload/hp（67495 B / md5 676669f2… / b4770215…）。
  - professional_case 实测 5 项全 var_camera；professional_hqraw_case 原厂 3 项；rear_sat 无 professional_mode；无 xpan_mode。大师 LMT stock 6/6、无 master_mode marker。
  - LSPosed：MasterMode on=false, xpan=false；MasterStockFilters: stock state: master filters not injected（无 master group +6）；入口截图显示「专业」（JPG），无大师效果栏/铭牌/角标。Zeku 相册复核：无「大师」角标，画面无白雾/发灰。
  - 3 秒静默期：8 次采样约 6.7 s，unit/feature md5、applied=stock、mount root 全部不变，旧守护脚本未盖回。
- **样张（after/samples）**：
  - 专业 JPG IMG20261206134817.jpg：4,656,473 B；3072×4096；24mm / DZ1.1429；fType3/bkMode0；algo 74,45,16,19；JPEG。与 M0 IMG20261206124646.jpg 的尺寸/焦段/fType/algo 一致（大小差来自 ISO 500 vs 160 的场景曝光）。
  - 专业 RAW IMG20261206134422.dng：10,141,139 B；TIFF/DNG 1.4；3072×4096；24mm/DZ1.1429；SubIFD CFA 16bit RGGB（Photometric 32803、Samples 1、BlackLevel 64、WhiteLevel 1023、CFA 2×2=0,1,1,2），ColorMatrix/AsShotNeutral 有，预览 fType67/bkMode14；第二次 IMG20261206134812.dng 10,291,111 B 同结构。**与 M0 的 1.86MB JPEG-in-.dng 不同**；未加任何 raw 路由/super_raw/alias，归因原厂 professional_case。Zeku 拍板 A：接受并保持 stock，M1.0a 通过。
  - 普通拍照 IMG20261206134442.heic：743,093 B；3072×4096；21mm/DZ1.0；fType61。与 M0 同为 12MP/fType61（M0 24mm 是 1× 裁切位，本轮 21mm 原生位，不是配置改动）。
  - 无相机黑屏/闪退/白雾；logcat crash 无本时段相机崩溃，无 SetupRequestData/RaiseSignalAbort/FATAL/ANR 命中。
- **回滚验证**：master_x10.sh off（相机已停）→ unit 2aacfd07…/30421 B、feature 8b7c9d75…/67569 B（SAT）；applied=off、master_x10_off 置位；mode_data.db mtime/size 未变（1796535766/20480）；POP/HP/XPAN/palette marker 未清；未调用 restore.sh。master_x10.sh enable → 回 stock（5f10a620…/676669f2…），flag 清除。回滚后重开相机预览正常，随后 force-stop、租约已还。最终状态 stock。
- **独立审查**：oil-code-review 独立子 Agent 结论 PASS（无 Must Fix）；四问核实：Unlock25mp 未被本轮改动、professional_case 5 项全 var_camera、POP 关时无第二最后写者、回滚只动本阶段。审查后补了两处窄修：POP 开时 apply_stock 跳过 unit/feature（避免原厂 unit 盖掉 retro_camera_case，最小修法）、feature_source 非 stock 状态返回 SAT（只影响 status 显示）；未重编 APK，离线检查重跑 PASS。
- **已知限制/下一步**：POP 开仍走旧 SAT 路径（stock 不覆盖 POP）；XPAN 开仍走旧 XPAN + SAT professional（M1.0b 才做独立变体，当前请保持 XPAN 关）；status.sh 的 which_payload 尚未认识 payload/master_x10/stock（未在允许范围，设置页状态可能误报，待后续）；新 service.sh 待下次重启完全接管。证据 [round1-m10a/README.md](../artifacts/master-x10/round1-m10a/README.md)。
- **设备状态**：相机 7.006.120；大师关；XPAN 关；stock 挂载；相机已停；租约空闲；代码已提交 1949dbd，HANDOFF/证据未提交；/data/local/tmp 临时目录已清理。

## 第 324 轮（12-06 14:10—15:00，真机）· 大师 X10 M1.0b：XPAN 最小变体项通过，XPAN 开时专业 RAW 未过；M1.0b 不标通过

- **任务**：按已定稿方案只做 M1.0b（大师关 + XPAN 开），不做 M1.1。唯一变量：XPAN 从「旧 payload = master_sat + 4 项」切成「M1.0a stock + 4 项」；不继承 professional SAT、不带大师身份、不改 RAW 路由、不新增 master 模式行。规格 [master-x10-pro-max-replica-plan.md](master-x10-pro-max-replica-plan.md) §5 M1.0b、§4.3、§8、§10。
- **开工核对**：M1.0a 已验收证据复核通过（stock unit 3280dc06…/21575 B、HP feature 676669f2…/67495 B；professional_case 5 项全 var_camera；专业 JPG 3072×4096/24mm/DZ1.1429/fType3；专业 RAW 10.1MB 真 DNG；大师 LMT off、MasterStockFilters stock 不注入；master_x10 applied=stock；工作树只 Unlock25mp +39 行，sha256 34c8283a…）。设备开工时 stock、XPAN 关、mode_data.db 不存在（14:03 off 删库后未开相机）。
- **依赖分析**（[round2-m10b/dependency-analysis.md](../artifacts/master-x10/round2-m10b/dependency-analysis.md)）：stock→旧 XPAN 29 项逻辑差异 = 25 项 SAT/POP + 4 项 XPAN；旧 XPAN 相对 master_sat 只多 4 项（mode_operation_mode.xpan_mode=80AC、rear_main/rear_wide += xpan_mode、usecase_info.xpan_case 4 项 var_camera）；capture_stream_number.xpan_mode stock 本来就有。APK XpanPort.hasNativeConfig 只检查这 4 项；feature 的 xpan_mode/common 在 factory/HP/SAT 都是原厂 6 条，不需要 XPAN feature 变体。旧 XPAN 的 professional_case/hqraw/rear_sat professional/retro 全部判为 C/B 类，第一版不带。
- **改动**（全部在允许范围）：
  - 新增 module/lafa_look/payload/master_x10/xpan/{camera_unit_config,make_xpan_variant.py,README.md}。变体 21776 B / md5 db362ed1… / sha256 c4c0ceb2…；生成器只允许 4 项逻辑差异，拒绝 retro_camera_mode/professional_mode/master 身份字符串。
  - 改 module/lafa_look/bin/master_x10.sh：新增 XPAN_VARIANT 常量/校验；新增 apply_xpan；unit_source/feature_source 增加 xpan 状态；off/enable 支持 stock / xpan / 旧路径，回执区分 off / off-legacy；status/verify 覆盖 xpan；仍不重建 mode_data.db、不清 marker、不调 restore.sh。
  - 改 module/lafa_look/bin/xpan.sh：PAYLOAD 指向最小变体，旧 payload 保留为 LEGACY_PAYLOAD 仅作回滚/对照；on/off 仍走 master_x10 唯一最后写者，回执格式不变。
  - 改 module/lafa_look/service.sh：开机/HP/POP 变化后都由 master_x10 收口；POP 开时也不再让 pop.sh 末尾的 master_sat.sh 成为最后写者；XPAN 前置守卫同时认新/旧 payload。
  - Java 未改（MasterX10Controller/MasterStockFilters 未动；stock 不注入、XPAN 开保留既有 +6 滤镜门控）。
- **离线**：bash -n 8 份脚本通过；变体 20/20、stock 17/17；stock→min_xpan 恰好 4 项逻辑差异；无 professional SAT/retro/master 身份/rawSuper/hq.raw/jpg.max；Unlock25mp 未动；git diff --check 通过；offline_checks.sh **40/40 PASS**。证据 [offline-checks-final.txt](../artifacts/master-x10/round2-m10b/offline-checks-final.txt)。
- **构建/安装**：只编译一次（tools/wt.sh build master-x10），APK sha256 **6ce65dcc…**、34,489,549 B，**与已装 M1.0a APK 逐字节相同**，故未重装（避免同一字节的二次装包/force-stop）。模块 zip 41e96ea9… / 276,775,249 B（510 entries；只带运行数据，生成器/README 不随包）；未 ksud 刷，脚本/配置 push 到 /data/adb/modules/lafa_look/ 并逐项核对 sha256。见 [build/README.md](../artifacts/master-x10/round2-m10b/build/README.md)。
- **第一次上机（Zeku 打开 XPAN，大师保持关）**：
  - applied=xpan、request=xpan、无回滚 flag；unit root=payload/master_x10/xpan（21776 B/md5 db362ed1…）、feature root=payload/hp（67495 B/676669f2…）；professional_case 5 项全 var_camera；rear_sat 无 professional_mode；无 retro；master_sat.log 无新条目（本轮没有走 SAT 常挂）。
  - 8 次采样约 7 s，unit/feature md5、applied、mount root 不变；无第二最后写者。
  - XPAN 0.6× 2912×7872/16mm/DZ6.9264/fType63；1× 21mm/fType61；2.7× 65mm/fType61；均 65:24。另拍一张开水印：3212×9772 画布、clean 2912×7872 at 150,950，XPAN/HASSELBLAD 白框正常（[xpan-watermark-preview.jpg](../artifacts/master-x10/round2-m10b/after-first/xpan-watermark-preview.jpg)）。三张 XPAN 均保存 live photo clip（显影/实况），切后台日志 recreated HdrTransformTexturePreview textures on resume，无黑屏/崩溃。
  - LSPosed：MasterMode installed, on=false, xpan=true；MasterStockFilters installed（既有行为）；日志 patched 2 vendor tags, master version off (xpan-only, no identity tags) + patched algo_switch_config: master capture + preview sections；无大师身份 tag（日志）；角标按第 287 轮隔离，待 Zeku 相册复核。crash buffer 本时段无相机 SIGABRT/SIGTRAP。
  - 专业 JPG：14:42:18/14:42:29 两张 3072×4096/24mm/DZ1.1429/fType3/bkMode0，与 M1.0a 基线一致；普通拍照 14:42:44 3072×4096/21mm/fType61，同层。
  - **专业 RAW 未过**：14:44:21/14:45:17 两张 25,538,456 B，IFD0 直接 16-bit CFA（compression 1、photometric 32803），**无 273/279 strip、无 330 SubIFD、无 JPEG 预览**，payload 372632 起为 CRFU 私有块；相册看很暗；0.9× 选 RAW 落 JPEG（14:44:42/14:45:06，3388×6100/24mm/fType3）。详见 [professional-raw-analysis.md](../artifacts/master-x10/round2-m10b/professional-raw-analysis.md)。
- **归因 A/B（旧 XPAN 路径）**：相机停 → master_x10.sh off（XPAN 仍开）→ unit 回旧 payload/xpan（SAT professional_case）+ SAT feature，applied=off-legacy；再开相机拍 1× 专业 RAW：**快门不落盘、相机卡死**，相册无新 DNG。结论：旧 SAT 不是解法，不能为专业 RAW 恢复全 SAT；最小变体的 professional_case 不是暗 DNG 的原因。
- **关闭 XPAN 回归（after-off）**：applied=stock；unit 回 21575 B/5f10a620…/3280dc06…，feature HP 67495/676669f2…；professional_case 5 项全 var_camera；xpan_applied=off、无 config/xpan、无 xpan_limits；MasterMode on=false xpan=false、MasterStockFilters stock state not injected。专业 JPG 14:52:37 3388×6100/24mm/fType3（相机当前画幅比例与 4:3 不同，焦段/处理层一致）；专业 RAW 14:52:41 **9,757,150 B 标准 DNG（JPEG 预览 + SubIFD 16-bit CFA compression 7）**；普通拍照 14:52:58 3388×6100/fType61。8 次采样约 7 s，unit/feature md5/applied 不变。
- **回滚验证**：XPAN 关时 master_x10.sh off → flag=on、applied=off、unit stock/feature HP；mode_data.db size/mtime 未变（20480/1796539946）；POP/HP/XPAN/palette marker 未清；未调 restore.sh。enable → flag=off、applied=stock、unit/feature 仍 stock/HP，mode db 仍未变。XPAN 开时 off 也验证到 applied=off-legacy + 旧 unit/SAT feature，但旧路径的专业 RAW 会卡死（见上）。最终 stock、相机已停、租约已还。
- **0.9×/1× 取景一样**：XPAN 开和关都复现（Zeku 复核），属既有 0.9×/Wide21 链路；0.9× 建的是 rear_wide 会话、RAW 回退 JPEG。不是 M1.0b 引入，未在本阶段修。
- **独立审查**：oil-code-review 子 Agent 结论 **PASS_WITH_NITS**（无 Must Fix）；越界/Unlock25mp/M1.0a/旧 XPAN 整套搬回/隐性大师身份/未清注入均“没有”；Should Fix 1/2/3/5 已修（service 守卫认新变体、off/off-legacy 回执、POP 开时 HP 分支也由 master_x10 收口、offline_checks 重复项），status.sh 不认新目录（不在允许范围）记录待后续。见 [review/code-review.md](../artifacts/master-x10/round2-m10b/review/code-review.md)。
- **结论**：按 §十 通过标准，**M1.0b 不通过**——XPAN 入口/本轮实际可用档 0.6/1/2.7/65:24/水印/显影/切后台与“独立最小变体、无 SAT 复用、无大师身份 tag、XPAN 关回 stock”均达成；但“专业 RAW 与基线一致”未达成（XPAN 开时 raw-only CRFU DNG、暗；0.9× RAW 回退 JPEG）。**不进入 M1.1**。下一步需 Zeku 决定：接受该限制并记录，或另开受控任务定位 XPAN 开时的专业 RAW（候选：MasterModeUnlock 的 force_super_raw=0/master 算法节、native xpan_limits），不得回全 SAT。
- **设备状态**：相机 7.006.120；大师关；XPAN 关；stock 挂载；相机已停；租约空闲；工作树 wt/master-x10 未提交（3 脚本 + 新 xpan payload + 继承 Unlock25mp）；HANDOFF/证据未提交；/data/local/tmp/omnicam-m10b 已清。

## 第 325 轮（12-06 15:00—15:15，真机受控诊断）· XPAN 开时专业 RAW 根因：MasterModeUnlock 在 xpan-only 写 force_super_raw=0；跳过即恢复标准 DNG，XPAN 正常

- **任务**：Zeku 指定另开受控任务，定位 M1.0b 遗留的“XPAN 开时专业 RAW 25.5MB raw-only/暗”的原因（候选：force_super_raw、master 算法节、native xpan_limits）。任务书 [xpan-prof-raw-diag-task.md](xpan-prof-raw-diag-task.md)；不改 production（不改 M1.0b 脚本/unit config，不 merge，不 commit）。
- **T2（relax 关，零编译）**：XPAN 开最小变体、xpan_limits_relax=false、专业 1× RAW → 仍 25.5MB raw-only CRFU，且 RAW 后相机卡死一次；**xpan_limits 排除**。证据 [diag-raw/t2/IMG20261206150325.dng](../artifacts/master-x10/diag-raw/t2/IMG20261206150325.dng)。
- **T3（marker 跳过 force_super_raw=0）**：新建独立 worktree wt/xpan-raw-diag（从 wt/master-x10 @ 1949dbd，含继承 Unlock25mp；工作树已删、分支保留），只在 MasterModeUnlock 加两个默认关闭 marker：master_diag_skip_force_super_raw / master_diag_skip_algo_master；编译诊断 APK xpan-raw-diag-1949dbd-dirty.apk（sha256 2759cbfa…，34,489,549 B）并安装。marker 在相机进程启动前创建（15:08:56 进程启动，日志出现 DIAG: skip force_super_raw=0 + patched 1 vendor tags）后，专业 1× RAW 变为 **9.74MB 标准 DNG**（IFD0 JPEG 预览 compression 7 + 330 SubIFD 16bit CFA compression 7；预览 mean 81.82），与 XPAN 关的 9.76MB 标准 DNG 同层。证据 [diag-raw/t3/IMG20261206150923.dng](../artifacts/master-x10/diag-raw/t3/IMG20261206150923.dng)、[diag-raw/t3/lsposed-diag.txt](../artifacts/master-x10/diag-raw/t3/lsposed-diag.txt)。
- **T3-XPAN**：保持 marker（只跳过 force_super_raw=0），Zeku 实测 XPAN 能进、滤镜轮在、1× 正常出片（65:24）；说明 XPAN 不依赖这条 tag，Hasselblad 与 master algo 节保留即可。H2（master 算法节）因此未单独测。
- **根因与修复建议**：MasterModeUnlock.patch() 在 if (on) 块外面无条件写 KEY_FORCE_SUPER_RAW=0（on||xpan 路径都会写）；xpan-only 时这条 tag 让专业 RAW 走 CRFU raw-only。建议把它移进 if (on)，只 master 真开时写：补丁 [force-super-raw-only-master.patch](../artifacts/master-x10/diag-raw/fix/force-super-raw-only-master.patch)。**生产未应用**；需另开修复任务、重新编译+审查，并重跑 M1.0b 的专业 RAW + XPAN 回归后才能重评 M1.0b。
- **范围/审查**：只改诊断 worktree 的 MasterModeUnlock（marker-gated，默认行为不变）；未改 M1.0b 工作树、未改 native、未改 unit config、未回 SAT、未 merge/commit。诊断源码 diff 留 [diag-marker.patch](../artifacts/master-x10/diag-raw/fix/diag-marker.patch)。
- **收尾**：诊断 marker 已删；诊断 APK 已卸回生产 6ce65dcc…（设备 base.apk 同哈希）；XPAN 关、stock 挂载、applied=stock；relax 开关恢复为开（用户平时状态）；相机已停、租约已还；诊断 worktree 已删除，分支 wt/xpan-raw-diag 保留（无新提交）。
- **结论**：根因确定且可单行修复；**M1.0b 仍维持“不通过”**，直到修复应用并重跑通过。证据 [diag-raw/README.md](../artifacts/master-x10/diag-raw/README.md)。
- **设备状态**：相机 7.006.120；大师关；XPAN 关；stock；相机已停；租约空闲；生产 APK 6ce65dcc…；诊断 marker 无；/data/local/tmp 无本轮残留。

## 第 326 轮（12-06 15:17—15:40，真机）· M1.0b 修复：force_super_raw 只在大师真开时写，XPAN 开时专业 RAW 回到标准 DNG；M1.0b 修复后通过

- **任务**：应用第 325 轮定位的一行修复（[force-super-raw-only-master.patch](../artifacts/master-x10/diag-raw/fix/force-super-raw-only-master.patch)），重编译/安装，做专业 RAW + XPAN 开/关两态回归；不做 M1.1、不动大师功能、不改 RAW 路由/MAX/RAWSuper、不回全 SAT。
- **唯一改动**：`MasterModeUnlock.patch()` 里 `changed += putTag(data, existing, KEY_FORCE_SUPER_RAW, "0", true);` 从 `if (on)` 块外移入块内（注释同移）。master 真开时照旧写（与修前等价）；master 关 + XPAN 开（xpan-only）不再写这条 tag；Hasselblad tag 与 `patchAlgoSwitch` 的 master capture/preview 算法节不动（XPAN 滤镜依赖）。
- **离线**：`git apply --check` 通过后应用；dexdump 对比修复前后 classes3.dex：`MasterModeUnlock.patch` 582→583 code units、该类后续行号 +3、其余类无差异；zip 内只有 classes3.dex 变化；`apksigner verify` V2 通过、`zipfile.testzip` 无坏项。`Unlock25mp` +39/−0 保留；M1.0b 三脚本与 `payload/master_x10/xpan/`（md5 db362ed1…、21776 B）未动；源码无 diag marker。
- **构建/安装**：只编一次（`tools/wt.sh build master-x10`），APK sha256 **867d5b78…**、35,123,948 B；租约内 `adb install -r` → 设备 base.apk 同哈希，Hydrogen 1.2.0 / versionCode 1200；装完 force-stop、租约还。编译前把旧包备份成 `master-x10-1949dbd-dirty.rollback-m10a-6ce65dcc.apk`（6ce65dcc… / 34,489,549 B）。新包比旧包大 634KB：gradle 增量打包把旧 classes3.dex 本地头清零、新 dex 追加到末尾（zip 内零区未被引用），装机与运行正常。
- **第一轮（大师关 + XPAN 开，15:27:55 开）**：applied/request=xpan、无 off flag；unit root=`payload/master_x10/xpan` 21776 B/md5 db362ed1…、feature HP 67495 B/md5 676669f2…；professional_case 5 项全 var_camera（check_xpan_variant 20/20）；4×1 s 采样 md5/applied 不变、master_sat.log 无新条目（单最后写者）。LSPosed：`MasterMode: installed, on=false, xpan=true`；**`MasterMode: patched 1 vendor tags, master version off (xpan-only, no identity tags)`**（修前为 2）；`patched algo_switch_config` 照旧；无身份 tag，相册无大师角标（Zeku 确认）。
- **专业 RAW（核心）**：15:28:16 `IMG20261206152816.dng` **9,647,162 B**——IFD0 compression 7（JPEG 预览 4096×3072 mean 78.26）+ 273/279 strip + 330 SubIFD 16bit CFA（compression 7、RGGB、black 64 / white 1023）。**标准 DNG，不再是 25.5MB raw-only CRFU**；与 T3（9.74MB）、XPAN 关基线（9.76MB）同层。
- **专业 JPG / 普通拍照**：15:28:27 与 15:28:37 均 3388×6100 / 24mm / DZ1.1429（当轮画幅是「全屏」比例；第二轮 4:3 时回到 3072×4096，与 M1.0a 基线一致）。
- **XPAN 回归**：0.6× 16mm/DZ6.9264、1× 21mm、2.7× 65mm（三张 3212×9772 水印画布），干净画幅 2912×7872 = 65:24 两张（15:29:42、15:33:22）；四张 JPG 都内嵌 MotionPhoto（实况/显影）；入口/滤镜轮正常、切后台回来不黑屏（15:33:21 `recreated HdrTransformTexturePreview textures on resume`）。
- **第二轮（XPAN 关，15:35:27 关）**：applied/request=stock、xpan_applied=off；unit 21575 B/3280dc06…、feature HP 67495/676669f2…；`check_xpan_variant --expect stock` 17/17；3×1 s 采样不变；LSPosed `on=false, xpan=false`、`MasterStockFilters: stock state: master filters not injected`、`xpan limits marker removed (default 63)`、XPAN gate closed、无 master vendor tag patch。专业 JPG 15:35:43 **3072×4096/24mm/DZ1.1429**；专业 RAW 15:35:51 **10,449,042 B 标准 DNG**；普通拍照 15:37:55 3072×4096/24mm/DZ1.1429。
- **回滚**：相机停 + 租约内 `master_x10.sh off` → applied=off、flag 置位、unit/feature 仍 stock/HP、**mode_data.db size/mtime/md5 全不变（20480 / 1796542532 / 79523984…）**；`enable` → applied=stock、flag 清除、同样不变。未调 restore.sh、未真写分区。XPAN 开关本身删库重建属既有行为（`xpan off: mode_data.db reset`），与回滚路径区分。
- **审查**：oil-code-review 独立子 Agent 结论 **PASS_WITH_NITS，无 Must Fix**——确认只改这一行、HEAD+补丁与工作树逐字节相同、Unlock25mp 未动、M1.0b 未回退、无 diag marker、APK/回滚哈希与设备一致，并用反汇编证明装机包就是修后源码（patch 行号 884→886、分支目标 0175→0181）。Should Fix 两条：① `payload/master_x10/xpan/` 仍未被 git 跟踪（存档时要 add，本轮按规定未舞台）；② 新 APK 含 634KB 未被引用的零区（增量打包，装/跑正常，归档前可 clean 重建）。Nits 四条含 phone.sh 装机记账未更新。见 [review/README.md](../artifacts/master-x10/round2b-fix/review/README.md)。
- **结论**：按 §十 通过标准，六项（专业 RAW 标准 DNG、XPAN 全部回归、XPAN 关回 stock、无大师身份、单最后写者、回滚可用）全部满足，**M1.0b 修复后通过**；不据此直接宣布进入 M1.1（阶段决定留 Zeku）。
- **提交**：`wt/master-x10` 上 `1237b4e`（M1.0b 脚本 + xpan payload）、`6bbf480`（force_super_raw 修复）；HANDOFF 在主树 `main` 单独提交。继承的 `Unlock25mp.java`（+39/−0）按约定原样保留、未提交。证据目录未入库（沿用既往约定）。
- **设备状态**：相机 7.006.120；大师关；XPAN 关；stock 挂载；相机已停；租约空闲；APK 867d5b78…（设备 base.apk 同哈希）；无诊断 marker；工作树 `wt/master-x10` 只剩继承的 `Unlock25mp.java` 未提交。

## 第 327 轮（12-06 15:56—16:35，真机）· 大师 X10 M1.1a 通过：master 配置候选封存未挂载，专业/XPAN 与 M1.0a/b 逐字节一致，master=true 记 not-enabled

- **任务**：按已定稿 [大师 X10 Pro Max 1:1 复刻方案](master-x10-pro-max-replica-plan.md) §5 M1.1a、§4.3、§8 **只做 M1.1a**：为未来大师拍照准备一份独立的 master 配置候选并封存——**不挂载、不启用大师、不写身份 tag**；证明 master=false 时 stock / 最小 XPAN 两态与 M1.0a/M1.0b 完全一致，master=true 被明确拒绝。不做 M1.1b，不新增 mode_data 的 master 行，不改 professional_case、RAW 路由、MAX、实况。
- **工作树**：`~/OmniCam-wt/master-x10`，分支 `wt/master-x10` @ `6bbf480`（`1949dbd` M1.0a + `1237b4e` M1.0b + `6bbf480` 修复），原基点 `1bd0a1b`。开工核对 status 只有继承的 `Unlock25mp.java` +39/−0（`34c8283a…`），**没有再 apply 继承补丁**；全程未 add/stash/reset/commit。
- **唯一变量与产物**：新增 `module/lafa_look/payload/master_x10/master/{oplus_camera_algo_switch_config, make_master_candidate.py, README.md}`。候选 **163,821 B / md5 `a4801915…` / sha256 `d023bcdb…`** = 设备当前挂载的 palette algo 配置（161,092 B / `b41f738d…`）+ 两个 `mode=master` 节；两个节的 entity 与 lafa `professional` **逐字段相同**（只把 `mode` 键换掉），预览用 `preview_rectify` 1440×1080（**不是**旧实验的 `preview_default`）。白名单 = `super_raw / raw2yuv / basic_tone / cfr / mfnr`（+ 原有 rectify/watermark/rotate_mirror/filter/upscale/face_info）；**不含** `hybridraw`（留 M3）、`dcg_fusion`/`mfll`（本机无此键）、`hdr_transform`/`turbo_hdr`/`mask_refine`、任何 RAW/MAX 门控（`hq_raw`/`jpg_max`/`super.raw.force`）、任何身份 tag / TAGS_15 / captureparam / preset.flags、任何 SAT 改动。相对 base 的 diff 只有 2 个 hunk、90 行。
- **为什么没有新增 `MasterX10Config.java`**（方案 §4.2 建议件）：候选是**打包产物**——需要在没有相机进程/挂载的条件下从 161 KB base 精确生成并离线逐字节复核（`--check`），脚本生成更合适；方案要撤掉的恰恰是 `MasterModeUnlock.patchAlgoSwitch` 的运行时硬编码补节，再加一个运行时写配置的 Java 类会走反方向；Java 侧只保留 `MasterX10Controller` 做门控。理由写进 `payload/master_x10/master/README.md` §4。
- **unit / feature 本阶段没有候选**：大师拍照与专业共用 `professional_mode`（本机/参考的 unit config 都只有视频侧 `master_video_mode`，无 still-photo master 注册），feature 表没有独立的大师 still-photo key（M0 §4.2 已核实）；M1.1a 又不许改 `professional_case`，所以 unit/feature 没有可封存的差异，`master_x10.sh` 也不引用该目录。逐项对照见 `round3-m11a/master-candidate.md`。
- **代码改动（全部在允许范围）**：
  - `bin/master_x10.sh`：四组合解析保留；新增 `mount_state()`（挂载只看 XPAN）、`master_enabled()`（恒 false）、`expected_applied()`（master 请求→`not-enabled`）、`candidate_mounted()/assert_candidate_not_mounted()`（verify 每轮断言候选未挂载）、`master-candidate` 只读子命令、`apply --request-master` 测试开关；`off` 改为回 M1.0b stock/xpan（旧 SAT 回滚退役，因第 324 轮 A/B 证明它会卡死专业 RAW）。
  - `MasterX10Controller.java`：新增 `masterEnabled()`（恒 false）、`masterRequested()`、`masterActive()`、`xpanActive()`、`masterFilterCarrier()`、`receipt()`；四组合可解析，但所有门控都得到「未启用」。
  - `MasterStockFilters.java`：在既有 stock 门控之后加一条 `masterFilterCarrier()` 门控（+7 行）——master 未启用不注入，XPAN 单开仍注入；stock 日志行保持不变。
  - `service.sh`：只改注释（最后写者逻辑零改动，diff 5 行全是 `#`）。
  - 未改：`MasterModeUnlock.java`、`SettingsActivity.kt`、`MasterCapMode*`、`preview_decision`、RAW 路由、`mode_data.db`、`xpan.sh`、XPAN 最小依赖、POP/GR/palette。
- **静态验收（上机之前）**：`validate_master_candidate.py` **21/21 PASS**（任务书 14 项 + 7 项补充：候选哈希/脚本常量/生成器可复现/base 未变/禁改文件未动/Unlock25mp +39−0/service.sh 只改注释/xpan.sh 未改）；`offline_checks.sh` **PASS**，含宿主机四组合模拟（`host_sim_prepare.py` 只替换 namespace 前导、其余逐字节相同）：master 请求不改变挂载、候选四态都 mounted=no。证据 `round3-m11a/static-validation.md`、`static-validation-raw.txt`、`offline-checks-raw.txt`。
- **构建/安装（各一次）**：`tools/wt.sh build master-x10` → `master-x10-6bbf480-dirty.apk` **1bfe9bb2… / 35,124,656 B**；模块 zip `lafa_look-m11a.zip` `ce274af3…`（未 ksud 刷）；租约内 `adb install -r` → Success → `force-stop` → 立刻 release；`push_m11a.sh` 把脚本/候选推进模块并逐项核对 sha256。设备 base.apk = 1bfe9bb2…；回滚包 867d5b78… / 6ce65dcc… 原样保留。
- **上机三状态（Zeku 配合开/关 XPAN）**：
  - **状态 1（大师关 + XPAN 关）**：applied=**stock**；unit `payload/master_x10/stock` `3280dc06…`/21575、feature HP `b4770215…`/67495（= M1.0a，逐字节）；候选 `mounted=no`；LSPosed `MasterMode: installed, on=false, xpan=false`、`MasterStockFilters: stock state: master filters not injected`、无 `patched N vendor tags`（无身份 tag）；入口截图底部「专业」。专业 JPG `IMG20261206162053.jpg` 4,828,980 B / 3072×4096 / 24mm / DZ1.1429 / fType3 / bkMode0；专业 RAW `IMG20261206162028.dng` 9,599,132 B 标准 DNG（DNG1.4、IFD0 compression 7 JPEG 预览、SubIFD 16bit CFA RGGB、black 64/white 1023、ColorMatrix + AsShotNeutral 在）——与 M1.0a（10,141,139 B）/ M1.0b（10,449,042 B）同构同层，大小差来自场景曝光。
  - **状态 2（大师关 + XPAN 开，Zeku 打开）**：applied=**xpan**；unit `payload/master_x10/xpan` `c4c0ceb2…`/21776、feature HP；`xpan.sh verify` 0；`xpan.log` 16:24:11 on → unit verified → mode_data reset。XPAN 21mm `IMG20261206162428.jpg` 11,549,676 B / **2912×7872（65:24）** / DZ1.0 / fType61 / bkMode28 / 内嵌 MotionPhoto（显影）；切后台 16:24:38 `XpanPort: recreated HdrTransformTexturePreview textures on resume` 未黑屏；专业 JPG（XPAN 开）`IMG20261206162447.jpg` 3072×4096/24mm/DZ1.1429/fType3 = 基线。LSPosed `on=false, xpan=true`、`patched 1 vendor tags, master version off (xpan-only, no identity tags)`、大师组 +6（既有）。
  - **状态 3（请求大师 → 被拒）**：用 `apply --request-master`（只影响脚本的「请求」判定，**不写设置、不写身份 tag**）→ 日志 `master: NOT ENABLED in M1.1a (candidate sealed …; no master_sat/alias fallback)`、request=`master` / **applied=`not-enabled`**、挂载一行没变、候选 mounted=no、模块设置 `master_mode_unlock=false` 未改；随后 `apply` 恢复 stock。UI：设置页「大师模式」开关 `[click,disabled]`「开发中，暂不开放」、相机「更多」面板 15 项**无「大师」**（`grep -c 大师`=0）、会话日志无身份 tag。
- **回滚验证**：`master_x10.sh off`（相机停、租约内）→ applied=off、flag 置位、unit/feature 不变、**mode_data.db 未重建**（20480 B / md5 `79523984…` / mtime 未变）、marker 未清、未调 `restore.sh`、候选文件保留；`enable` → applied=stock、verify ok。证据 `round3-m11a/after/rollback/`。
- **收尾**：Zeku 在设置页关回 XPAN；最终 applied=**stock**、master 关、XPAN 关；mode_data.db 重建后 20480 B / `79523984…`（与基线同内容）；相机已停、租约已还；本轮的设备临时文件（`/data/local/tmp/m11a-mode.db` 快照、`omnicam-m11a` staging）已删，无残留；crash buffer 无本时段相机条目、无 `SetupRequestData`/`RaiseSignalAbort`。
- **审查**：oil-code-review 独立子 Agent 结论 **PASS_WITH_NITS，无 Must Fix**——越界改动「无」（`MasterModeUnlock`/`SettingsActivity`/`MasterCapMode*`/`preview_decision`/`xpan.sh` 均未改，`Unlock25mp` +39/−0 原样）；隐性打开大师「无」（`master_enabled()` 恒 false、applied=not-enabled、无候选挂载、无身份 tag/TAGS_15/RAW·MAX 门控）；stock/xpan 与 M1.0b「等价」（HEAD 版与新版同跑 POP×HP×XPAN 8 组合，`unit-source`/`feature-source` 全 SAME；设备实测同哈希）。Nits 7 条，其中 ①`offline_checks.sh` 的 `py_compile` 会把 `__pycache__` 写进 payload 已修（加 `PYTHONPYCACHEPREFIX`，复跑 PASS、payload 无 pycache）、⑤mode_data 瞬时快照已加注、⑥审查报告已落盘；其余为文案/去重/文件膨胀（611 行，后续可把只读子命令拆出）。见 [round3-m11a/review/code-review.md](../artifacts/master-x10/round3-m11a/review/code-review.md)。
- **结论**：按 §十 与任务书通过标准，M1.1a **通过**：候选静态验收通过、master=false 两态与既有阶段逐字节一致、master=true 被明确拒绝（无入口/无角标/无 alias）、专业 JPG/RAW 基线不变、XPAN 不受影响、回滚可回到 M1.0b。**具备进入 M1.1b 的条件**（是否推进留 Zeku 决定）。未 commit，代码留在 `wt/master-x10` 工作树。
- **设备状态**：相机 7.006.120；大师关；XPAN 关；stock 挂载；相机已停；租约空闲；APK 1bfe9bb2…（设备 base.apk 同哈希）；无诊断 marker。

## 第 328 轮（12-06 16:43—17:2x，真机）· 大师 X10 M1.1b 通过：测试开关默认关，打开只写身份 2.0 + 挂 M1.1a 候选，入口「大师」、JPG 可拍；关闭回专业/XPAN，无残留

- **任务**：按已定稿方案 §5 M1.1b 只做「测试开关 + 身份 2.0 + M1.1a 候选挂载」：默认 false；打开后 requested=master、只写 `com.oplus.feature.master.mode.version=2.0`、挂 `payload/master_x10/master/` 候选；入口显示大师、能进、能拍 JPG；关闭后专业/XPAN 回 M1.0b、无大师角标/残留。不做 M1.2，不禁用/修改 RAW alias，不拍 RAW、不碰 MAX、不做风格 UI；不新增 mode_data master 行；不真写分区。
- **工作树**：`~/OmniCam-wt/master-x10`，分支 `wt/master-x10`；开工 HEAD `6bbf480`，实施期间另一窗口把 M1.1a 提交为 `e1dee9c`（不是本轮提交）。**M1.1b 代码已提交 `d86c5ea`（6 files，+512/−169）**；继承 `Unlock25mp.java` +39/−0（`34c8283a…`）仍未提交，未纳入本提交。
- **代码（6 文件：4 个 M1.1b + MF-1 批准的 service.sh/palette.sh）**：
  - `SettingsActivity.kt`：大师项去掉 `enabled=false`，改「大师模式（原生复刻实验）」；XPAN 开着时置灰；新增 `applyMasterModule`（开关落盘后轮询 prefs，再 `su` 调 `master_x10.sh apply`）。
  - `MasterX10Controller.java`：`masterEnabled=state==MASTER && !rollbackFlag && candidateReady`（163821 B + `mode: master`，2 秒缓存）；`masterActive=requested && enabled`；回滚标记 `files/jiege/master_x10_off`；master+xpan 拒绝；候选没挂时 fail-closed。
  - `MasterModeUnlock.java`：身份拆 `writeIdentity`（只写 KEY_VERSION=2.0）；`TAGS_15/hq.raw/force_super_raw` 各自 `LEGACY_*=false` 常量门控；哈苏/铭牌/风格 UI 只在 xpan-only 路径；`installRawSuper` 保留 raw→super_raw + master→professional，仅把安装门控改为 active 并加一次 raw_value 日志（M1.2 整套移除）。
  - `module/lafa_look/bin/master_x10.sh`：`master_enabled`（master-only+XPAN/POP 关+未回滚）；`apply_master` 挂候选；stock/xpan 撤自己的 ALGO 层；`applied=not-enabled`；`off` 置相机侧回滚标记、`enable` 清除；verify 断言候选挂载状态。
  - `service.sh` / `palette.sh`（MF-1 批准修复）：`service.sh` 在启动 palette 块后与守护循环两处 `palette_apply` 后各补一次 `master_x10_apply`；`palette.sh` 在 master enabled 时跳过 algo bind。
  - 未改：`MasterStockFilters.java`、`ModuleSettings.java`、`xpan.sh`、`MasterCapMode*`、algo/preview_decision、RAW 路由、mode_data.db、POP/GR LMT/palette 的其它内容、候选。
- **静态验收**：`validate_m11b.py` **57/57 PASS**（候选哈希/两个 master 节唯一/无 hybridraw·dcg·mfll/无 hq.raw·jpg.max·super.raw.force/无 TAGS_15·SAT·parallel·captureparam·preset/候选无身份 tag/无 2.1/身份只写 2.0/LEGACY 门控/rawSuper 未改/默认 false/设置页/脚本/范围/漂移）；`git diff --check` OK、`sh -n` OK；候选 163821 B / `a4801915…` / `d023bcdb…` 未变。证据 `round4-m11b/static-validation.md`。
- **构建/安装**：唯一一次 `tools/wt.sh build master-x10` → `master-x10-e1dee9c-dirty.apk` `5afe6cd8…` / 35,130,452 B；模块 zip `lafa_look-m11b.zip` `674b4bfc…` / 276,782,880 B（存档未刷；打包迭代已修 `xpan.sh`/`palette.sh` 覆盖，zip 内 master_x10 `d3a4accf…`/palette `da1febde…`/service `f3d8843e…`）。租约内 `adb install -r` Success → force-stop → release；设备脚本 `d3a4accf…`/`da1febde…`/`f3d8843e…` push 到模块，候选 `d023bcdb…` 未变；APK 未变无需重装。
- **状态 A（默认关）**：master=false/xpan=false；applied=stock；候选未挂；unit `3280dc06…`/21575、feature HP `b4770215…`/67495、algo palette `bcb546da…`/161092；无身份 tag；专业入口。
- **状态 B（Zeku 打开开关）**：master=true/xpan=false；applied=**master**；候选 mounted=yes `a4801915…`/163821；unit/feature 仍 stock/HP；LSPosed **patched identity only: …=2.0 (M1.1b; tags15=false, hq.raw=false, force_super_raw=false)**；入口截图「大师 ×」、Auto/Pro、JPG；JPG `IMG20261206170723.jpg` 3,905,970 B / 3072×4096 / 24mm / DZ1.1429 / fType3 / bkMode0 / algo 74,45,16,19；可解码、无白片偏粉/卡死；3 秒三次采样 requested/applied/候选/unit/feature 全同。
- **JPG 实际路由（如实记录，不宣称原生链）**：capmode 只读探针 `getApsModeName: professional_mode id=0 -> professional`；`BaseMode.la() -> none`；fType/algo 与 M1.0a/b 专业 JPG 同层 → **仍是 professional 旧路**；本阶段允许，M1.2 才整套禁用 rawSuper 并验 master capmode。rawSuper hook 已安装（日志 M1.2 removal item），本阶段未拍 RAW、未改路由。大师 LMT 6/6 `master64_luma`（既有显示域修正）；`MasterStockFilters` +6（既有载体）；风格 UI 未打开。
- **状态 C（Zeku 关闭 + 专业 JPG/RAW）**：master=false/xpan=false；applied=**stock**；候选 mounted=no；algo 回 palette `bcb546da…`/161092；LSPosed `master_requested=false/master_active=false/candidate=absent`；LMT stock 6/6；无 `master_mode`/`master_x10_off` marker。专业 JPG `IMG20261206171233.jpg` 3,928,245 B / fType3 / algo 同层；MakerNote 键与 M1.0a 基线完全一致、无 master/水印/铭牌字段；专业 RAW `IMG20261206171237.dng` 8,672,340 B 标准 DNG 1.4（CFA RGGB 16bit、ColorMatrix+AsShotNeutral），与 M1.0a/b 同构；相册无大师角标。
- **XPAN 回归**：Zeku 开 XPAN 拍 `IMG20261206171500.jpg` 12,036,902 B / 2912×7872（65:24）/ 21mm / fType61 / bkMode28 / MotionPhoto；关 XPAN 后 unit 回 stock（`xpan.log`）；M1.0b 变体 `c4c0ceb2…`/21776 未变，`xpan.sh` `3b8277…` 未改；开态 mountinfo 未单独抓（`xpan.log` 被 off 覆盖），以 65:24 成片 + 未改脚本/变体为证；不展开全焦段。
- **回滚**：相机停 + 租约内 `master_x10.sh off` → applied=off、config+相机侧标记 present、候选撤、unit 仍 stock、mode_data 未重建（`79523984…`）；`enable` → 两标记 absent、applied=stock、verify ok；未调 restore.sh、未真写分区。
- **mode_data**：大师开/关本身未重建（17:12 仍 20480 B/mtime 16:27/`79523984…`）；之后 XPAN 开关按既有行为 reset（17:15，内容同 md5），不是大师阶段改动；库里 mode_info 22 行，只有 professional(4)/masterVideo(36)，无新增 master still 行。
- **审查**：oil-code-review 独立子审查 **PASS（Must Fix 0；MF-1/MF-2 已关闭）**。首审发现 MF-1（palette 顺序 + bind-on-bind 源泄漏 + applied 回执），按 Zeku 批准修复：`service.sh` 三处 palette 后 `master_x10_apply`；`palette.sh` master enabled 时跳过 algo bind；`master_x10.sh` `clear_src`/`algo-owner`/`restore_palette_algo`/status 警告。boot #1 失败（源路径被 palette 覆盖 161092，check_source 拒绝）→ boot #2 成功（候选 mounted、入口大师、palette 日志 skip、身份 only 2.0）；master 关恢复 palette algo `bcb546…`。复审发现 MF-2（最终 zip 漏 palette.sh），已修（`674b4bfc…` 内 `da1febde…`）并由复审者解包复核。静态 **57/57**。8 Should Fix / 3 Nit 非阻塞（S3/S7/S8 建议 M1.2 前看）；详见 [subagent-review.md](../artifacts/master-x10/round4-m11b/review/subagent-review.md)。
- **结论**：M1.1b **通过**：默认关闭、打开只写 2.0 + 挂候选、入口大师、JPG 可拍；MF-1 已修并 boot #2 验证；关闭回专业/XPAN、algo 回 palette、无残留；回滚通过；MF-2 打包已关闭；独立复审 PASS。**代码已提交 `wt/master-x10` @ `d86c5ea`（6 files，+512/−169；继承 Unlock25mp 未提交；`e1dee9c` 是另一窗口 M1.1a）。具备进入 M1.2 的条件**（M1.2 前建议看复审的 S3/S7/S8）。
- **设备状态**：相机 7.006.120；大师关；XPAN 关；stock 挂载；相机已停；租约空闲；APK `5afe6cd8…`（设备 base.apk 同哈希）；无诊断 marker。
- **证据**：[round4-m11b/README.md](../artifacts/master-x10/round4-m11b/README.md)。

## 第 329 轮（12-06 18:00—19:10，真机）· 大师 X10 M1.2 未通过/阻塞：两层 rawSuper 已整套删除，SDK 原生仍判 professional（无 master 节点）；已回滚 M1.1b

- **任务**：按已定稿方案只做 M1.2：大师开启（master=true, xpan=false）时整套禁用旧 alias（`BaseMode.la()` raw→super_raw + `ApsDataConvert.getApsModeName` master→professional），验证大师 JPG 仍可拍、APS 是否拿到 master；不拍 RAW、不碰 MAX、不改候选/配置、不做风格 UI；不新增 mode_data 行、不真写分区。
- **工作树**：`~/OmniCam-wt/master-x10` @ `d86c5ea`（分支 wt/master-x10）；开工 status 只有继承 `Unlock25mp.java`（`34c8283a…`，+39/−0），全程未 add/stash/reset/commit。本轮改动 2 files（+130/−99），**未提交**。
- **alias 全量盘点**（[alias-inventory.md](../artifacts/master-x10/round5-m12/alias-inventory.md)）：A1 `MasterModeUnlock.installRawSuper`（`la()` raw→super_raw）、A2 `installApsModeName`（master→professional）为整套删除对象；B1 `MasterCapModeAlias`（marker `master_capmode_alias`）、B2 `MasterCapModeConfig`、B3 `MasterCapModeForce`（3 marker）保留文件、默认关。设备上 `master_raw_super` 与 3 个 alias marker **全部不存在**，无需清理。SDK 判定（`symbols_work/sdk_txt.txt` 262990–263500、463760–463930）：`isSupportMasterModeV1` 只在 `master.mode.version` 精确 1.1/2.1 为真，其后才看 `KEY_SUPPORT_MASTER_MODE_APS_PARALLEL`。
- **代码**：删除 `installRawSuper`/`installApsModeName`/`rawSuper()` 与三个日志去重字段；安装时记录 `M1.2: rawSuper disabled … (capmode not asserted here; see probe)`；新增默认关只读探针 `master_x10_probe`（记录 la()/getApsModeName，验收后删）；`MasterX10Controller` 新增 `nativeMasterJpg()`、`aliasFallbackAllowed()`（恒 false），启用条件不变（master-only+候选+未回滚）。未改候选、unit/feature、脚本、ModuleEntry、MasterStockFilters、身份写入（仍只写 2.0）。
- **静态/构建/审查**：`validate_m12.py` **38/38 PASS**；APK `master-x10-d86c5ea-dirty.apk` 35,130,432 B / sha `cf1d8d2e…`（dex 断言 alias 方法 0 次、探针在）；独立子审查 **PASS_WITH_NITS，无 Must Fix**，SF-1/SF-2/N-1 已修并复审关闭。详见 [round5-m12/](../artifacts/master-x10/round5-m12/README.md)。
- **上机（探针包，19:05—19:06）**：master=true/xpan=false、applied=**master**、候选 `a4801915…`/163821 **mounted=yes**；身份 `patched identity only …=2.0`；**关键实测**：`probe M1.2: master BaseMode.la() -> none`、`probe M1.2: getApsModeName(professional_mode, 0) -> professional`；两张 JPG `IMG20261206190616.jpg` 4,090,707 B / `IMG20261206190622.jpg` 4,087,472 B，3072×4096 / 24mm / DZ1.1429 / fType3 / bkMode0 / algo 74,45,16,19，完整解码、无白片偏粉、无 abort；截图 `after/master-jpg/master-on-screen.png`（底部「大师 ×」、JPG、Auto/Pro）。
- **根因（不是 alias 的问题）**：version=2.0 不在 V1 集合（1.1/2.1），`parallel.support=false`、`professionalFull=false` → SDK 原生返回 professional；被删的两个 hook 在 2.0 下本来就没触发（M1.1b 同样实测）。删 alias 只是不再掩盖失败，不会把 professional 变成 master。
- **§九 止损与回滚**：命中「getApsModeName 仍 professional / captureMode 仍 professional / 无原生 master 节点」→ 停。Zeku 关大师 → 删探针 marker 与残留 `master_mode` → 租约内装回 M1.1b `5afe6cd8…`（设备 base.apk 同哈希）→ force-stop → release。`applied=stock`、unit/feature 回 stock/HP、候选未挂；mode_data 未重建；未调 restore.sh。详见 [after/rollback.md](../artifacts/master-x10/round5-m12/after/rollback.md)。
- **回归（19:09—19:10）**：专业 JPG 4,064,473 B / 3072×4096 / 24mm / fType3（与 M1.0a/b 同层）；普通拍照 4416×5888 / fType77（`unlock_25mp=true` 的既有 25MP）；XPAN 13,982,862 B / 3212×9772 / 21mm / **MotionPhoto=6**；GR 1,513,753 B / 2732×4096 / 28mm；POP 入口不在记 N/A；无闪退/HAL abort。详见 [after/regression/README.md](../artifacts/master-x10/round5-m12/after/regression/README.md)。
- **附带：XPAN 显影实况「失效」= HEIF 不兼容（非本阶段代码）**：相机 MMKV `pref_heif_format_key=on`、`pref_photo_codec_click_key=HEIF`；XPAN 出 HEIC（18:59 `IMG...185957.heic` 无 MotionPhoto），模块 `XpanLivePhoto.isXpanJpeg()` 只认 JPEG → 跳过。切回 JPEG 后 19:03 `IMG...190328.jpg`（15,169,778 B）恢复 **MotionPhoto=6**，Zeku 实测确认。详见 [after/xpan-live-diag/README.md](../artifacts/master-x10/round5-m12/after/xpan-live-diag/README.md)。
- **结论**：**M1.2 未通过/阻塞**。代码侧「整套禁用 rawSuper 且无 alias fallback」成立，但不满足「APS 拿到 master / 有原生 master 节点」。缺的是配置二选一：`master.mode.version`→2.1（M2.0 变量，需带 `jpg.max.support=0` 保护位）或只写 `master.mode.aps.parallel.support=1`（2.0 下即可，变量更小）。需 Zeku 拍板另开受控阶段；**不进入 M2**，不在本阶段硬补。
- **设备状态**：相机 7.006.120；大师关；XPAN 开（回归后保持）；applied=xpan；相机已停；租约空闲；APK `5afe6cd8…`（设备同哈希）；无诊断/alias marker；工作树 2 个 M1.2 文件 + 继承 Unlock25mp 未提交。
- **证据**：[round5-m12/README.md](../artifacts/master-x10/round5-m12/README.md)、[alias-inventory.md](../artifacts/master-x10/round5-m12/alias-inventory.md)、[after/master-jpg/](../artifacts/master-x10/round5-m12/after/master-jpg/)、[after/regression/](../artifacts/master-x10/round5-m12/after/regression/)、[after/xpan-live-diag/](../artifacts/master-x10/round5-m12/after/xpan-live-diag/)、[review/](../artifacts/master-x10/round5-m12/review/)。

## 第 330 轮（12-06 19:22—20:45，真机）· 大师 X10 M1.2a 未通过：2.1 + jpg.max=0 生效、APS 拿到 master，但决策节点 ALGO_NONE（无原生 master 节点）；已回滚 M1.1b

- **任务**：按已定稿方案只做 M1.2a：把大师身份 `com.oplus.feature.master.mode.version` 从 2.0 改成精确 2.1，同处写 `com.oplus.feature.master.jpg.max.support=0` 作 JPG MAX 保护位；保留 M1.2 的 alias 整套删除；不写 parallel.support、不写 hq.raw/super_raw/TAGS_15；不改候选/unit/feature/algo/preview_decision/mode_data；不写分区；不进入 M2。
- **工作树**：`~/OmniCam-wt/master-x10`，分支 `wt/master-x10` @ `d86c5ea`；开工仅 M1.2 两文件 + 继承 `Unlock25mp.java` +39/−0（`34c8283a…`）；全程未 add/stash/reset/commit。本轮最终源码仍是 3 个未提交文件。
- **唯一变量与代码**（只 2 个文件）：
  - `MasterModeUnlock.java`：`VERSION 2.0→2.1`；新增 `KEY_JPG_MAX`；active 分支新增 `writeJpgMaxGuard()`（`putTag(..., "0", true)`，Byte/1/0）；身份日志写明 `version=2.1 + jpg.max.support=0`；M1.2 的 alias 删除不变；临时只读探针先加（marker `master_x10_probe`，记录 la()/getApsModeName/isMasterModeSupportJpegMax）后从最终源码删除。
  - `MasterX10Controller.java`：文档/回执改 M1.2a；`nativeMasterJpg()`、`aliasFallbackAllowed()=false`（fail-closed）不变。
  - 未改：候选 `a4801915…`/`d023bcdb…`、unit/feature/algo/preview_decision、`master_x10.sh`/service/palette/xpan、ModuleEntry、MasterStockFilters、MasterCapMode*、TAGS_15/hq.raw/force_super_raw/风格 UI、mode_data、Unlock25mp。
- **静态/构建**：`validate_m12a.py` 探针包 **59/59 PASS**、最终源码（删探针）**57/57 PASS**；`git diff --check` 干净、`bash -n` 4 脚本 OK、候选生成器 `--check` 可复现。探针包 APK `55bf512e…` / 35,131,340 B；dex 断言 `installRawSuper=0`/`installApsModeName=0`、`VERSION="2.1"`、`KEY_JPG_MAX` 正确、`writeJpgMaxGuard` 调 `putTag(key,"0",true)`。因验收未过，未构建「无探针 M1.2a 最终包」。
- **上机 A（门控，Zeku 开大师）**：master=true/xpan=false、applied=master、候选 mounted；LSPosed `patched identity only … version=2.1 + jpg.max.support=0`（tags15/hq.raw/force_super_raw=false）；`getConfigValue version Float -> 2.1`、`isSupportMasterModeV1: true`、`getApsModeName(professional_mode,0) -> master`、`BaseMode.la() -> none`；APS `captureMode: 33` + `capture_mode=master`。**没有** professional alias / SUPER_RAW。
- **上机 B（两张 JPG + 节点）**：默认 JPG/Auto 两张 `IMG20261206200650/51.jpg` 3,686,991 / 3,684,053 B、3072×4096、24mm、ISO160、fType1、bkMode0、algo 78,45,16,19，完整解码、无白片偏粉；为抓节点补拍 20:17:46（+20:11 旁证）。实时 logcat：`doProcessImages … captureMode: 33, case_algo_name: ALGO_NONE, featureType: 1, bracketMode: 0, found algo: 78 basic_tone/45 cfr/16 rotate/19 upscale`。**没有任何 ALGO_HYBRIDRAW_MASTER_* 节点**；`sensorMode` 未在该段日志出现，如实记“未取得”。
- **失败根因（配置，不是路由）**：本机没有无条件认 master 的节点；`ALGO_HYBRIDRAW_MASTER_MODE`（decision config:3692）要 `turboRawNightLimiter` 或手动曝光/ISO，`ALGO_HYBRIDRAW_MFNR`（:1749）还要 `turboRawBurstCaptureNums >= threshold`；本次 Auto/ISO160/单帧两个附加条件都没满足。且 MASTER_MODE 的 algoList 是 `APS_ALGO_HYBRIDRAW`，M1.1a 候选 master 捕获节没有 `aps_algo_hybridraw`。两处缺口都在配置层，按 §7.B 停，未在本阶段改 candidate。详见 `round5b-m12a/after/node-gap.md`。
- **上机 C（JPG MAX 保护）**：版本 2.1 下格式菜单只有 JPG/RAW，无 JPG MAX（截图 + UI XML）；身份补丁写入 `jpg.max.support=0`。直接 `isMasterModeSupportJpegMax()` 打点因探针只用 `classLoader`、没回退 parent loader 而未命中（installed 2/3）；以字节码门控 + 菜单实际结果 + 历史同机 A/B 作证据。
- **上机 D（2.1 UI）**：入口仍「大师 ×」、Auto/Pro、0.6/0.9/1/2/2.7/3 焦段、JPG、右上菜单；**没有**新版效果栏/参数项；无黑屏/崩溃/布局异常。截图 + UI XML 留档，只记录不修 UI。
- **回归 E（关大师后）**：`applied=stock`；专业 JPG 3,906,099 B/fType3/algo 74,45,16,19；专业 RAW 8,564,148 B 标准 DNG1.4（16bit CFA RGGB、ColorMatrix+AsShotNeutral）；普通拍照 fType60；GR 2732×4096/28mm；XPAN 3212×9772/MotionPhoto 在；POP 入口不在 N/A；无相机闪退/HAL abort。仅 20:11:43 一条非相机 PID 的 libc FORTIFY 日志（无 tombstone/dropbox/exit-info），如实记录。
- **回滚**：删两个 probe marker → 租约内装回 M1.1b `5afe6cd8…` → force-stop → release；20:39 设备 base.apk = `5afe6cd8…`，`applied=xpan`（XPAN 按 Zeku 实际保持开）、候选未挂、unit xpan、feature HP、未调 restore.sh、未写分区；`mode_data` 20480 B——master 开时是 `79523984…`（与 M1.2 同值），20:27 回 XPAN 后按既有行为 reset 回 `5f118d28…`，**回滚本身未重建**、最终 md5 与起点相同。20:39:42 开相机确认 M1.1b `version=2.0`、无探针安装行，随后 force-stop。20:40–21:30 USB 断开；21:30 重新连上后只读复核（`after/rollback/state-final.log`）：APK/挂载/设置/mode_data/crash 均与 20:39 一致，期间未改配置。
- **审查**：oil-code-review 独立子 Agent **PASS（代码改动），Must Fix=0**（自己重跑 57/57、重建探针/最终源码比对差异仅探针、核候选哈希与回滚快照）。5 条 Should Fix 全是证据/文档口径，已修：mode_data 中间态、node-gap「唯一节点」措辞、JPG MAX 未直接读值的原因、跨组件 2.0 文案（`master_x10.sh` status、`ModuleSettings:183`、`ModuleEntry:363`，本轮禁改待同步）、2.1 第三处消费者（27c6ec）待枚举。详见 `round5b-m12a/review/subagent-review.md`。
- **结论**：**M1.2a 未通过**：身份 2.1、JPG MAX 保护、getApsModeName=master、APS captureMode=master 全部成立；但原生 master 决策节点缺位（ALGO_NONE），不满足 §8 的「本机原生 master 节点命中」。**M1 仍未完成**；下一步回到配置阶段（补 `aps_algo_hybridraw` + 明确 Auto/夜景条件），不恢复 alias、不进入 M2。未 commit。
- **设备状态**：相机 7.006.120；大师关；XPAN 开；applied=xpan；M1.1b APK `5afe6cd8…`；相机已停、租约空闲；无 probe/alias marker。
- **证据**：[round5b-m12a/README.md](../artifacts/master-x10/round5b-m12a/README.md)、[after/master-on/](../artifacts/master-x10/round5b-m12a/after/master-on/)、[node-gap.md](../artifacts/master-x10/round5b-m12a/after/node-gap.md)、[after/regression/](../artifacts/master-x10/round5b-m12a/after/regression/)、[after/rollback.md](../artifacts/master-x10/round5b-m12a/after/rollback.md)、[review/subagent-review.md](../artifacts/master-x10/round5b-m12a/review/subagent-review.md)。

## 第 331 轮（12-06 21:42—23:3x，真机）· 大师 X10 M1.2b 未通过：补 aps_algo_hybridraw 后原生节点确实命中并执行，但成片纯灰/全白且每拍触发 HAL abort（APSRefFrameProcessor 非法 free），已回滚 M1.1b

- **任务**：按任务书只做 M1.2b：给 master **捕获**节补 `aps_algo_hybridraw`（唯一配置变量），用大师 **Pro 手动 ISO/曝光** 让本机 `ALGO_HYBRIDRAW_MASTER_MODE` 条件成立，验证节点被选中、`APS_ALGO_HYBRIDRAW` 真正执行、JPG 可解码且不是 alias/单帧。不设计 Auto 节点、不改 `preview_decision` 条件、不动 2.1/jpg.max=0/alias、不写分区、不进入 M1.2c/M2。
- **工作树**：`~/OmniCam-wt/master-x10`，分支 `wt/master-x10` @ `d86c5ea`；开工即 M1.2+M1.2a 两文件 + 继承 `Unlock25mp.java` +39/−0（`34c8283a…`）；本轮新增改动 = 生成器、候选、候选 README、`master_x10.sh` 常量、`MasterX10Controller.ALGO_SIZE`。共 7 个未提交文件，全程未 add/stash/reset/commit。
- **改动（只 1 个算法、1 处）**：
  - `make_master_candidate.py`：新增 `MASTER_CAPTURE_ADDITIONS=("aps_algo_hybridraw",)`，只写 master 捕获 `entity id 0`；校验从「逐字节等于 professional」改成「逐字段等于 professional + 唯一允许的 extra=1」，并断言 master 节内 hybridraw 恰好 1 次；节级禁列表去掉 hybridraw、保留 dcg_fusion/mfll/hdr_transform/turbo_hdr/mask_refine。
  - 新候选 **163,866 B / md5 `876c1063c9252425a594d83d8484493c` / sha256 `1f43052b076951bf53a4c93d7a220c0b50bd69ef5418af39f386602d74edaa19`**（旧 163,821 / `a4801915…` / `d023bcdb…`）；文本 diff **只有 1 删 2 增**（`aps_algo_mfnr` 补逗号 + 新增 `aps_algo_hybridraw: 1`）。
  - 同步：`master_x10.sh` 的 SIZE/MD5/SHA、`MasterX10Controller.ALGO_SIZE=163866L`。
  - 未改：`MasterModeUnlock`（2.1 + jpg.max=0 + alias 删除原样）、preview_decision、unit/feature、RAW/MAX、xpan/stock、SettingsActivity、mode_data。
- **静态**：`validate_m12b.py` **47/47 PASS**（候选哈希、diff 只有那 1 行、master 节只多一个键、无 dcg/mfll/hdr、无身份/RAW/MAX/TAGS_15 串、生成器 `--check` 与复跑逐字节一致、脚本/控制器常量同步、7 个允许文件、preview_decision 未改、HEAD 未动、Unlock25mp 未漂移、`bash -n`、无分区写操作）。证据 `round6-m12b/README.md`、`static-validation-raw.txt`。
- **构建/装机**：`tools/wt.sh build master-x10` → `master-x10-d86c5ea-dirty.apk` **35,128,448 B / `3f8f3ff3431335519351dd8b1a1e1705a809491001eee819ea98506dfacf08f6`**，**无探针**（dex：`installRawSuper=0`、`master_x10_probe=0`、`ALGO_SIZE=163866`）；租约内装第 1 次 + push 新候选/脚本，逐项核哈希通过（候选 `1f43052b…`、脚本 `92d12f51…`、base.apk `3f8f3ff3…`）。
- **上机 A（Auto）**：master=true/xpan=false、applied=master、候选 mounted；`patched identity only … 2.1 + jpg.max.support=0`；`doProcessImages captureMode: 33, case_algo_name: ALGO_HYBRIDRAW_MASTER_MODE, featureType: 61, frameNum: 12, found algo: 69 aps_algo_hybridraw + 78/45/16/19`。**首次命中原生 master 节点**，但成片 6.28 MB 严重过曝灰雾（mean 200.8，极值到 255）；22:13:32 相机崩（tombstone_11）。
- **上机 B/C（Pro 手动 ISO 800）**：`iso_value_from_app=800`（手动值确实进 paramsHolder），3/3 命中 `ALGO_HYBRIDRAW_MASTER_MODE`，`aps_algo_hybridraw` 执行；但 4 次快门 = 1 张没落盘 + 3 张**纯灰白片**（RGB 三通道均值完全相同 219.6/219.6/219.6、stddev 8.8、极值 194–233）；22:47:50、22:50:53 再崩两次（tombstone_12/13）。
- **崩溃根因（决定性）**：三份 tombstone 一致——`tid=RefFrameProc`、`signal 6 SIGABRT`、`Abort message: 'Invalid address 0x… passed to free: value not allocated'`，栈为 `libAlgoInterface.so rtoyRefProcess` → `libAlgoProcess.so APSRefFrameProcessor::doProcess/workingThread`。即 **HybridRAW 2EXP 参考帧合并在本机 HAL 内踩坏堆**，一拍一崩；与历史 W12「master 走 HybridRAW 不通」是同一堵墙，不是配置写错。
- **止损**：按 §8.3「provider abort / RaiseSignalAbort + 白片 + 0B」封档，不追加 `dcg_fusion/mfll/hdr_transform`、不改节点条件、不进入 M1.2c。Zeku 关大师 → 租约内装回 M1.1b `5afe6cd8…` + 恢复老候选 `d023bcdb…`（163,821）+ 老脚本 `d3a4accf…` → force-stop → release。
- **回滚后状态**：`master=off xpan=off → stock`；unit stock `3280dc06…` / feature HP `b4770215…`；候选 mounted=no；marker 只剩 `master_applied`（`master_mode` 已随 active=false 删除）；`mode_data` 20480 B / `79523984…`（本轮开始时是 `5f118d28…`，变化来自相机自身在 master/XPAN 切换时的重建，非代码写入）；已核对 `mode_info` **22 行、只有 professional(4)/masterVideo(36)、无新增 master 行**。未调 `restore.sh`、未写分区。
- **回归**：Zeku 要求先写 HANDOFF，专业 JPG/RAW、普通、GR、XPAN、POP 的烟测**本轮尚未做**，待补（见 `round6-m12b/after/regression/`）。
- **审查**：见 `round6-m12b/review/`（独立只读审查，本轮以配置产物为主）。
- **结论**：**M1.2b 未通过**。要证明的两件事（配置白名单补齐后节点能选中、算法能执行）**都成立**；但成片不可用且触发 HAL abort，不满足「两张 JPG 可解码且可用、无白片/无 HAL abort」。**M1 仍未完成**；原生 master JPG 这条路在本机固件上被 HybridRAW 合并链堵死。未 commit。
- **下一步（需 Zeku 拍板）**：① 不再往 master 捕获节加 dcg/mfll/hdr 等算法（崩点在 HAL，不在白名单）；② 若坚持原生 master JPG，只剩「让 master 走非 HybridRAW 的原生节点（如 ALGO_MFNR 的 master 分支）」，已非 1:1，需重新评估；③ 或按 §8.3 把「大师原生 JPG」标为受固件限制，转回 M1 其它子项（实况/焦段/辅助），RAW/MAX 维持封档。
- **设备状态**：相机 7.006.120；大师关；XPAN 关；applied=stock；M1.1b APK `5afe6cd8…`；相机已停、租约空闲；无 probe/alias marker。
- **证据**：[round6-m12b/README.md](../artifacts/master-x10/round6-m12b/README.md)、[after/crash-summary.md](../artifacts/master-x10/round6-m12b/after/crash-summary.md)、[after/master-on/](../artifacts/master-x10/round6-m12b/after/master-on/)、[after/manual-jpg/](../artifacts/master-x10/round6-m12b/after/manual-jpg/)、[after/rollback.md](../artifacts/master-x10/round6-m12b/after/rollback.md)、[static-validation-raw.txt](../artifacts/master-x10/round6-m12b/static-validation-raw.txt)。

## 第 332 轮（12-06 23:49—12-07 00:46，只读离线审计）· 大师 X10 M1.2b 原生失败判定 **D（本机 HAL/Pipeline 不具备）**；建议封档 1:1 原生链

- **任务**：M1.2-native-audit —— 只读、离线核查 M1.2b 的原生失败（每拍后 SIGABRT + 灰白片），判断还有没有安全可行的继续路径。边界：不改代码/不编译/不安装/不开相机/不动配置挂载/不写分区/不 commit；**审计时设备离线**（`adb devices` 空），未做任何 adb 写操作。
- **输入**：round6-m12b 全套证据（三张 tombstone、decision/addFrameBuff 日志、samples/flatness、master-on/rollback 快照）、计划书 M1.2/§8.3/§9、HANDOFF 329–331、历史 11-11 exp33 / 11-12 capmode33 成功 / 12-01 rear_normal 2EXP / 12-04 XPAN hybridraw、仓库库副本与 X10 ROM。原生函数级由独立子 Agent（juexiesubscribe / DeepSeek-Flash-1017 / reasoning=max）串行 REA + 有界反汇编完成，REA 已 close_binary。
- **观测（决定性）**：
  1. 三张 tombstone 同栈同偏移：13 帧、`#03 waitInflightResultCompleted+1452`、`#08 rtoyRefProcess+300`、`#09 APSRefFrameProcessor::doProcess+3420`；libAlgoProcess `36e4ff86…` / libAlgoInterface `ec79188d…` 三张一致；free 指针 0x74dbf13440 / 0x73ca78e880 / 0x74dac99f80 均在 `[anon:libc_malloc]`、16B 对齐、三张不同。
  2. 指令级：`0x643de8 = bl APSMemTrace::Native::free(x19,…)`，x19 = 结果表节点 `+0x38`（per-frame `camera_metadata*`）；先 `getGammaFromOfflineMetadata` 再 free（源码行 0x57d）；包装函数尾调用 `free@plt`，故 tombstone 无其帧。
  3. 两条独立非法 free 机制（结构上均成立，静态无法判定本次是哪条）：① `waitOfflineResultCompleted`(行0x557) 与 `waitInflightResultCompleted`(行0x57d) **共用同一张 `this+0x128` 结果表、free 同一 `node+0x38`**，free 后不 erase/不清零，表析构不兜底；B2Y HDR 专用注册入口 `initOfflineRequestByB2YHDR`(0x63ef90) 同时写 offline vector 与 inflight list（double free 触发条件，推断）。② `convertFromAidl`(0x633644) **不分配**，只把 AIDL `vector.begin()` 当 metadata 交出；三个写入分支里两个存借用指针，再 free 同样非法。`waitCaptureResultCompleted` 先 waitOffline(15 s) 再 waitInflight(10 s)，与“拍后 15–30 s 崩”自洽。
  4. 库身份：崩溃进程 `libAlgoProcess` = stock 7,275,960 B（palette 不替换）；`libAlgoInterface` = palette 补丁版（maps 有 X9/X10 BasicTone；shim 仅 0x1000+0x2000 B），但 stock↔palette 只有 **9 段/36 B** 在 .text（6 处跳 cave + 3 处 NOP）、2 B 改段头（.text +0xC00 映射 cave）、2166 B 是 cave；`rtoyRefProcess`（936 B）**区间 0 字节差异**。`libOPAlgoCamHybridRaw` = stock `4d4b6903…` 且已 mmap。
  5. 请求/流契约在可观测层匹配：captureMode 33、featureType 61、frameNum 12、algo 69、4096×3072、captureStreamNumber 2、decisionFormat 37，与 12-01 成功 2EXP 对照同型；master 白名单缺 `aps_algo_hdr_transform`（84，决策链对 MASTER 要求），但 11-11 含 84 仍常数场，且 HAL 报 `get master pipeline null` / `hybrid.raw.param is null` / `imageBuffer is nullptr`。**补 84 不能修掉 abort**（free 逻辑与节点无关）。
  6. 同机可工作对照：rear_normal `ALGO_HYBRIDRAW_DAYTIME_2DOL`（12-01，有输出）、XPAN `ALGO_HYBRIDRAW_MASTER_HQRAW/NIGHT`（12-04，真 50MP）、master `ALGO_NONE`（11-12，正常 SDR JPG）；**没有** master capmode 33 + HybridRAW 的成功记录。
- **判定**：**D（本机 HAL/Pipeline 不具备）**。不是 A（请求/流对齐；84 不足以解释，且与 free 无关）；不是 B（free 代码/崩溃函数均 stock；palette 在挂时同机 HybridRAW 有成功对照；palette 补丁不触崩溃链）；C 是技术残留（需整套 HAL/offline camera 移植，X10 库不同源不可替换），风险越过 B1。
- **结论/建议**：**不建议继续 1:1 原生链**；按 §8.3 封档（版本回 2.0、保持 `jpg.max=0`、不追加 dcg/mfll/hdr、不恢复 alias、不再用白片/abort 样本碰运气）。M1 其它子项（实况/焦段/辅助）可继续；RAW/MAX 维持封档。**不提出下一步实验**；若 Zeku 坚持最后一次单变量确认，唯一有依据的是 master 捕获节只加 84（需重建 APK 同步 ALGO_SIZE；不能修 abort，最多验证灰白半；11-11 已反证；不推荐）。
- **系统分区**：没有证据表明写分区能修复 invalid free/常数场；bind mount 足够；继续不写分区。
- **设备状态**：本轮未动设备（审计时 adb 离线）；按第 331 轮收工状态：相机 7.006.120、大师关、XPAN 关、applied=stock、M1.1b APK `5afe6cd8…`、相机已停、租约空闲；未 commit。
- **证据**：[native-audit/README.md](../artifacts/master-x10/native-audit/README.md)、[stack-analysis.md](../artifacts/master-x10/native-audit/stack-analysis.md)、[library-matrix.md](../artifacts/master-x10/native-audit/library-matrix.md) / [.json](../artifacts/master-x10/native-audit/library-matrix.json)、[buffer-contract.md](../artifacts/master-x10/native-audit/buffer-contract.md)、[working-controls.md](../artifacts/master-x10/native-audit/working-controls.md)、[verdict.md](../artifacts/master-x10/native-audit/verdict.md)、[rea-findings.md](../artifacts/master-x10/native-audit/rea-findings.md)、[evidence-index.md](../artifacts/master-x10/native-audit/evidence-index.md)。




## 第 333 轮（12-07 10:57—11:30，离线）· M1.2-HAL-R1 运行时未执行（D：设备离线）；离线完成地址核实（PASS）、Frida 脚本、预检与回滚资产

- **任务**：M1.2-HAL-R1 —— 用一次受控实验确认 M1.2b 非法 free 是 double free 还是 free 借用指针，并验证“只跳过 `waitInflightResultCompleted+1452` 这次 free”能否阻止 SIGABRT。边界：不是产品修复，不做 M1.2c/M2，不加算法、不改 Auto 节点、不拍 RAW/MAX、不写系统分区、不写 NOP、不 commit。
- **结论**：**运行时实验未执行**。设备不在 adb 列表（Linux `adb` 与 Windows `adb.exe` 均空；REA `list_adb_devices` 为 `[]`；REA `list_frida_devices` 只有 local/socket/barebone；宿主无 frida CLI/frida-python）→ R1a 无法 attach，按任务书不进入 R1b。Zeku 选择“现在不方便，先交付离线部分”。按第十节属于 **D 的前半段：Frida/设备不可用，停止运行时实验**；没有类型 1/2/3 判定。
- **地址核实（独立子 Agent：juexiesubscribe / DeepSeek-Flash-1017 / reasoning=max；REA Ghidra 12.2 串行，已 close_binary）**：**PASS**。
  - `waitOfflineResultCompleted` 0x642fec/1476 B；`waitInflightResultCompleted` 0x64383c/1532 B；`waitCaptureResultCompleted` 0x643e38/320 B；`convertFromAidl` 0x633644/480 B；`initOfflineRequestByB2YHDR` 0x63ef90/4856 B；`APSMemTrace::Native::free` **0x3f09d0/68 B（实现体，非 PLT）**；`getResultFrameInfo` 0x641530/4372 B；`APSMetadata::copyMetadata` 0x2c111c/928 B。
  - free 点：`0x643de8` = `bl 0x6c25d8`（PLT）→ GOT `0x6dbee8` → 实现 `0x3f09d0`；上下文 `0x643de0 mov x0,x19`（x19=node+0x38=pMetadata）、`0x643de4 mov w2,#0x57d`（行 1405）；waitOffline 同构 free 在 0x643560（行 0x557）。三张 tombstone 的 #03/#04/#08 与 build-id（`36e4ff86…`/`ec79188d…`）逐条吻合。
  - **更正既往审计**：`initOfflineRequestByB2YHDR` **只写 `this+0x98` 的 vector，完全不访问 `this+0x180` 的 list**；旧文“7/7/6/6 双写”把 `[sp,#0x180/0x188]` 栈局部误计为 this 成员。因此“同一 frame id 被同一注册函数双写”的 double-free 触发链**没有静态证据**，需 R1a 动态确认。
  - 两个 wait 的 key 都不从 `AlgoProcessData*` 读：offline 是 vector 元素首 4 B（`0x64319c ldr w10,[x21]`），inflight 是 list 节点 `+0x28`（`0x6438fc ldur w10,[x21,#0x28]`）；同 32 位、同表 `this+0x128/0x130`。
- **离线交付**：`artifacts/master-x10/hal-r1/` —— `address-map.md` / `address-map.json`（PASS）、`preflight.md` / `logs/preflight.txt`、`scripts/r1a-trace.js`（入口级 + node 级 0x643da0/0x643518 探针；语法检查 + 本地 mock 事件流通过；未真机加载）、`scripts/r1b-skip-free.js`（replace 0x3f09d0，未真机加载）、`RUNBOOK.md`、`README.md`；`r1a-verdict.md` / `r1b-result.md` 明确写“未执行”，`r1a-trace.jsonl` 只有一条 `not_run`。
- **构建物/回滚**：R1 APK `3f8f3ff3…` / 35,128,448 B；回滚 APK `5afe6cd8…`；R1 候选 163,866 B / `1f43052b…`（md5 `876c1063…`）；回滚候选 163,821 B / `a4801915…` / `d023bcdb…`（本地副本 `round6-m12b/before/candidate/`）；回滚脚本 `d3a4accf…`（本地副本 `round6-m12b/before/device/module-scripts/`）。本轮未安装、未挂载、未开相机。
- **未做/未宣称**：没有指针轨迹、没有 double-free/借用指针分类；没有 R1b；没有新 tombstone；没有落盘/图像结论；未改代码、未编译、未 commit、未写系统分区、未写 NOP、未动 `/odm/lib64`。设备状态仍按第 331/332 轮记录（M1.1b + 老候选 + 老脚本、master off、相机停、租约空闲），本轮**无法复核**。
- **下一步**：设备接回后按 `hal-r1/RUNBOOK.md` §1 备份 → 装 M1.2b/挂新候选 → attach Frida 加载 `r1a-trace.js`（`FRAME_ID_OFF` 可保持 null；用 node+0x10 与 convert/copy 来源）→ 拍一张 → 按类型 1/2/3 判定；需要时再做一拍 R1b，拍后立即 force-stop 并回滚。跳过 free 不是修复，不得 ship。
- **证据**：[hal-r1/README.md](../artifacts/master-x10/hal-r1/README.md)、[address-map.md](../artifacts/master-x10/hal-r1/address-map.md)、[preflight.md](../artifacts/master-x10/hal-r1/preflight.md)、[r1a-verdict.md](../artifacts/master-x10/hal-r1/r1a-verdict.md)、[r1b-result.md](../artifacts/master-x10/hal-r1/r1b-result.md)、[RUNBOOK.md](../artifacts/master-x10/hal-r1/RUNBOOK.md)。

## 第 334 轮（12-07 14:16—12-09 22:2x，只改电脑端）· 设备命令改为默认拒绝网关：chcon -R / restorecon -R 在工具层无入口，事故回归与旁路静态检查落地

- **背景**：12-07 的事故是 AI 通过 `adb shell su -c` 执行了 `chcon -R u:object_r:vendor_configs_file:s0 /`（`$M/$d` 在双引号里被本地展开为空），把 /data 大量文件标签改成 vendor_configs_file，system_server 读不了 /data/system、/data/misc，卡开机第二屏；随后 `restorecon -R /data` 因 /data 是挂载点被 Skipping，等于没修。Zeku 要求**杜绝**同类问题，不是减少。
- **边界**：本轮只做电脑端。**没有连接手机、没有执行真实 adb/fastboot、没有任何手机写操作**；不改手机系统、模块 payload、分区。
- **改法**：
  - 新增 `tools/device_gateway.py`：默认拒绝。`--check` 只输出执行计划、绝不启动进程；`--execute` 校验后执行一次、不重试。没有 ADB 环境变量覆盖；未知参数/未知命令/控制字符/管道/重定向/串联一律拒绝。
  - chcon/restorecon **没有通用入口**：只保留 `relabel-file` 与 `restore-file` 两个专用动作；relabel 从目录前缀改为**精确单文件清单**，设备侧用 `chcon -h`（不解引用 symlink）；restore-file 限定 `/data/user/0/com.oplus.camera/files` 下的规范绝对路径。
  - 租约强制：网关自读 `$OMNICAM_LEASE`，校验存在/非符号链接/owner 匹配/未过期；camera=true（含 relabel/restore）在 `--execute` 前必须过租约，直接调用网关绕不过去。`phone.sh` 通过 `gateway_run` 传 owner。
  - `tools/phone.sh`：删除任意命令透传与 `ADB` 覆盖；`run` 只接受白名单 `adb`/`force-stop`；相机判定 JSON 解析失败 → 126（不再静默免租约）；安装记录只在返回 0 且输出 Success 后写。
  - 新增 `tools/device_client.py`；ui/uiflow/check_pop_frame/hp_verdict/cleanup/verify_* 等 Python 工具不再自行查找 ADB，统一走 phone.sh→网关。
  - 旧高风险入口 fail-closed：lookmgr 设备写流程、xpan_mount 手工 bind、pop_rollback、pop_glow_test 停用；verify_looks 删除 `sys.exit` 之后的旧 push/root 死代码，保留只读检查。
  - 新增 `tools/check_device_safety.py`（递归 tools/**，查 subprocess 首参 adb、shell=True/1/变量、os.popen/system、create_subprocess_shell、裸 adb/fastboot、ADB 变量）与 `tools/device_safety_test.py`（事故矩阵 + 拒绝时零进程调用 + 租约四种状态）。
- **复审**：独立只读复审第一轮给出 1 Must Fix（relabel 目录前缀 + chcon 解引用 symlink，可经 /data/local/tmp 链到任意 inode）+ 5 Should Fix（相机判定 fail-open、直接调网关绕租约、静态检查漏扫、restore 无测试、verify_looks 死代码），已全部修复；第二轮复审无 Must Fix（补强的 25 项断言与畸形 JSON 模拟通过），最后的收尾复核因超时被停止，未形成最终报告。
- **验证（全部离线）**：`python3 tools/device_safety_test.py` → `device safety regression: PASS`；`python3 tools/check_device_safety.py` → `device bypass scan: clean`；涉及 Python 文件 `py_compile` OK；`tools/**/*.sh` `bash -n` OK；`git diff --check` 干净。
- **未做/未宣称**：没有证明宿主层无法直接调用 adb.exe/fastboot（拥有本机 shell 权限仍可绕过仓库工具）；没有远端 symlink 复核；没有部署手机端第二道守卫；旧 POP 回滚暂时没有自动入口。
- **下一步（需 Zeku 点头）**：部署手机端守卫（固定白名单动作 + 远端 realpath/类型校验 + 拒绝一切递归改标签）；把宿主设备二进制入口收敛到网关。
- **证据**：[artifacts/device-safety-20261207/README.md](../artifacts/device-safety-20261207/README.md)、[interception-evidence.log](../artifacts/device-safety-20261207/interception-evidence.log)。

## 第 335 轮（12-10 12:23—13:0x，真机）· 手机端守卫 lafa_guard 落地：开机自检关键目录标签 + 备份/还原，已装机验证

- **背景**：Zeku 要求手机端第二道防线，选“轻量守卫模块”（开机自检 + 变更前备份 + 一键还原 + 白名单挂载动作）。手机端拦不住已执行的 root 命令，所以守卫定位是“改坏了能自动修回去”。
- **设备状态变化（重要）**：手机已线刷回原厂（12-07 事故后），12-10 用户重新 root：管理器 `io.github.itos.usk`（第三方 KSU），KSU 以 **LKM 模式**加载（`/proc/modules` 有 `kernelsu ... Live`，内核版本字符串不变）。LSPosed 与 OmniCam 模块 App 尚未重装。
- **su 排查（排除电脑端守卫）**：`/data/adb/ksu/bin/su` 与 `/data/adb/usk/bin/su` 报 `inaccessible or not found`（exit 127），对照被守卫拒绝时是 `DEVICE_GUARD_DENIED`（exit 126）——说明命令已到手机，与守卫无关。根因是 KSU 用户空间入口未就绪（无 `ksud`、`/system/bin/su` 不存在）。重启 + 在管理器给 Shell 授权后，`su` 出现在 `/system/bin/su`，`uid=0 context=u:r:ksu:s0`。
- **模块安装失败根因**：首次 zip 在父目录打包，包内是 `lafa_guard/module.prop`，KSU 报 `Error: specified file not found in archive`。改为进入模块目录打包，使 `module.prop` 位于 zip 根后安装成功。
- **模块内容**（`module/lafa_guard/`，另打包 `module/lafa_guard.zip`，zip 被 .gitignore 忽略）：
  - `post-fs-data.sh`：开机早期跑 `guard.sh early`，只做一级目录（/data/system、/data/misc、/data/user、/data/user/0、/data/user_de/0、/data/adb、/data/adb/modules、/data/vendor*）的单层快检快修。
  - `service.sh`：延迟 45 秒后台跑 `guard.sh deep`，只对 /data/system、/data/misc、/data/user/0 递归修复，带 180 秒超时，不阻塞开机。
  - `bin/guard.sh`：`early/deep/check/fix/backup <tag>/restore <tag>/status`；SKIP 明确排除模块 payload（/data/adb/modules/lafa_look、lafa_guard）与 /data/local/tmp；**永不 restorecon -R /data**；restore 只接受 L1 白名单里的精确路径，备份文件被改也改不了别处。
- **网关扩展**：`SU_PATHS` 增加 `/data/adb/usk/bin/su`；新增守卫脚本白名单（`GUARD_SCRIPT`），只允许 check/status（只读）与 fix/early/deep、backup/restore <tag>（写，需租约）。回归 `device_safety_test.py` PASS、`check_device_safety.py` clean。
- **上机验证**：
  - `guard.log`：`early: clean`（12-10 12:43）、`deep: /data/system clean`、`deep: /data/misc clean`、`deep: /data/user/0 clean`。
  - `guard.sh check`：10 个一级目录 + 3 个递归子树全部 0（无标签漂移）。
  - `guard.sh backup verify-20261210` 生成快照；内容为 10 行“标签+路径”，如 `/data/system -> u:object_r:system_data_file:s0`、`/data/user/0 -> u:object_r:system_data_file:s0:c512,c768`。
  - `guard.sh restore verify-20261210`（持租约）逐条回写 10 个目录，guard.log 有完整记录，`check` 仍为 0。
- **未做/未宣称**：没有做破坏性演练（不主动改坏关键目录标签再修）；守卫只能覆盖白名单目录，不覆盖 /data 全部；模块不能拦截已执行的任意 root 命令；boot.log 权限为 666（umask 未收紧，非功能问题）；LSPosed/OmniCam 模块尚未重装。
- **设备状态**：root 可用（USK/KSU LKM）；已装 lafa_guard 1.0.0；相机与相册为原厂、无模块；租约空闲、相机未动。
- **下一步**：重装 LSPosed + OmniCam 模块与 lafa_look；按需给新功能加声明式挂载动作；守卫增加“变更前自动备份”钩子。

## 第 336 轮（12-10 13:40—18:44，真机）· 适配相册 17.24.84 水印，恢复哈苏和 LUMO

- 相册 17.24.84 最初有 2 个未匹配字段和 3 条水印方法错误。先用本机 REA CLI 串行检查实际 APK。全包超过 2 GiB Java 堆，本轮用原包逐字节一致的 DEX 提取容器。手机生效 APK 的 SHA-256 与本地对照一致，三个目标类均只出现在原包的 `classes10.dex`。
- 两个 GR 字段按初始化方法的读写关系匹配到 `i1` 和 `a1`。三处旧 Java 入口涉及 5 个方法，分别是哈苏视频 `d0`、哈苏照片 `K`、系列列表 `w`、通用页 `W0` 和理光页 `X0`。新增 4 个方法指纹，理光页复用 `Section.refreshStyles`。Zeku 确认按 37/0 验收。相机 316 条符号逐字节一致。
- 每个改动各编一包，由 Zeku 手动覆盖安装并重开相册。第 7 包三处入口全部加载，真机打开水印页又暴露系列标签构造函数换了类型。第 8 包用原厂列表里的条目类型，以唯一的五参构造函数补标签。适配以 17.24.84 为本轮真机基准，静态核对旧版文本索引也符合对应的指纹及构造形状。最终包 SHA-256 为 `2ff457c5a5d75df34b42e3fa8cb221c1388880cbdf310beaa4b29349cecdb5e8`，与手机安装包一致。
- 相机「水印」页的哈苏和 LUMO 由 Zeku 确认可见。第 8 包使用相册「编辑 → 水印」后，Zeku 确认哈苏和 LUMO 回来。日志确认标签依序为无 → 哈苏 → 理光 GR → LUMO，三个水印入口加载成功，运行路径未再出现系列标签构造错误。相册 37/0、相机 316/0。相册卡、GR「机型文字」、普通拍照与 XPAN 出片待核对。
- 随后的相册调色盘缺失有独立原因。模块原先显示 `palette: off`，所以相册私有目录缺少待加载的 SDK。Zeku 打开已有调色盘开关后，模块状态变为 `on`，日志确认相册调色盘已加载，编辑器实际进入 `palette mode`，Zeku 确认面板恢复。现有开关与共享底层的拆分待另行对齐，本轮调色盘代码及模块内容保持原样。
- 本轮未加调试探针。8 个手机临时 APK 已按准确路径逐一清理，租约空闲。静态证据见 [rea-evidence.md](../artifacts/gallery-symbols-17.24.84/rea-evidence.md)，分步和最终日志见 [staged-install.log](../artifacts/gallery-symbols-17.24.84/staged-install.log) 与 [final-verification.txt](../artifacts/gallery-symbols-17.24.84/final-verification.txt)。

## 第 337 轮（12-10 18:45 后，离线验证）· 相册调色盘常开验证包待手动装机

- Zeku 确认相册调色盘常开，现有开关只控制相机。验证包将共享库和相册所用调色数据与相机专用配置、色表、SDK 和捕获开关分开。相机关态保留原有公共 LMT/SCLut，切换相机开关时相册就绪标记继续有效。相册仍走原有照片适用规则。
- BasicTone 在明确安全上下文的临时内存文件系统中制作，不递归改标签。只有确认当前 /odm/lib64 已由内存叠层提供时才创建缺失的 X9/X10 挂载目标。相册的 SDK 和就绪标记也改为临时挂载，重启即撤，避免禁用模块后仍使用旧 SDK。运行中撤共享层前先停相关进程，可保留的层出错时配置失败回执。
- 离线 mock 通过相机关、开、再关、相册标记持续、旧 SDK 清除、相机配置失败回收、撤挂失败保留依赖、就绪恢复、共享挂载失败和模块暂停。Shell 语法、设备网关两项回归、ZIP 完整性通过。对照基线，验证 ZIP 仅含五个脚本差异和测试版本名，其他 payload 保持相同，相机和相册符号表未改。
- 验证包和已装模块的基线回退 ZIP 均已制作，等待 Zeku 手动安装。此轮没有装机或启停相机。真机需验证开机挂载、相册进程可读性，以及相机关态下的相册调色保存、普通拍照和 XPAN 出片。
- [方案与回退](gallery-palette-decouple-task.md) · [离线记录](../artifacts/gallery-palette-decouple/offline-check.txt) · [两个包的校验值](../artifacts/gallery-palette-decouple/SHA256SUMS.txt)。

## 第 338 轮（12-10 19:04 后，首包真机故障与二版离线）· 修复相机调色盘关闭回执

- 真机首包用户点关闭出现通用 Root 错误提示。共享回执是 `failed-on`，X9/X10 的库挂载目标缺失；现场 `/odm/lib64` 确认是现有的内存叠层。应用发出关闭请求后，旧脚本在共享层缺席时仍写 `failed-off`，应用于是恢复原开关。首包早期挂载日志被重定向丢弃，不能独立断定是叠层启动顺序还是创建目标失败。
- 二版让相机关闭可以单独清配置与私有 SDK、写 `off`，开启仍要求共享层。早挂未成功时，启动后先检查安全的内存叠层再补挂，先停仍在运行的进程；早挂日志另存 `config/palette_early.log`。相机关闭和共享故障用离线 mock 分别验证，设备网关回归通过。共享库晚挂后是否真的进到原生服务仍待相册实拍、调色与保存验证。
- 二版和基线回退仍由 Zeku 手动装。本轮没有装机或启停相机。证据见 [首包故障](../artifacts/gallery-palette-decouple/device-v1-failure.txt)、[二版离线检查](../artifacts/gallery-palette-decouple/offline-check-v2.txt) 和 [包校验值](../artifacts/gallery-palette-decouple/SHA256SUMS-v2.txt)。

## 第 339 轮（12-10 19:09 后，二版真机与三版离线）· 相机关闭已通过，相册卡在临时挂载权限

- 用户在真机二版成功关闭现有开关，回执是 `off`。相册调色盘仍缺。二版共享库的晚挂已走到下一步，随后为 BasicTone 暂存创建带标签的 tmpfs 被系统拒绝，日志为 `Permission denied`。原厂可见树无相册所需的 `palette` 目录和相关 INI，所以相册就绪标记未发布。
- 三版改用模块自己的磁盘副本。只为新创建的副本根目录设置标签，挂载前读回所有子项标签，任何不符即中止。相册 SDK 沿用已验过的私有 JAR 投放，`ready` 引用现有 /dev 内存文件系统中的单独标记，重启自动失效。两条路径都撤去创建新 tmpfs 的步骤。相机关闭的独立回执保留。
- 离线 mock 通过错误标签时不发布、模拟重启删除易失标记、相机关闭与共享故障分离、相机开关反复切换等场景。ZIP 完整性、Shell 语法、设备网关回归通过。真机还需确认新副本继承标签、相册进程能读取就绪标记、调色能保存。
- [二版真机故障](../artifacts/gallery-palette-decouple/device-v2-failure.txt) · [三版离线检查](../artifacts/gallery-palette-decouple/offline-check-v3.txt) · [包校验值](../artifacts/gallery-palette-decouple/SHA256SUMS-v3.txt)。

## 第 340 轮（12-10 19:17 后，三版真机与四版离线）· 相册入口恢复，预览变色，相机开关卡在停止进程

- 三版真机相机签收 `off`、共享层签收 `on`。相册已经加载 SDK 并进入 `palette mode`。Zeku 两张截图显示同一张图用「标准」时正常，点「清新」后预览出现大面积彩虹色带。截图只在本轮用于对照，未放入仓库。
- 临时开相机调色盘的对照无效。手机回执始终为 `off`，日志中 `am` 请求系统停止相机进程时报 `Failed transaction (2147483646)`。手动强停再点开关依然失败。不能用这次结果判断彩虹预览是否依赖相机开关或附加色表。
- 四版将调色盘涉及的进程停止命令按模块其他路径惯例改用 `/dev/null`，避免 Binder 收到模块私有日志文件描述符；系统调用仍失败时明确记录进程名。离线模拟覆盖日志重定向情形与此前状态矩阵。相册渲染代码、本地色表和水印、符号都未改。待 Zeku 手动装机确认开关确实签收 `on`，再对照同图「清新」。
- [三版开关证据](../artifacts/gallery-palette-decouple/device-v3-toggle-failure.txt) · [四版离线验证](../artifacts/gallery-palette-decouple/offline-check-v4.txt) · [验证与回退包校验值](../artifacts/gallery-palette-decouple/SHA256SUMS-v4.txt)。

## 第 341 轮（12-10 19:25 后，四版真机与五版离线）· 开态预览恢复，验证关态保留相册所需色表

- Zeku 装四版后成功打开相机调色盘。手机确认 `palette_applied on`、共享层 `on`；同一张照片点「清新」时彩虹色带消失。相册日志仍为 `palette mode`，本次相机符号 316/0。四版开关打开时新增了四张 LMTPhotoLut 和九张 SCLut，原始副本备份目录为空，确认这台手机的当前底表没有这 13 个路径。开关同时还启用了相机专用配置与 SDK，所以四版对照只能锁定开关带来的差异，尚不能单独证明具体哪张表。
- 五版只调整共享副本的这 13 个位置。路径已存在则保留设备原有文件，路径缺失才补模块表。相机关闭时回到这份共享副本，撤掉相机专用配置、私有 SDK 和捕获标记。下一次验收保持相机关，检查相册同图「清新」、调色保存与重开、普通和 XPAN 出片。若关态依旧异常，先以四版实际开关差异为证据继续定位。
- [五版离线检查](../artifacts/gallery-palette-decouple/offline-check-v5.txt) · [验证与回退包校验值](../artifacts/gallery-palette-decouple/SHA256SUMS-v5.txt)。

## 第 342 轮（12-11，调色盘停止拆分与批量水印排查）

- 五版真机相机关、共享层开。补齐的 LMTPhotoLut/SCLut 已在挂载层，对照 payload 校验一致；Zeku 仍看到彩虹预览。此前四版相机开态同图正常，二者不足以唯一定位配置或算法。Zeku 决定结束拆分并恢复统一开关。
- 六个实验脚本恢复到 `e78b234`。Zeku 手动覆盖并重启后，真机读到原版 Hydrogen 1.2.1，核对了开关及启动脚本的校验值。`palette_applied=on`，相机捕获与相册编辑就绪标记都已生成，日志相册 37/0、相机 316/0。
- 10:22:23 两张测试照片进入批量队列，第一张编辑器进入前台。首张保存后，第二张编辑器于 10:22:32 在相册私有显示屏恢复运行。10:22:52 LSPosed 记录 `BatchWatermark: no save within 20000 ms`。复现期间无私有显示屏拒绝、样式应用异常或面板打开超时。现有日志只能定位到第二张编辑器启动与保存结果之间，批量逻辑未改。
- REA 在设备相册 17.24.84 中确认，当前批量代码依赖的 `WatermarkMasterVM.A0(ImagePack)` 在原厂初始化时只在 `ImagePack.b` 存在时进入，缺失时走另一条初始化分支（REA `ev_bd3434ebf28421b882f037689e097a02b5d484e65da473897def923bcfe3530a`）。若继续修，先确认测试第二张有没有命中这个入口，以及原厂保存按钮有没有收到点击。

## 第 343 轮（12-11，批量水印验证包）

- REA 确认 17.24.84 缺少水印数据时，异步监听同样只在 `ImagePack.b` 存在时才调用旧入口（`ev_3e637535360f22dcd84e8c88200394470baffd4b54bc82e4d5c5dd98029559b3`）。因此普通照片可能跳过模块的自动应用和保存操作。
- 批量后续照片改为在原厂水印初始化返回 Kotlin Unit 后应用样式。只在主线程处理，按原厂编辑模型所属的 Activity 校验当前批量步骤，避免上一步或普通编辑器的迟到回调串入下一张。
- 相册符号表只替换一个指纹，实测 APK 指纹唯一匹配新版 `x`、旧版 `y`。编译、签名和离线核对通过，包中相册仍 37 项、相机 316 项逐条一致。保存继续走原厂编辑器。
- 手机验证包 `/data/local/tmp/OmniCam-batch-watermark-test.apk`（SHA-256 `84dd42f1…`）。原装 APK 回退副本 `/data/local/tmp/OmniCam-before-batch.apk`（`2ff457c5…`）。两份推送后 SHA-256 与电脑一致，待 Zeku 手装后验证两张普通图是否都保存同一水印，并收集相册 37/0、相机 316/0 的真机日志。
- 真机随后核对已安装 `84dd42f1…`，相册 37/0、相机 316/0。Zeku 复验仍只有首张保存。第二张在 10:37:08 启动，10:37:10 新出现相册编辑器的窗口和遮罩，直到 10:37:28 无保存结果关闭。对照旧包同一张照片，10:22:34 也出现同类窗口，说明上一轮把焦点放在初始化还不足以解决这次复现。REA 确认原厂保存可发出一个等待选择的对话框（`ev_7550ca9a14e500b36d81cd80e28929ad77df009791abc5c70679ba390473cad4`），待核对本次副屏窗口的具体文字和按钮。

## 第 344 轮（12-11，批量水印处理原厂保存弹窗）

- Zeku 指出单张编辑可弹「覆盖原图」和「另存为新图片」，并确认批量后续遇到每次询问时默认覆盖。若第一张明确选择了保存方式，后续沿用本批选择。REA 确认新版原厂编辑器用 AndroidX 对话框展示这两个按钮并调用自己的保存回调（`ev_c1245d1179cbb8f42860967777be1445684d9e714cd54abf18eef5e408383dee`）。
- 仅当前批量编辑器按下保存后，才按原厂资源识别按钮。首张保留手动选择，后续后台自动选择该方式。原厂未提供目标按钮时保持原流程。只点击原厂现有按钮，保存和结果统计继续由既有代码处理，记住选项由原厂控制。
- 本轮将初始化验证包的源码改动撤回，单独验证保存弹窗。APK 内符号资产与回退包逐字节一致（相册 37 项、相机 316 项）。编译和签名成功。验证包 `/data/local/tmp/OmniCam-batch-watermark-save.apk`（`eb1b4350…`）与本地校验一致，回退仍用 `/data/local/tmp/OmniCam-before-batch.apk`。等待手动安装后用两张测试照片确认覆盖方式和第二张水印，随后复核符号日志。
- Zeku 已确认第二张成功保存水印。10:44:03 日志有两张入队，10:44:14 第二张进入原厂保存后打开成片的路径，本轮无保存超时。已装包的 SHA-256 为 `eb1b4350…`，相册进程 37/0。上一轮相机启动 316/0，本包相机符号资产与当时一致。

## 第 345 轮（12-11，相册调色盘滤镜预览和保存）

- Zeku 报告相册「色彩风格」不同滤镜的预览与保存后照片看起来相同。测试照是昨天用本机拍的，相机滤镜正常。真机相册已进入调色盘模式，原版统一开关回执 `on`。
- 10:46 同一张 3072×4096 的 HDR 照片，原厂桥接请求中滤镜 ID 为 `fuji_cc.bin`。进入替换版 SDK 时，滤镜 ID 被写进 `palette_color_temperature`，高度 4096 被写进要求 Bitmap 的 `palette_portrait_mask_image_data`，渲染以 ClassCastException 结束。原厂相册 17.24.84 的 DEX 方法（REA `ev_4d1f7f12a9922ee853697d171c0f2ebc738bc7e1d0b4360d26bfe122269db7ee`）引用的是正确字段。设备原厂 SDK 与阶段投放 SDK 的静态字段顺序对照中，输入、输出纹理、预览高度、滤镜 ID、影调的槽位分别精确对应日志错写的五个字段，指向预编译代码继续使用系统 SDK 的字段偏移。
- 只在相册进程换完 SDK 加载器后，通过 LSPosed 让原厂调色盘桥接类的 Java 方法回到解释执行，让它从 DEX 引用解析字段。保留现有 P010 路径和原版统一开关。编译、代码审查和 APK 签名核对通过，符号资产逐字节与上版一致。
- Zeku 手装后确认恢复。已装 APK 的 SHA-256 为 `cb2e6262…`。10:54:28 相册启动日志为 37/0。10:54:45 同一张图的输入纹理、预览高度 4096、滤镜 `fuji_cc.bin` 分别写进正确字段，渲染返回 0。相机 316 项符号与已验收包逐字节一致，本轮未另行启动相机复测。
- 验证用临时 APK 已清理，回退包保留在 `/data/local/tmp/OmniCam-palette-rollback.apk`（`eb1b4350…`，即已验收的批量水印版）。相机前台空闲，无本轮调试注入。

## 第 346 轮（12-11，代码合并）· 大师 X10 M1.1b 身份隔离合入 main，M1.2 失败实验不合

- **任务**：Zeku 要求把大师模式分树（`~/OmniCam-wt/master-x10`）上「大师模式与其他模式隔离」的代码合并到主树；确认范围是已提交、真机通过的 M1.1b，不包含工作树里未提交的 M1.2 失败实验。
- **合并**：main 上 `git merge --no-ff d86c5ea`，合入 5 个提交：`1949dbd`（M1.0a stock professional_case 恢复）、`1237b4e`（M1.0b 最小 XPAN 变体）、`6bbf480`（force_super_raw=0 只在大师真开时写）、`e1dee9c`（M1.1a master 候选封存）、`d86c5ea`（M1.1b 身份 2.0 + 候选 + MF-1/MF-2）。合并提交 `ba8700c`；备份分支 `backup/pre-master-m11b` 指向合并前 main `9a115d1`。共 17 files, +7109/−111，新增 `MasterX10Controller.java`、`master_x10.sh`、`payload/master_x10/{stock,xpan,master}`。
- **隔离口径**：`MasterX10Controller.masterActive()` 要求 master-only（`master=true`、`xpan=false`）+ 候选 163,821 B 已挂载 + 未回滚；只有它成立时 `MasterModeUnlock` 才写 `master.mode.version=2.0`。`TAGS_15`/`hq.raw`/`force_super_raw`/哈苏/铭牌/新版效果 UI 都不再随身份写（`LEGACY_*=false`）；大师关、XPAN 开时只走 XPAN 最小变体和 `patchAlgoSwitch`，不写大师身份。设置页大师开关改成默认关的「原生复刻实验」测试开关，切换时调 `master_x10.sh apply`。
- **验证**：`bash -n` 四个脚本 OK；两个生成器 `py_compile` OK；`./gradlew :app:assembleDebug --no-daemon` **BUILD SUCCESSFUL in 33s**，APK 35,792,160 B / sha256 `48469ac52107c56bf85f292e8327958ebaff28471725fc3dba7ad22931925cdf`，dex 内已含 `MasterX10Controller`；`tools/module_safety_test.py` 2 tests OK，`tools/device_safety_test.py` PASS。`git diff d86c5ea HEAD -- <相关路径>` 为空，确认与分支 M1.1b 内容一致；`git diff --check` 报 3 处行尾空白（分支原有 config/生成器），按要求不改分支内容。**未上机**。
- **未合/边界**：M1.2/M1.2a/M1.2b（alias 删除、版本 2.1 + jpg.max=0、HAL abort 封档）仍在工作树未提交，本轮没有 add/stash/reset/commit 那些文件；分支上的 `edb1cc2`（设备网关）与 main 已有网关等价，未重复合入。
- **风险/下一步**：M1.1b 生效依赖模块 payload（`/data/adb/modules/lafa_look/bin/master_x10.sh` + `payload/master_x10/*`），**必须先重打模块 zip 并装机**；否则设置开关只会保存、`candidateReady()` 为假、大师不激活。设备 12-07 线刷后仅恢复 root + `lafa_guard`，LSPosed/OmniCam 模块尚未重装，因此本轮无法真机验收；下次上机先装 App + 模块，再按 M1.1b 的四组合回归（master-only / xpan-only / 双关 / master+xpan 拒绝）。
- **设备状态**：未动手机、未借租约、未写 `/data/local/tmp`；设备按 §0 仍是原厂 + root + 守卫模块，相机空闲。

## 第 347 轮（12-11，只改电脑端）· 主树分批代码审查：7 个只读子代理，修 38 个文件

- **任务**：Zeku 要求用子代理分批审查主树代码（POP 模式、大师模式、大师色彩、大师滤镜相关跳过），有问题直接修。
- **分批**：A 相机钩子（25MP/高像素/变焦/模式状态/视频/入口）、B XPAN+实况、C 相册/水印/GR/快门、D 自然/滤镜/柔光/X10 桥接、E 公共层/设置/Kotlin UI、F native C++、G KernelSU 脚本+tools。默认模型首批撞并发限制，C/D/E/G 失败后改用 `opendesign/deepseek-v4.1-flash`（reasoning=max）补派，A/B/F 也重派一次；全部只读、未编译未上机。
- **修复（38 files, +407/−171）**：按批列在上面 §0 的那条；每条都先回读源码核实成立再改，不成立的（如 `commandOutput` 改语义会破坏 `restart()` 的 null 判定）没动。
- **验证**：`./gradlew :app:assembleDebug --no-daemon` **BUILD SUCCESSFUL in 20s**（含 CMake native），APK sha256 `c57400ca9e50d0963539eff51a9e08afbd45bcbb2c17dc9bbd3b849584f14754`；`bash -n` 全部改动脚本 OK、`py_compile` 全部改动工具 OK；`tools/module_safety_test.py` 2 tests OK、`tools/device_safety_test.py` PASS。**未上机**。
- **未修/待定**：① `unlock25mp/tele25`、`main25` marker 无任何代码创建 → 真 25MP 只在手写 marker 时生效（属产品行为，需 Zeku 拍板是否随「25MP」开关自动建）；② `natural_mode.cpp` 的 `apsDecryptBuff` 链式替换不释放上一块，但调用方是否 `free(*buffer)` 未确认，贸然加 free 可能双重释放（待 REA 查所有权）；③ `LiveColorEncode.convertSubVideo` 等约 220 行无调用点（EIS 子轨仍是 709 像素 + 2020 标签）；④ `entry/InCameraEntry` 自建 UI 死代码、`LegacyFilterPanel` 的 looks 死分支（红线相关，留给 Zeku 决定删不删）。
- **设备状态**：未动手机、未借租约、未写 `/data/local/tmp`；相机空闲。

## 第 348 轮（12-11，只改电脑端）· 三件待办落地：25MP marker 自同步 / 解密缓冲回收 / 实况子片段转码接回

- **任务**：Zeku 把第 347 轮留给他拍板的三件事派给子代理：① 真 25MP marker 跟着开关自动建；② 查解密缓冲归谁释放；③ 把无人调用的子片段转码接回。
- **① marker 自同步**（子代理 fix-25mp-markers，只改 `Unlock25mp.java`）：新增 `installMarkerSync()`/`syncMarkers()`，相机启动对齐一次 + `CaptureRequest.Builder.build` 500ms 节流持续校准；开关开建 `tele25`/`main25`、关则删、手删补回；失败只记日志。`Tele25Mp`/`Main25Mp` 生效条件未动，但类注释与 `docs/09x-true25mp-handoff-prompt.md` 已注明「删 marker 做 A/B 失效，改拨开关」。
- **② 解密缓冲归属（只读查证，REA）**：`apsDecryptBuff @ 0x7b71a4`（`artifacts/libAlgoProcess_lafa.so`，sha256 `ace541e2…`）只把 `decode()` 的新块写回 `*param_1`，不 free 入口块；唯一代码调用点 `json_object_from_fd_ex @ 0x7b69e8` 在 `0x7b6bac` 调 `printbuf_free(pb)`，释放的是**最后**那块；`printbuf_free` 就是 `free(p->buf)`，与我们的 `std::malloc` 匹配。结论：15 个补丁每替换一次漏一块；入口原块原厂自己也不回收（与我们无关）。证据 `ev_992d2ad7…`、`ev_a6c8c8c7…`。
- **② 的修法**：`natural_mode.cpp` 的 `hookDecryptBuff` 加 `owned` + 泛型 lambda（各补丁返回 `void`/`bool` 不统一）：只 free「上一块且等于我们自己上一次分配的那块」，入口块/原厂 decode 块不碰、最后一块留给调用方（三条禁忌写进注释）。不改成原地改写（`decode` 只分配 `len-8`，`[size]=0` 需要多 1 字节）。
- **③ 子片段接回**（子代理 wire-subvideo，只改 `LiveColorEncode.java`）：`process()` 在 `splice` 后算 `tailStart = ftyp + clip.length`，先探测「尾部有 `ftyp` 且其 box 头也在尾部」（防 `convertSubVideo` 从 `ftyp-4` 盖回时越过尾部），再调用；异常只记一行并清理临时文件，主片段照常落盘。等长契约与 XMP 长度不变均已核对。子代理扫了 `artifacts/` 下 19 张带 `OpCamera:VideoLength` 的实况，尾部都没有第二个 `ftyp`——**本机素材上稳定走跳过分支**，真机需看 `LiveColorEncode: sub clip` 行确认 OPPO 是否真的写第二段。
- **验证**：`./gradlew :app:assembleDebug --no-daemon` **BUILD SUCCESSFUL**（含 CMake；中途一次编译错误：部分补丁返回 `bool`，lambda 改成泛型后通过），APK sha256 `93f6706d…`；`tools/module_safety_test.py` 2 tests OK、`tools/device_safety_test.py` PASS。
- **上机（12:43—12:50，已装同哈希包）**：设备 base.apk 拉回比对 sha256 = `93f6706d138a1900e9f51d3bad78cc211d3120ceb47397c2d6f964287f2f6223`，与本地产物逐字节一致；相机正常打开（截图 `artifacts/round348/camera-opened.png`）。
  - **marker 自同步通过**：打开「25MP」后日志 `Unlock25mp: tele25/main25 markers on`，`files/jiege/unlock25mp/` 下 `enabled/main25/tele25` 均在（12:46—12:47）。关着时首次启动日志为 `markers off (upscaled 25MP)`，符合预期。
  - **真 25MP 通过**：关掉实况后补拍两张，1× = 4416×5888 / 24mm / DZ 1.1429，3× = 4416×5888 / 72mm（FL 15.38 / DZ 1.1128），均为真 25MP；日志 `Main25Mp: skip rear_sat/2 8192x6144`、`Tele25Mp: rear_sat/2 8192x6144 -> 11776x8832`。
  - **实况开着时仍是 3072×4096**（三张 JPG，`LiveColorEncode: main clip is 1728x1296 … skip`）：实况走分箱是既有行为，本轮未改。
  - **解密缓冲改动无回归**：多次重启相机 + 十余次拍摄，进程存活、无新 tombstone（最新仍是 10:23 的 `tombstone_08`）。
  - **EIS 子片段转码（12:58，通过）**：哈苏超清实况 `IMG20261211125743.jpg` 处理成功——日志 `transcoded 67 video samples 4096x3072` → `sub-video 3519321 B at trailer+4492` → `transcoded 23 video samples 1920x1440` → `sub-video re-encoded 1920x1440 into the same 3519321 B` → `re-encoded … clip 13686300 -> 13916888 B, file 20676940 -> 20907528 B, 16982 ms`。落盘后结构自洽：`MotionPhoto=1`、`Item:Length=17441189`、`ftyp+motion == file length`、子片段 offset/长度（3,519,321 B）未变，等长替换成立。
  - **排查中的发现**：第一次哈苏超清实况完全没处理，加诊断日志后是 `LiveColorEncode: skip: off=false sdr709=true mode=highPixel`——模块设置「拍摄 → 哈苏超清 → 实况色彩标准」当时选的是「BT.709 + SDR（快速，不转码）」。切回「BT.2020 + HLG（HDR，拍完转码）」后立刻转到。**这个设置是用户项，本机现在是 HLG；要不要改回 SDR 由 Zeku 定**。诊断日志（每次实况一行跳过原因）保留，便于以后定位。
- **待真机确认**：① 开「25MP」后 logcat 应有 `Unlock25mp: tele25/main25 markers on`，关掉应有 `off (upscaled 25MP)`；② 1×/2.7×/3× 出片仍 4416×5888；③ 新拍一张 EIS 实况看有没有 `sub clip` 日志；④ 解密回收只影响内存，长时间使用无异常即可。
- **设备状态**：未动手机、未借租约、未写 `/data/local/tmp`；相机空闲。
