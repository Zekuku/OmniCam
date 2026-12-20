# OmniCam · lafa 分支

**把 realme GT8 Pro（RMX5200 / lafa）原厂相机 `com.oplus.camera` 被机型策略关掉的功能，一项一项加回来。**

本仓库是 **OmniCam Muse**（OPPO Find X9 Ultra / PMA110 的相机增强模块）的移植分支。
上游的目标是"把 Find X9 Ultra 的相机能力做完整"，这个分支的目标是"在 GT8 Pro 上把能搬的都搬过来"——
效果对齐 OPPO OmniCam Muse / Find X9 Ultra，而不是在相机里另画一套界面。

> **不改 APK，不写分区。** 设置应用是 LSPosed 模块，在相机、相册、系统框架进程里改行为；
> KernelSU 模块用 bind mount 把配置、色表、资源送进 `/odm`。停用模块再重启，就是完整原厂状态。

## 1.4.0

APK 与 KernelSU 模块的版本均为 1.4.0。前置 POP Ultra HDR 恢复色温、色调、自然饱和度和光感，真机验收保留 3072×4096 竖图和可解码的 1536×2048 增益图。后置 POP 鱼眼、非 4:3 取景和实况处理也已更新。使用下方的编译与素材准备步骤构建。

## 两块组成

| 目录 | 是什么 | 产物 |
|---|---|---|
| `lafa-port/` | 设置应用（LSPosed 模块），Kotlin / Java + C++（CMake） | `app-debug.apk` / `app-release.apk` |
| `module/lafa_look/` | KernelSU 模块，开机把配置、滤镜、贴图挂进相机 | `OmniCam-1.4.0.zip` |

前置条件：手机已 root（KernelSU）、已装 LSPosed、ADB 可用。没有这些，代码能编译，但效果验证不了。

## 已验收的功能（真机逐项验过）

### 拍摄链路

| 功能 | 说明 |
|---|---|
| 自然化 | 关 AI 细节增强、关局部对比度增强、进一步柔化，三项独立开关 |
| 25MP 直出 | 放宽 25MP 自动切换的照度 / ISO / 温度 / 运动条件 |
| 哈苏超清 200MP | 解除人脸识别门禁，画面里没有大人脸也走真 200M 全像素读出 |
| 哈苏超清 0.9× 满幅 | 成片 21mm / DZ 1.0000 |
| 哈苏超清焦距表 | 成片 EXIF 四档原生 21 / 42 / 65 / 130mm |
| 哈苏超清成片柔光 | 柔光作用在哈苏超清的成片上 |
| 大师模式三档满幅 | 16 / 21 / 65mm（JPG） |
| 片门全开 | 隐藏 HDR / LOG |
| 快捷焦段 0.9 | 轮盘文字与请求倍率对齐 |
| 柔光三档 | 弱 HDF / 中 1/4 黑柔 / 强白柔，散射按场景光计算，高光溢散与实体滤镜一致 |

### 外观与色彩（需要自备素材，见下节）

| 功能 | 说明 |
|---|---|
| 相机滤镜条 | 原厂被 `key_support_palette=false` 关掉的滤镜条重新拉起 |
| 8 个 look | 保时捷、哈苏、徕卡、胶片… 烘成 MS-LUT，走相机自己的滤镜链 |
| POP 五滤镜 | Inst、CCD、流光、Portra、正片 |
| 灼影漏光 | 漏光叠加 |
| XPAN | 全焦段出片、切后台防黑屏、原厂相框与显影实况共存 |

### 相册与声音

| 功能 | 说明 |
|---|---|
| 实况视野 | 取景与实况封面一致 |
| 快门声 | 静音 / 振动下照常出声，含独立音量 |
| 相册水印 | 哈苏、LUMO、理光 GR 水印 |

## 快速开始

### 1. 编译设置应用

需要 **JDK 17**、**Android SDK 37**、**NDK 29.0.14206865**、**CMake 3.22.1**。

```bash
cd lafa-port
export ANDROID_HOME=~/Android/Sdk     # 或在 local.properties 里写 sdk.dir=...
./gradlew :app:assembleDebug
```

产物：`lafa-port/app/build/outputs/apk/debug/app-debug.apk`

> 本仓库的精简版在 WSL2 / Ubuntu 26.04 / JDK 17 下实测通过：
> `BUILD SUCCESSFUL in 54s`，APK 33.3 MB（2026-12-11）。

### 2. 装机

1. 安装 APK（包名 `local.zk.camera`）。
2. 在 LSPosed 里启用模块，作用域勾 **系统框架 / 相机 / 相册**。
3. 刷入 KernelSU 模块并重启。
4. 强制停止相机，再打开。

### 3. 打包 KernelSU 模块

```bash
python3 tools/pack_module.py --output OmniCam-1.4.0.zip
```

这一步**不能开箱即跑通**：它需要 `module/lafa_look/payload/`（从原厂相机提取的资源）和同级的
`OmniCam-Muse/` 参考目录。两个都不在本仓库里，见下一节。

## 素材自备（重要）

本仓库**刻意不包含任何从 realme / OPPO 原厂相机 APK 或 ROM 里提取的素材**——那是厂商的资产，
公开上传不合适。所以下面这些路径在仓库里是空的或不存在，需要你从**你自己的设备**上补齐：

| 缺什么 | 用在哪 | 怎么来 |
|---|---|---|
| `module/lafa_look/payload/` | 模块挂载的滤镜表、POP 色表、调色盘、水印 | 备份自己机器的 `/odm/etc/camera/`，或用 `tools/` 里的脚本重烘 |
| `looks/*.lmt`、`module/lafa_look/looks/` | 8 个 look 与滤镜条 | 同上；`lafa-port/tools/bake_master_luts.py` 可以从 `.cube` 重烘 |
| `lafa-port/inputs/master_luts/` | 大师色彩烘焙用的 `.cube` 源表 | 自己的 LUT，或公开的胶片模拟 |
| `lafa-port/app/src/main/assets/xpan_res/` | XPAN 相框、显影动画资源 | 从原厂相机 APK 里解出来 |
| `lafa-port/app/src/main/assets/gr_sounds/` | 理光 GR 快门音 | 自己录，或换任意 3 个 `.ogg` |
| `lafa-port/inputs/stock_audio/` | 烘快门音量用的 `audio_policy_volumes.xml` | 从自己机器 `/odm` 拷 |

`.gitignore` 已经把这几个路径挡住了，你补进来也不会误提交。

**只靠 hook 就能用的功能不受影响**：自然化、25MP、200MP 门禁、片门全开、快捷焦段、大师三档
这些只改运行时的判断，不替换资源文件。

## 目录

```
AGENTS.md                 工作约定（人和 AI 都按这个来）
README.md                 本文件
LICENSE / NOTICE.md       GPL-3.0 与第三方来源
lafa-port/                设置应用源码
  app/src/main/java/local/jiege/hook/    按功能分目录的钩子
  app/src/main/cpp/                      原生代码（柔光、大师色彩引擎）
  tools/                                 LUT 烘焙 / 离线测试
module/lafa_look/         KernelSU 模块（bin/ 开机与功能脚本，src/ 原生辅助）
tools/                    adb 租约、界面自动化、取证、打包工具
docs/                     HANDOFF、命令、特性说明、格式说明
.agents/skills/           这个仓库在用的 AI 工作流（可选，不影响编译）
```

## 它是怎么做出来的

这个项目不是一次写出来的，是 **348 轮真机迭代**：每轮一个可证伪的假设 → 最小实验 →
日志 / EXIF / 截图证据 → 写回交接文档。所以仓库里除了代码，还有大量"哪条路是死路"的记录。

- [`docs/HANDOFF.md`](docs/HANDOFF.md) — 现状 + 最近 30 轮的完整记录（现象、根因、改法、验证）
- [`docs/HANDOFF-archive.md`](docs/HANDOFF-archive.md) — 更早的轮次
- [`docs/agent-playbook.md`](docs/agent-playbook.md) — 方法论：同一个现象背后可能是完全不同的机制
- [`AGENTS.md`](AGENTS.md) — 红线：哪些东西碰了会让相机"变砖"
- `.agents/skills/` — 可复用流程（编译装机、反编译取证、点屏、存档、收工）

几条一直在用的规矩：反编译用 Ghidra（REA）而不是 `strings` 碰运气；一次只改一个变量；
调试注入验收即清；改完必须上机验证，编译通过不算好。

## 适配其他机型

欢迎参考，但**别照搬**：这些功能改的是 `/odm` 下的相机配置、调色资源、HAL 决策节点和原生库，
和机型、相机版本强绑定。先读 [`lafa-port/docs/MODULE.md`](lafa-port/docs/MODULE.md) 里每个功能的
原理和涉及文件，再对照目标机型自己的配置逐项核对。

## 免责声明

- 仅供**个人学习与研究**。请勿用于商业用途，请勿用于绕过付费或版权保护。
- 需要 root。刷机、挂载、改系统配置都有风险，**后果自负**：先备份，先准备好回滚。
- 与 realme / OPPO / 哈苏 / 徕卡 / 理光等厂商**没有任何关系**，未获其授权或认可。
- 仓库内不含任何原厂素材。若权利人认为本仓库内容侵犯其权益，请开 issue，我会删除相关内容。
- 商标与机型名归各自权利人所有，仅用于说明兼容性。

## 许可

- 本仓库：**GPL-3.0**（见 [LICENSE](LICENSE)）。上游 OmniCam Muse 同样以 GPL-3.0 发布。
- 第三方来源与各自许可：[NOTICE.md](NOTICE.md)。
