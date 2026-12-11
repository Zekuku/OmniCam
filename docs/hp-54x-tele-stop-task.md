# 交接任务书 · 哈苏超清长焦「130mm 档（5.4×）」打通

> 2026-12-04 第 295 轮更新：本轮基线拍照已经收到 5.4，结果是 389mm。长焦相对倍率改为 1.8 后，EXIF 到 130mm，但 fType 94 出全白，已回滚。下文保留旧实验过程，结论以[试拍记录](../artifacts/hp-54x/README.md)为准。

> 给新窗口：开工先读 AGENTS.md → git status --short → docs/HANDOFF.md §0 与最近两轮 → tools/phone.sh status。
> 本任务**只做「5.4× 档能真正拍出 130mm」**，先不碰真 50MP / QBC —— 那是下一步，由 Zeku 看到 5.4 出片后再定。

## 0. 一句话

哈苏超清（HP）轮盘现在有 0.6 / 0.9 / 2 / 2.7 / 6（「焦段拓展」开时多出 2× 和 6×）。
目标是**再加一个 5.4× = 130mm 的点档，并且按下快门时成片 EXIF 真的是 ~130mm / DZ ≈ 2.0**，而不是只改显示。

## 1. 已经查实（别重做）

| 事实 | 证据 |
|---|---|
| 哈苏超清原本**没有** 6×；6× 是模块「焦段拓展」(hp_zoom_extend) 才保留/补上的点档 | Wide21Stop.installPointHooks（开关关时把 6.0 收回）、addXpanSix 里 presenter.j(6.0)/i(6.0) |
| 2× 同样是模块补的：addHighPixelTwo → presenter.j(2.0)/i(2.0) | lafa-port/app/src/main/java/local/jiege/hook/wide/Wide21Stop.java |
| 长焦「点档 → 倍率」表来自 com.oplus.more.tele.zoom.point.value，在 m9.a$c.<clinit> 里经 CameraConfig.j(String, boolean) 读入（默认 6.0） | symbols_work/cam_txt/classes.txt:775734 附近 |
| **5.4 只让「显示/预览」生效，拍照仍按 6.0**：成片 EXIF 恒为 144mm / DZ 2.2187 | 见 §2 三次实验 |
| 5.4× 就是 2.7× 长焦的数码裁切，不是另一颗镜头（Zeku 确认） | 对话 2026-12-04 |

## 2. 三次上机实验（全部失败，但把范围缩到「拍照侧」）

| # | 改法 | 结果 |
|---|---|---|
| A | 往轮盘注入 5.4 点档（照 addHighPixelTwo / addXpanSix 的写法 j(5.4)/i(5.4)） | 轮盘出现 5.4、点它高亮、预览真的拉到 5.4；**成片 EXIF 仍 144mm / DZ 2.2187** |
| B | 把 CameraConfig.j("com.oplus.more.tele.zoom.point.value") 的返回值 6.0 改成 5.4（配置层） | 轮盘那颗变成 5.4、预览 5.4；**成片仍 144mm / 2.2187**；顺带把 2× 挤掉（已修：addHighPixelTwo 允许 5.4 当锚点） |
| C | 点 6× 时把 e2.r0(x) 的入参改成 5.4（只改请求） | 预览/显示 5.4，成片仍 144mm |

结论：**三次改的都是「显示 / 预览 / 点档表」，拍照请求的倍率来自另一处**（三次 EXIF 都是 144mm）。

## 3. 下一步该查的地方（按优先级）

1. **ApsRequestTag.mZoomRatio / mZoomDisplayRatio**：ApsProcessor.createMetaItemInfo 里这两个字段决定 APS 判决与裁切。先打点：打出 tag 的两个 zoom + mPictureSize + mCaptureMode，确认「点 5.4 时拍的是几倍」。
2. **wl.i0.U1() / buildSession**：模块对 2× 做过 installTwoXRestore（vl.f.g(2.0) 与 U1() 两处回写）。本轮对 5.4 也补了同样的回写，日志确认 vl.f.g 5.4 -> 5.4 (was 1.0)，但 **U1 从未被调到** → 会话层倍率来源还没找到。
3. **相关配置键**（都可先只读 dump）：com.oplus.more.tele.zoom.point.value(6.0)、com.oplus.ultra.tele.zoom.value、com.oplus.sat.tele.zoom.range([4.0])、com.oplus.available.sat.all.zoomvalues。
4. **镜头切换点**：HAL 的 [SATSwitchRatio] CameraSwitchRatio = 0.875; 2.7 —— 2.7 以上一定是长焦；5.4 只是长焦的数码裁切，所以**不需要换镜头**，只要把「拍照请求倍率」改成 5.4。
5. 若仍不通：用只读探针看 libAlgoInterface 收到的 zoom 元数据（别先改），确认 HAL 拿到的是几倍。

## 4. 已有代码（都在工作树 wt/qbc2x，**未合 main**）

**代码在分支 `wt/qbc2x`（工作树 `../OmniCam-wt/qbc2x`），main 里一行都没有——在 main 搜不到属于正常。**
真机跑通 130mm 的提交是 `029337d`（`git -C ../OmniCam-wt/qbc2x show 029337d`）。

| 环节 | 文件 : 行 | 作用 |
|---|---|---|
| 轮盘点档 | `hook/wide/Wide21Stop.java:997` `addQbcTelePoint` | 往轮盘补一格 5.4×（`QBC_TELE_RATIO`，第 68 行） |
| 显示/预览回写 | `Wide21Stop.java:545`（`e2.k` 之后） | 轮盘夹取后把显示倍率还回 5.4 |
| **长焦相对倍率换算** | `Wide21Stop.java:661`（`installQbcZoomRestore`） | `vl.f.g(5.4)` 的结果从 5.4 改成 **5.4/3.0 = 1.8**（`TELE_LABEL`=3.0）。这一行是「成片 130mm」的关键：会话里长焦 1× 是 3.0，直接写 5.4 会拍成 389mm |
| 会话回写 | `Wide21Stop.java:666` `wl.i0.U1()` | 建会话时同口径回写（buildSession） |
| **原生判决门** | `cpp/hasselblad_tags.cpp:372` `patchApsTele54Binning` | 在 HQRAW 节点长焦分支排除「哈苏超清 + 倍率≈1.8」，让它走原厂分箱链（fType 63/28）；不排除会落进 4X IZOOM QBC（fType 94）出白片。注册在 `natural_mode.cpp:857`、声明在 `native_hooks.h:45` |
| 旧实验（未参与 130mm） | `hook/highpixel/QbcTelePoint.java` | 把 `com.oplus.more.tele.zoom.point.value` 读成 5.4，只改配置层，成片仍按 6×，**已证伪** |
| 2×/6× QBC 窗口 | `cpp/hasselblad_tags.cpp:330` `patchApsHqrawWideZoom` | 1.6→2.4，第 294 轮遗留，与本档无关 |

两个 marker（默认都不存在，删掉即回原厂行为）：

- `files/jiege/hp_qbc_zoom_tele` —— 开启 5.4× 点档
- `files/jiege/hp_tele54_binning` —— 开启上面的原生判决门

注意：工作树 `wt/qbc2x` 里可能还有**别的窗口未提交的改动**（正在把上面这堆 marker 改成模块设置里的正式开关），比较前先 `git -C ../OmniCam-wt/qbc2x status`，别当成自己的改动覆盖掉。

## 5. 上机步骤

```
# 0) 手机是共享的
tools/phone.sh status
tools/phone.sh acquire --purpose "5.4x 档打通"

# 1) 工作树编译装机
cd lafa-port && export JAVA_HOME=$HOME/tools/jdk17 PATH=$JAVA_HOME/bin:$PATH ANDROID_HOME=$HOME/tools/android-sdk
flock -w 1800 /tmp/omnicam_build.lock -c './gradlew :app:assembleDebug --no-daemon --console=plain'
tools/phone.sh adb install -r app/build/outputs/apk/debug/app-debug.apk

# 2) 开 marker（root 建的文件要 chmod 666，否则相机进程看不见）
su -c 'touch /data/user/0/com.oplus.camera/files/jiege/hp_qbc_zoom_tele /data/user/0/com.oplus.camera/files/jiege/hp_request_log'
su -c 'chmod 666 /data/user/0/com.oplus.camera/files/jiege/hp_qbc_zoom_tele /data/user/0/com.oplus.camera/files/jiege/hp_request_log'

# 3) 进哈苏超清
tools/phone.sh adb shell am force-stop com.oplus.camera
tools/phone.sh adb shell am start -n com.oplus.camera/.Camera --ei mode 24

# 4) 点 5.4 —— **让 Zeku 点**：adb 合成点击在这个轮盘上经常不生效（tap/swipe 多坐标都试过）
#    点完看日志：Wide21Stop: tap zoom 5.4

# 5) 按快门；临时帧 3072x4096 会先出，最终片 80-90s 后才替换，必须等
tools/phone.sh adb shell input tap 720 2552
sleep 90
f=$(tools/phone.sh adb shell "su -c 'ls -t /storage/emulated/0/DCIM/Camera/*.heic | head -1'" | tr -d '\r')
tools/phone.sh adb pull "$f" artifacts/hp-54x/final.heic
python3 artifacts/hp50-check-1202/heic_verdict.py artifacts/hp-54x/final.heic

# 6) 收工
su -c 'rm -f /data/user/0/com.oplus.camera/files/jiege/hp_qbc_zoom_tele /data/user/0/com.oplus.camera/files/jiege/hp_qbc_tele54'
tools/phone.sh force-stop && tools/phone.sh release
```

**成功判据**：成片 EXIF eqmm ≈ 130、DZ ≈ 2.0（不是 144 / 2.2187），画面是一张正常的 130mm。

## 6. 注意

- 「强制真 50MP」开关现在是**关**的（Zeku 原状态），关着时 2×/6× 走 fType 63 属正常；本任务**不需要**开它。
- 别动 1× / 0.9× / 2.7× / 3×；别碰 200MP；别写 /odm。
- 同一时间手机只跑一个 APK，装包前看 tools/phone.sh status 的 installed_at / by_short。

## 7. 证据

| 内容 | 路径 |
|---|---|
| 5.4 显示 OK 但成片 144mm 的样张 | artifacts/hp-2x-qbc/qbc-54e.heic、qbc-54f.heic |
| 6× QBC 成片（完整但偏紫） | artifacts/hp-2x-qbc/preview-qbc-54f.png |
| 轮盘截图（含 5.4 档） | artifacts/hp-2x-qbc/ui-tele54.png、ui-final-wheel.png |
| 判定工具 | artifacts/hp50-check-1202/heic_verdict.py（HEIC 专用） |
