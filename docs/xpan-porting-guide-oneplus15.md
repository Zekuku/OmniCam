# XPAN 移植笔记：从 realme GT8 Pro 到一加 15

> 写于 2026-12-05。读者：准备在一加 15（PLK110，ColorOS 16 / Android 16）上把 XPAN 模式做出来的同学。
> 我们做的是 realme GT8 Pro（RMX5200，相机 7.006.120，相册 17.10.7），参考机是 OPPO Find X10 Pro Max（PMX110）、Find X9 Ultra（PMA110）。
>
> **结论分级**：**[实测]** = 有真机证据；**[静态]** = 来自 APK / 配置反编译；**[推断]** = 由机制推出但没上机；**[未知]** = 还没答案。文中所有"我们"都指这套 OmniCam 移植。
>
> 这篇不是"点两下就好"的教程。它假设你会：反编译 APK / 解 OPPO 加密配置、写 LSPosed 模块、用 KernelSU 做 bind mount、看 tombstone。缺哪样，先补哪样。

**文档结构**：0 速览 / 1 原厂形态 / 2 我们做出来的 / 3 架构 / 4 侦察 / 5 实施步骤 / 6 代码地图 / 7 十四个坑 / 8 一加 15 差异 / 9 验收 / 10 附录。

**你不需要我们的仓库**：关键类名、方法名、配置字段、算法名都在文中；按这些锚点在你自己的 ROM 里定位即可。

---

## 0. 先看这一页

### 0.1 一句话

**XPAN 不是一套新算法，而是 OPPO 相机里一个被配置关掉的普通模式。** 模式类、取景器、曝光轮、65:24 裁切、水印带、APS 算法表、HAL 模式枚举，出厂 ROM 里全都带着；关掉它的只有两处：

1. App 侧 vendor tag **com.oplus.feature.xpan.mode.support = 0**；
2. native 的 **camera_unit_config** 没把 **xpan_mode** 注册进 **mode_type_list**，也没给 capture 模式号和 use case。

把这两处打开，入口和取景就能出来；真正的工作量在**出片链路、被裁掉的 UI 资源、以及每台机器不一样的 HAL/APS 行为**。

### 0.2 三条必须先记住的结论

1. **只开 App 开关没用。** 模式清单不是 App 自己列的，是 SDK 的 **JsonParser.parseSupportedMode()** 读 native **camera_unit_config.mode_type_list** 得来的。tag 开了、native 没注册，UI 可能连入口都不出现；就算出现了，点进去也建不了会话。
2. **只补 native 配置、不开 App 门也没用。** 两个地方读这个 tag：模式列表构建（**dq.e**）和模式工厂（**sm.g4.a("xpan")**）。tag 为 0，App 根本不会 **new um.j3("xpan", ...)**。
3. **XPAN 是单摄链路，不是 SAT 多摄。** 每个焦段是一台物理镜头自己的会话：0.6× 超广、1× 主摄、2.7× 长焦。**xpan_parallel** 里的 "parallel" 指 HybridRAW 两段并行，不是多摄融合。别把 **xpan_mode** 注册进 **rear_sat**。

### 0.3 一加 15 的预判（先给结论）

我们手头有一加 15 的 **PLK110 17.0.1.201** ROM 解包（ColorOS 16 / Android 16，项目号 24831），离线核对结果：

| 项 | 一加 15（PLK110 17.0.1.201） | 含义 |
|---|---|---|
| com.oplus.feature.xpan.mode.support | **0** | 门是关的，和 lafa 一样 |
| 其余 9 条 com.oplus.xpan.* | 全在：main/wide/tele.picturesize = 7872x2912、四组 crop region、all.camera.support=1、switch.camera.mm=1 | 尺寸和裁切不用自己造 |
| algo_switch_config 的 "mode":"xpan" | 预览、拍照各一节，内容与 lafa 相同（filter / watermark / rotate_mirror / upscale=0；预览 1440×1080） | APS 认识 xpan |
| preview_decision_config | 有 **APS_CAPMODE_XPAN** 分支（挂在 SINGLE_ALGO_BASIC_TONE 上），**没有** xpan_parallel，**没有** HQRAW 的 XPAN 入口 | 老一代决策树，采集链和 lafa 不同 |
| camera_unit_config | 手头 ROM 里没解出来 | 你要自己 pull |
| 相机 APK / XPAN 类 / 资源 | 手头 ROM 里没解出来（可能在 my_stock） | 你要自己确认 |

**预判**：一加 15 的 ROM 也把 XPAN 预置了一半，入口/预览的改法和我们类似；但它的 APS 决策树是**老一代**（52 个 multiAlgo 节点、**APS_CAPMODE_XPAN**、无 HQRAW），所以：

- 我们那套 **xpan_parallel** 注入、fType 60/63 判定、9 处 HDR 指令补丁，**不要照搬**；
- 一加 15 上 XPAN 大概率走 stock **xpan** 的轻量链，出片可能是"正常拍照 + 65:24 裁切"，先接受这个基线，再谈画质；
- 真 50MP 在 17.0.1.201 这棵树上**很可能不存在**，别把"真 50MP"当第一目标。

> 注意：以上只对 17.0.1.201 这份 ROM 成立。你手上如果已经是更新的固件，相机版本、决策树、资源都可能变，**以设备实测为准**。

### 0.4 工作量与顺序（我们的真实经历）

| 阶段 | 内容 | 我们的耗时 |
|---|---|---|
| 侦察 | 确认 ROM 里代码/配置/资源都在，定位 5 个配置缺口 | 半天（离线） |
| 入口 | 开 tag + 补 native 注册 + 重建模式库 | 1 天（含一次闪退、一次冻屏） |
| 资源 | 49 张 0 字节 drawable 从参考机补回 | 半天 |
| 出片 | 打通 APS 链，修 3 处 native 空指针 | 3 天（密集上机） |
| 焦段/相框/水印 | 0.6/0.9/2/2.7/6、原厂白框、相机设置卡片 | 2 天 |
| 实况/显影 | 自建编码器 + 匹配 + lpex + 快门声 | 3 天（可选项） |
| 真 50MP | 判定树补丁 + 阈值 + HAL 会话类型 | 3 天（实验性，可跳过） |

**最小可行路径（MVP）**：入口 + 预览 + 能出 7872×2912 的静态照片。按这份文档，熟手 3–5 天；不熟 REA/反编译，按 1–2 周估。
**完整路径**：再加相框、水印带、实况、快门声、真 50MP，按 2–4 周估。

### 0.5 不要做的事（先划红线）

- **不要把 lafa 的 camera_unit_config 直接刷到一加 15。** 两台机器的镜头、模式、use case、stream number 全不同；轻则冻屏，重则相机起不来。必须在**你自己的原厂配置**上做加法。
- **不要写 /odm。** 只做内存 bind mount；重启即恢复，卸载模块即还原。
- **不要只改一处就上机。** 一次只改一个变量；每一步都要有"通过标准"和"回滚"。
- **不要把 9 处指令补丁做成全局常开。** 我们在 lafa 上踩过：普通照片 0.9× 连拍 8/8 全暗。
- **不要在 XPAN 会话中途删 xpan_raw_case 这类 marker。** per-call 钩子会同时失效，下一次按快门 HAL 直接崩。
- **不要拍完立刻拉文件判尺寸/判色。** XPAN 是延迟落盘：先写临时 12MP，再替换成最终图；读太早会得到错的数据。
- **不要用 am start 模拟相机的水印设置入口。** 会留下未返回的 Activity，相机等结果，整屏卡死。

---

## 1. XPAN 在原厂是什么

### 1.1 模式形态

- 画幅 **65:24**，成片 **7872×2912**（2.703:1；65/24 = 2.7083，不是严格相等）。
- 单摄会话，每个焦段一台物理镜头：
  - 0.6× 超广（16mm 等效）
  - 0.9× 主摄满画幅（请求 0.875，21mm）
  - 2× 主摄数码（48mm，原厂点档）
  - 2.7× 长焦原生（65mm）
  - 6× 长焦数码（144mm，需长焦满画幅/拓展）
- 取景是宽的，上下有哈苏机身/画框遮罩；有曝光轮、物理滤镜轮（彩色/黑白胶片）。
- 水印：原厂不是画一个"XPAN 相框"，而是**复用哈苏水印带**：画面 7872×2912 + 底部 488 px 白带 = **7872×3400**，带上是机型名、5 个色卡、拍摄参数。

### 1.2 原厂的两个"相框"概念（别混）

| 名字 | 是什么 | 尺寸 | 出处 |
|---|---|---|---|
| 哈苏水印带 | 相机通用水印在 XPAN 下加一条底带 | 7872×3400 | 相机 APS **aps_algo_watermark**；**com.oplus.xpan.hswatermark.height** |
| hassel_style_xpan_1 | 相册里的水印**样式**：白底四边、左上机型+参数、右上 HASSELBLAD、左下 XPAN 字标 | 横 8172×4812 / 竖 3212×9772 | 相册 APK **assets/watermark_master_styles/** |

我们最后做的是后者（1:1 原厂样式），它和"显影实况"能共存。

### 1.3 为什么有些机器没有

XPAN 是哈苏联名/营销相关的模式。OPPO/一加把代码和配置都打进 ROM，但用 **com.oplus.feature.xpan.mode.support=0** 关掉；native 侧也不注册。这样同一套相机可以按机型/地区/合作状态开关，不用维护两个分支。

**关键含义**：你不需要"实现 XPAN"，你只需要"把已经存在的东西接上"。

---

## 2. 我们最终做出来的东西

| 能力 | 状态 | 关键规格 / 证据 |
|---|---|---|
| 模式入口 | 已验收 | 「更多」面板出现 XPAN；模式库 24 项（关掉是 23 项） |
| 取景 | 已验收 | 65:24 宽幅、哈苏框、曝光轮、物理滤镜轮 |
| 静态出片 | 已验收 | 7872×2912；横竖都正常 |
| 全焦段 | 已验收 | 0.6 / 0.9 / 2 / 2.7 / 6；2×/6× 由「焦段拓展」控制，默认关 |
| 水印带 | 已验收 | 7872×3400，488 px 底带 |
| 原厂白框 | 已验收 | 8172×4812（横）/ 3212×9772（竖） |
| 相机水印设置卡片 | 已验收 | XPAN → 设置 → 水印 → HASSELBLAD 组出现「XPAN · 宽幕人生」 |
| 显影实况 | 已验收 | 2.5 s 显影 + 0.3 s 停留；HEVC/AVC；带快门声 |
| 快门声 | 已验收 | 静音/振动下也响（独立功能） |
| 取景净化 | 实验 | 关小/大遮罩、关显影动画；三个开关默认关 |
| 真 50MP（fType 60） | 实验 | 「放宽真 50MP」开关 + 四滑块；默认仍是 63（分箱+放大） |
| 切后台防黑屏 / 防闪绿 | 已修 | 见第 7 节 |

**没有做到的**：真 50MP 默认不开（画质/偏色有历史问题）；大师 RAW 与 XPAN 无关；6× 不是真 200MP（这条别追）。

---

## 3. 总体架构：两半、四层

### 3.1 一张图

~~~
┌─────────────────────────────────────────────────────────────┐
│ 相机 App  com.oplus.camera                                   │
│                                                             │
│  ① 模式列表 dq.e                                             │
│     问 CameraConfig.getConfigBooleanValue(                   │
│        "com.oplus.feature.xpan.mode.support")                │
│     true → 追加 xpan 行 → 写 mode_data.db(mode_info)         │
│                                                             │
│  ② 模式工厂 sm.g4.a("xpan")                                  │
│     同一个 tag true → new um.j3("xpan", ...)                 │
│                                                             │
│  ③ 模式类 um.j3 extends BaseMode                             │
│     向 SDK 要 use case / 请求 tag                            │
└───────────────┬─────────────────────────────────────────────┘
                │ SDK: ConfigClient.getAllSupportCameraMode()
                │      JsonParser.parseSupportedMode()
                ▼
┌─────────────────────────────────────────────────────────────┐
│ /odm/etc/camera/config/camera_unit_config  （native 读）      │
│                                                             │
│  mode_type_list.rear_main / rear_wide  += "xpan_mode"        │
│  mode_operation_mode.xpan_mode = "80AC"                      │
│  usecase_info.xpan_case = [preview / capture_raw10_fullsize  │
│                            / raw_output / capture_raw10_dol] │
└───────────────┬─────────────────────────────────────────────┘
                ▼
┌─────────────────────────────────────────────────────────────┐
│ HAL / APS                                                    │
│  APS captureMode: "xpan" 或 "xpan_parallel"                  │
│  决策树 → featureType 60（真 50MP QBC）或 63（分箱+放大）     │
│  APS 算法：hybridraw / oplus_segment / basic_tone /          │
│            hdr_transform / filter / watermark ...            │
└───────────────┬─────────────────────────────────────────────┘
                ▼
        成片 7872×2912（+ 水印带 / 白框）
~~~

### 3.2 四层，缺一不可

| 层 | 文件/位置 | 作用 | 缺了会怎样 |
|---|---|---|---|
| App 配置层 | /odm/etc/camera/config/oplus_camera_config（加密 vendor tag） | feature.xpan.mode.support 决定 App 是否建入口、是否建模式 | 没有入口，或点进去崩 |
| native 模式层 | camera_unit_config（明文 JSON） | 决定 SDK 报不报 xpan_mode、capture 模式号、建流组合 | 入口在但建不了会话；取景冻住/黑 |
| 模式库层 | /data/user/0/com.oplus.camera/databases/mode_data.db | 存模式面板的行；**只在库不存在/初始化时重建** | 开关切了入口不出现/不消失 |
| APS/HAL 层 | algo_switch_config、preview_decision_config、libAlgoInterface.so / libAlgoProcess.so | 决定出片链、帧数、fType、水印/滤镜 | 能预览不能出片，或出片崩 |

### 3.3 为什么两半必须同时开

- **tag=1，native 没注册**：模式列表里有 XPAN，um.j3 也构造了；但 SDK 拿到的支持模式里没有它，建会话时找不到对应 use case → 取景冻住（我们的现象：预览正常、所有按钮无响应，force-stop 重开仍复现）。
- **native 注册了，tag=0**：App 不建入口、不建模式；native 认识也没用。
- **两半都开，模式库没重建**：入口不出现。mode_data.db 只在"文件不存在/初始化"时重建，健康库不会补插被删的行。所以开关切换必须删库。

### 3.4 软件栈（我们这台）

- 相机 **com.oplus.camera** 7.006.120，APK 与 artifacts/OplusCamera_7.006.120.apk 同 SHA-256。
- 相册 **com.coloros.gallery3d** 17.10.7。
- HAL：/odm/lib64/libAlgoInterface.so、libAlgoProcess.so、camera.oemlayer.v2.so。
- root：KernelSU + LSPosed；模块 APK 包名 local.zk.camera（源码包 local.jiege.*）。
- 所有系统改动都是**内存 bind mount**，不写分区。

---

## 4. 移植前先侦察一加 15

### 4.1 我们已经看到的（PLK110 17.0.1.201）

| 检查项 | 结果 | 证据等级 |
|---|---|---|
| 10 条 XPAN 相关 vendor tag（1 条 feature + 9 条 com.oplus.xpan.*） | 全在；support=0 | [静态] |
| algo_switch_config 的 xpan 节 | 预览/拍照都有，内容与 lafa 相同 | [静态] |
| preview_decision_config | 有 APS_CAPMODE_XPAN，无 xpan_parallel、无 HQRAW | [静态] |
| master 能力 | master.mode.version=2.0、master.mode.aps.parallel.support=1、SAT 配置在 | [静态]（来自 artifacts/plk110/README.md） |
| HAL 库代际 | libAlgoInterface.so 78.9 MB vs lafa 79.3 MB，同代同平台 | [静态] |
| camera_unit_config / 相机 APK | 未取得 | [未知] |

### 4.2 你要在设备上确认的 12 项

按顺序做，全部只读，不需要拆机：

| # | 查什么 | 怎么查 | 判据 |
|---|---|---|---|
| 1 | 机型/系统/相机版本 | adb shell getprop ro.product.model；dumpsys package com.oplus.camera 里看 versionName | 记录基线 |
| 2 | 相机 APK 路径 | adb shell pm path com.oplus.camera | 通常在 /product/app/... 或 /my_stock/... |
| 3 | XPAN 类在不在 | jadx/REA 搜 com.oplus.camera.feature.xpan、XPanViewManager、EventMessageXpanUIState | 有 80+ 个匹配 = 代码齐 |
| 4 | 模式类 | 搜 extends BaseMode、日志 TAG XPanViewManager | 找到 um.j3 的对应类 |
| 5 | 0 字节资源 | unzip -l 相机.apk，筛 size=0 | 统计 0 字节条目；XPAN 相关通常几十张 |
| 6 | vendor tag | 解 oplus_camera_config，搜 xpan | 至少 10 条；support 是多少 |
| 7 | native 模式表 | cat /odm/etc/camera/config/camera_unit_config | mode_type_list 有没有 xpan_mode |
| 8 | capture 模式号 | 同上，看 mode_operation_mode.xpan_mode | 有就是捡到；没有就补 80AC 试 |
| 9 | use case | 同上，看 usecase_info.xpan_case | 没有就补 4 条 var_camera |
| 10 | APS 算法节 | 解 oplus_camera_algo_switch_config，搜 "mode":"xpan" | 有预览+拍照两节 = APS 认识 |
| 11 | 决策树代际 | 解 oplus_camera_preview_decision_config，搜 XPAN_PARALLEL / APS_CAPMODE_XPAN | 有 parallel = 新树；只有 XPAN = 老树 |
| 12 | 相册相框素材 | 解相册 APK，看 assets/watermark_master_styles/hassel_style_xpan_1.json；搜 drawable xpan_watermark_dark / hasselblad_watermark_dark | 有 = 相框可以零代码先试 |

### 4.3 三分钟判断"能不能移植"

只要 3、6、7、10 四项里有任意一项缺失，就不是"开个开关"的事：

- **3 缺**（没有 XPAN 类）→ 这台机器的相机分支不带 XPAN，工作量会翻几倍，建议先放弃。
- **6 缺**（没有 vendor tag）→ 入口门控找不到，可能要用别的 tag 或直接 hook 工厂；风险高。
- **7 缺**（native 没注册）→ 正常，补配置即可。
- **10 缺**（APS 没有 xpan 节）→ 出片链要自己接，难度最高。

**一加 15 的 6/10 我们已经从 ROM 侧确认存在；3 需要你从相机 APK 里确认，7 需要你 pull 设备。**

### 4.4 工具与命令（可直接抄）

~~~bash
# 1) 拉相机 APK
adb shell pm path com.oplus.camera
adb pull /product/app/OplusCamera/OplusCamera.apk ./OplusCamera.apk

# 2) 看 XPAN 类和 0 字节资源
unzip -l OplusCamera.apk | grep -i xpan | head -50
unzip -l OplusCamera.apk | awk '$1==0 {print}' | wc -l

# 3) 拉配置（需要 root）
adb shell su -c 'ls -l /odm/etc/camera/config/'
adb shell su -c 'cat /odm/etc/camera/config/camera_unit_config' > camera_unit_config.json
adb pull /odm/etc/camera/config/oplus_camera_config ./oplus_camera_config.enc
adb pull /odm/etc/camera/config/oplus_camera_algo_switch_config ./algo_switch.enc
adb pull /odm/etc/camera/config/oplus_camera_preview_decision_config ./decision.enc
adb pull /odm/lib64/libOplusSecurity.so ./libOplusSecurity.so

# 4) 解加密配置（我们仓库的离线解密器；需要 unicorn）
python3 tools/rom/oplus_decrypt.py libOplusSecurity.so oplus_camera_config.enc oplus_camera_config.json
python3 tools/rom/oplus_decrypt.py libOplusSecurity.so algo_switch.enc algo_switch.json
python3 tools/rom/oplus_decrypt.py libOplusSecurity.so decision.enc decision.json

# 5) 搜关键项
python3 -c "import json;d=json.load(open('oplus_camera_config.json'));[print(r) for r in d if 'xpan' in r.get('VendorTag','').lower()]"
grep -o '"mode"[^,]*xpan[^,]*' algo_switch.json
grep -c 'APS_CAPMODE_XPAN' decision.json
grep -c 'APS_CAPMODE_XPAN_PARALLEL' decision.json
~~~

> oplus_decrypt.py 的原理：这些配置被 libAlgoProcess!apsDecryptBuff 包了一层，实际是 dlopen libOplusSecurity.so 调 decode(buf+4, len-8, 1)。脚本用 unicorn 在 x86 上模拟 AArch64 的 decode()，不需要手机。

### 4.5 先备份这五样

1. 原厂 camera_unit_config（文件 + md5）。
2. mode_data.db（含 -journal/-wal/-shm）。
3. files/photo_watermark/ 整个目录。
4. files/jiege/（如果你之前有别的功能）。
5. 当前相机 APK 的版本号 + SHA-256，以及相册版本。

---

## 5. 实施步骤（按顺序，每步都有通过标准和回滚）

### 5.0 MVP 与完整路径

- **MVP**：Step 0 → 1 → 2 → 3 → 4 → 5（只求能出 7872×2912 静态图）。
- **完整**：MVP → 6（如需）→ 7（可选）→ 8 → 9（可选）→ 10 → 11。
- 建议每完成一步就提交一次 Git/备份一次配置；不要攒着一起上。

### Step 0：环境、备份、回滚

**目的**：保证任何一步失败都能回到原厂。

1. root（KernelSU/Magisk）+ LSPosed 可用；相机能正常启动。
2. 备份（见 4.5）。
3. 准备一个"一键还原"：
   - 卸载 LSPosed 模块 → force-stop 相机 → 重开 = 回到原厂 App 行为；
   - umount 掉 bind 挂载 / 重启 = 回到原厂 native 配置；
   - 删 mode_data.db → 重开 = 重建原厂模式列表。
4. 相机租约/占用：改配置、装 APK、点屏前先确认没有别的窗口在用相机。

**通过标准**：你能在 5 分钟内把机器恢复到"没有 XPAN、相机正常"的状态。
**回滚**：见上。

### Step 1：打开 App 门

**目的**：让相机愿意创建 XPAN 模式、愿意把它列进模式面板。

三处（都在相机进程里）：

1. **CameraConfig.getConfigBooleanValue("com.oplus.feature.xpan.mode.support")** → 答 **true**。
2. **CameraConfig.m(int, String)**（或同类读 int 配置的方法）读 **com.oplus.xpan.mode.version** → 答 **3**。版本 2 是缺省；3 会多一路 7872×2912 / format 35 的 YUV 拍照输出，我们靠它建会话。
3. **CameraConfigHelper.isUseXpanMultiFrame()** → 答 **true**。原因：XpanMode.getSurfaceUseCase 在没有 master V1、也没有 multiFrame 时会退回 simple_photo_case；答 true 才会走 xpan_case。

然后处理模式库：

~~~java
// 相机进程启动早期
File db = new File("/data/user/0/com.oplus.camera/databases/mode_data.db");
// 库里没有 xpan 行 → 删库（含 -journal/-wal/-shm），让相机重建
// 库里有 xpan 行 → 不动
~~~

**通过标准**：
- 相机「更多」面板出现 XPAN 入口；
- mode_data.db 的 mode_info 里能查到 mode_name='xpan'（我们重建后是 id 28 / position_mode_panel / rank 15；你机器上由构建器给，别硬编码）；
- 点进去不闪退（如果闪退，先看 Step 3 的 0 字节资源）。

**失败排查**：
- 只有入口、点进去闪退 → 90% 是 0 字节 drawable，去 Step 3。
- 连入口都没有 → tag 没生效（确认 hook 的是相机进程的 classloader）、或模式库没重建。
- 入口有、点进去冻住 → native 配置没挂/不完整，去 Step 2。

**回滚**：关开关 + 删模式库 + 重开相机；或卸载模块。

### Step 2：注册 native 模式

**目的**：让 SDK 的 mode_type_list 报出 xpan_mode，并给 HAL 一个能建流的 capture 模式号和 use case。

在**你自己的** camera_unit_config 上做加法（不要用我们的文件）：

~~~json
{
  "mode_type_list": {
    "rear_main": [ "...原有...", "xpan_mode" ],
    "rear_wide": [ "...原有...", "xpan_mode" ]
  },
  "mode_operation_mode": {
    "xpan_mode": "80AC"
  },
  "usecase_info": {
    "xpan_case": [
      { "preview": "var_camera" },
      { "capture_raw10_fullsize": "var_camera" },
      { "raw_output": "var_camera" },
      { "capture_raw10_dol": "var_camera" }
    ]
  }
}
~~~

要点：

- **只注册 rear_main 也能先跑 1×**；rear_wide 是为了 0.6× 超广不崩建流。我们的 hasNativeConfig 守卫要求两者都在，你可以按需要放宽。
- **80AC 是 XPAN 的 capture 模式号**；lafa、X10（PMX110）、X9 Ultra（PMA110）都是它。如果 HAL 不认，先用 8001（普通拍照）对照，看是模式号问题还是配置问题。
- **xpan_case 用 RAW10 全尺寸四件套**。我们试过 YUV capture（capture_yuv），会触发 Raw2rawCrop / HAL abort；改 capture_raw10_fullsize + raw_output + capture_raw10_dol 才通。
- **不要加 rear_sat**。XPAN 是单摄会话。
- **不要照抄 X10 的 tuning_data_raw / 3dol**。我们在 lafa 上实测那两项会让预览一直 "not ready"、按不动快门（第 128 轮）。
- **XPAN 不需要改 camera_unit_feature_config.protobuf**——我们没改；如果新机的模式列表还查特性表，再补。

挂载（bind mount，不写分区）：

~~~bash
# 以 root 执行
cp camera_unit_config /data/local/tmp/xpan_camera_unit_config
chmod 644 /data/local/tmp/xpan_camera_unit_config
chcon u:object_r:vendor_configs_file:s0 /data/local/tmp/xpan_camera_unit_config
mount --bind /data/local/tmp/xpan_camera_unit_config /odm/etc/camera/config/camera_unit_config
# 校验
md5sum /odm/etc/camera/config/camera_unit_config
~~~

**通过标准**：
- cat /odm/.../camera_unit_config 里能看到 xpan_mode、80AC、xpan_case；
- 进 XPAN 后取景不冻、按钮有响应；
- 相机日志里能看到 XPAN 会话创建，没有 Unsupported set of inputs/outputs / not ready。

**失败排查**：
- 取景冻住 → 配置没挂上/被别的层覆盖（bind-on-bind）；mount | grep camera_unit_config 看层数。
- 黑屏 → 会话建了但预览输出不对；看 dumpsys media.camera 的流尺寸/格式。
- 快门按不动 → xpan_case 或 stream number 不对。

我们的模块脚本 **bin/xpan.sh** 把开关切换做成四步：am force-stop 相机 → 按 config/xpan 选 payload 挂 unit 配置 → md5 校验 → 删 mode_data.db；切换后重开相机才重建入口。手动实验可以不做脚本，但顺序不能反。

**回滚**：umount 目标（可能有多层，逐层卸）→ 重启相机。**注意**：/odm 是只读分区，bind 只在内存里，重启即消失。

### Step 3：补 0 字节 UI 资源

**目的**：让 XPAN 的曝光轮/滤镜轮/指示器能 inflate，不闪退。

我们的数据（lafa）：相机 APK 里 XPAN 相关 drawable 753 项，其中 **49 张被原厂裁成 0 字节**；全包 141 个 0 字节条目，138 个在 res/。关键那张 **xpan_triangle_indicator_with_shadow_bg**（0x7f080a2a）是 0 字节 webp，它的 layer-list 父项 0x7f080a29 inflate 时抛 "item tag requires a drawable"，直接带走 Activity。

做法（我们用的）：

1. 从参考机 APK（同代、带 XPAN 的包）导出这 49 张真图；
2. 放进模块 APK 的 assets/xpan_res/，配一个 index.json（资源 ID → 文件名）；
3. hook **androidx.core.content.a$a.b(Context, int)**（ContextCompat.getDrawable 的桥）和 **Resources.getDrawable(int, Theme)**；命中已知 ID 时，从**模块 APK 的 zip** 里读图解码，返回 BitmapDrawable。
   - 注意：相机进程看不到模块 APK 的 classloader 资源，必须自己 ZipFile 读 assets/xpan_res/...。
4. 对 layer-list 那张（0x7f080a29）直接返回子图，绕开 inflate。

**通过标准**：点 XPAN 不闪退；曝光轮/滤镜轮/取景框正常显示。
**失败排查**：logcat | grep XpanAssets 看 hook 是否装上、资源 ID 是否命中；Resources.getDrawable 的 hook 可能被厂商 ROM 的 Resources 子类绕过。
**回滚**：关开关 + 重开相机。

> 一加 15 的 0 字节清单和资源 ID 会不同。用 unzip -l 找 0 字节条目，用 aapt2 dump resources 或 arsc 工具把 ID 和文件名对上；参考机最好选同代 OPPO/一加带 XPAN 的包（X10 Pro Max 或 Find X9 Ultra）。

### Step 4：第一次进模式

**目的**：确认入口、预览、按钮都正常，再谈出片。

检查清单：

- 模式面板出现 XPAN；
- 进模式不闪退、不冻屏；
- 预览是 65:24，不是拉伸/黑边；
- 曝光轮能转、滤镜轮能翻；
- 按快门有反应（先不管成片）。

**常见现象**：
- **预览冻住**：native 配置不全（Step 2）。
- **闪退**：0 字节资源（Step 3）或 master 标签依赖（见第 7 节坑 7）。
- **预览黑**：会话/格式不对，或者 HDR 纹理没重建（见第 7 节坑 10）。
- **预览绿几帧**：GL 纹理 ID 为 0（见第 7 节坑 10）。

### Step 5：打通出片链路

**目的**：按下快门能落一张 7872×2912 的图。

先判断你的机器属于哪一代：

| 判据 | 新树（lafa 这代） | 老树（PLK110 17.0.1.201） |
|---|---|---|
| 决策配置里有 APS_CAPMODE_XPAN_PARALLEL | 有 | 无 |
| 决策配置里有 ALGO_HYBRIDRAW_MASTER_HQRAW 的 XPAN 入口 | 有 | 无 |
| algo_switch_config 里有 "mode":"xpan_parallel" | 参考机有，lafa 原厂无（我们注入） | 无 |
| XPAN 采集 | xpan_parallel + HybridRAW 多帧 | APS_CAPMODE_XPAN + 单算法 basic tone（推测） |

**新树（我们这台）要做的**：

1. 把 **com.oplus.xpan.mode.aps.parallel.support** 答 true；
2. 在 AlgoSwitchConfig 里把 xpan@* 复制成 xpan_parallel@*，并补算法：
   aps_algo_hybridraw、aps_algo_oplus_segment、aps_algo_mask_refine、aps_algo_basic_tone、aps_algo_hdr_transform、aps_algo_mfnr、aps_algo_cfr、aps_algo_upscale、aps_algo_rotate_mirror、aps_algo_filter、aps_algo_watermark；
3. 在 **APSClient.fillDecisionResult** 的结果里，给 xpan_parallel 的算法链补 aps_algo_oplus_segment（放在 hybridraw 之前）；
4. 让 **ULTRA_HDR_ENABLE / mbUltraHdrEnable** 在 XPAN 下为 on；
5. 如果 getSurfaceUseCase 退回 simple_photo_case，用 Step 1 的 multiFrame hook。

**老树（一加 15 可能）**：先**不要**注入 xpan_parallel。让 stock "mode":"xpan" 走；观察 APS 日志里的 captureMode 是 xpan 还是 xpan_parallel，再决定要不要补。老树的 xpan 节只有 filter/watermark/rotate_mirror/upscale=0，出片可能是单帧/少帧；先接受，再谈多帧。

**通过标准**：
- 成片 7872×2912（或带水印带 7872×3400）；
- 文件能正常解码，亮度/颜色不离谱；
- 0.6× / 1× / 2.7× 都能出（2×/6× 看开关）；
- 连拍/重复拍不崩。

**失败排查**：
- 快门后闪退 → 看 tombstone；我们踩过三处 native 空指针（见 Step 6）。
- 出片小/糊 → 读的是临时帧；等 10–30 s 再拉。
- 出片全黑/全白 → 会话/格式/算法链不对；先回到 1× 单张。
- HAL abort / Unsupported set of inputs/outputs → use case/stream 表不对；回 Step 2。

### Step 6：native 崩溃补链（只在需要时）

**目的**：当 XPAN 的 capMode 走进 lafa 的 HybridRAW 分支，而某些结构体只在参考机路径上分配时，补上它们。

我们踩到的三处（lafa，capMode=34 / xpan_parallel）：

1. **Stage1PostProcCl::process + 2080**，pFaceMask / pSkyMask 为空 → 在 hybridRawProcessStageOneRawAlign 里补 hybridrawInitRemapTableInfo(..., 1024, 768, 1, true)。
2. **hybridRawProcessStageOne + 7844**，light_up_coeff 空 → 指向一个静态 5 元 0.0f 数组兜底。
3. **cropResizeTwoStep + 740**，inParams+0x908 等为空 → 把 enhance 分支的 b1 置 false，走普通 resize。

**重要**：这些偏移/结构是 lafa 这版 libAlgoProcess.so 的，**换机器/换版本必须重新用 tombstone + REA 定位**。思路是通用的：崩溃点是某个 mask/参数指针为空 → 找到它在参考机路径上哪里分配 → 在 XPAN 分支补同样的初始化。

**通过标准**：0.6/1/3× 连续拍不崩；tombstone 计数不增加。
**回滚**：去掉对应 hook 编译即可；这些 hook 只应在 XPAN 的 capMode 下生效。

### Step 7：真 50MP（可选，实验性）

**先判断你的树有没有这条路**：在决策配置里搜 **ALGO_HYBRIDRAW_MASTER_HQRAW**，看它的 condition 里有没有 **APS_CAPMODE_XPAN_PARALLEL**。没有就跳过这一节。

lafa 的机制（简述）：

- 原厂 HQRAW 节点的 or 第 3 支就是 XPAN；命中后由 plan[6] 给 HR_PSL_QBC + QUADBAYER(60) + bracket 35，4 帧 8192×6144。
- 我们的默认补丁把这 50 字节（"eq2":["captureMode","APS_CAPMODE_XPAN_PARALLEL"],）删掉，XPAN 落到链尾 ALGO_HYBRIDRAW_NIGHT → 63 / 28 / 8 帧 4096×3072 + 放大。
- 「放宽真 50MP」开关打开后，native 把 XPAN 入口和 plan[6] 改成按用户四阈值比较：ISO < X、亮度 > L、夜景亮度 > N、反差 < D；默认值就是原厂门槛（1650 / 420 / 380 / 1.5）。
- 真 50MP 路径还会把 HAL 会话类型从 0x80AC 换成 0x8001（用拍照档的标定），否则暗部偏紫。

**对应代码**：lafa 的 native 补丁在 lafa-port/app/src/main/cpp/natural_mode.cpp 的 patchXpanSkipHqraw()；四阈值替换在 lafa-port/app/src/main/cpp/xpan_limits.h；离线回归用 tools/xpan_tree.py 和 tools/xpan_limits_test/。

**为什么默认关**：60 路径有偏紫、细节更软的历史；不同场景/版本表现不稳定。把它做成开关，默认 63，是负责任的做法。

**验收判据**：MakerNote fType=60、bkMode=35、节点 ALGO_HYBRIDRAW_MASTER_HQRAW、4 帧（亮场）；ISO 2000 暗场 6 帧。只看尺寸会被骗（63 也写 7872×2912）。

### Step 8：相框与水印

**目的**：1:1 复刻原厂 hassel_style_xpan_1 白框，或至少保留哈苏水印带。

**零代码先试**：让相机进 XPAN → 设置 → 水印，看 HASSELBLAD 组有没有 XPAN 卡片；相册编辑里看有没有 XPAN 样式。一加 15 的相册如果有这个样式，可能直接可用。

**要自己做的话**：

1. 从相册 APK 取 assets/watermark_master_styles/hassel_style_xpan_1.json + 两张字标（xpan_watermark_dark、hasselblad_watermark_dark）。
2. 把 JSON 的 bitmapSourceType 从 0 改成 3（从文件读），bitmap 指向 PNG；连同 PNG 放进相机 files/photo_watermark/hassel_style_xpan_1/。
3. 把水印槽指向这个样式：pref_ai_master_watermark_photo_style_id（+ backup、open、capture switch）。
4. 因为相机全 App 共用一条水印槽，要做**进出模式换碟**：进 XPAN 保存"其他"槽、换上 XPAN 槽；离开 XPAN 反向恢复。样式文件也要备份/恢复（相机会删非选中样式的资源目录）。
5. 相机设置页的卡片：hook **WatermarkCameraSection.U0()**（或同类"是否显示 XPAN 卡片"的方法），在页面组装后按 XPAN 会话答 true；会话标志从 Intent extra **ai_master_watermark_mode_name == "xpan"** 取。

**尺寸**：横 8172×4812、竖 3212×9772（我们的实测；样式参数 baseImageSize=291、边距 15/95）。

**通过标准**：白框四边、左上机型+参数、右上 HASSELBLAD、左下 XPAN；画面不裁不拉伸；普通/大师/POP/GR 的水印不变。
**回滚**：删样式目录 + 恢复槽位 + 关开关。

### Step 9：显影实况（可选，工作量最大）

**目的**：XPAN 照片在相册里长按照片时，播放"负片显影成照片"的 2.5 s 动画，外面是白框。

原厂在参考机上有显影实况；lafa 的 XPAN 只写静态图，没有可用的实况片段，我们自建了编码器：

- 从 APS 水印合成入口 **MasterWatermarkAssembler.assemble** 拿"干净原图"（无框），存盘；
- 每次相机写 XPAN JPEG（先快速图、后最终图）时，把实况片段挂上去；
- 匹配：干净图 vs 带框图裁切区，先 1/8 缩略图，再降到 **32×12（横）/12×32（竖）低频块均值**，阈值 25.0（高频纹理不会误杀）；
- 编码：长边 2160、30 fps、2.5 s 显影 + 0.3 s 停留、HEVC/AVC、约 0.4 bpp、静音；
- 写 **lpex** box（LivePhotoExtension JSON：videoSize / cropRect / originPhotoSize / photoCropRect）；
- 音轨：把相机自己的 **raw/camera_xpan_shutter_sound** 解码后重编码成 AAC 塞进去。

**为什么自建**：原厂 il.i / GenerateVideoThread 那条路在 lafa 上是残的（底层回调不触发）。如果一加 15 的原厂实况链是完整的，优先用原厂，不要自建。

**通过标准**：相册里长按照片能播放；关掉水印时干净图正确；普通照片实况不受影响；连拍不 OOM。
**风险**：内存/编码器兼容性/相册版本差异；这是整份文档里最不值得先做的部分。

### Step 10：手感项（可选）

- **焦段**：XPAN 走"原生档 + 关数码裁切"：0.875（21mm）、2.7（65mm）；2×/6× 用开关控制；6× 需要把 XPAN 的模式倍率上限从 3.0 抬到 6.0。
- **快门声**：原厂 XPAN 快门音在 **raw/camera_xpan_shutter_sound**；静音/振动下也要响，需要单独走闹钟音轨（见我们的 ShutterSound，与 XPAN 无关）。
- **取景净化**：三个开关——关小遮罩、关大遮罩、关显影动画；实现是 GL mask 的开口/圆角改写 + CoverDrawable 跳过动画。默认关。

### Step 11：回归与收尾

必测：

- 普通照片 1× / 0.9× / 2× / 2.7× / 3×；
- 哈苏超清 50MP；
- 大师（如果开了）；
- POP / GR（如果开了）；
- 录像、实况、水印；
- 冷启动直接还原到 XPAN（上次模式是 xpan）；
- 切后台/多任务回来；
- 设置页进出；
- 卸载模块/重启后回到原厂。

收尾：删 marker、删 /data/local/tmp 里的临时文件、停相机、还租约、写交接。

---

## 6. 代码地图：lafa 的名字 → 语义 → 新机怎么找

> 混淆类名每版都会变。**不要硬编码类名**；用字符串、日志 TAG、方法签名、调用关系去定位。

| 功能 | lafa 落点 | 关键锚点 | 新机怎么找 |
|---|---|---|---|
| 入口/门控 | XpanPort | com.oplus.feature.xpan.mode.support；CameraConfig.getConfigBooleanValue；CameraConfig.m(int,String)；CameraConfigHelper.isUseXpanMultiFrame；dq.e；sm.g4.a | 搜字符串 feature.xpan.mode.support，找它的两个读取点；搜 XPanViewManager 找模式类 |
| 模式库 | XpanPort.rebuildModeDbIfRowMissing | mode_data.db、mode_info、mode_name='xpan' | 直接 SQLite 看表结构 |
| UI 资源 | XpanAssets | androidx.core.content.a$a.b；Resources.getDrawable；0 字节条目 | 反编译资源表，找 XPAN drawable；抓 ResourcesNotFound / inflate 异常 |
| APS 算法 | XpanRawPipeline | AlgoSwitchConfig.parseConfigData；sPreviewConfigMap / sCaptureConfigMap；APSClient.fillDecisionResult；mCaptureMode / mApsAlgoFlag；UConfigureKeys.ULTRA_HDR_ENABLE；XpanMode.createRequestTag | 搜 xpan_parallel、APS_CAPMODE_XPAN、AlgoSwitchConfig |
| HAL 会话 | XpanHalOperationMode | android.hardware.camera2.params.SessionConfiguration 构造；0x80AC→0x8001 | 搜 SessionConfiguration 的构造 hook；看 dumpsys media.camera 的 operation_mode |
| HDR 指令补丁 | XpanHdrGate + natural_mode.cpp | libAlgoInterface.so；hdrTransformRegister、hdrTransformProcessSrc、hdrTransformProcessFinal、hdrTransformRefProcess、hybridRawProcessStageOne、hybridRawGetMetadataV3、doBasicToneProcessV1 | 先别做；确需时按函数名/字节签名找 |
| 预览修复 | XpanPort 内部 | bo.h1#s/R；com.oplus.camera.common.gl.i#k；zf.u#effectProcess；wg.g#newTextures | 看 GL 线程、ExtTexture、HdrTransformTexturePreview |
| 实况 | XpanLivePhoto | MasterWatermarkAssembler.assemble；OLiveCreator；src.image；lpex | 搜 OLiveCreator、LivePhotoExtension、src.image |
| 显影编码 | XpanDevelopingVideo / XpanLiveExtension / XpanShutterAudio | MediaCodec、MediaMuxer、camera_xpan_shutter_sound | 先确认原厂实况链是否可用，再决定自建 |
| 相框/水印槽 | XpanWatermarkIsolation / CameraWatermark | ModeSwitch.switch；WatermarkStyles.load；pref_ai_master_watermark_photo_style_id；WatermarkCameraSection.U0 | 搜水印偏好键、样式加载、相机设置页 |
| 焦段 | Wide21Stop | vl.f#e；e2.i/j；ZoomSeekBar#e6；DisableZoomCrop；com.oplus.available.sat.all.zoomvalues | 搜 DisableZoomCrop、zoomvalues |
| 取景净化 | XpanViewfinderClean | XpanMaskViewDrawer；CoverDrawable | 搜这两个类名 |

**源码位置**（我们仓库）：lafa-port/app/src/main/java/local/jiege/hook/xpan/，native 在 lafa-port/app/src/main/cpp/natural_mode.cpp，root 模块在 module/lafa_look/。

---

## 7. 十四个坑（都是我们真踩过的）

### 坑 1：只开 support，入口还是没有/点不进去

- 现象：tag 答 true，模式面板没出现 XPAN；或出现但点了没反应。
- 根因：模式清单来自 native mode_type_list，App 的 tag 只控制"要不要加这一行/建这个类"。
- 修法：先补 native 注册（Step 2），再开 tag。

### 坑 2：配置不全 → 取景冻住

- 现象：能进 XPAN，预览正常但所有按钮无响应，force-stop 重开仍复现。
- 根因：mode_operation_mode / usecase_info 缺，HAL 建不了采集流。
- 修法：补齐四件套；用 hasNativeConfig 这类守卫，配置不完整就**不要**打开 App 门。
- 恢复：补挂配置 → force-stop → 重开。

### 坑 3：0 字节 drawable → 一进 XPAN 就闪退

- 现象：IndexOutOfBounds / InflateException / "item tag requires a drawable"；严重时"相机打不开"（因为上次模式记成了 xpan，每次冷启动都在 XPanPresenter.onCreate 崩）。
- 修法：Step 3 补资源；先把上次模式切回照片（改 pref_camera_mode_key）再修。

### 坑 4：模式库不重建 → 开关切了入口不出现

- 现象：关一次 XPAN 再打开，相机里没有 XPAN 了。
- 根因：mode_data.db 只在不存在/初始化时重建；健康库不会补插被删的行。
- 修法：切开关时删 mode_data.db*；模块脚本 xpan.sh 做这件事；App 侧再兜一层"缺行就删库"。

### 坑 5：xpan_case 用 YUV capture → HAL abort

- 现象：一按快门就 Raw2rawCrop / HAL abort，或会话建不起来。
- 根因：用例和 HAL 的流组合不匹配。
- 修法：改 RAW10 全尺寸四件套；不要照抄参考机的 tuning_data_raw / 3dol。

### 坑 6：3× 快门闪退，三处空指针

- 现象：0.6/1× 正常，3× 按快门 tombstone。
- 根因：pFaceMask / pSkyMask、light_up_coeff、cropResizeTwoStep 的输入在 XPAN 路径上没分配。
- 修法：Step 6；每处都要按 capMode 门控。

### 坑 7：XPAN 的物理滤镜列表靠大师标签

- 现象：大师关、XPAN 开，一进 XPAN 就 IndexOutOfBoundsException（rl.d.A() 返回空列表，get(0) 崩）。
- 根因：sHasselbladXpanFilterGroup 由 IPU 滤镜 SDK 按模式填充；大师标签关着时 xpan 组为空。
- 修法：XPAN 开时补 master 配置集，但把"大师身份"的显示闸门 la.l0.W() 答 false（界面仍是"专业"）。
- 一加 15：master 是原厂自带，大概率不需要这个 workaround；先验证。

### 坑 8：9 处 HDR 指令补丁污染普通拍照

- 现象：XPAN 拍完切普通照片，0.9× 连拍 8/8 全暗（hdrStat 1 / lightUp 0 / cvtm -1）。
- 根因：补丁改的是进程代码段，同一进程所有拍摄共用。
- 修法：只在 XPAN 会话打补丁，离开立即还原（XpanHdrGate + LiveMode）；marker 只在 XPAN 期间存在。

### 坑 9：真 50MP 偏紫/更软

- 现象：fType 60 的图 R/B 各高约 25%、边缘能量比 63 低 48–57%。
- 根因：60 走 RAW16/QBC 路径，色彩矩阵/白平衡与 63 不同；还可能和 HAL 会话标定有关。
- 修法：会话类型 0x80AC→0x8001（我们的实测能把暗部色差从 +0.038/+0.041 收到 +0.003/+0.002）；仍然软，属路径差异。
- 结论：默认 63，60 只做开关。

### 坑 10：切后台回来黑屏/闪绿

- **黑屏**：HdrTransformTexturePreview 在 pause 时 recycleTextures()，resume 同模式不重建 → getOutputTexture()==null → 走黑分支。修法：effectProcess 前检测并 newTextures()。
- **闪绿**：ExtTexture 在非 GL 线程创建，glGenTextures 返回 0，上传丢帧，空 P010 被当零值 YUV。修法：在 GL 线程、上传前补纹理 ID；上传入口 s/R 都要挂。

### 坑 11：预览偏暖

- 现象：XPAN 预览比普通照片暖。
- 根因：进 XPAN 建出的也是同一张 694d6982 暖表（table mode=xpan type=1 camera=2 hash=694d6982）。
- 修法：把 xpan 纳入统一的表替换（我们覆盖 common/highPixel/xpan）。

### 坑 12：实况匹配误杀

- 现象：带白框拍草地/树叶，实况时好时坏。
- 根因：带框图裁切与原图缩放存在亚像素相位差，高频边缘把 matchError 冲到 22，超过 8.0 门限。
- 修法：降到 32×12 低频块均值，门限 25.0；同一张从 22.15 降到 0.06。

### 坑 13：marker 的属主/权限

- 现象：App 建了 marker，native 读不到；或相机进程读不到。
- 根因：marker 在 /data/user/0/com.oplus.camera/files/jiege/，属主必须是相机 uid（u0_aXXX），权限/SELinux 上下文要对。
- 修法：在相机进程里建；或 chown 到相机 uid；不要用 shell 随手 touch。

### 坑 14：读太早，拿到临时片

- 现象：拍完立刻拉文件，尺寸/颜色/EXIF 都不对。
- 根因：XPAN 延迟落盘，先写临时 12MP，再替换成最终图；实况片段也是后挂的。
- 修法：等 10–30 s，或看文件大小稳定（XPAN 约 780–880 KB；临时片约 250 KB）；判 fType/hdrStat 而不是只看尺寸。

---

## 8. 一加 15 的差异与预判

### 8.1 结构差异

| 项 | lafa（realme GT8 Pro） | 一加 15（PLK110） | 影响 |
|---|---|---|---|
| 专业/大师链路 | 单摄 professional_case，我们后来补 SAT | 原生 SAT（rear_sat 多摄融合） | **XPAN 是单摄**，不要注册 rear_sat；但你的 base config 是 SAT 的，做加法时别破坏它 |
| 决策树 | 新树（46 节点，HQRAW + XPAN_PARALLEL） | 老树（52 节点，APS_CAPMODE_XPAN，无 HQRAW） | 采集链/画质/真 50MP 都不同 |
| 相机版本 | 7.006.120 | 未知（17.0.1.201 的相机可能在 my_stock，未解） | 混淆类名/资源 ID 会变 |
| master 标签 | 原厂关，需要补 | 原厂有（version 2.0、parallel/sat） | 坑 7 可能不存在 |
| 相册 | 17.10.7，有 hassel_style_xpan_1 | 未知 | 有 = 相框零代码；无 = 自己搬 |

### 8.2 哪些可能更简单

- **入口/预览**：同一套 XPAN 类、同一套 vendor tag、同一套 "mode":"xpan" 算法节；Step 1–4 基本可以照做。
- **物理滤镜列表**：一加 15 原厂 master 标签在，坑 7 大概率不用处理。
- **相框**：如果相册自带样式，Step 8 可以零代码先试。

### 8.3 哪些可能更麻烦

- **采集链**：老树没有 HQRAW，XPAN 可能只是"正常拍照 + 裁切"，没有多帧 QBC；如果你想要更好的画质，要自己接 xpan_parallel/HybridRAW，但老树没有对应决策分支——这是**研究题**，不是配置题。
- **真 50MP**：17.0.1.201 这棵树上很可能没有；别把 lafa 的 60/63 补丁直接搬。
- **混淆名**：所有 Java hook 都要重新定位；native 偏移全部作废。
- **HAL 版本**：0x80AC 可能不被接受；先用 8001 对照。
- **系统版本**：Android 16 / ColorOS 16 的 LSPosed 兼容性、相机进程隔离、SELinux 都可能更严。

### 8.4 建议的第一周

| 天 | 做什么 | 产出 |
|---|---|---|
| D1 | 第 4.2 节的 12 项侦察；备份；解配置 | 一份"有什么/缺什么"的表 |
| D2 | Step 1 + 2；只注册 rear_main；重建模式库 | 能进 XPAN、预览正常 |
| D3 | Step 3 补 0 字节资源；处理闪退 | 曝光轮/滤镜轮正常 |
| D4 | Step 5 出片；先 1×，再 0.6/2.7 | 第一张 7872×2912 |
| D5 | 连拍/切后台/冷启动回归；修黑屏/绿帧 | 稳定出片 |
| D6–7 | Step 8 相框；Step 10 焦段/快门声 | 可交付的 MVP+ |

---

## 9. 验收清单（可直接打勾）

| # | 项 | 通过标准 | 怎么验 |
|---|---|---|---|
| 1 | 入口 | 模式面板出现 XPAN | 截图 |
| 2 | 进入 | 不闪退、不冻屏、按钮有响应 | 点按 + logcat |
| 3 | 取景 | 65:24，无拉伸/黑边 | 截图对比 |
| 4 | 静态出片 | 7872×2912（或 7872×3400 带水印带） | identify/PIL 读尺寸 |
| 5 | 颜色/亮度 | 与同场景普通 1× 同向，无明显偏紫/偏绿 | 通道均值 |
| 6 | 焦段 | 0.6/0.9/2/2.7/6 可点，成片焦距正确 | EXIF FocalLengthIn35mmFilm |
| 7 | 水印带 | 488 px 白带，机型/参数/色卡正确 | 看底部 |
| 8 | 白框 | 8172×4812（横）/3212×9772（竖） | 尺寸 + 目视 |
| 9 | 相机水印卡片 | HASSELBLAD 组出现 XPAN | 截图 |
| 10 | 实况 | 长按播放 2.5 s 显影；带快门声 | 相册播放 |
| 11 | 切后台 | 多任务回来预览不黑 | 复现 3 次 |
| 12 | 设置页 | 进设置再返回不闪绿 | 复现 3 次 |
| 13 | 回归 | 普通/超清/大师/POP/GR/录像正常 | 各拍一张 |
| 14 | 回滚 | 卸载模块 + 重启 = 原厂 | 冷启动对比 |

---

## 10. 附录

### 10.1 路径与文件

| 路径 | 内容 |
|---|---|
| /odm/etc/camera/config/camera_unit_config | native 模式/用例表（明文 JSON） |
| /odm/etc/camera/config/oplus_camera_config | vendor tag（加密） |
| /odm/etc/camera/config/oplus_camera_algo_switch_config | APS 算法表（加密） |
| /odm/etc/camera/config/oplus_camera_preview_decision_config | APS 决策树（加密） |
| /odm/etc/camera/config/camera_unit_feature_config.protobuf | 特性表（protobuf） |
| /odm/lib64/libAlgoInterface.so / libAlgoProcess.so | APS/HAL 算法库 |
| /data/user/0/com.oplus.camera/databases/mode_data.db | 模式库 |
| /data/user/0/com.oplus.camera/files/jiege/ | 我们的 marker |
| /data/user/0/com.oplus.camera/files/photo_watermark/ | 水印样式 |
| module/lafa_look/ | KSU 模块（bin/xpan.sh、payload/xpan/） |
| lafa-port/app/src/main/java/local/jiege/hook/xpan/ | XPAN hooks |

### 10.2 常用命令

~~~bash
# 相机重启（改配置/改 marker 后必做）
adb shell am force-stop com.oplus.camera
adb shell am start -n com.oplus.camera/.CameraActivity

# 模式库
adb shell su -c 'ls -l /data/user/0/com.oplus.camera/databases/mode_data.db*'
adb shell su -c 'sqlite3 /data/user/0/com.oplus.camera/databases/mode_data.db "select mode_name,position_mode_panel,rank from mode_info"'

# 挂载层
adb shell su -c 'mount | grep camera_unit_config'

# 相机流/会话
adb shell dumpsys media.camera | head -100

# 崩溃
adb shell ls -lt /data/tombstones | head
adb shell cat /data/tombstones/tombstone_XX

# 日志
adb logcat -b all -d | grep -iE 'Xpan|xpan|APS|HAL' | tail -200
~~~

### 10.3 我们仓库里的证据

- artifacts/xpan/xpan-gap-analysis.md：5 个配置缺口、双栏证据。
- artifacts/xpan/frame/factory/：hassel_style_xpan_1.json + 两张字标。
- artifacts/xpan/watermark/xpan-watermark-evidence.md：水印带机制。
- docs/xpan-60-63-decision-tree.md：60/63 判定树、阈值、补丁。
- docs/xpan-hdr-patch-scope-handoff.md：9 处指令补丁的作用域问题。
- docs/xpan-raw16-handoff-prompt.md：60 路径偏紫/更软的取证与失败路线。
- docs/xpan-purple-handoff-prompt.md：偏紫排查方法。
- docs/xpan-frame-task.md / docs/xpan-camera-watermark-task.md：相框与相机卡片。
- docs/HANDOFF-archive.md 的 XPAN-1～XPAN-12、第 103/106/114/116/119/120/121/124/128/211/268/269/272/273/317/318 轮：完整时间线。

### 10.4 术语

- **APS**：OPPO 的算法处理服务（libAlgoProcess.so），负责多帧/降噪/色彩/水印。
- **fType / featureType**：APS 决策输出的采集类型。60 = HYBRIDRAW_QUADBAYER（真 50MP QBC），63 = HYBRIDRAW_HDR_SR_BINNING（分箱+放大）。
- **bkMode / bracketMode**：曝光包围模式。35 = HR_PSL_QBC，28 = TR_PSL_STATIC。
- **QBC**：Quad Bayer Coding，四像素合一/重排。
- **HQRAW**：高像素 RAW 节点（ALGO_HYBRIDRAW_MASTER_HQRAW）。
- **LMT**：Look Mapping Table，影调/色彩查找表。
- **SAT**：多摄融合（rear_sat），大师/专业在部分机型上走这条。
- **OLiveCreator**：相机的实况照片封装器。
- **lpex**：实况照片的 LivePhotoExtension box，记录视频/照片区域。

### 10.5 构建与部署（快速迭代）

**LSPosed 模块 APK**（我们仓库 lafa-port/）：

~~~bash
cd lafa-port
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
# LSPosed 里启用模块，作用域勾：相机（com.oplus.camera）；做相册/水印再加相册
adb shell am force-stop com.oplus.camera
~~~

- JDK 17、Android SDK、NDK 按项目 README 配；native hook 在 app/src/main/cpp/，用 CMake 编。
- 改完 APK 必须 force-stop 相机再开，否则新补丁不生效。
- 调试日志：LSPosed 日志 + logcat；native 侧如果 __android_log_print 进不了 logcat，就写文件探针（我们的做法：/data/user/0/com.oplus.camera/files/jiege/native_probe.log）。

**KSU 模块**（我们仓库 module/lafa_look/）：

~~~text
lafa_look/
  module.prop
  post-fs-data.sh     # 开机最早：权限自愈、wide21、palette libs
  service.sh          # boot_completed 后：挂载、守护、模式库
  bin/                # xpan.sh / master_sat.sh / pop.sh ...
  payload/xpan/       # camera_unit_config（XPAN 版）
  config/             # 开关与状态文件
~~~

- 打包：cd module && zip -r lafa_look.zip lafa_look/（注意不要把 payload 大文件漏掉；.gitignore 可能忽略）。
- 安装：KSU/Magisk 刷 zip → 重启（post-fs-data 先跑）。
- 快速实验可以不走模块：su -c mount --bind 手动挂，重启即消失。
- 每次改配置后核对：md5sum /odm/.../camera_unit_config 与 payload 一致；mount | grep camera_unit_config 只有一层（toybox 的 bind-on-bind 会叠层，把 payload 盖掉）。

### 10.6 判读成片（别只看尺寸）

XPAN 的 63 和 60 都写 7872×2912，**尺寸不能当判据**。要读 MakerNote：

| 字段 | 真 50MP（60） | 分箱+放大（63） |
|---|---|---|
| fType / featureType | 60 | 63 |
| bkMode / bracketMode | 35 | 28 |
| 节点 | ALGO_HYBRIDRAW_MASTER_HQRAW | ALGO_HYBRIDRAW_NIGHT |
| 帧数（亮场） | 4 | 8 |
| 单帧尺寸 | 8192×6144 | 4096×3072 |
| 算法链 | 无 45 | 有 45（aps_algo_upscale） |

我们的度量脚本（仓库 tools/dark09_measure.py）会一次打出 mean / fType / bkMode / hdrStat / lightUp / cvtm / EXIF：

~~~bash
python3 tools/dark09_measure.py --dir /tmp/xpan-shots
~~~

颜色判读（PIL + pillow_heif）：

~~~python
from PIL import Image
import pillow_heif, numpy as np
pillow_heif.register_heif_opener()
im = Image.open(path).convert('RGB')
a = np.asarray(im).astype(np.float32)
print(im.size, a.mean(), a[...,0].mean(), a[...,1].mean(), a[...,2].mean())
~~~

- 正常暖调参考：R≈108 / G≈103 / B≈91（同场景普通 1×）。
- 偏紫：G 明显低于 R 和 B（如 R=136 / G=105 / B=125）。
- 暗片：mean 很低，hdrStat 1 / lightUp 0 / cvtm -1。

**读文件时机**：拍完等 10–30 s，或看大小稳定（XPAN 最终图约 780–880 KB，临时片约 250 KB）。读太早会拿到临时 12MP，颜色/尺寸/EXIF 都不对。

### 10.7 版本与免责声明

- 本文基于 2026-12-05 的代码与证据；相机/相册/系统升级后，类名、偏移、资源 ID、决策树都可能变。
- 所有素材（相框 JSON/PNG、快门音）来自我们自己设备/ROM，仅用于个人移植研究；不要随包分发受版权保护的资源。
- 改系统前先备份、先想好回滚；变砖/丢数据自己负责。

---

## 附：一页纸检查表（打印版）

~~~
[ ] 已确认 ROM 里有 XPAN 类（com.oplus.camera.feature.xpan / XPanViewManager）
[ ] 已确认 10 条 XPAN 相关 vendor tag（含 feature.xpan.mode.support），support=0
[ ] 已确认 APS algo_switch 有 "mode":"xpan"
[ ] 已 pull 并备份 camera_unit_config（md5 记录）
[ ] 已备份 mode_data.db / photo_watermark / files/jiege
[ ] 已准备一键还原（卸载模块 / umount / 删库 / 重启）
[ ] App 门：support=true、version=3、isUseXpanMultiFrame=true
[ ] 模式库：缺 xpan 行就删库重建
[ ] native：rear_main（+rear_wide）注册 xpan_mode；80AC；xpan_case 四件套
[ ] 资源：0 字节 drawable 已补
[ ] 进入 XPAN：不崩、不冻、取景正确
[ ] 出片：7872×2912；等 10–30 s 再判
[ ] 回归：普通/超清/大师/POP/GR/录像
[ ] 收尾：marker 清、临时文件清、相机停、租约还
~~~
