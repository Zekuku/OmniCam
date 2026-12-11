# 任务书：录像时拍实况照片（视频实况）—— **已放弃，保留作历史**

> **2026-12-03 Zeku 决定删掉这个功能**。本轮把链路查到了底：原厂 Java 侧能被特性表唤醒、能建
> `GenerateVideoThread`、能把照片归属写进 `.videolive`、也能把参数递给延迟作业，但底层回调
> `qf.o.generateVideoFrame` 在这台机器上从不触发，片段永远切不出来；开着原厂「实况照片」快门类型时
> 快门照片还会被一直扣住不落盘。模块侧自研封装方案 Zeku 不采纳 → **代码、设置开关、特性表补丁、
> marker 全部已删除**。本文档只作记录，不要再照着执行；详情见 `docs/HANDOFF.md` 第 293 轮与
> `artifacts/video-live-1203/README.md`。
>
> 以下为当时的交接原文（历史）。

> 窗口交接用。上一窗口已经把「原厂链路为什么不出片」查清，并把原厂的录像实况实现了**接回特性表**；
> 现在差最后一段：**切片段/生成视频那一步没执行**。

## 0. 一句话目标

在 realme GT8 Pro（lafa / RMX5200）上，让相机**录像中按快门**真正生成可播放的实况照片
（成片 JPEG 带视频段），并把它做成模块设置项「录像时拍实况照片」的正常行为。

## 1. 必读

- `AGENTS.md`（协作与红线）
- `docs/HANDOFF.md` §0 与文末最近两轮
- 本文件 + `artifacts/video-live-1203/README.md`（本轮全部实测记录）

## 2. 已经确认的事实（都是真机 + 反编译双证据，别重查）

1. **lafa 的 ROM 有实现、没注册**：APK 里有 `il.*` 包与 `VideoLivePhotoPresenter` /
   `VideoLivePhotoProcessor(il.m)` / `VideoLiveVideoProcessor(il.q)` / `GenerateVideoThread`，
   打包目录里也有 `feature/video_livephoto` 的资源；但特性表字符串池里**没有**
   `com.oplus.camera.feature.video_live_photo`，所以组件被创建却收不到任何事件。
2. **参考机都有这个功能**：
   - X9 Ultra：`OmniCam-Muse/module/payload/camera_unit_feature_config.protobuf`
     在 `video_mode`（和 `photo_mode`）下注册了 `com.oplus.camera.feature.video_live_photo`；
   - X10 Pro：`artifacts/x10pro/camera_7.013.51.apk` DEX 里有同名特性 + Presenter + GenerateVideoThread。
   → 结论：**移植，不自研**。
3. **按 X9 注册后组件活了**（实测 14:56/14:58）：`il.i` 收到 `onVideoDataAvailable` /
   `onRecordStageChanged` / `onCaptureStageChanged`；按快门后作业写进
   `/data/vendor/camera_process/0/livephoto/.videolive`：
   `{"Identity":"content://media/external/video/media/23472","Data":"{\"mLivePhotoList\":[7210823325595],...}"}`
   —— 即「这张快门照片属于哪段录像」已经记下来了。
4. **两条死路（别再试）**：
   - 让照片模式的实况组件（`oh.y1`）顶班：能打开、能预备 1920×1080 编码器，但一按录制/快门就崩
     （`oh.y1.M1` 计数器 null；补初始化后 `onPreviewDrawn` 里 `OplusCaptureResult.getFrameNumber()` null）。
     根因：录像预览帧不带 capture result。相关 hook 已全部收进 marker `video_lp_force`，**默认关**。
   - 给相机手工塞 `<identity>_main` 片段文件：相机会在几秒内放弃并删掉待定相册记录，不受影响。

## 3. 代码现状（工作树，未提交）

只改了 `lafa-port/app/src/main/java/local/jiege/hook/livephoto/VideoLivePhoto.java`（+185 行），新增：

| 方法 | 作用 | 触发条件 |
|---|---|---|
| `installVideoJobTrigger` | 钩 `il.i.onCaptureStageChanged`：打点 + 把 `CameraRequestTag.d1`（实况标记）和 stage 的 `g` 标志置 true | 模块开关 / marker `video_lp` |
| `keepLiveOn` | 钩 `oh.y1.w2` 前把 `pref_live_photo_key` 置 on、关闭原因置 0 | 同上 + marker `video_lp_force` |
| `installUnitRewrite` | 把 `video_mode` 伪装成 `photo_mode`（给照片组件用） | 仅 `video_lp_force` |
| `initPresenters` | 给 `oh.y1` 的 null AtomicInteger 补实例 | 仅 `video_lp_force` |
| 事件打点 | `onRecordStageChanged` / `onVideoDataAvailable` / `onPreviewCaptured` | `video_lp_trace` |

marker 全在 `/data/user/0/com.oplus.camera/files/jiege/`：
- `video_lp`：强制打开（测试用；正式走模块设置 `video_live_photo`）
- `video_lp_trace`：打日志
- `video_lp_force`：**危险**，会把照片模式的实况组件塞进录像模式，按录制会崩，只在排查历史问题时才用

## 4. 特性表补丁（已做成工具）

```bash
python3 tools/patch_video_live_feature.py <stock.pb> <out.pb>
```
对 lafa 现用表：`src 67569 8b7c9d75…` → `out 67628 5059b027…`
（只在池尾追加一个字符串 + 给 video_mode 的 ct0 加一条 Feature，既有索引不变）

真机挂载（已验过，注意 chcon，否则相机读不到会退化成空特性表）：
```bash
adb push out.pb /data/local/tmp/feature_vlphoto.pb
tools/phone.sh adb shell "su -c 'chmod 644 /data/local/tmp/feature_vlphoto.pb; \
  chcon u:object_r:vendor_configs_file:s0 /data/local/tmp/feature_vlphoto.pb; \
  mount --bind /data/local/tmp/feature_vlphoto.pb /odm/etc/camera/config/camera_unit_feature_config.protobuf'"
# 回滚
tools/phone.sh adb shell "su -c 'umount /odm/etc/camera/config/camera_unit_feature_config.protobuf'"
```

## 5. 卡点（本轮停在这里）

作业进了 `.videolive`，但 **`GenerateVideoThread` 从来没跑过**（日志零输出），
所以既没切片段，那张快门照片也一直没落盘（相册里看不到）。

**下一步要查的就是这条**：
1. `il.m` 的作业执行入口（`j()` 已被 `il.i.onCaptureStageChanged` 调用；之后谁唤起 GenerateVideoThread？）；
2. `il.i.onRecordStageChanged` 在录制停止（stage 3）时记录 `this.h`（视频 Uri）之后，
   是否还需要 `VideoSavedParams`（`il.i.c`）里的数据才肯生成；
3. 生成后片段要 append 进 JPEG 并发布——注意 §2.4 已证明「相机几秒内会放弃待定照片」，
   所以生成必须在保存窗口内完成，或者接受「模块自己补充」。

## 6. 复现步骤（可直接脚本化）

```bash
tools/phone.sh acquire --purpose "录像实况验证"
# 1) 挂特性表（见 §4）+ 放 marker
tools/phone.sh adb shell "su -c 'cd /data/user/0/com.oplus.camera/files/jiege && touch video_lp video_lp_trace'"
# 2) 装包：cd lafa-port && ./gradlew :app:assembleDebug --no-daemon，然后 adb install -r
tools/phone.sh force-stop; tools/phone.sh adb logcat -c
tools/phone.sh adb shell am start -n com.oplus.camera/.Camera --es "com.oplus.camera.mode" "commonVideo"
# 3) 看界面：headline_view desc 应含「视频模式」；按钮坐标（1440×3136 竖屏）
#    录制/停止 = (720,2552)；录制中的拍照 = (272,2552)
tools/phone.sh adb shell input tap 720 2552; sleep 4
tools/phone.sh adb shell input tap 272 2552; sleep 5
tools/phone.sh adb shell input tap 720 2552; sleep 10
# 4) 判定
tools/phone.sh adb shell 'ls -lat /sdcard/DCIM/Camera | head -3'
tools/phone.sh adb shell "su -c 'cat /data/vendor/camera_process/0/livephoto/.videolive'"
tools/phone.sh adb logcat -d | grep -a -E 'VideoLivePhoto|GenerateVideo'
```

**判读**：成片带 `ftyp`/`lpex` = 真出实况；只有 `.videolive` 有记录 = 作业排上但没执行。

## 7. 红线

- 工作树里 `ModeStateSplit.java`、`HighPixelLiveSize.java`、`natural_mode.cpp`、两份 `Diagnostics`、
  三个 `docs/max-*` 是**另一个窗口的未提交改动**，不要 commit、不要 reset。
- 不动 `AGENTS.md` §九 清单；不重建 POP 三件套挂载。
- 相机前台要先 `tools/phone.sh acquire`，装包/点屏后立刻 `release`。
- 收工按 `omnicam-wrapup`：清 marker、卸特性表、删测试片、写 HANDOFF。

## 8. 设备当前状态（2026-12-03 15:03）

- 特性表已 umount 回原厂（`8b7c9d75…`），marker 全删，租约已还，相机正常。
- 手机装的是本轮编译的 debug 包（含上述 hook，默认不动作）。
- 证据目录：`artifacts/video-live-1203/`（logcat 切片、崩溃栈、真实实况样本、特性表副本、README）。
