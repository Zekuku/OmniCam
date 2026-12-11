# lafa 复刻 Muse 计划

目标：把 OmniCam Muse **原样**搬到 realme GT8 Pro（RMX5200 / lafa），
形态保持「KSU 模块 + LSPosed 设置应用」，界面与功能对齐原项目，
只把底层适配换成 lafa 的相机栈（无大师模式、GR 原生、库版本不同）。

## 0. 两个项目的事实差异

| 项 | 原项目 PMA110 | lafa |
|---|---|---|
| 相机 / 相册 | 7.006.119 / 17.10.7 | **7.006.120** / 17.10.7 |
| libAlgoInterface.so | 79,298,968 B | 同尺寸，仅差 Muse 的补丁点（同一构建） |
| libBasicTonePhoto | X9 版 538,232 B | 538,784 B（同符号、不同编译） |
| libmsnativefilter | 10,957,976 B | 8,661,008 B（柔光需重新逆向） |
| ISP 调校 | `lighthouse*` | `lafa*`（不能混用） |
| 大师模式 | 有 | **没有**（`professional` = 专业模式） |
| 色彩链 | LMT+SC+CWCM+ODT+Vig | **只有 LMT**（32³，恒等，每 sensor 8 张） |
| GR | 需要移植 | 原生已有 |
| XPAN / POP / 微距 | 有 | 入口被裁（代码在） |

## 1. 复刻的总体结构（与原项目一致）

```
module/                 KSU 模块
  post-fs-data.sh       挂载 /odm 资源（lafa 只需 LMT + 少量资源）
  service.sh            开机后期任务
  payload/              LMT 表、必要资源
app/                    LSPosed 设置应用（Compose UI 不变）
  hook/                 相机/相册钩子
  cpp/                  原生钩子
  symbols.json          指纹（已按 7.006.120 重定位，由 tools/spec_lafa.py 生成）
```

## 2. 必须替换的部分

### 2.1 色彩引擎（核心）

原项目：大师模式 → 64³ LMT + SC/CWCM/ODT，8 个家族替换主 LMT。
lafa：普通拍照 → 32³ LMT（每 sensor 8 张，共 32 个文件），无其他级。

复刻做法：
- 新增 `ColorEngine` 功能：8 个家族各烘一张 32³ 表（每 sensor 一张，可先共用）。
- 挂载/切换沿用已验证的 `bind mount + umount`（不能叠挂）。
- 进阶：hook `BasicTone::readLMTLut` / `MergeLutTet_resize` 做运行时切换，免重启相机。
- 设置页把原「大师色彩」tab 改为「色彩引擎」，交互保持一致（家族列表 + 强度/混合）。

### 2.2 符号指纹

原指纹针对 7.006.119。lafa 是 7.006.120：类布局一致，但成员名整体位移（`FilterPresenter.palette` 在
Muse 是 `X3`，在 lafa `X3` 变成 `apply`），所以只能按结构重定位，不能沿用名字。

**已完成**（HANDOFF §8.1）：`tools/spec_lafa.py` 以 Muse 资产为只读基线叠加 20 条结构补丁，产出
`lafa-port/app/src/main/assets/symbols.json`（camera 312 键，ok 297 / multi 15 / **miss 0**，无回归）。
映射表、反汇编证据、相机升级后的重找方法都在 [`symbols-lafa.md`](symbols-lafa.md)。

> 不要用 `tools/symbols/`（`sym.py`）重建：那套 spec 源码比随包资产少 65 个 camera 符号
> （滤镜条的 `FilterMenu*`/`FilterStrip*`/`StylePager`/`FilterPresenter` style 一族），重建会把它们删掉。

### 2.3 资源与库

- 不再随模块分发 PMA110 的 `libAlgoInterface.so` / ISP bin / basictone 全量资源。
- lafa 侧只挂：32 个 LMT 文件（+ 后续需要的少量资源）。
- 柔光（libmsnativefilter）暂缓；libBasicTonePhoto 走符号名 hook。

### 2.4 功能取舍（第一版）

保留：水印解锁/批量水印/地址跳转、快门声、快启键、25MP、自然模式、4K60 滤镜、移轴、机型伪装、
色彩引擎（新）。
暂缓：大师模式相关（不存在）、柔光、XPAN/POP（入口被裁，需单独移植）。

## 2.5 进展（2026-10-24）

- 构建环境：JDK17 + SDK37 + NDK29 + CMake3.22，`assembleDebug` 通过（1–5 分钟）
- P1：原项目源码装上真机，界面与原版一致，识别出 7.006.120 / RMX5200
- P2 符号回放：相册 31/31；相机 279/309（缺 16、多命中 14），缺失集中在滤镜面板/柔光
  - **2026-10-24 17:40 已清零**：叠加补丁后相机 297 ok / 15 multi / 0 miss（312 键），详见 `symbols-lafa.md`
- lafa 分支：`ModuleEntry.isLafa()`（Build.MODEL=RMX5200）装上 Java 侧安全子集
  - 相机：KeyLaunchMode、ShutterSound、ModeStateSplit、ModelSpoof（均 installed，无崩溃）
  - 相册：WatermarkSeriesUnlock、BatchWatermark、AddressNavigation
- 应用状态页原先显示「16 个符号未匹配」——补符号后为 `已注入`（无后缀）；真机日志 17:59 复验通过（312/0、31/0）
- 相机内滤镜条（18:45）：本机无调色盘（`key_support_palette=false`），开条期间把 `FilterPresenter.palette` 答真即可走通原厂菜单；
  条里换成 `原厂 + 6 个 look`，选中写 `lafa_request`，模块守护进程等相机离开前台再换表（不杀正在用的相机）

## 3. 阶段

| 阶段 | 内容 | 验收 |
|---|---|---|
| P0 | 构建环境（JDK17 / SDK37 / NDK29 / CMake3.22） | `gradlew assembleDebug` 能跑 |
| P1 | 源码原样编译 + 装到 lafa | 设置应用能打开，界面与原项目一致 |
| P2 | 符号移植（相机 7.006.120 / 相册 17.10.7） | 至少一个功能（如水印）在 lafa 生效 |
| P3 | 色彩引擎改造（8 家族 → LMT）+ 设置页 | 能在相机里切换并出片 |
| P4 | 相机内入口（设置项注入） | 入口在相机设置里可见 |
| P5 | 深水区：XPAN/POP/25MP/移轴/原生 hook | 逐项 |

## 4. 已知风险

- 符号指纹在 7.006.120 上可能部分失配 → 逐项排查，缺失就单独补。
- `libBasicTonePhoto` 不同编译 → 只能用符号名，偏移不能复用。
- 相机内入口需要 hook 设置页列表，属于最容易触发相机崩溃的一类改动 → 必须可一键停用。
- 构建产物签名：不同证书不能覆盖安装，需要统一 keystore。

## 4.5 P4 进展

- 相机内入口：hook `com.oplus.camera.Camera` 的 onResume/onCreate，在 `oplus_setting_bar_right`
  末尾插入一个白色线稿图标（矢量 `ic_lafa_color`，从模块 APK 的 Context 取资源），
  点击打开设置应用并带 `lafa_color` extra 直达「大师色彩」页。
- 大师色彩页：按原版结构重做——`大师模式色彩` 家族卡片（OPPO/胶片/HNCS/Leica M9）
  → `模式选择` 子卡（Portra 400 / Gold 200 / C200 / GR 正片 / 标准）
  → `状态` 卡 → `恢复默认`。
- 切换仍走「App 写 request → 模块守护进程在全局命名空间挂载」。
- 相机内滤镜条已接通（见 §2.5 与 `lafa-port/docs/MODULE.md` 的「滤镜条：lafa 移植」）：上滑入口 → 条里 7 页 look →
  选中写请求 → 离开相机后换表。

## 5. 挂载切换的两个坑（2026-10-24 实测）

1. **卸载顺序**：相机进程 mmap 着 LMT 文件时 `umount` 会 EBUSY。
   必须「先 `am force-stop com.oplus.camera` → 再 umount → 再 mount」，且校验 md5。
2. **KernelSU 挂载命名空间**：App 内 `su -c mount --bind` 只落在该 App 自己的命名空间，
   相机进程和全局都看不到（文件写入不受影响，所以 config 会"看起来成功"）。
   做法：App 只写 `config/request`；模块 `service.sh` 启动的 root 守护进程在全局命名空间
   执行挂载并写 `config/applied`。验证：`nsenter -t <camera_pid> -m -- md5sum /odm/...`。
