---
name: omnicam-build-install
description: OmniCam 的编译与装机流程：gradlew assembleDebug 的 JDK/SDK 环境变量、build 锁、编译 APK、装机时借相机租约、装完 force-stop 重开相机、打包 KernelSU 模块 zip、看 LSPosed 日志。触发场景包括 编译、重编译、assembleDebug、gradlew、编译失败、装 APK、adb install、install -r、装到手机、打包模块、lafa_look.zip、模块 zip。
---

# OmniCam：编译与安装

## 单窗口：手写流程

```bash
ADB=/mnt/c/Windows/system32/adb.exe
cd ~/DSHWorkspace/OmniCam/lafa-port
export JAVA_HOME=$HOME/tools/jdk17 PATH=$JAVA_HOME/bin:$PATH ANDROID_HOME=$HOME/tools/android-sdk
# 两个窗口同时编译会抢 build 目录：先拿 build 锁（不占手机）
flock -w 900 /tmp/omnicam_build.lock -c './gradlew :app:assembleDebug --no-daemon --console=plain'

# 安装要借相机前台；装完 force-stop 后立刻 release（release 默认不关相机）
cd ~/DSHWorkspace/OmniCam
tools/phone.sh acquire --purpose "装 APK"
tools/phone.sh adb install -r lafa-port/app/build/outputs/apk/debug/app-debug.apk
tools/phone.sh force-stop
tools/phone.sh release
```

## 两个窗口：一条命令

`tools/wt.sh install <名字>` 会编译 + 装 + 记录装的是哪棵树/哪个提交；别在主树和别人的工作树之间抢 build 目录。

## 装完必做

- **重启相机**：force-stop 再打开，否则新补丁不生效。
- 确认装的确实是新包：装机输出/bin 时间戳/版本号都要对得上，别只看"Success"。

## 看日志

```bash
$ADB shell "su -c 'ls -t /data/adb/lspd/log/modules_*.log | head -1'"
# 再 grep PopGlow|NaturalMode
```

## 打包 KernelSU 模块

`python3 tools/pack_module.py`，产物 `module/lafa_look.zip`；模块版本在 `module/lafa_look/module.prop`，APK 版本在 `lafa-port/app/build.gradle.kts`。更多命令（开/关 POP、回滚、模式库）见 [`docs/commands.md`](../../../docs/commands.md)。

## 注意

- **编译不占手机**；只有安装要租约，装完立刻还，不要带着租约读日志或编译。
- 编译前 `git status` 看清哪些未提交改动会被一起编进 APK（多窗口时尤其）。
- 调试注入按 AGENTS.md §6 验收后清掉，别跟着包发出去。
