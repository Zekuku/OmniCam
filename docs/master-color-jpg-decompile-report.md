# 大师 JPG 实际使用哪张色表 —— GT8 Pro（RMX5200 / lafa，相机 7.006.120）静态反编译报告

- 日期：2026-11-24
- 范围：只追「大师模式 → 1× → 普通 JPG」的成片链接口，不做真机验证、不改代码。
- 方法：REA（Ghidra 12.2）只读反编译 + 本机 NDK llvm-objdump 定点核对。
- 结论分级：**确证**＝指令/伪代码直接可见；**推断**＝由确证事实推出、缺一个运行期取值；**待真机**＝静态无法判定。

## 0. 输入与身份

| 文件 | SHA-256 | 本次用途 |
|---|---|---|
| artifacts/libBasicTonePhoto_lafa.so | e41fb15c8161d8202e19983d495b57c510ca9f736dc670d60891977b04537806 | 主目标：读盘、选表、应用、主图输出 |
| artifacts/libAlgoInterface_lafa.so | 3c402fa72ac62faa92784a0e1a3eb724f5e06b6b55b8cc239b6c9e3bf88f667c | APS 侧：ProcessParam 形成、CamMode 赋值 |
| artifacts/libAlgoProcess_lafa.so | ace541e2a0e8e14659d84b410f5f174558a7efb1a140e9f804e90432db9827a4 | 本次未需要（主图交接在本库已闭合到输出 buffer） |

Build ID 与任务书一致（517e46d8951513e6ae0b6945d861c4ceb00959f8）。

**地址约定**：本文全部用 **ELF 符号虚拟地址（文件内相对地址）**，与任务书一致。REA/Ghidra 里显示的是 **+0x100000**（Ghidra image base 0x100000），例如 0x518c4 在 REA 中是 0x1518c4。已用 llvm-nm -D 逐条核对符号名与地址。

## 1. 先给判断

### 1.1 基线（Canon 单色取景黑白、JPG 仍有色）

**静态证据最支持：成片 BasicTone 这一路没有把新表读进来，而且不是「读了但没生效」。** 两个可独立成立的原因，都不需要「读失败」：

1. **LMT 读盘分支根本没进（确证的门控 + 推断的运行值）**：loadContext 里是否调用 readLMTXML/readLMTLut 由 ProcessParam+0x40、+0x41、+0x19 三个字节决定（见 §2.3.6）。CamMode(+0x10) 只决定读哪个 .ini、路径带不带 Photo/SensorN。若 +0x40==0，任何 CamMode 都不会读 LMT。
2. **CamMode==1 时路径被规则改回原厂（确证）**：CamMode 1 的模板是 <LMT目录>/Photo/Sensor<N>/LMTLut<i>；而当前 masterColorRemapPath（lafa-port/app/src/main/cpp/master_color.cpp:514-530）对 live 目录里**不在顶层**的名字一律改写成 /odm/etc/camera/basictone/lmt/<name>。也就是说 <live>/<key>/Photo/Sensor2/LMTLut0 会原样落到 /odm/etc/camera/basictone/lmt/Photo/Sensor2/LMTLut0——路径拼对了、打开成功了，但读的是 ODM 那一份。原厂这份是恒等表（HANDOFF §4.2），但 2026-11-24 实测该处 32 个槽正被 lafa_look bind 挂着我方 look 表（§2.7），所以「读到什么」取决于当时的挂载状态。

两者都会表现为「目录确实传进去了，JPG 仍有颜色」。

### 1.2 强开 master_bt_only + 只把 BasicTone CamMode 改到 0 的实验

先给一个**会改变问题性质的确证事实**：APS 侧 doBasicToneProcessV1（0x203617c）自己就会把 **APS 拍摄模式 7 映射成 BasicTone CamMode 0**（0x2039094: str wzr,[sp,#0x2770]；判定掩码与 getLmtParamsV1 同一张表 {7,29,33,34,37,38}；掩码里的 33=大师、37=GR 与项目已知一致，7=专业模式见 HANDOFF 第154轮，见 §2.3.8）。所以「把 +0x10 强改到 0」很可能**本来就已经是 0**，这个实验大概率没有改变任何东西。

在这张前提下，仍彩色最可能的解释按可能性排序：

| # | 解释 | 需要的运行期证据 | 现在的把握 |
|---|---|---|---|
| A | +0x40==0（模式 7 的 stage 1 下等于 isAlgoEnabled(data, 84) 为假）→ 不进 LMT 分支 | loadContext 的 Flag_x_x_x_x_x 日志里第 2 位 | **最可能**；确证门控存在，运行值待测 |
| A2 | +0x40==0 且 +0x19==1（ODT 请求）→ 走 ODT-only：只应用厂商 64³ ODT（master ini 里 ODT=1、两槽都在），LMT 不读 | Flag_ 第 2、4 位 | 与 A 同级；A 与 A2 都要求 +0x40=0 |
| B | 进了 LMT 分支但 ini/尺寸不匹配 | — | **已排除**：真机实测 master ini 为 LMT=1 / 64³ / 6 槽，live 表 3,145,728 B 完全吻合（§2.7） |
| C | CamMode 强改没有作用到 loadContext 看到的那个 ProcessParam（对象不是同一个 / 调用方重建） | loadLut 的 currCameMode 日志 + 钩子打印的 +0x40/+0x41 | 可能性低（伪代码里 +0x10 就是 CamMode） |
| D | 新表确实读入并上传了，但主图输出 buffer 之后又被另一路覆盖 | 需要下游（libAlgoProcess / JPG 编码）观测同类 buffer | 本库静态无法排除 |

**待真机确认（任务书要求标注）**：那次拍摄实际用的文件名、实际 CamMode、实际选中的 LUT 槽位，静态都无法确认。ini 的开关与尺寸已由 §2.7 实测补齐；仍要运行期才能确认的只剩两项：Flag_*（+0x40/+0x41/+0x19）与 <live>/<key> 下 LMTLut<i> 的 fopen 路径/返回值。

## 2. 证据表

### 2.1 函数清单（均已按符号名核对）

| 库 | 符号 | 地址 | 大小 |
|---|---|---|---|
| BasicTone | BasicTone_OGL::loadLut(CamMode) | 0x518c4 | 0x348 |
| BasicTone | BasicTone::read3DlutSet(char const*) | 0x4c94c | 0xbd0 |
| BasicTone | BasicTone::mallocLutCPU(CamMode) | 0x4a094 | 0x160 |
| BasicTone | BasicTone::LMTLutMalloc(CamMode) | 0x4a1f4 | 0x298 |
| BasicTone | BasicTone::LMTLutFrameMallocOTM(CamMode) | 0x4a48c | 0x2c0 |
| BasicTone | BasicTone::LMTLutFramereadFile(int,CamMode) | 0x4dc28 | 0x374 |
| BasicTone | BasicTone::readLMTXML(CamMode) | 0x4d51c | 0x70c |
| BasicTone | BasicTone::readLMTLut(int,int) | 0x4e744 | 0x1120 |
| BasicTone | BasicTone_OGL::loadContext(Fmt,Fmt,void*,void*) | 0x51c0c | 0x19e4 |
| BasicTone | BasicTone_OGL::processCore(Image*,Image*,void*,void*) | 0x53b14 | 0x984 |
| BasicTone | BasicTone_OGL::init(void*) | 0x51000 | 0x8a8 |
| BasicTone | BasicTone::freeLutCPU() | 0x4c164 | 0x6b8 |
| BasicTone | BasicTone::readSensorPhysicId(int) | 0x4fda4 | 0x1d0 |
| BasicTone | BasicToneRender::init(...) | 0x55078 | 0x90c |
| BasicTone | BasicToneRender::process(...) | 0x559ec | 0x440 |
| AlgoInterface | android::getLmtParamsV1(ProcessParam&,AlgoProcessData*,int) | 0x20349e0 | 0x179c |
| AlgoInterface | android::doBasicToneProcessV1(OCamBasicToneV1*,AlgoProcessData*,int,vector&,int) | 0x203617c | 0x8cb8 |

### 2.2 阶段证据表（任务书要求的五阶段）

| 阶段 | 库/地址 | 关键条件 | 字段/参数来源 | 回退行为 |
|---|---|---|---|---|
| **文件请求**（配置） | read3DlutSet 0x4c94c | CamMode==1 → Normal.ini；==5 → Dolby.ini；其它（含 0）→ Master.ini | 配置目录基址 = this+0x808（init 的 paths[3]，Set 路径）；CamMode 来自 ProcessParam+0x10 | 读不到 ini 时字段是否保持旧值**未逐条验证**（推断：readIniKeyInt 失败不改写 → 可能沿用上一份 ini 的开关） |
| **文件请求**（LMT 表） | LMTLutMalloc 0x4a1f4 / LMTLutFramereadFile 0x4dc28 | CamMode==1 → <LMT>/Photo/Sensor<N>/LMTLut<i>；否则 <LMT>/LMTLut<i>（无 Photo/Sensor） | LMT 目录基址 = this+0x8（init 的 paths[0]）；N = LMTUseSensor 数组下标 0..count-1；i = 0..LMTLutNum-1 | 打开失败 → 返回 -1，但已 malloc 的槽位指针仍留在 this+0xd70（未初始化内容），没有原厂回退 |
| **文件请求**（触发表） | readLMTXML 0x4d51c | CamMode==1 → TriggerBINPhoto_Sensor<this+0xd14>；否则 TriggerBIN | this+0x808；this+0xd14 = ProcessParam+0x14 经 readSensorPhysicId 校验（<4 才接受） | 读不到 → this+0xdd8==0，readLMTLut 立刻返回，d48 保留 LMTLutMalloc 预读的 LMTLut0 |
| **读入** | LMTLutFramereadFile 0x4dc28 | fread(buf,4,lut_size^3*3)，元素 float32；32³=98,304 floats=393,216 B；64³=786,432 floats=3,145,728 B | lut_size=this+0xc9c，lut_size³=this+0xca0；每槽 malloc ca0*12 B（3 平面 R/G/B 连续） | fread 数量不等 → 关闭文件、返回 -1，槽内容不确定 |
| **选表** | readLMTLut 0x4e744 | 先用 lux（+0x38，CamMode1）或（CamMode0）由 +0x2c/+0x30/+0x34 算出的 lux 取 4 个槽：lux 段×CCT 段双线性 | 槽索引 = i + LMTLutNum*sensor（LMTUseSensor!=1 时） | this+0xdd8==0 直接返回；否则无论文件是否读成功都混合 |
| **应用** | loadContext 0x51c0c → load3DLut<half> → GLTexture3D(0xf00) | 见 §2.3.6 门控树；LMT-only 要求 +0x40!=0 && +0x41==0 && +0x19==0 && switch/LMT!=0 | 混合结果 this+0xd48；尺寸 = this+0xc9c | 未建纹理 → iVar6=0，shader 不含 merge 段，直通输出 |
| **应用**（shader） | BasicToneRender::init 0x55078 / process 0x559ec | 仅当 param_14(iVar6)!=0 时 shader 才含 lookup3dLut(mergeLutTexture, imergeLutLevel)；process 把 0xf00 绑到该 uniform，imergeLutLevel = lut_size-1 | setParams 0x559cc | 无 merge 段 = 只做 YUV→YUV 直通 |
| **主图交接** | processCore 0x53b14 | param_2 = 输出 Image（AHardwareBuffer @+0xa0）；GL framebuffer 直接挂该输出的纹理；最后 saveOutImg(param_2) 写回同一 buffer | 输入 param_1 宽高 @+0/+4、格式 @+0x1c | 本库内**原地写**；不产生第二份主图 |

### 2.3 决定性分支（最短伪代码 + 地址）

#### 2.3.1 loadLut：缓存与 ini 选择（0x518c4）

```c
// 0x51994: ldr w6,[this,#0xeb0]（m_preCameMode） 0x519b4: ldr w8,[this,#0xea8]（m_iMalloced）
if (m_iMalloced == 1) {
    if (m_preCameMode == cm) return 0;          // 0x51adc 比较，命中即跳过全部读盘
    freeLutCPU(this);                            // 0x4c164
    read3DlutSet(this, cm==1 ? "SimTool_Photo_Normal.ini"     // 0x125d3e
                     : cm==5 ? "SimTool_Dolby.ini"            // 0x125d2c
                             : "SimTool_Photo_Master.ini");   // 0x12378a
    mallocLutCPU(this, cm);                      // 0x4a094
} else if (m_iMalloced == 0) {
    read3DlutSet(...); mallocLutCPU(...); m_iMalloced = 1;    // 0x51a6c
}
m_preCameMode = cm;                              // 0x51bf4
```

**this+0xeb0 = -1 使哪些缓存失效（确证）**：它只是把 m_preCameMode 弄成「不等于本帧 CamMode」，从而在 **m_iMalloced==1** 时强制走 freeLutCPU → 重新读 ini → 重新 malloc/读 LUT 这一整段。它**不**失效：配置目录（0x808）、TriggerBIN 读入（每次 loadContext 都现读）、GL 纹理与 render 对象（每次 processCore 重建）、<LMT>/BaseLut（0xed0，只在 init 读一次；本库这条链上未被消费）。若在 m_iMalloced==0（首帧）时置 -1，没有额外效果——首帧本来就读。

#### 2.3.2 read3DlutSet：配置路径与字段（0x4c94c）

```c
snprintf(buf, 0x200, "%s/%s", this+0x808, ini_name);       // 0x4c98c 附近
readIniKeyIntArr("SensorInfo","LMTUseSensor", buf, this+0xc74, this+0xce4); // 数组 + 个数
readIniKeyInt   ("LMTLut","lut_size",  buf, this+0xc9c);   // 32 或 64
this->ca0 = c9c*c9c*c9c;
readIniKeyInt   ("LMTLut","LMTLutNum", buf, this+0xcd4);
readIniKeyInt   ("SCLut","lut_size",   ..., this+0xcac);
readIniKeyInt   ("SCLut","SCLutNum",   ..., this+0xcdc);
readIniKeyInt   ("CMCWLut","lut_size", ..., this+0xcb4);
readIniKeyInt   ("CMCWLut","CMCWLutNum",..., this+0xce0);
readIniKeyInt   ("ODTLut","lut_size",  ..., this+0xca4);
readIniKeyInt   ("ODTLut","ODTLutNum", ..., this+0xcd8);
readIniKeyInt   ("switch","LMT",   buf, this+0xce8);       // ★ 是否启用 LMT
readIniKeyInt   ("switch","SC",    buf, this+0xcec);
readIniKeyInt   ("switch","CWCM",  buf, this+0xcf0);
readIniKeyInt   ("switch","ODT",   buf, this+0xcf4);
readIniKeyInt   ("switch","Vig",   buf, this+0xcf8);
readIniKeyInt   ("switch","Merge", buf, this+0xcfc);
```

注意 freeLutCPU 用的是**上一份 ini** 的开关值，所以跨 CamMode 切换时（例如 Normal→Master）释放的集合可能与新分配集合不同；不会造成「旧表被当新表用」，但会留下未释放的旧 buffer（泄漏），排查内存时要知道。

#### 2.3.3 LMTLutMalloc / LMTLutFramereadFile：路径模板（0x4a1f4 / 0x4dc28）

```c
// LMTLutMalloc(this, cm)
this->d48 = malloc(ca0 * 12);                              // 混合后的表
if (cm == 1) snprintf(p,"%s/Photo/Sensor%d/LMTLut0", this+8, this->ce4 - 1); // 注意 -1
else         snprintf(p,"%s/LMTLut0", this+8);
f = fopen(p,"rb");                                          // ← bionic fopen → 我们的路径钩子
if (!f) return -1;                                          // 不 free d48，不替换为原厂表
fread(d48, 4, ca0*3, f);

// LMTLutFramereadFile(this, sensor, cm)   —— 由 LMTLutFrameMallocOTM 对 0..ce4-1 各开一个线程调用
if (cm == 1) snprintf(base,"%s/Photo/Sensor%d/LMTLut", this+8, sensor);
else         snprintf(base,"%s/LMTLut", this+8);
for (i = 0; i < cd4 /*LMTLutNum*/; i++) {
    slot[i + cd4*sensor] = malloc(ca0 * 12);
    snprintf(name, 0x200, "%s%d", base, i);                  // 0x1274a8 = "%s%d"
    f = fopen(name,"rb");
    fread(slot[...], 4, ca0*3, f);                           // 数量不等 → 返回 -1，槽保留未初始化内容
}
```

**Sensor 编号来源（确证）**：物理 ID 来自 ProcessParam+0x14（APS 侧 doBasicToneProcessV1 用 AlgoProcessData+0x24 查表 0x23f884 得到），readSensorPhysicId 接受 <4 的值并写 this+0xd14；而 LMT 目录里的 Sensor%d 用的是 **LMTUseSensor 数组下标**（0..count-1），不是物理 ID 本身。LMTLutMalloc 预读的是 Sensor<count-1>（数组最后一项）。

#### 2.3.4 readLMTXML：触发表（0x4d51c）

```c
if (cm == 1) snprintf(p,"%s/TriggerBINPhoto_Sensor%d", this+0x808, this+0xd14);
else         snprintf(p,"%s/TriggerBIN", this+0x808);
f = fopen(p,"rb"); if (!f) { this->dd8 = 0; return -1; }
fread(&luxSize, 2, 1, f);                                  // 第一条 ushort = lux 段数
buf = malloc(luxSize*2); fread(buf, 2, luxSize, f);        // 各段长度
for (i...) { this->de0[i] = buf[i]; all += buf[i]*2; }     // 累计成偏移表
alloc(all*2); fread(buf, 2, all, f);                       // CCT 表
```

#### 2.3.5 readLMTLut：选表与插值（0x4e744）

```c
if (this->dd8 == 0) return;                     // 触发表没读到 → 不选表、不混合
lux = clamp(lux, 1, 999);  cct = clamp(cct, 1, 9999);
// lux 分档：在 de0[] 序列里找到第一个 >= lux 的段
// CCT：每段的小表里找第一个 >= cct 的项，得 k 与插值系数
// 4 个槽：lux 段 k 与其后一段，各取 CCT 相邻两项 → d04/d08/d0c/d10
// 权重：(1-luxW)*(1-cctW) 等四项；写 d48 = Σ w_j * slot[idx_j]
// 同时在 c26 生成 "LMTLut%d_%d_%d_%d" 名字供日志
```

**只有 LMT-only 分支（+0x40!=0、+0x41==0、+0x19==0）**在 lux/cct 来源上区分 CamMode：CamMode==1 取**传入元数据** ProcessParam+0x38/+0x3c（PhotoMode 子分支）；CamMode==0（大师）不用元数据，由 +0x2c/+0x30/+0x34 三个浮点算：lux=(int)(f0*10+0.5)，cct=(int)((f1/(f2+1e-4))*10+0.5)（0x5209c-0x5213c 是同一段算法的另一份内联）。而两个「全合并」分支（B2a 0x52380 / B2b 0x52060）**不看 CamMode**，一律用 +0x2c/+0x30/+0x34 现算 lux/cct（0x5209c 与 0x523a4 两处同样的计算）。

#### 2.3.6 loadContext：门控树（0x51c0c）★ 决定「读不读 LMT」

```c
loadLut(this, *(u32*)(param_4+0x10));           // CamMode
readSensorPhysicId(this, *(u32*)(param_4+0x14));
u8 f19=*(u8*)(p4+0x19), f40=*(u8*)(p4+0x40), f41=*(u8*)(p4+0x41);
// 0x52054: cbz f40 ; 0x52058: cbz f41 ; 0x5205c: cbz f19
```

| +0x40 | +0x41 | +0x19 | 走哪条（地址） | 是否读 LMT |
|---|---|---|---|---|
| 0 | 0 | 0 | 0x5252c：什么都不做 | 否 |
| 0 | 0 | ≠0 | 0x5232c → ODT 分支（要求 switch/ODT=1，否则跳过） | 否（只 ODT） |
| 0 | ≠0 | 0 | 0x52248 → SC+CWCM（toneLmt）；四个 tone 参数全 0 时直接跳过 | 否 |
| 0 | ≠0 | ≠0 | 0x5231c：跳过 | 否 |
| ≠0 | 0 | 0 | 0x522c0 → 要求 switch/LMT=1 → **LMT-only**（colorSpaceLmt） | **是** |
| ≠0 | 0 | ≠0 | 0x5252c：跳过 | 否 |
| ≠0 | ≠0 | 0 | 0x52380 → 要求 SC、CWCM、LMT 三个开关都=1；tone 参数全 0 → LMT+ODT 合并，否则 LMT+SC+CWCM(+ODT) 全合并 | **是** |
| ≠0 | ≠0 | ≠0 | 0x52060 → 要求 LMT/SC/CWCM/ODT 四个开关都=1 → 全合并 | **是** |

LMT-only 分支的 0x10 取值再分两种（确证）：

```c
if (*(int*)(p4+0x10) == 1) { readLMTXML(1); readLMTLut(*(int*)(p4+0x38), *(int*)(p4+0x3c)); } // 元数据 lux/cct
else if (*(int*)(p4+0x10) == 0) { readLMTXML(0); readLMTLut(lux_from_floats, cct_from_floats); } // 0x523a4 起
else { /* "not support error" 但仍会用 d48 建纹理 */ }
```

> 特别注意最后一行的 else：CamMode 不是 0/1（例如 5）却进了 LMT-only 分支时，**不重新读表**，直接用 d48 现有内容建纹理。这是「复用旧表」的一条实际路径。

#### 2.3.7 processCore / render / saveOutImg：写入哪个 buffer（0x53b14）

```c
lock(output->AHardwareBuffer);                       // 0xa0
iVar6 = loadContext(this, in->fmt, out->fmt, p3, p4); // 建表 + 建纹理 0xf00
if (render) render->process(inputTex, 0,0, in->w, in->h);  // 0x1559ec，绑 0xf00 到 mergeLutTexture
saveOutImg(this, out);                               // 0x544ec：结果写回 out 的 AHardwareBuffer
```

shader 只在 init(..., param_14=iVar6) 非 0 时包含：

```glsl
dstYuv = lookup3dLut(dstYuv.rgb, mergeLutTexture, imergeLutLevel);
```

process 里 setTarget(uniform_0x38, 1, tex0xf00.w, tex0xf00.h)、set(imergeLutLevel = *(int*)(this+0xd0))，而 d0 由 setParams 写成 lut_size-1（0x559cc）。所以「应用」这一步唯一的 3D LUT 输入就是 0xf00——无论它是 LMT、ODT 还是 SC/CWCM 合并出来的。

#### 2.3.8 APS 侧：哪来的 CamMode，哪来的 +0x40/+0x41（0x203617c / 0x20349e0）

**CamMode（+0x10）由 doBasicToneProcessV1 写，不由 getLmtParamsV1 写（确证）**。ProcessParam 是该函数栈上的对象（sp+0x2760，所以 +0x10 = sp+0x2770）：

```asm
; 0x203905c  tbz w8,#0 → 0x203906c
;   若某标志置位：
0x2039060  mov w8,#5
0x2039064  str w8,[sp,#0x2770]        ; CamMode = 5（Dolby）
; 否则看 APS 拍摄模式 AlgoProcessData+0x18：
0x203906c  ldr w8,[x22,#0x18]
0x2039070  cmp w8,#0x26               ; >38 直接走 fallback
0x2039078..0x2039088  mask 0x80|0x2000<<16|0x66<<32 = {7,29,33,34,37,38}
0x203908c  tst / b.eq 0x203951c
0x2039094  str wzr,[sp,#0x2770]       ; CamMode = 0（Master）
; fallback 0x203951c：
0x203951c..0x2039544  构造键 "retro_camera_mode"（0x1b0113）
0x2039548  bl 0x1522258               ; 取该设置（字符串→int）
0x2039550  bic w8,#1,w0 ; str w8,[sp,#0x2770]   ; CamMode = !retro
```

**传感器 +0x14**：0x20390b4-0x20390cc，(AlgoProcessData+0x24) - 2 查表 0x23f884（越界=0）→ sp+0x2774。

**调用点**：算法名向量里出现 "lmt" 时调用 getLmtParamsV1(&pp, data, stage)（0x20391a4）；整段 LMT 还额外受 isAlgoEnabled(data, 108) 控制（0x20391f4，假则跳到 0x203a91c 的另一条路）。

**getLmtParamsV1 写了什么（确证，均为 1/4 字节整存）**：

| 字段 | 宽度 | 写入点 | 值来源 |
|---|---|---|---|
| +0x18 | u8 | 0x2035b48（置 1）、0x2036008（清零） | 某分支标志，不参与 LMT 门控 |
| +0x1c | s32 | 0x2035c88 | 设置 master_mode_cyan_magenta（0x106668） |
| +0x20 | s32 | 0x2035c24 | 设置 master_mode_cold_warm（0x23176e） |
| +0x24 | s32 | 0x2035b80 | 设置 master_mode_saturation（0x1d3926） |
| +0x28 | s32 | 0x2035bd4 | 设置 master_mode_contrast（0x11776e） |
| +0x2c/+0x30/+0x34 | f32 | 0x2034b9c / 0x2034f34 / 0x20351b8 | 触发亮度三通道（用于 CamMode0 算 lux/cct） |
| +0x38/+0x3c | s32 | 0x20358e4 等 | 元数据 lux / CCT |
| +0x40 | u8 | 0x2035ca4（默认 1）、0x2035d94（=1）、0x2035da8（=0） | 默认 1；仅在 stage/模式命中时改写 |
| +0x41 | u8 | 0x2035dcc | (saturation\|contrast\|cold_warm\|cyan_magenta) != 0 |
| +0x10/+0x14 | — | **无写入** | 由调用方（doBasicToneProcessV1）设置 |

+0x40 的改写逻辑（0x2035d0c-0x2035dcc，汇编直读）：

- 先无条件 strh 1 → [p+0x40]（+0x40=1、+0x41=0）。
- stage==1 且 APS 拍摄模式 ∈ {7,29,33,34,37,38} 时：+0x40 = isAlgoEnabled(data, 84)（0x2035d7c mov w1,#0x54，0x2035d88 分支）。
- stage==0 时走另一条 "process_type"+<tid> 键（0x2035cb0-0x2035cf4：先把 gettid 的十进制写进 ostringstream，再把 "process_type" insert 到开头，推断键形如 process_type<数字>；语义未确认）：命中（(v & ~0x40)==0）→ +0x40=0；否则保持 1。
- 无论哪条，只要走到 0x2035dcc，就写 +0x41 = (四个 master_mode_* 任一非 0)。

**这意味着三件事**：
1. **APS 模式 7 本来就映射 CamMode=0**，「强切 CamMode」很可能没改变任何东西。
2. **真正的门是 +0x40**，在模式 7 的 stage 1 下就是 **isAlgoEnabled(data,84)**——decision tree 没开 ALGO 84，CamMode 改成什么都进不了 LMT 分支。
3. 用户把大师的饱和度/对比度/冷暖/青品红任一调成非 0，+0x41 就变 1，LMT-only 快路被换成「全合并」，此时还要求 SimTool_Photo_Master.ini 里 **SC 与 CWCM 开关都为 1**（0x52380），否则整段跳过。

### 2.4 字段速查（BasicTone 对象 / ProcessParam）

| 字段 | 含义 | 谁写 | 谁读 |
|---|---|---|---|
| this+0x8 | LMT 表目录（init paths[0]） | BasicTone_OGL::init 0x5111c（ldr x4,[x24]） | LMTLutMalloc / FramereadFile |
| this+0x208/0x608 | ODT / Vig 目录（paths[1]/[2]） | 同上 | ODT/Vig 读盘 |
| this+0x808 | 配置/触发目录（paths[3]，Set） | 同上（0x51148） | read3DlutSet / readLMTXML |
| this+0xea8 | m_iMalloced | loadLut 0x51a6c | loadLut |
| this+0xeb0 | m_preCameMode | loadLut 0x51bf4；构造清零 0x49fc8 | loadLut 0x51994 |
| this+0xc9c / 0xca0 | LMT lut_size / ³ | read3DlutSet | 选表、分配、纹理尺寸 |
| this+0xcd4 | LMTLutNum | read3DlutSet | 每 sensor 槽数 |
| this+0xce4 | LMTUseSensor 个数 | read3DlutSet | 线程数、槽偏移、LMTLutMalloc 的 -1 |
| this+0xce8..0xcfc | switch LMT/SC/CWCM/ODT/Vig/Merge | read3DlutSet | mallocLutCPU、loadContext 门控 |
| this+0xd14 | 物理 sensor 索引 | readSensorPhysicId | TriggerBIN 文件名、vig 表索引 |
| this+0xd48 | 混合后的 LMT（float32×3×lut³） | readLMTLut | load3DLut<half> |
| this+0xd70 | 槽指针数组 [count×Num] | LMTLutFrameMallocOTM | readLMTLut |
| this+0xdd8 | TriggerBIN 缓冲 | readLMTXML | readLMTLut |
| this+0xd04/08/0c/10 | 选中的 4 个槽索引 | readLMTLut | 日志 / 调试 |
| this+0xed0 | BaseLut（<LMT>/BaseLut，64³×3 floats） | init 0x51350 读入 | 本库内未见消费（0x582b8 是 GLFramebuffer 的同偏移假命中） |
| p4+0x10 | CamMode（0 大师/1 普通/5 Dolby） | APS doBasicToneProcessV1 | loadLut / loadContext |
| p4+0x14 | 物理 sensor ID | 同上（表 0x23f884） | readSensorPhysicId |
| p4+0x18/19/1a | 三个 bool（19 参与门控/ODT） | APS | loadContext、render init |
| p4+0x40/41 | LMT 请求 / tone 请求 | getLmtParamsV1 | loadContext 门控 ★ |

### 2.5 路径规则核对（任务书里的路径假设）

master_color.cpp:514-530 masterColorRemapPath：

```c
if (!strncmp(path, kLive, ...)) {
    rest = path + strlen(kLive); slash = strchr(rest,'/');
    name = slash + 1;
    if (!strcmp(name,"LMTLut0") || !strcmp(name,"key.bin") || strstr(name,".tmp")) return nullptr; // 原样
    if (!strncmp(name,"LMTLut",6) && name[6] between '1'..'9' && name[7]==0) {
        if (existsRaw(path)) return nullptr;         // 目录里有真表 → 原样
        snprintf(buf, ..., "%.*sLMTLut0", ...);      // 顶层 LMTLut1..9 → 顶层 LMTLut0
    } else {
        snprintf(buf, ..., "%s%s", kStockLmt, name); // 其它名字 → 原厂 ODM 同名
    }
}
```

**结论（确证）**：请求 <live>/<key>/Photo/Sensor2/LMTLut0 时，name="Photo/Sensor2/LMTLut0" 不满足 LMTLut1..9 规则 → 落到 /odm/etc/camera/basictone/lmt/Photo/Sensor2/LMTLut0。即 **CamMode==1 时，live 目录只对顶层文件名生效，带 Photo/SensorN 的请求会读原厂表**。任务书里的这条假设成立。

反过来说：CamMode==0 时模板是 <live>/<key>/LMTLut<i>，与 live 目录结构完全匹配，只有 LMTLut1..9→LMTLut0 的合并规则参与（且目录里有同名真表时不改写）。

### 2.6 复用 / 读失败 / 回退 / 保底（Q1 后半）

1. **仍会复用旧表**：
   - m_preCameMode == CamMode 时 loadLut 直接返回（0x51adc），路径改了也不会重读——但钩子用 strcmp 判断，路径真变了才写 -1，所以同目录同 CamMode 的连续帧复用是有意的。
   - LMT-only 分支遇到 CamMode∉{0,1} 时**不重读**，直接把 d48 现有内容上传（0x5232c 附近 "not support error"）。
   - readIniKeyInt 失败时字段不改写，可能沿用上一份 ini 的开关（属推断，需看读 ini 的失败路径）。
2. **读失败**：fopen 失败或 fread 数量不符 → 函数返回 -1，但已 malloc 的槽位仍在 d70 数组里且内容未初始化；readLMTLut 不检查成功与否，照样按索引混合 → **结果是未初始化内存，不是原厂表**。这是「路径指错」最危险的一种表现（画面可能花/偏色，也可能碰巧接近正常）。
3. **改读原厂文件**：live 目录里任何非顶层名字（含 Photo/SensorN/...）都改回 /odm/etc/camera/basictone/lmt/<name>。
4. **走保底表**：本库没有「LMT 读失败 → 用原厂 LMT」的分支；唯一的「保底」是 readLMTXML 失败时 readLMTLut 直接返回，此时 d48 里只有 LMTLutMalloc 预读的单个 LMTLut0。BaseLut（0xed0）在本库这条链上未被消费。

### 2.7 真机实测（2026-11-24 21:40，只读）

设备在线（3B15AF00R3900000 / RMX5200）。实测把 §1.2 的 B 假设排除掉了。

**目录分工（证实 §2.3）**：配置目录 this+0x808 = /odm/etc/camera/basictone/setting（ini 和 TriggerBIN 在这里）；LMT 目录 this+0x8 = /odm/etc/camera/basictone/lmt。

| 项 | SimTool_Photo_Normal.ini（CamMode 1） | SimTool_Photo_Master.ini（CamMode 0） |
|---|---|---|
| LMTUseSensor | 0/1/2/3 → 4 个 | 0/ → 1 个 |
| LMT lut_size / Num | 32 / 8 | 64 / 6 |
| SC lut_size / Num | 32 / 9 | 16 / 9 |
| CWCM lut_size / Num | 32 / 9 | 16 / 9 |
| ODT lut_size / Num | 64 / 2 | 64 / 2 |
| switch LMT/SC/CWCM/ODT/Vig/Merge | 1/0/0/0/0/0 | 1/1/1/1/1/1 |
| 文件 mtime | 2026-11-07 23:09（被改过） | 2026-10-05 18:20（原厂） |

**触发表**：setting/TriggerBIN 38 B，TriggerBINPhoto_Sensor0..4 各 52 B，都在 → readLMTXML 不会因缺文件失败。TriggerBIN 解析：lux 段数=2、两段 CCT 项数=3/3，随后 16 个 u16 偏移表，与伪代码 readLMTXML 里 uVar10 = 4 + Σ(len×2) = 16 一致。

**表文件**：
- 顶层 LMTLut0..5 = 3,145,728 B（64³×3×float32），与 master ini 的 64/6 吻合；内容是一张真实色彩变换（纯红 → [1.00, 0.32, 0.43]、纯绿 → [0.13, 0.94, 0.59]），**不是恒等**，是厂商自己的大师 LMT。
- Photo/Sensor0..3/LMTLut0..7 = 393,216 B（32³），与 normal ini 的 32/8 吻合。这些路径当前 32/32 被 lafa_look bind 挂载（mount 显示 dm-42），模块 status 自报「look 设为原厂，但还挂着 32/32 个槽位（没撤干净）」→ **此刻读 ODM 的 Photo 槽，读到的是我方 look 表**，不是原厂恒等表。
- 顶层 6 个槽也被模块挂成「原厂副本」（status: master ok 6/6）；本文拉到的就是副本内容（sha256 见下）。

**154 轮实验现场（live 目录）**：16:38–16:47 生成的目录（p03900 / p04000 / mb03908 / mb04007 / t03908 / t03959 / t04007）每个只有 **LMTLut0 = 3,145,728 B（64³）** → 与 master ini 的 64/6 **尺寸完全匹配**。B 假设（尺寸不符）排除。

**表内容**：live 表 R≈G≈B（最大差 4e-4），确认是黑白表；但数值域偏亮——均值 0.88，中灰 (32,32,32) → 0.877，纯红→0.93、纯绿→1.00、纯蓝→0.99。若这张表真被 BasicTone 应用，成片应接近白片；154 轮成片是正常彩色 → **反证这张表没有被应用**。同时提醒接手方：修好门控后若直接应用这张表，可能得到过曝黑白，需先核对烘焙域/权重（与门控问题并列的第二个缺陷）。

**本地证据（artifacts/master-color-jpg/device/）**：

| 文件 | 大小 | sha256 前 8 位 |
|---|---|---|
| stock_lmt_top_LMTLut0.bin | 3,145,728 | 839cfc33… |
| live_p03900_LMTLut0.bin | 3,145,728 | df778ccd… |
| live_mb03908_LMTLut0.bin | 3,145,728 | 7124a086… |
| TriggerBIN.bin | 38 | 51829244… |

**更新结论**：配置侧全部可用（LMT=1、64³、6 槽、触发表在、live 表尺寸对）。154 轮「仍彩色」只剩两条：① 门控（+0x40/+0x19）没进 LMT 分支（A / A2）；② 进了但主图被下游覆盖（D）。B 已排除。

**风险提示（非本任务）**：SimTool_Photo_Normal.ini 的 mtime 是 2026-11-07，且它在 setting/ 下没有 .bak、没有 bind mount → 是**真写到了 /odm**；原厂内容目前没找到备份。SimTool_Master.ini 仍为原厂时间，可作对照。

## 3. 最小验证（一次大师 1× JPG 对照）

目标：用一次拍摄把 A/B/C/D 四个解释分开。**只加日志，不改行为**（回滚 = 删 marker 或 revert 一次 commit）。

### 3.1 要记录的最少字段（按 processCore 调用分别记，缩图/主图各一行）

| # | 观察点 | 怎么拿 | 用来判定 |
|---|---|---|---|
| 1 | 主图/缩图标识 | processCore 入口 in->w × in->h（已知 1280×960 / 4096×3072） | 哪一次是主图 |
| 2 | CamMode 与门控位 | loadLut 入口读 p4+0x10/0x40/0x41/0x19 打一行；或直接开 loadContext 自带 Flag_%d_%d_%d_%d_%d 日志（0x52044，需 mLogLevel bit2） | +0x40=0 → 解释 A |
| 3 | ini 与实际开关 | read3DlutSet 的 LMTLutSize/LMTLutNum/LMTUseSensor 日志 + switch 六项 | master ini 的 LMT/尺寸是否可用 → 解释 B |
| 4 | 最终文件路径 + 返回值 | 在路径钩子 fopen/openat 里打 最终路径 + fd（只打在 *.lmt*/LMTLut* 上） | 读的是 live 还是 ODM；成功/失败 |
| 5 | LUT 槽位 | readLMTLut 自带 ReadLut:%d_%d / NextLutname_%s | 选表是否真的发生 |
| 6 | 主图输出 | saveOutImg 前后对 out 的 AHardwareBuffer 指针取一次 hash/指针值 | 是否「应用了但被替换」（需下游再对一次） |
| 7 | 成片 | JPG 平均饱和度（沿用 154 轮的 38.6 基线） | 颜色是否真的变了 |

### 3.2 判读表

| 现象 | 结论 |
|---|---|
| +0x40==0 | 读盘分支没进。不要再改 CamMode；要查 decision tree 是否给 ALGO 84（以及 108）使能，或换注入点 |
| +0x40==1、CamMode==1、fopen 落在 /odm/.../Photo/SensorN/LMTLutX | 命中 §2.5 的规则；要么把 CamMode 固定 0，要么让 remap 支持 Photo/SensorN/LMTLutX |
| +0x40==1、CamMode==0、fopen <live>/<key>/LMTLut0 失败（大小不符） | 表尺寸与 ini 的 lut_size 不匹配；按 32³(393216)/64³(3145728) 核对 |
| fopen 成功、ReadLut 有值、JPG 仍彩色 | 「读到了但没应用/被替换」：先看主图 hash 是否被 BasicTone 改过，再追下游 buffer |
| +0x40==0、+0x19==1 | 只应用了厂商 ODT（README 里 A2）；LMT 分支根本没跑，属预期行为，不是 bug |

### 3.3 唯一变量（供接手方复核）

先只做 3.1 的日志（零行为变化）。若日志显示 +0x40==1 且 CamMode==0 且 fopen 成功，则**唯一改动**是：在 processCore 钩子里把 p4+0x40 临时置 1（或把 p4+0x10 置 0，二选一，不同时改），打完一张就恢复；回滚 = 去掉该行/删 marker。不要同时动 CamMode 和 +0x40，否则无法归因。

## 4. 限制与未确认

- 静态只能证明「门控存在、路径怎么拼、表怎么选」；**哪次拍摄实际用了哪张表**必须真机日志（第 3 节）。
- 2026-11-24 21:40 设备已连，两个 ini、触发表、表尺寸与表内容已实测（§2.7）。仍未确认的只剩运行期门控值（+0x40/+0x41/+0x19）与 ALGO 84/108 语义。
- isAlgoEnabled(data,84) 与 isAlgoEnabled(data,108) 的语义（对应 decision tree 哪个节点）未确认；ALGO 84 = 0x54、108 = 0x6c。
- getLmtParamsV1 里 stage==0 的 "process_type"+<tid> 键看起来是厂商内部生成键，语义未确认；只影响 +0x40 的一个分支。
- BasicTone 输出之后的 JPG 编码链（libAlgoProcess 及下游）本次未展开；「主图被后续替换」只能靠 buffer 观测排除。
- readIniKeyInt 失败时是否保持旧值、load3DLut<half> 对空表的处理，未逐条验证。
