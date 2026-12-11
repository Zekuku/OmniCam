# 任务书：相册水印符号适配到 17.24.84（v2）

> 写于 2026-12-10（v2）。**路线已定：适配新版，不回退相册。** Zeku 明确否决了「卸载相册更新」的方案，不要再提。
> 给接手的 AI 窗口。开工前先读 AGENTS.md，按 §零 跟 Zeku 对齐范围再动手。
> 仓库现状：main @ `75a19fe`（工作区干净）；设备已装 OmniCam APK **Hydrogen 1.2.0**、KernelSU 模块 lafa_look、守卫模块 lafa_guard。

## 1. 现象（2026-12-10 真机实测）

OmniCam 设置页「注入状态」：相册那张卡 **3 条错误 + 2 个符号未匹配**；相机那张卡正常。

LSPosed 日志（`/data/adb/lspd/log/modules_*.log`）：

```
(com.oplus.camera)      Symbols: camera: 316 resolved, 0 missing
(com.coloros.gallery3d) Symbols: gallery: 31 resolved, 2 missing
(com.coloros.gallery3d) Symbols:   missing Personalized.style: 0 matches []
(com.coloros.gallery3d) Symbols:   missing Personalized.labels: 0 matches []
```

相册进程里 3 个钩子装不上（相机进程 0 条异常）：

```
CameraWatermark: hasselblad styles unavailable  NoSuchMethodException:
    com.oplus.gallery.photoeditor.editingvvm.watermarkmaster.WatermarkMasterVM.f0 []
CameraWatermark: page groups unavailable  NoSuchMethodException:
    com.oplus.gallery.photoeditor.editingvvm.watermarkCamera.WatermarkCameraSection.c1 []
WatermarkSeriesUnlock: watermark style list unavailable  IllegalStateException:
    no style list builder x() on com.oplus.gallery.photoeditor.editingvvm.watermarkmaster.WatermarkMasterVM
```

## 2. 事实与版本

| 项 | 值 |
|---|---|
| 相机 com.oplus.camera | **7.006.120**（没变，316 符号全中） |
| 当前生效相册 `/data/app/~~…/base.apk` | **17.24.84**（versionCode 170240840） |
| 相册包名 | com.coloros.gallery3d |
| 设备 | RMX5200，Android 17，`RMX5200_17.0.0.106(CN01)`；USK/KSU LKM root 可用 |

根因：相册更新后 Dex 混淆名整体重排，旧符号表（按 17.10.7 做的）指向的字段/方法名不存在了。**功能没被删，是名字对不上。**

## 3. 需要修的东西（全部在相册侧）

### 3.1 两个字段符号（`assets/symbols.json` → `gallery`）

| 符号 id | 当前指纹 | 用途 |
|---|---|---|
| `Personalized.style` | `{"kind":"field","in":"com.oplus.gallery.photoeditor.editingvvm.watermarkpersonalized.WatermarkPersonalizedEditSection","name":"g1","type":"java.lang.String"}` | GR 个性化水印：读风格名（`gr_style_*` 前缀才介入） |
| `Personalized.labels` | 同类的 `name:"Y0"`，type `java.util.List` | 往标签列表插「机型文字」 |

### 3.2 三处写死在 Java 里的方法名

| 文件 | 现在怎么写 | 要找到什么 |
|---|---|---|
| `hook/gallery/CameraWatermark.java` → `hookHasselStyles()` | `vmClass.getMethod("f0")`（视频样式列表）、`vmClass.getMethod("L", boolean.class)`（样式列表） | WatermarkMasterVM 上这两个方法在本版的真名 |
| `hook/gallery/CameraWatermark.java` → `hookPageGroups()` | `section.getDeclaredMethod("c1")`（通用页）、`("d1")`（理光 GR 页） | WatermarkCameraSection 上两个无参页构建方法 |
| `hook/gallery/WatermarkSeriesUnlock.java` → `hookStyleList()` | 遍历 `getDeclaredMethods()` 找名字 `x`、签名 `(VM, boolean)` | 样式列表构建方法（签名可能也变了） |

**要求：这 3 处顺手改成 symbols.json 指纹**（`in` + `params`/`ret` + `fields`/`strings`/`calledBy`/`invokes` 组合），Java 里只写 `symbols.method("...")`。理由：下次相册再升级只改 JSON，不用再改三处代码。改法参考 `hook/common/SymbolSearch.java` 的 `findMethod` / `findField`：字段支持 `in`、`name`、`type`、`readBy`、`writtenBy`、`notWrittenBy`、`static`；方法支持 `in`、`name`、`params`、`ret`、`strings`、`numbers`、`invokes`、`fields`、`calledBy`、`notInvokes`、`static`、`abstract`。

## 4. 已收集的线索（省时间，但都要再验证）

- 新版相册 APK：`/tmp/gallery-17.24.84.apk`（235 MB；可重拉，命令见 §5）。
- 旧版 17.10.7 对照：`/product/priv-app/OppoGallery2/OppoGallery2.apk`（378 MB，ROM 内置；可以拉了做前后对照，但**不要装回去**）。
- 已解出 dex 到 `/tmp/galdex/classes*.dex`（18 个）；没有 `unzip`，用 python zipfile 解。
- `WatermarkPersonalizedEditSection` 在 **classes10.dex**。本版该类字段：String 有 `Z0` / `i1` / `n`，List 有 `X0` / `a1`。带 `feature_is_support_hassel_device` 指纹的那个方法（原 setup 钩子挂的位置）里写了 `i1`(String) 和 `X0`(List)——**这两个是最像 style/labels 的候选，但必须验证**（看谁读它们、谁赋 `gr_style_` 值），别直接填。
- `dexdump -d` 一个 9 MB dex 会产出 ~148 MB 文本，**一定先重定向到 /tmp 再解析**，别在管道里 grep 全量。
- 反编译优先 REA MCP（一次只跑一个重任务），dexdump 只做快速定位，结论回 REA 或代码交叉确认。

## 5. 取包命令

```bash
# 当前生效的相册（网关已允许路径里的 ~ 和 =）
tools/phone.sh adb shell pm path com.coloros.gallery3d
tools/phone.sh adb pull '/data/app/~~…/base.apk' /tmp/gallery-17.24.84.apk

# 只读核对版本
tools/phone.sh adb shell dumpsys package com.coloros.gallery3d | grep -E 'versionName|versionCode'
```

## 6. 建议流程

1. 读 `hook/gallery/CameraWatermark.java`、`hook/gallery/WatermarkSeriesUnlock.java`、`hook/gr/GrGalleryWatermark.java`，弄清每个钩子要什么方法/字段。
2. 用 REA 打开新版相册，定位 3 个类：`WatermarkMasterVM`、`WatermarkCameraSection`、`WatermarkPersonalizedEditSection`。
3. 逐个确定新名字或新指纹；**先用 `--check` 思路在本地静态验证能唯一命中**（比如在 dexdump 里按 `params`/`ret` 过滤，确认只有一个候选）。
4. 改 `symbols.json` + 3 处 Java（改成 symbols 引用）。
5. 编译：`cd lafa-port && export JAVA_HOME=$HOME/tools/jdk17 PATH=$JAVA_HOME/bin:$PATH ANDROID_HOME=$HOME/tools/android-sdk && flock -w 900 /tmp/omnicam_build.lock -c './gradlew :app:assembleDebug --no-daemon --console=plain'`
6. 推 APK 给 Zeku 手动装（见 §8），他装完重启相册/相机。
7. 验日志（§7），不对就回到第 3 步。**一次只改一个符号**，别 5 个一起猜。

## 7. 验收标准

1. `Symbols: gallery: 33 resolved, 0 missing`，且相册进程不再出现 `unavailable` 行。
2. 相机侧仍是 `316 resolved, 0 missing`（**不许为了相册改动相机符号**）。
3. OmniCam 设置页：相册无错误、无未匹配。
4. 功能抽查（Zeku 看界面，AI 读日志确认）：
   - 相机 → 设置 → 水印：有「哈苏」「LUMO」分组，能选样式；
   - 相册 → 编辑 → 水印：大师/哈苏系列标签在、顺序对；
   - GR 照片的「机型文字」标签出现（对应 `Personalized.style`/`.labels`）。
5. 拍照/模式/滤镜回归不变（相机 316 符号、普通拍照、XPAN 各一张不崩）。

## 8. 装机与环境坑（踩过，别再踩）

- **ColorOS 拦 adb install**：日志 `OplusPackageInstallInterceptManager … allowInterceptAdbInstallInInstallStage`，`adb install` 会一直挂到超时，还在 `/data/app` 留 `vmdl*.tmp` 半截会话；挂起期间指令锁被占，别的手机命令全返回“手机命令忙”。
  **做法：push 到 `/data/local/tmp/`，让 Zeku 用 MT 管理器点开装。**
  ```bash
  tools/phone.sh adb push lafa-port/app/build/outputs/apk/debug/app-debug.apk /data/local/tmp/OmniCam-app-debug.apk
  ```
- 本任务**只换 APK**，不用重打模块 zip、不用改模块脚本。
- 装完 `tools/phone.sh force-stop`，租约立刻 `release`；编译阶段不用占手机。
- 手机命令一律走 `tools/phone.sh`（网关白名单）；**禁止 `chcon -R` / `restorecon -R`**（12-07 事故即此）。
- 改动 `tools/` 就跑 `python3 tools/device_safety_test.py` 与 `python3 tools/check_device_safety.py`。

## 9. 红线

- 不改相机侧 316 个符号，不动 §九 已验收路径（PopPreviewSplit / PopTrace / calculateFinalSize / mh.b0.U0）。
- 不在相机 App 内自建 UI；只改符号与钩子。
- 猜不准就把候选列出来问 Zeku，不要靠“试到不崩”蒙。

## 10. 收尾

- HANDOFF 追加本轮（现象/根因/改法/验证/设备状态），更新 §0。
- 只 add 本轮文件 → commit；证据（日志摘录、前后对照）放 `artifacts/`，大日志不进 git（>256K 的原始 logcat 不用存）。
- 旧版 17.10.7 的符号条目如被替换，在 HANDOFF 里记一句“自 17.24.84 起生效”，方便回看。
