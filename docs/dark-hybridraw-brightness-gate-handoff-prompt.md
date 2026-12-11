# 新窗口交接：离线定位 HybridRaw 第 8 帧 brightness 过滤门

> **本轮只做离线静态分析，不操作手机。**
> 主工作树：`~/OmniCam`。
> 目标：找出 `MainBinningPickFrame::process` 中 `frame 8 with abnormal brightness` 的判据及其怎样决定第 8 帧是否进入 sharpness 打分池。不能把未验证推断写成结论。

## 1. 已确认事实（不要重复验证）

### 暗片与候选池

- 暗片 HEIC：mean≈5–7（×14 后结构正常）；MakerNote `fType 61 / bkMode 28 / hdrStat 1 / lightUp 0 / cvtm -1`。正常片 mean≈105–115、hdrStat 2、lightUp 1、cvtm 176/144。
- 暗片 9 帧计划：`EV=[0,-21,0,-21,0,-21,0,-21,-33~-39]`；`EV0Count=4 / EV12Count=4 / EV24Count=1`。index 8 是**负 EV 短曝光帧**，不是长曝光帧（旧说法已更正）。
- 第 8 帧 `brightGain[8]` 实测 25–82 倍；补偿增益本身用于曝光归一，但会放大噪声。
- 9 帧暗片现场：第 8 帧分数最高（Sharpness 3.6–4.9），被选为 base；其他正常 EV0 分数约 1.8–2.2。暗片根因为错误 base 后只落盘线性帧。

### 最关键对照

- 台灯场景 17 张：全是 9 帧计划，EV0=4、EV12=4、EV24=1；第 8 帧都触发 `frame 8 with abnormal brightness`，均正常。
- 暗片历史：
  - hit-203657：5 张暗，`brightness[8]/brightness[0]≈1.023–1.034`，无 abnormal 行，第 8 帧入打分池。
  - hit-184403 18:43:45：暗，ratio≈1.035，无 abnormal 行，第 8 帧入池；18:43:56：正常，ratio≈0.904，有 abnormal 行，第 8 帧被排除。
  - hit224138 22:40:56：暗，ratio≈1.000，无 abnormal 行，第 8 帧入池。
- 这些样本显示约 ±4% 分离，但**只是经验样本推断**，不得称为代码已证实的固定阈值。
- 判空不是竞态：暗/亮 9 帧样本都对 5 帧打出 `NULL != rgbImage:1`。差别是第 8 帧是否通过候选过滤。
- 蒙镜头只出 6 帧全 EV0 MFNR；暗房+灯入画可出 9 帧。触发 9 帧需要高动态范围，不是单纯更暗。

### 当前代码定位

- 库：`artifacts/libOPAlgoCamHybridRaw.so`，SHA-256 `d91e5eff545486d68bf0346c763a6ff59aff964360b544c448176be49deaaecd`；设备 /odm 库与本地 MD5 一致。
- ELF arm64。宿主 `objdump` 不支持 AArch64；Python Capstone 5.0.7、readelf 可用。
- 函数：`MainBinningPickFrame::process` @`0x9cb9dc`，约 50 KB。REA/Ghidra 函数边界有误，不能依赖其伪代码。
- 正确字符串起点（注意 `strings -t` 命中有时是子串，不是字符串起点）：
  - `[PickFrame] dog_detect frameSharps[%d]: %f, faceRectSharpness...` @`0x2acdcc`
  - `[PickFrame] dog_detect frameSharps[%d]: %f, objectRoiRectSharpness...` @`0x2dd94a`
  - `frame %d with abnormal brightness` 位于 `.rodata` @约`0x2dd928`（需重新核对精确字符串起点；它与 dog_detect 格式串邻接）
  - `[HybridRawImpl] PickFrameResults Sharpness[%d]: %f` @`0x2b8000`；Pro @`0x2d937c`；Pro50M @`0x2b258d`。
- 打分循环 @`0x9cf698–0x9cf7e0`：index 在 x19；循环上界 x23 = `[sp,#0x178] >> 3`；x21 是单独跳过的 index（`cmp x19,x21; b.eq`）；x25 = `sp+0x4c8`，每帧 byte flag 非零则跳过，为 0 才继续打分。
- 循环入口附近：`0x9cf684 mov w21,w8`，需继续追 w8 来源；候选 flag 数组 x25 的写入点/生成逻辑尚未找到。
- 狗检测格式串引用在 `0x9cf6a0/0x9cf6a4`。先前已确认此处是打分入口区域。
- 已发现其它相关代码：`0x9cf548–0x9cf57c` 计算 faceBrightnessMean；`0x9cf5b4–0x9cf660` 算 std 和门控阈值；`0x9cf684` 开始打分循环。

## 2. 本窗口目标：从“写 Sharpness 数组 / 候选 flag”反向追过滤条件

按以下顺序做，一次一个假设：

1. **先定位 abnormal 日志的真实引用点**：精确读取 .rodata NUL 边界；全 .text 扫 ADRP→ADD（寄存器与指令间距都跟踪）及调用格式串解析。之前因把子串偏移当起点，漏了真实引用；避免再犯。
2. 定位此日志调用的分支条件，记录 compare/tst/cset、输入寄存器、阈值常量和来源。由该点反向追 brightness[8] 与 EV0 brightness 的计算/比较。
3. 追 x25（`sp+0x4c8`）候选 byte flag 所有写入：包括栈指针别名、STRB、向量/批量写入；找它如何由 EV list、brightness abnormal 判断和 frame index 构建。
4. 从 `0x9cf684 mov w21,w8` 反向追 w8 赋值：确定“被跳过的特定 index”到底是什么、何时等于 index 8。
5. 把静态条件代入样本：台灯 17 正常、203657 5 暗、184403 暗/亮、224138 暗。逐项核对代码预测，不可只挑支持样本。
6. 若静态代码显示 ratio/±4%，再核实精确运算与常量；否则修正文档中的经验阈值。任何证据不足都明确标为“未证实”。

## 3. 已证伪/禁止重复

- `baseframeid=0`：有效且热读；20 张正常，但全场景牺牲自动挑清晰 EV0，当前默认关闭。
- `baseframeid=8`：8 帧计划越界 SIGSEGV 两次；不要再设任何非 0 值。
- `evlistcheck=1`：14:19 哈苏超清下 SIGABRT；19:37 照片模式 9 帧计划下也 SIGABRT，栈在 `MainBinningPickFrame::process @0x9d77c8`。属性已清空，不是可用修复，不要再上机测试。
- “9 帧计划必暗”已证伪：台灯场景 17/17 九帧正常。
- “等帧到齐竞态”已证伪：暗/亮样本输入帧均非空，判空次数一致。
- “原厂只按奇偶判断 EV0”不成立为通用规则：4 帧全 EV0 时下标 0..3 都会打分；9 帧计划里第 8 帧是异常候选。
- 本窗口纯离线：不要操作手机、改属性、改模块默认值或进行拍摄。

## 4. 环境/交接记录

- 主树：`~/OmniCam`
- 关键证据：`artifacts/dark-photo/round266/{hit224138,hit-203657,hit-184403}/logcat.txt`；本次台灯日志/照片：`artifacts/dark-photo/round272/`。
- HANDOFF 最近 commits 包括：`a99be72`（亮度过滤器证据闭合）、`5ecc027`（evlistcheck abort 记录），详见 `docs/HANDOFF.md`。
- 当前设备最后检查：`evlistcheck=[]`、`baseframeid=[]`，租约空闲；但本任务是纯离线，不必再查设备。
- 新窗口完成后：在 `docs/HANDOFF.md` 追加一段说明（明确分开静态证据/样本推断/未知），只提交本次文档改动；不要对 artifacts 整库 `git add -A`。
