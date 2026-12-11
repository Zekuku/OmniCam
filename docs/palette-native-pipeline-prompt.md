# 调色盘原生链路任务书（普通拍照 1× 成片套用调色盘）

> **2026-11-27 第 180 轮结论：本任务已闭环，无需再改链路。**
> 实测证明调色盘 LUT **确实进了最终 JPEG**（X10 日志读到面板值并走 `MergeLut only palette!`；
> 左下/右上成片平均差 49.7；把 9 张 `SC16Lut` 做红蓝对调，成片跟着对调）。Zeku 已验收。
> 第 179 轮「成片没有调色盘效果」是**假阴性**（两次拍到的参数相同）。
> 复测流程必须**先 force-stop 冷启动相机**再调面板拍摄，否则参数可能只进预览。
> 细节与证据：`docs/HANDOFF.md` 第 180 轮、`artifacts/palette-normal/round180/README.md`。

给接手的 AI 窗口：这是 OmniCam 项目（realme GT8 Pro / lafa）的独立任务。请先读本文件，再读 `AGENTS.md`、`docs/HANDOFF.md` 的 §0 与第 176–179 轮、`OmniCam-Muse/docs/MODULE.md` 的「调色盘：人像与前置成片」。Zeku 没有代码基础：汇报用中文、先说结论、少贴日志。

## 0. 一句话目标

普通拍照、后置主摄 1×、JPG：**让调色盘的效果真正进入最终 JPEG**，同时保持预览跟手、quick JPEG 正常（≤4 s 出片）、调色盘默认关闭、不影响其它模式。

现状：预览已经跟手（App 侧 LUT），quick/速度已修好，**成片还没有调色盘效果**——调色盘节点在 APS 里跑了，但结果没有被最终 JPEG 消费。本任务就是把这条原生链路接通。

## 1. 工作区与设备（2026-11-27 15:05 状态）

- 主树 `~/OmniCam`（只写 HANDOFF/文档）；代码工作树 `~/OmniCam-wt/palette`，分支 `wt/palette`，HEAD `693f33b`（调色盘节点插到 `hdr_transform` 前）。
- 手机：realme GT8 Pro（RMX5200 / lafa），Android 17，相机 `com.oplus.camera` 7.006.120，root + LSPosed + KernelSU 模块 `lafa_look`。
- 装机 APK：`~/OmniCam-wt/_builds/palette-693f33b.apk`，sha256 `7241931cb58f47b4aea8c898d6c6421bef381f6bd571ff6dcbccd6b58ad701d9`。
- **当前是安全基线**：无 `/data/adb/modules/lafa_look/config/palette_on`；`files/jiege/palette_capture_off` 存在；`/odm/lib64/libBasicTonePhoto.so` 原厂 md5 `0839ce40a6563f67eced2a6e0e2942ec`；三份相机配置原厂（`aps_algo_color_palette` 0 处）；无 palette 挂载；相机已停、租约已还。
- 手机操作一律走 `tools/phone.sh`：只读可直接 `tools/phone.sh adb ...`；装包/force-stop/点屏/挂载前 `tools/phone.sh acquire --purpose "..."`，干完立刻 `release`。**绝不直接 adb force-stop**。
- 反编译优先 REA MCP；不可用时用 NDK `llvm-objdump`（`~/tools/android-sdk/ndk/29.0.14206865/toolchains/llvm/prebuilt/linux-x86_64/bin`）和 `symbols_work/` 索引，并在 HANDOFF 注明原因。

## 2. 已确认的事实（别重复踩）

1. **预览不走 X10/APS**，是 App 侧 `Lut3dDataManager` + `libCombineLut` 用挂载的 `/odm/etc/camera/basictone/palette/{SDR,HDR}/SC16Lut0..8` 生成 palette 预览 LUT（`emCamMode: 2`、`SimTool_Preview_Palette_Normal.ini`、`mPaletteFlag: true`）。拖动/重置实时生效（第 178 轮证据）。
2. **成片链路**：开启后 `PaletteCaptureAlgo` 把 `aps_algo_color_palette` 插入拍照算法表；`693f33b` 之后顺序为
   `[aps_algo_hybridraw, aps_algo_oplus_segment, aps_algo_basic_tone, aps_algo_fb_hdr_convert, aps_algo_rotate_mirror, aps_algo_upscale, aps_algo_color_palette, aps_algo_hdr_transform]`
   快门后 `X10ToneRoute: mode=6 palette=1 backend=X10`（两次），随后 `mode=1 palette=0 backend=X9`（hdr_transform 的 tone 步骤）。
3. **成片没有调色盘效果**（第 179 轮更正）：
   - Zeku 实测：调色盘网格左下/右上两张成片一样；「滤镜强度」滑块预览+成片都生效。
   - 复测（同场景、面板开口拍）：新顺序 影调−100/饱和80 vs 影调100/饱和−80，成片平均差 12.0（p95 25，主要是亮度）；旧顺序（palette 追加在最后）0/0 vs 100/100 平均差 20.4（p95 30，同样主要是亮度）。预览两档差别明显。
4. **X10 侧静态线索**（`libBasicTonePhotoX10.so`）：
   - `BasicTone_OGL::loadContext` 里 `ldp w6,w7,[x20,#0x24]` → `iSaturation`/`iContrast`（ProcessParam +0x24/+0x28）；相关日志串：`Trigger iSaturation and iContrast: %d_%d`、`MergeLut only palette, but bypass due to 0!`、`Using_PalettePath: %s`、`CPU palette only, reading setting file %s`。
   - `BasicTone_OGL::loadLut(CamMode,const char*,bool)`（0x57164）里 flag 存 `[x0+0xec8]`，flag=1 走 palette 分支，按 CamMode 6/7/8 选 `SimTool_Palette_Photo_{Normal,Night,Portrait}.ini`；flag=1 且首次加载时 `[x0+0x10b0]=1`。
   - X10 只引用 `SimTool_Palette_Photo_*.ini`，**不引用 `SimTool_Preview_Palette_Normal.ini`**（预览 INI 是 App 侧 CombineLut 用的）。
5. **APS 请求参数**（`ApsAdapter, APSClient: addFrameBuff` 日志）：`palette_capture_enable=true`、`master_mode_saturation=-80`、`master_mode_contrast=100`（面板值会跟着变）、`ultra_hdr_enable=1`、`10bits_enable=0`、输出 4096×3072。所以“面板值 → APS 请求”这段是通的，**问题在 X10 读的字段或节点输出的消费**。
6. **节点顺序的代价**（必须保留 `693f33b` 的插入点，除非另有证据）：
   - palette 追加在最后（旧）：quick JPEG = 37,748,736 B 原始 10bit 缓冲（无 `ffd8`），`hw_jpeg_aidl.cpp:312 jpeg encode fail!` 约 13 s 后 fallback，成片约 17 s，重拍还会把 36 MB 原始缓冲写成 `.jpg`。
   - palette 在 hdr_transform 前（`693f33b`）：quick 2.4 MB 正常 JPEG（`ff d8 ff e1`），成片约 3 s，无 `jpeg encode fail`。但成片无调色盘效果。
7. **旧 APK/冷启动坑**：force-stop 后必须冷启动相机，确认 `PaletteSdk: install`、`PaletteCapture: hook installed` 出现；WARM 启动可能复用没有 hook 的旧进程。logcat 缓冲转得快，抓日志要 `logcat -c` 后立刻 dump；流式 logcat 不要走 `phone.sh`（会锁住其它 adb），用 adb 直连。
8. **X10 的 INFO 日志默认不输出**；`vendor.camera.algo.3as.basictone.debug.enable=1` 试过仍看不到 palette INFO（原因未查明，别在这上面耗太久）。

## 3. 参考实现（Muse）

`OmniCam-Muse/docs/MODULE.md`「调色盘：人像与前置成片」：Muse 的调色盘在**后置人像 / 前置人像 / 前置拍照**的算法清单里，但流水线没有执行节点；它 patch `libAlgoInterface.so`，在三个类（`RearBokeh25021`、`FrontBokeh25021`、`FrontNormal25021`）的 `addCommonPipelines` 入口跳到库末尾（`0x2902860` 起约 1.6 KB，代码段 `p_filesz/p_memsz` 扩到 `0x2903000`）的共用例程：

- 调色盘算法未启用：直接返回；
- Ultra HDR 开：把 `paletteInit/Proc/Uninit` 追加进流水线数组；
- Ultra HDR 关且没有滤镜算法：走库里原有的单节点 `0x458` 路径；
- 依赖：后置人像 `bokeh3`、前置人像 `copyUhdrP010`、前置拍照 `fbHdrConvertUninit`；`aps_algo_rsp` 启用时再加 `rspProcess`，并让 `rspUninit` 依赖 `paletteProc`。

**本任务要做的，就是给“普通拍照（后置 normal）”找到等价的 decision 类/流水线入口，按同样思路把 palette 节点接进数据流，或者让 APS 把参数填到 X10 真正读取的字段。**

## 4. 建议的排查顺序（一次只改一个变量）

1. **先确认 X10 在拍照时到底读到了什么值**（关键分叉）：
   - 目标：在 `loadContext` 处打印 ProcessParam `+0x24`（iSaturation）、`+0x28`（iContrast）、`+0x68`（palette flag）。
   - 手段任选：Frida（若设备有 frida-server）；或自己写一个最小 debug shim 替换 `/odm/lib64/libBasicTonePhoto.so`（现有 shim 就是这个位置，导出/调用方式可先用 readelf + 反汇编现有 shim 学会）；或 patch 现有 shim 的 `X10ToneRoute` 日志格式串，把 `+0x24/+0x28` 一起打出来（注意 AArch64 varargs 寄存器够不够，必要时改成先 `__android_log_print` 两条）。
   - 判定：
     - 若两值为 0（或与面板值不符）→ **参数映射问题**：查 APS（`libAlgoProcess`/APS 侧）把 `master_mode_saturation/contrast` 填到 ProcessParam 的哪一段，或改 App 侧 hook 直接写 X10 期待的位置。可先搜 `palette_capture_enable`、`master_mode_saturation` 在 `libAlgoProcess.lafa.so`/`libAlgoInterface.so` 的引用。
     - 若两值正确但成片仍无变化 → **输出未被消费**：按 Muse 思路补流水线依赖（见 §3），或确认 palette 节点输出 buffer 是否被 hdr_transform 重新覆盖。
2. **别急着改顺序**：`693f33b` 的顺序解决了 quick/速度；只有在确认“palette 必须在最后才能生效”时才回退，并同时解决 P010/RAW 缓冲进 JPEG 的格式问题（否则回到 17 s/36 MB）。
3. 每改一处：写回滚步骤 → 上机 → 抓日志 + 两张极值成片 → 量化（平均差、p95、色相变化）→ 再改下一处。
4. 通过后：**回归**（palette_on 时）POP/HP/XPAN/大师/柔光/普通拍照；关 palette 时必须完全回到原厂（当前 baseline 已验证）。

## 5. 验收（Zeku 的标准）

- 普通拍照 1×：调色盘网格两个极值各拍一张，成片**明显不同**（不是只亮度差；应能看到色相/饱和度变化，平均差建议 >30 且不是单一亮度通道）；
- 预览与成片观感一致；
- quick JPEG 是正常 JPEG（SOI `ffd8`，~2.4 MB），成片 ≤4 s 落盘，相册不转圈；
- 调色盘默认关（`palette_on` 才生效）；关闭时其它模式与原厂一致；
- 不碰 AGENTS §9 冻结项；不破坏 POP 三件套挂载。

## 6. 交付

- 工作树 `wt/palette` 提交（含改动说明：现象/根因/改法/验证/回滚）；需要时重打 `module/OmniCam Hydrogen.zip`；
- 新 APK 放 `_builds/palette-<commit>.apk` + sha256，并 `tools/phone.sh adb install` 记录；
- `docs/HANDOFF.md` 新写一轮（第 180 轮）：现象/根因/改法/验证/设备状态/待办；§0 的调色盘条目同步；
- 证据放 `artifacts/palette-normal/round180/`（预览/成片/quick、关键日志、A/B 统计）；
- 收工：清 `/data/local/tmp` 本轮临时目录、还租约、恢复安全基线（palette 默认关）。

## 7. 常用命令

```bash
cd ~/OmniCam
tools/phone.sh status

# 开调色盘（实验）
tools/phone.sh acquire --purpose "调色盘原生链路实验"
tools/phone.sh force-stop
tools/phone.sh adb shell 'su -c "touch /data/adb/modules/lafa_look/config/palette_on; sh /data/adb/modules/lafa_look/bin/palette.sh apply"'
tools/phone.sh adb shell 'su -c "mount | grep -E "libBasicTone|oplus_camera_(config|algo_switch|preview_decision)|basictone""'

# 回安全基线
tools/phone.sh force-stop
tools/phone.sh adb shell 'su -c "rm -f /data/adb/modules/lafa_look/config/palette_on; sh /data/adb/modules/lafa_look/bin/palette.sh apply"'
tools/phone.sh release --stop-camera

# 抓路由/参数日志（清完立刻拍，拍完立刻 dump）
tools/phone.sh adb shell 'su -c "logcat -c"'
tools/phone.sh adb shell 'su -c "logcat -d -v threadtime | grep -a -E "X10ToneRoute|PaletteCapture|addFrameBuff" | tail -20"'

# 编译
cd ~/OmniCam-wt/palette/lafa-port
export JAVA_HOME=$HOME/tools/jdk17 PATH=$HOME/tools/jdk17/bin:$PATH ANDROID_HOME=$HOME/tools/android-sdk
flock -w 900 /tmp/omnicam_build.lock -c './gradlew :app:assembleDebug --no-daemon --console=plain'
```

## 8. 关键文件

| 路径 | 内容 |
|---|---|
| `artifacts/palette-normal/libs_muse/libBasicTonePhoto.so` | 路由 shim（8,960 B，tag `X10ToneRoute`，按 mode/palette 选 X9/X10） |
| `artifacts/palette-normal/libs_muse/libBasicTonePhotoX10.so` | X10 后端（palette 能力在这里） |
| `artifacts/palette-normal/libs_muse/libBasicTonePhotoX9.so` | X9 后端（非 palette） |
| `artifacts/palette-normal/libs_muse/libAlgoInterface.so` | 已打 X9U/Muse 接口补丁的库（Muse 人像 palette 节点补丁在参考项目里） |
| `module/lafa_look/payload/palette/` | 四库、三配置、basictone palette 数据/INI、SDK dex |
| `module/lafa_look/bin/palette.sh` | apply/off 一键挂载（6,764 B） |
| `artifacts/popframe/decrypted/lafa/*.plain` | 原厂解密配置（对比用） |
| `artifacts/palette-normal/round178/`、`tmp/diag`、`tmp/old` | 预览/成片/quick、新旧顺序 A/B 证据 |
| `lafa-port/app/src/main/java/local/jiege/hook/palette/PaletteCaptureAlgo.java` | 插入 palette 算法的 hook（`693f33b` 的改动） |

## 9. 已知风险

- 原生链路可能走不通（APS 版本/流水线不匹配）：先做 §4.1 的分叉判断再决定是否继续；若证明不可行，把“为什么不行 + 证据”写进 HANDOFF，再向 Zeku 提备选（借滤镜链 / 拍后 LUT），不要默默降级。
- 别用“多挂配置碰运气”；一次一个变量。
- 不要把“亮度差”当成调色盘生效：同场景、同曝光下比较色相/饱和度通道。
- 不要把 36 MB 原始缓冲留在相册里；实验照片及时删（MediaStore content delete）。

## 10. 交接前必须做的三件事

1. 读 `docs/HANDOFF.md` 第 176–179 轮，确认本文件的“现状”与代码/手机一致；
2. 确认手机在安全基线（palette 默认关、原厂库、无挂载），再开始；
3. 动手前把“这次先验证哪一个变量、期望看到什么、失败怎么回滚”写给自己（也在 HANDOFF 里留一句）。
