# 风光（aiScenery）接入调色盘 · 原生补丁任务书

> 交接给新窗口。开工前必读：`AGENTS.md`（铁律/§9 不要碰/§10 汇报格式）、`docs/HANDOFF.md` 的
> `## 0. 一句话现状` 与**第 180–183 轮**（调色盘全部历史）。Zeku 没有代码基础：汇报用中文、先说结论、少贴日志。

---

## 0. 一句话目标

让**风光模式（aiScenery）**和普通拍照、人像一样能用调色盘：开关打开时三个模式都出调色盘，
关闭时三个模式一起回滤镜。**当前风光一用调色盘，拍照后约 40–60 秒相机必崩（native abort）**，
配置层已证明无解，需要改原生库 `libAlgoInterface.so`。

## 1. 已经做完的（不要重复）

### 1.1 调色盘本身是通的（第 180 轮，Zeku 验收）

普通拍照 1× 用调色盘：预览跟手、成片套用、quick JPEG 正常（约 3 s）。三条独立证据：

- X10 日志读到面板值 `Trigger iSaturation and iContrast: -100_-100` / `100_100`，走
  `MergeLut only palette!`（不是 bypass）；
- 网格左下 vs 右上成片平均差 **49.7**（p95 65）；
- 把 9 张 `SCLut` 全换成红蓝对调表，成片跟着对调（`C3 = M @ C2`，M 是置换矩阵）。

人像（portrait）同样可用。**只有风光不行。**

### 1.2 风光入口已经能打开（第 182 轮）

`lafa-port/app/src/main/java/local/jiege/hook/palette/PaletteScenery.java`（**已撤销，需重写**）当时做过：
钩 `FilterPresenter` 里转发给当前模式 `getSupportFunction(String)` 的 `(String)->boolean` 方法，
只在 `files/jiege/palette_capture_on` 存在时对 `aiScenery` + `key_support_palette` 答 true。
效果：风光右侧按钮变成调色盘，面板能开，`X10ToneRoute: mode=6 palette=1 backend=X10`。

### 1.3 已证伪的四条假设（别再试）

| 假设 | 做法 | 结果 |
|---|---|---|
| 只给拍照算法表加 | `aps_capture_configs` 的 aiScenery 加 `aps_algo_color_palette=1`，预览表不加 | 仍崩（`tombstone_17`） |
| 面板 0/0 会 bypass 所以不崩 | 风光拖到 0/0 中心拍 | 仍崩（`tombstone_19`） |
| 自动 HDR 干扰 | 关「自动 HDR」+ 干净 1.1.1 + 原始 5 处配置 | 仍崩（`tombstone_21`） |
| 关掉调色盘就不会崩 | 关链路后拍照片 | 稳定；**但连着崩几次后照片也开始崩**（`tombstone_22`），再拍变成 `APSTimer::thirdPartyAlgoTimerFunc` abort（`tombstone_23`） |

> **环境坑（务必记住）**：连续崩几次后，`/odm/etc/camera/basictone/palette` 会残留 9 张 LUT，
> 相机进入「怎么拍都崩」的退化状态。**重启可完全恢复**（palette 目录消失、库回原厂、拍摄稳定）。
> 实验失败先重启再判断，别在脏状态上继续测。

## 2. 崩溃现场（4 次完全一致的签名）

`/data/tombstones/tombstone_{17,19,21,22}`：

```
Abort message: 'Pointer tag for 0x… was truncated'   ← free 到野指针
#00 libc.so (abort)
#01 libc.so (free)
#02 libBasicTonePhotoX10.so  BasicTone::freeLutCPU()+852
#03 libBasicTonePhotoX10.so  BasicTone_OGL::destroy()+468
#04 libBasicTonePhotoX10.so  releaseHandle(void*, void*)+144
#05 libBasicTonePhoto.so     release+80                     ← 我们的路由 shim
#06 libAlgoInterface.so      APSAlgoBase_V2::uninitAlgo(void*)+528
#07 libAlgoInterface.so      basicToneUnregisterV1(AlgoProcessData*)+460
#08 libAlgoInterface.so      basicToneRefUnregisterV1(AlgoProcessData*)+364
#09 libAlgoProcess.so        APSRefFrameProcessor::doUninitExcludeAlgoType(vector<unsigned int> const&)+540
#10 libAlgoProcess.so        APSRefFrameProcessor::doUninit()+220
#11 libAlgoProcess.so        APSRefFrameProcessor::workingThread(void*)+1188
```

**已静态确认**：路由 shim `libBasicTonePhoto.so`（8,960 B）的 `release()`（VA `0x4db4`）
**一次 release 同时释放 X9 与 X10 两个后端句柄**（`ldr x8,[x19]` → `blr`；`ldr x8,[x19,#8]` → `blr`）。
所以只要同一 BasicTone 实例被卸载两次（或卸载了从未初始化的那一半），第二次 free 的就是已被复用的内存。

## 3. 最可能的原因（按优先级，逐个验证）

### 假设 A（首选，改动最小）：风光的 ref-frame 卸载**没有排除** BasicTone

`APSRefFrameProcessor::doUninitExcludeAlgoType(const vector<unsigned int>&)` 接收一个「排除列表」：
列表里的算法类型不会被 uninit。普通拍照（common）不崩，说明它的列表里有 basicTone；风光的列表里**没有**，
于是 basicTone 被 ref-frame 线程卸了一次、普通卸载路径又卸一次 → 双释放。

**怎么验证**（离线 + 一条日志就能定）：
1. 在 `libAlgoProcess.so` 里找 `doUninitExcludeAlgoType` 的调用者（`APSRefFrameProcessor::doUninit` 0x3b6920 往上），
   看 exclude 列表是怎么按 capMode 组装的；
2. 或在 `basicToneRefUnregisterV1`（`libAlgoInterface.so` 0x2033178）入口打一条日志（打印 mode 名 + 是否已初始化），
   风光拍一张，对比照片拍一张，看两者差别。

**若成立**：把 `aps_algo_color_palette`（algo type 108）加进风光的 exclude 列表，或让它走与 common 相同的分支。

### 假设 B（Muse 做法）：给风光的 `addCommonPipelines` 补 palette 节点 + 依赖

Muse（`OmniCam-Muse/docs/MODULE.md`「调色盘：人像与前置成片」）的做法是在
`RearBokeh25021` / `FrontBokeh25021` / `FrontNormal25021` 三个类的 `addCommonPipelines` 入口
跳到库末尾（`0x2902860` 起约 1.6 KB，代码段 `p_filesz/p_memsz` 扩到 `0x2903000`）的共用例程：

- 调色盘未启用 → 直接返回；
- Ultra HDR 开 → 把 `paletteInit/Proc/Uninit` 追加进流水线数组；
- Ultra HDR 关且没有滤镜算法 → 走库里原有的单节点 `0x458` 路径；
- **依赖**：后置人像 `bokeh3`；前置人像 `copyUhdrP010`；前置拍照 `fbHdrConvertUninit`；
  `aps_algo_rsp` 启用时再加 `rspProcess`，并让 `rspUninit` 依赖 `paletteProc`，
  **否则有人脸时 RSP 提前释放蒙版，相机在 `~ReSamPlingStrategy` abort**（与我们的现象同族）。

**lafa 上要打的类**（相机 7.006.120 的 build 号是 **24624**，不是 Muse 的 25021）：

| 符号 | VA | 大小 |
|---|---|---|
| `ApsCapDecisionRearNormal24624::addCommonPipelines(ProcPipelineC*, AlgoProcessData*, int&)` | `0x2309084` | 10,016 |
| `ApsCapDecisionRearNormal24624::getPreProcessorPipeline(AlgoProcessData*)` | `0x2423720` | 456 |
| `ApsCapDecisionRearNormal24624::updatePipelines(AlgoProcessData*, ProcPipelineC*, int&)` | `0x22a4f24` | 409,400 |

> 注：`APS_CAPMODE_AISCENERY` 这个枚举名就出现在 `ApsCapDecisionRearNormal24624` 里
> （`_ZZN23ApsCaptureDecision24624C1EvE66sCapDecisionModeApsCapDecisionRearNormal24624APS_CAPMODE_AISCENERY`），
> 即**普通拍照和风光共用这个 decision 类**，差别在 capMode 分支 —— 所以先查「分支里 exclude/依赖不同」（假设 A），
> 再考虑整段补丁（假设 B）。

### 假设 C：shim 的引用计数与 X10 不匹配（我们独有，Muse 没有）

Muse 直接 bind 原厂的 `libBasicTonePhoto.so`；我们用的是 8,960 B 的 **shim** 转发到 X9/X10。
崩溃栈正好经过 shim 的 `release`。若 A、B 都不成立，就检查 shim：`init` 是否对两个后端都初始化、
`release` 是否应该只释放「process 里实际用到的那个」。

## 4. 关键文件与符号

| 路径 | 说明 |
|---|---|
| `artifacts/palette-normal/libs_muse/libAlgoInterface.so` | 79,298,968 B，md5 `f58e16fea8f815b4fbfb354420317d2f`（**Muse 已打补丁的版本**，与 lafa 同一构建） |
| `OmniCam-Muse/module/system/odm/lib64/libAlgoInterface.so` | 同一文件（Muse 发布版） |
| 设备 `/odm/lib64/libAlgoInterface.so` | 原厂，md5 `2511df34d36204ba641071d659e38cf3` |
| `artifacts/palette-normal/libs_muse/libBasicTonePhoto.so` | 路由 shim，8,960 B，md5 `e9cca775…`，tag `X10ToneRoute` |
| `artifacts/palette-normal/libs_muse/libBasicTonePhotoX10.so` | X10 后端（palette 能力），591,552 B |
| 设备 `/odm/lib64/libAlgoProcess.so` | md5 `ff4ad7e2…`（与 `artifacts/palette-normal/libs/libAlgoProcess.lafa.so` 一致） |
| `module/lafa_look/bin/palette.sh` | 开/关整条链路（4 库 + 3 配置 + basictone 合并 + SDK dex） |
| `lafa-port/app/src/main/java/local/jiege/hook/palette/` | 现有 palette 钩子（`PaletteCaptureAlgo` / `PaletteSdkPort` / `GalleryColorPalette`） |

已定位的相关符号（`libAlgoInterface.so`，VA = Ghidra 地址 − 0x100000）：
`ipuColorPaletteProcess` 0x20437b8、`getNatureToneParamV1` 0x20339fc、`basicToneProcessV1` 0x20401b4、
`basicToneUnregisterV1` 0x20329e4、`basicToneRefUnregisterV1` 0x2033178、`basicToneRefRegisterV1` 0x2032824。

## 5. 工作区与设备（2026-11-27 20:35 状态）

- 主树 `~/OmniCam`（只写 HANDOFF/文档）；代码工作树 `~/OmniCam-wt/palette`，
  分支 `wt/palette`，HEAD `e14401b`，**工作树干净**。
- 手机：realme GT8 Pro（RMX5200 / lafa），Android 17，相机 `com.oplus.camera` 7.006.120，
  root + LSPosed + KernelSU 模块 `lafa_look`。
- 装机 APK：`_builds/palette-e14401b.apk`（**Hydrogen 1.1.1**，sha256 `6802fb2f…`），
  设置页「拍摄 → 照片 → 调色盘」开关已在（默认关）。
- **当前是安全基线**（20:21 重启后已验证）：无 `config/palette_on`、`palette_applied=off`、
  `/odm/lib64/libBasicTonePhoto.so` 原厂 `0839ce40…`、algo 配置 0 处 `aps_algo_color_palette`、
  无 basictone/palette 残留、0 条 palette 挂载；20:29 拍照正常、70 s 后相机仍在。
- 手机操作一律走 `tools/phone.sh`：只读直接 `tools/phone.sh adb ...`；
  装包/force-stop/点屏/挂载前 `tools/phone.sh acquire --purpose "..."`，**干完立刻 release**；
  **绝不直接 adb force-stop**。上机前先看 `tools/phone.sh status` 的**持有者**，不是只看"空闲兜底时间"。
- 反编译优先 REA MCP（`mcp__rea__*`，先 `open_binary` 只传 path）；不可用时用 NDK
  `~/tools/android-sdk/ndk/29.0.14206865/toolchains/llvm/prebuilt/linux-x86_64/bin` 的
  `llvm-objdump` / `llvm-readelf` / `llvm-objcopy`，并在 HANDOFF 注明原因。

## 6. 建议的排查顺序（一次只改一个变量）

1. **先做假设 A 的判别**（离线 + 一条日志，1–2 小时）：
   照片拍一张、风光拍一张，各自打印 `basicToneRefUnregisterV1` 里的 mode / 初始化状态 / 调用次数。
   - 风光出现**第二次** uninit（或 uninit 一个未 init 的实例）→ 假设 A 成立 → 改 exclude 列表/分支。
   - 两边都是单次 → 转假设 B。
2. **假设 B**：给 `ApsCapDecisionRearNormal24624` 的 aiScenery 分支补 palette 节点 + 依赖
   （照 Muse 的 1.6 KB 共用例程做，注意 `aps_algo_rsp` 的 `rspUninit` 依赖）。
3. **假设 C**：改 shim 的引用计数（最后手段，因为它会影响照片/人像两条已验收的路径）。
4. 每改一处：**先写回滚步骤** → 上机 → 抓 tombstone + 拍一张量成片 → 再改下一处。

## 7. 验收（Zeku 的标准）

- 风光：调色盘网格两个极值各拍一张，成片**明显不同**（平均差 > 30，且不是单一亮度通道）；
  预览与成片观感一致；
- **拍完静置 90 秒相机不崩**（这是本任务的核心指标，前面所有失败都栽在这）；
- 关掉开关后，照片 / 人像 / 风光三个模式**一起**回到原厂滤镜（无调色盘入口、无 palette 挂载）；
- 不破坏已验收的照片 + 人像调色盘（改完必须回归这两条）；
- 不碰 `AGENTS.md §9` 冻结项，不破坏 POP 三件套挂载。

## 8. 交付

- 工作树 `wt/palette` 提交（改动说明：现象/根因/改法/验证/回滚）；
- 新 APK 放 `_builds/palette-<commit>.apk` + sha256，并 `tools/phone.sh adb install` 记录；
- 若改了库，把打完补丁的库放 `module/lafa_look/payload/palette/libs/`，重打 `module/OmniCam Hydrogen.zip`；
- `docs/HANDOFF.md` **新写一轮（第 184 轮）**：现象/根因/改法/验证/设备状态/待办；§0 的调色盘条目同步；
- 证据放 `artifacts/palette-normal/round184/`（成片、tombstone、关键日志、A/B 统计）；
- 收工：**重启一次**确认回到干净状态（本任务的退化状态只有重启能清）、清 `/data/local/tmp` 本轮临时目录、
  还租约、恢复安全基线（调色盘默认关）。

## 9. 已知风险

- **改原生库是高风险**：`libAlgoInterface.so` 79 MB，改动涉及代码段扩展（`p_filesz/p_memsz`）与
  流水线数组布局，错了就是相机起不来。**改前必须**：pull 原厂库留底 + 记 md5，并确认
  `palette.sh off`（撤挂载）能一键恢复。
- 若证明风光这条路走不通，**如实写进 HANDOFF 再向 Zeku 提备选**
  （只保留照片 + 人像用调色盘 / 风光拍后 LUT），**不要默默降级**。
- 判定"修好"必须拍一张并量成片亮度/颜色，**不能只看请求参数或日志**（第 183 轮教训）。
