# 反编译任务 · GT8 Pro 大师 JPG 实际使用哪张色表

请用 REA 对下列本地文件做只读反编译。目标机是 realme GT8 Pro（RMX5200 / lafa），相机版本 7.006.120。只追「大师模式 → 1× → 普通 JPG」的成片链。交付一份 Markdown 报告和能复核结论的短伪代码或汇编。测试和改代码由接手方另做。

## 输入

工作区 `~/OmniCam`。

| 顺序 | 文件 | 身份校验 |
|---|---|---|
| 必查 | `artifacts/libBasicTonePhoto_lafa.so` | Build ID `517e46d8951513e6ae0b6945d861c4ceb00959f8`，SHA-256 `e41fb15c8161d8202e19983d495b57c510ca9f736dc670d60891977b04537806` |
| 追参数来源时查 | `artifacts/libAlgoInterface_lafa.so` | SHA-256 `3c402fa72ac62faa92784a0e1a3eb724f5e06b6b55b8cc239b6c9e3bf88f667c` |
| 确认主图输出交接时才查 | `artifacts/libAlgoProcess_lafa.so` | SHA-256 `ace541e2a0e8e14659d84b410f5f174558a7efb1a140e9f804e90432db9827a4` |

已有资料见 [HANDOFF 第 154 轮](HANDOFF.md) 和 `lafa-port/app/src/main/cpp/` 下的 `gr_basictone.cpp`、`master_color.cpp`、`pop_path_remap.cpp`。这些源码说明注入想做什么，目标库决定厂商相机实际怎么做。下文入口是目标 ELF 的符号虚拟地址，请先复核文件身份和地址。

## 已测现象

- Canon 单色取景确实变成黑白，普通 JPG 仍有颜色。
- 短测开启 `master_bt_only` 后，JPG 走 `ALGO_OFFLINE_MFNR`，APS 拍摄模式是 `professional=7`。缩图输入 1280×960、主图输入 4096×3072，各有一次 `getLmtParamsV1 → processCore → loadLut`，两次都生成并传入各自的 Canon 单色色表目录。缩图、主图和最终落盘 JPG 是三个要区分的观察点。
- 实验在 `loadLut` 入口写过对象 `this+0x08` 的路径缓冲区，并把 `this+0xeb0` 写成 `-1`。另一次实验只在调用原函数期间把 `ProcessParam+0x10` 改成 `0`，试图进入大师 64³ 读表分支。两次的最终 JPG 都仍有颜色。日志只证明目录被传入，真实读取、选表和像素应用尚未观测。
- 复查源码发现，Muse 模块生成的是目录顶层的 `LMTLut0` 等 64³ 色表。路径重映射只识别顶层的 `LMTLut0..9`。如果相机请求 `<live>/<key>/Photo/Sensor2/LMTLut0`，目前的规则会把它映射到 `/odm/etc/camera/basictone/lmt/Photo/Sensor2/LMTLut0`。这是一个可核对的路径假设。请确认实际传入的 Sensor 编号和路径，示例里的 2 仅展示格式。

## 请回答的三个问题

### 1. 文件请求到哪里，读成功后放在哪里

从 `BasicTone_OGL::loadLut`（`0x518c4`）沿 `BasicTone::read3DlutSet`（`0x4c94c`）、`mallocLutCPU`（`0x4a094`）到 `LMTLutFramereadFile`（`0x4dc28`）。核对 `CamMode=1/0` 分别选择的配置文件、目录模板、Sensor 编号来源、文件编号和数量、元素类型及读入字节数。列出模板里目录基址来自对象哪个字段，以及底层打开文件的函数。

请答清 `this+0xeb0=-1` 使哪些缓存失效。再给出路径改写后仍会复用旧表、读失败、改读原厂文件或走保底表的条件。路径拼出来、成功打开、完整读入应当分别给证据。

### 2. 读进来的表在哪些条件下真正参与成片

从 `BasicTone_OGL::processCore`（`0x53b14`）追 `loadContext`（`0x51c0c`）、`readLMTXML`（`0x4d51c`）和 `readLMTLut`（`0x4e744`）。画出选表、插值、合并到纹理或像素处理的最短链。标出哪些分支只处理 ODT、复用已经合并的表、从传入元数据取表或直接跳过 LMT，分别需要什么条件。

核对 `ProcessParam+0x10/+0x18/+0x19/+0x40/+0x41` 的宽度、赋值点和读取点。优先用 `libAlgoInterface_lafa.so` 的 `getLmtParamsV1`（`0x20349e0`）和 `doBasicToneProcessV1`（`0x203617c`）说明 APS 模式 7 怎样形成 BasicTone 的 CamMode、这些条件位及外带表参数。APS 拍摄模式与 BasicTone CamMode 是不同参数。重点说明为什么仅改 CamMode 有可能依旧走不到自定义 LMT。

### 3. 哪个处理结果会成为最终 JPG

若静态证据显示自定义 LMT 所在分支能更新输出，继续追主图输出 buffer 到后续处理和 JPG 编码的交接。需要时再开 `libAlgoProcess_lafa.so`。指出能区分「只改缩图」「主图确实用新表」「主图用过新表但后续被另一个 buffer 取代」的最短观测点。优先追实际调用和 buffer 来源，按日志时间相邻只能提出假设。

## 交付格式

请保存为 `docs/master-color-jpg-decompile-report.md`，或把同样内容发回来。报告按以下顺序组织。

1. **先给判断。** 分别说明基线和强切 CamMode 的实验，目前证据支持哪个解释，哪个条件仍未知。如果静态分析无法确认那次拍摄实际用了哪张表，把文件名和选表结果注明为待真机确认。
2. **给一张证据表。** 每行列出阶段（文件请求、读入、选表、应用、主图交接）、库与相对地址、关键条件、字段或参数来源、回退行为。每个决定性分支附最短伪代码和对应地址。伪代码有歧义时贴相关汇编。
3. **给一项最小验证。** 提出一次大师 1× JPG 对照能补齐的最少记录，建议包括主图/缩图标识、CamMode 与决定是否用 LMT 的字段、最终文件路径和返回值、LUT 槽位或上传记录、主图输出标识。说明什么结果能区分「读取原厂表」「已读新表但未应用」「新表应用在别的图上」。若要改变一个变量，写出唯一改动及回滚方式，供接手方复核。
