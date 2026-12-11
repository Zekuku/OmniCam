# OmniCam 常用命令（原 `docs/HANDOFF.md` §9）

2026-11-20 从 HANDOFF 拆出，**正文一字未改**。查命令直接在本文件内 grep。

---


```bash
# 构建 + 安装
cd ~/DSHWorkspace/OmniCam/lafa-port
export JAVA_HOME=$HOME/tools/jdk17 PATH=$JAVA_HOME/bin:$PATH ANDROID_HOME=$HOME/tools/android-sdk
./gradlew :app:assembleDebug --no-daemon --console=plain
/mnt/c/Windows/system32/adb.exe install -r app/build/outputs/apk/debug/app-debug.apk

# 切 look（开发机）
ADB=/mnt/c/Windows/system32/adb.exe
$ADB shell "su -c 'echo leica_m9_5550 > /data/adb/modules/lafa_look/config/request'"
$ADB shell "su -c 'cat /data/adb/modules/lafa_look/config/applied; mount | grep -c basictone/lmt/Photo'"

# 抓 LSPosed 日志
LOG=$($ADB shell "su -c 'ls -t /data/adb/lspd/log/modules_*.log | head -1'" | tr -d '\r')
$ADB shell "su -c 'tail -80 $LOG'" | tr -d '\r' | grep -E "InCameraEntry|Symbols"

# 看界面：控件 + 中心坐标（优先用这个，约 2 秒；别截图 OCR）
tools/phone.sh ui                       # 有名字/可点的控件 + 坐标
tools/phone.sh ui --grep 快门            # 关键字过滤
tools/phone.sh ui --tap 快门             # 唯一匹配才点（要持租约）
tools/phone.sh ui --save artifacts/<主题>/ui.xml   # 留 XML 证据
# 兜底：原生 dump（要自己解析 XML）
$ADB shell uiautomator dump /sdcard/ui.xml && $ADB pull /sdcard/ui.xml

# 25MP：决策日志（每次决策变化一行：captureMode / remosaic / algo 列表）
LOG=$($ADB shell "su -c 'ls -t /data/adb/lspd/log/modules_*.log | head -1'" | tr -d '\r')
$ADB shell "su -c 'grep \"NaturalMode: decision\" $LOG | tail -20'" | tr -d '\r'

# 25MP：看成片尺寸（以 MediaStore 为准；直接解析 .heic 文件头会读到内嵌 JPEG，误判成 3072x4096）
$ADB shell "content query --uri content://media/external/images/media --projection _display_name:width:height --sort \"datetaken DESC\"" | tr -d '\r' | head -5

# POP：开 / 关（三件套 + 重建模式库；关之前先装回无探针 APK）
./artifacts/pop/enable_pop.sh
./tools/pop_rollback.sh

# POP：开机自动恢复（模块脚本，service.sh 在 mslut 之后按 config/pop 调用）
sh /data/adb/modules/lafa_look/bin/pop.sh          # 手动跑要 su -M
touch /data/adb/modules/lafa_look/config/pop       # 打开；删掉即关闭（再跑 pop_rollback 清模式行）

# POP：把相机读到的 LUT 修成 meicam 能读的 v1（幂等，留 .v3/.v4 备份）
python3 artifacts/pop/fix_luts.py --dry-run
python3 artifacts/pop/fix_luts.py

# 实况视野：开 trace → 拍一张 → 看会话尺寸 / 每帧 scale / GL 绘制（默认关，跑完删掉）
$ADB shell "su -c 'touch /data/user/0/com.oplus.camera/files/jiege/fov_trace'"
$ADB shell "su -c 'grep -a LivePhotoFov $LOG | tail -20'" | tr -d '\r'
#   H1(1920x1440, [4096x3072 4096x3072], camera 12) -> [1728x1296]
#   session: preview=1920x1440 active=[4096x3072] cropPreview=1728x1296
#   frame 0 scale 1.0x1.0 input 1920x1440 cropPreview 1728x1296
#   draw scale 1.0x1.0 -> 0.9x0.9          <- 开关生效时才有
$ADB shell "su -c 'rm /data/user/0/com.oplus.camera/files/jiege/fov_trace'"
# 实况视野：A/B（只把裁切答回原厂，EIS 仍关；marker 优先于设置）
$ADB shell "su -c 'touch /data/user/0/com.oplus.camera/files/jiege/fov_off'"
$ADB shell "su -c 'rm /data/user/0/com.oplus.camera/files/jiege/fov_off'"
# 实况块：临时片段（合并失败时留在设备上；ffmpeg 直接读，抽帧对比封面）
$ADB exec-out su -c "cat /data/vendor/camera_process/0/livephoto/*_main" > /tmp/live.mp4
python3 tools/pop_live_frame.py <成片.jpg> -o /tmp/frame.png --at 1.2    # 合并成功时从 JPEG 尾部抽

# POP livephoto：开探针 → 拍一张 → 看闸门/编码器/处理器三段（实况修复本身常驻，不需要 marker）
$ADB shell "su -c 'touch /data/user/0/com.oplus.camera/files/jiege/pop_trace'"
grep -aE 'format gate|codec format|muxer f\(\) state|readData run|re-dispatch' /tmp/live.log
$ADB shell "su -c 'rm /data/user/0/com.oplus.camera/files/jiege/pop_trace'"   # 用完删掉

# POP：重建两份配置（改了脚本之后）
python3 artifacts/pop/build_feature_config.py && python3 artifacts/pop/verify_feature_config.py
python3 artifacts/pop/build_unit_config.py && python3 artifacts/pop/setting_Retro/build_setting_retro.py

# POP：诊断三连（特性表展开 / 方法反汇编 / 索引查询）
python3 artifacts/pop/dump_feature.py artifacts/pop/feature_retro6.protobuf | grep retro
python3 artifacts/pop/dexdis.py cam 'Ljb/c0;' c | grep -A3 retro_camera
python3 artifacts/pop/q.py who-field 'Ljb/x0;' f

# 25MP：把解密后的配置 dump 出来（先建标记，重启相机后生成 dec_*.bin + dec.txt）
$ADB shell "su -c 'mkdir -p /data/user/0/com.oplus.camera/files/jiege/natural && touch /data/user/0/com.oplus.camera/files/jiege/natural/dump'"
$ADB shell am force-stop com.oplus.camera && $ADB shell am start -n com.oplus.camera/.Camera
$ADB exec-out su -c "cat /data/user/0/com.oplus.camera/files/jiege/natural/dec_2.bin" > /tmp/dec_2.json
grep -c "\"remosaicMFNRLuxIdxThresh\"" /tmp/dec_2.json   # 解锁关=4，解锁开=0（已被替换成大数字）

# 25MP：开关标记（默认开；关掉设置后标记会被删）
$ADB shell "su -c 'ls -la /data/user/0/com.oplus.camera/files/jiege/unlock25mp/'"
$ADB shell "su -c 'rm /data/user/0/com.oplus.camera/files/jiege/natural/dump'"   # 用完关 dump

# 符号：生成 / 校验 / 回放（spec_lafa.py 是唯一入口，别跑 sym.py）
cd ~/DSHWorkspace/OmniCam
python3 tools/spec_lafa.py --check      # 资产 == 生成结果 + 四项校验（约 35 s）
python3 tools/spec_lafa.py --write      # 改了 PATCH 之后重新生成资产
python3 tools/replay_lafa.py            # 随包资产：camera 312 键 / 297 ok / 15 multi / 0 miss
python3 tools/replay_lafa.py --muse     # Muse 基线：309 键 / 279 ok / 14 multi / 16 miss

# 真机符号验收（装 APK → 起相机/相册 → 解析 LSPosed 日志；0 missing 才返回 0）
cd ~/DSHWorkspace/OmniCam && python3 tools/verify_symbols.py

# look 做成真滤镜的验收（合并 LUT 目录 → 装 APK → 开滤镜条 → 查注入日志 + 截图）
cd ~/DSHWorkspace/OmniCam && python3 tools/verify_looks.py

# Git 存档（每轮收工存一次；不会自动存档，说明见 docs/git-guide.md）
cd ~/DSHWorkspace/OmniCam
./save.sh "第四十七轮：修好 xx"      # 存档（不带备注则自动用时间）
git log --oneline -10               # 看历史
git status --short                  # 看当前有没有未存档的改动
git diff HEAD -- <文件>             # 看某文件相对上次存档改了什么
```

**第五十八轮（11-07 10:05—10:35）：大师模式解锁——它其实就是专业模式**

1. **结论**：lafa 没有独立的「大师模式」，大师 = `professional`（`mode_data.db` mode_id **4**）。
   相机只用总闸 `com.oplus.feature.master.mode.version` 决定这个模式叫「专业」还是「大师」：
   `la.l0.W()` = `CameraConfig.j(key, true) > 0`（`classes.txt:156de0`），缺省缺键 = 0。
   证据：`CameraEntry.I0` 的 `shortcut_master_static` 用的就是 mode id 4（`classes.txt:1017002`），
   资源数组 `camera_setting_zake_handle_change_mode_values` 里 `"professional"` 对应
   `@string/camera_mode_master`（`aapt2 dump resources`，array 0x7f03004f）。
2. **OP Camera PRO 的做法**（`artifacts/master-mode-reverse/master-mode.md`）：
   hook `UpdateHelper.getValidConfigData`，在 APS vendor tag 表里追加
   `com.oplus.feature.master.mode.version = 2.0/2.1` + `master.hq.raw.support = 1`；
   另带一套大师 BasicTone profile（`assets/mode_port/profiles/classic/`）和
   `liboplus_camera_pro_native.so` 的 `modeport` 路由补丁。lafa 的 `/odm` 已有大师 LMT/ODT/ini，
   所以只复刻 vendor tag 这一步。
3. **已实现**：`lafa-port/.../hook/mastermode/MasterModeUnlock.java`，
   开关 `ModuleSettings.MASTER_MODE_UNLOCK`（默认关，设置页「大师模式」）；
   实验 marker `files/jiege/master_mode`，`master_mode_v21` 切 2.1。
   另加只读探针 hook `CameraConfig.w(String, boolean)`。
4. **上机验证（10:31）**：设备日志
   `MasterMode: installed, on=true, version=2.0` →
   `patched 2 vendor tags` →
   `CameraConfig com.oplus.feature.master.mode.version = 2.0`。
   链路 `APS tag → CameraConfig` 已通，`la.l0.W()` 必为 true。
5. **已验收（10:35，Zeku 目视）**：切到「专业」后标题显示「大师」，说明 tag 2.0 足够；
   10:41 起改由**模块设置开关**驱动（`master_mode_unlock`），不再依赖 marker，
   重启相机日志 `installed, on=true` → `CameraConfig … = 2.0`。
   待验：大师调节栏（饱和度/对比度/暗角/颗粒）与影调是否随模式生效；没有就给
   `professional_mode` 补特性表（`com.oplus.camera.feature.master_effect` / `capture_params`）。
6. **状态**：设置里「大师模式」已打开；marker 已删；相机 force-stop；未改挂载、未动 `/odm`。
   改设置的小坑：直接写模块 App 的 `shared_prefs` 不生效，LSPosed 读的是
   `/data/misc/apexdata/<uuid>/prefs/local.jiege.camera/module_settings.xml` 这份镜像；
   正常路径还是让 App 自己写。


**第五十八轮·续（11-10 12:38—13:30）：大师取景器发白——64³ 大师表被套到 SDR 预览上**

1. **现象**：Zeku 两张截图，普通拍照正常、大师取景器整幅发白（中位亮度 208 vs 124），
   但成片几乎一样（122 vs 121）。
2. **定位**：
   - 普通拍照预览**不跑** `CombineLut`（日志 0 行），大师预览**跑**（172 行）→ 差异只在预览。
   - 换 32³ `lmt/Photo/Sensor*/LMTLut*` 为恒等表：**无变化**（不是我们挂的 look）。
   - 换 **64³ `lmt/LMTLut0..5`** 为恒等表：中位亮度 **208 → 122**，白雾消失。
   - 会话对比：拍照 `mbPreviewHdrTransformEnable: true`、显示 `hdrSdrRatio 3.2`（EDR）；
     大师/专业 `false`、`hdrSdrRatio 1.0`（SDR）。`getSupportFunction` 对比：
     拍照 `um.e1.func_support_hdr_transform/preview_hdr = true`，专业 `um.z = false`。
   - 试把 `um.z` 的 `func_support_hdr_transform` 答真 → 相机退出（不可用），改走不动会话的换表。
3. **修法（已上机）**：
   - root 模块新增 `bin/master_lmt.sh on|off`，把 `/odm/etc/camera/basictone/lmt/LMTLut0..5`
     bind 成 `payload/master/identity64.lmt`（64³ 浮点恒等表，3 MB，md5 `1216fe47…`）。
   - `service.sh`：开机看相机 `files/jiege/master_mode` 标记；守护循环每秒比对，开/关自动挂/卸并 force-stop。
   - App `MasterModeUnlock` 现在把设置同步成该标记（开→建，关→删）；`on` 只由设置决定。
4. **验证（13:22）**：大师预览中位亮度 **121**（普通 124）；大师成片均值 119（修前 122 / 普通 121）；
   专业视频预览正常。截图为证：`artifacts/master-mode-reverse/m_final.png`（已清理中间图）。
5. **代价**：64³ 表换恒等后，大师模式不再有原厂「大师影调」，取景器/成片接近专业模式的中性色彩；
   要大师色彩需另接 `MasterColor`（lafa 分支目前不装）。
6. **设备状态**：设置「大师模式」开着；标记 `master_mode` 由 App 维护；6 张 64³ 表已挂恒等；
   相机 force-stop；测试照片已删。**建议重启一次**：本轮为重启守护进程手动 `pkill` 过
   `service.sh`，重启后 KernelSU 会按新脚本正常拉起（开机即挂恒等表）。

**第五十八轮·续二（11-10 13:35—14:05）：试把大师预览做成真 HDR——找到开关，但只走通一半**

Zeku 明确要求走 HDR 路线（不要恒等表），于是把会话层挖开：

1. **恒等表不是最终方案**，只是止血；15:40 前已验证 64³ 表换恒等能修预览，原厂表一直没删。
2. **会话层的开关找到了**：SDK（`/product/framework/com.oplus.camera.unit.sdk.jar`，
   包名 `com.coloros.ocs.camera`）里的
   `com.oplus.ocs.camera.producer.mode.BaseMode.isPreviewHdrTransformEnable(cameraType)`：
   - `isPreviewHdrEnable(cameraType)` = `getConfigureParameter(cameraType).PREVIEW_HDR_ENABLE`
     （应用建会话时按 cameraType 传的 ConfigureKey，lafa 上 professional 没传 → false）；
   - 且 `CameraConfigHelper.getConfigValue(KEY_PREVIEW_HDR_TRANSFORM_SUPPORT)`。
   `BaseMode.configure` 把结果写进 `ApsRequestTag.mbPreviewHdrTransformEnable`，
   再交给 `CameraSessionEntity`。
3. **强行答真的效果**：hook SDK `BaseMode.isPreviewHdrTransformEnable`，只对 `professional_mode`
   返回 true → 会话日志变成 **`mbPreviewHdrTransformEnable: true`**（修前 false），
   相机不崩、能出画。**这是 A 路走通的证据。**
4. **但显示端仍是 SDR**：`hdrSdrRatio 1.0` 不变，原厂 64³ 表套上去依然发白（中位 185，修前 208、
   普通 124）；换恒等表则回到 113。说明还缺“预览画面变成 10-bit HDR + 显示进 EDR”这后半段：
   - `OCAM_PreviewHDRControl.initPreviewHdrForceConfig` 里已经有
     `mOverrideHdrDs: DATASPACE_DISPLAY_P3_HLG`、`mOverrideHdrFormat: RGBA_1010102`，
     但 `mOverrideHdrEnable: false`；
   - 下一次要做的：把 PreviewHDRControl 的 override 打开（或直接把预览 Surface 的 dataspace/
     format 改成 P3-HLG + 1010102），再看 `hdrSdrRatio` 是否 >1、取景器是否正常。
5. **当前状态**：hook 代码留在 `MasterModeUnlock` 里，marker `master_hdr_force` 门控（**默认关**）；
   设备已恢复：marker 全删、6 张 64³ 表挂回恒等（预览可用）、相机 force-stop。
   设置「大师模式」仍开着；原厂表随时可 `master_lmt.sh off` 还原。
6. **结论**：A 路可行，卡在“预览表面/显示端 HDR”这一段；不是配置一行能解决，但已经不再是黑盒。

**第五十八轮·续三（11-10 14:05—14:20）：大师预览补上 10bit HDR 表面——原厂大师表回来了**

1. **SDK 判定点**（`/product/framework/com.oplus.camera.unit.sdk.jar`，包 `com.coloros.ocs.camera`）：
   `BaseMode.isPreviewHdrEnable(cameraType)` = 建会话参数 `PREVIEW_HDR_ENABLE`；
   `BaseMode.isPreviewHdrTransformEnable` = 上条 **且** `KEY_PREVIEW_HDR_TRANSFORM_SUPPORT`，
   结果写 `ApsRequestTag.mbPreviewHdrTransformEnable`。
2. **实抓参数差异**：照片给 `com.oplus.camera.preview.hdr.enable=true` + `ultra.hdr.enable=on`；
   大师给 `preview.hdr.enable=false`。
3. **实抓表面差异**（`bo.f0` = PreviewHDRControl）：
   照片 `D(surface,size,302383104 /*HLG P3*/,43 /*RGBA_1010102*/)`；
   大师 `E(...)` 算出来 ds=143261696/fmt=1（SDR），`D` 不调用。
4. **实验实现（marker `master_hdr_force`，默认关）**，三处：
   - `setParameter` 时把 `preview.hdr.enable` 强改 true；
   - 强答 SDK `isPreviewHdrTransformEnable`（只对 professional）；
   - `bo.f0.E` 之后补调 `D(surface,size,302383104,43)`。
5. **结果（14:20，最终版）**：会话 `mbPreviewHdrTransformEnable: true`，**原厂 64³ 大师表恢复使用**
   （恒等表已卸），大师取景器中位亮度 **135**（修前 208、普通 115–124、成片 123）；
   普通拍照 114.7–119.7 无回归；画面白雾消失、对比正常。
   注：一度想按模式名只对 professional 注入，`B6()` 拿到的名字不匹配导致注入失效，
   已回退成「marker 开时对所有模式注入」；照片模式本来就是 HDR，实测无影响。
6. **还差**：显示端没进 EDR（`hdrSdrRatio 1.0`），取景器比成片亮约 8–10%；照片模式进 EDR 还有窗口级
   HDR headroom 调用（`PreviewHDRControl.u(true)` 一族），下一步补这个就完全一致。
7. **续三补（14:25—14:35，Zeku 复看）**：HDR 表面 + 原厂表的效果**仍不对**：
   发白变成了**偏绿/偏青（墙面 G/R 1.042、B/R 1.045；普通拍照 1.015 / 0.992）**，
   中位亮度 120–135。又补了 `ultra.hdr.enable=on` 和 SDK `CameraConfigHelper` 的
   `PREVIEW_HDR_*` 配置读点（后者 hook 未触发，说明键名/类名不对），色偏不变。
   **判断**：表面按 HLG 显示、但相机 APS 给 professional 的预览内容仍是 SDR 编码，
   等于“把 SDR 当 HDR”，所以偏色；会话标志和表面 dataspace 都改了，APS 内部仍没走预览 HDR 变换。
8. **设备状态（14:35 收尾）**：marker `master_hdr_force` 已删；6 张 64³ 表挂回恒等（取景器中性可用）；
   相机 force-stop；实验截图留在 `artifacts/master-mode-reverse/`。
   `MasterModeUnlock` 里的 HDR 实验代码全部 marker 门控，默认不动。
9. **续四（14:30—14:45）**：补上 `BaseMode.ze()`（字段 `u2`，HDR 预览变换总开关）+ `PreviewHDRControl`
   的 override 字段（`i/j/k`）之后：**显示端终于进 EDR（`hdrSdrRatio 3.2`，与照片一致）**，
   会话 `mbPreviewHdrTransformEnable: true`。原厂表下取景器仍偏亮（中位 188、整体偏黄 B/R 0.83），
   成片 123.7 不受影响；恒等表 + HDR 下取景器自然（中位 106、中性）。
   → **HDR 管道本身已经打通**，剩下的不是“HDR 开关”，而是**大师表被喂错了编码域**：
   表是按采集域设计的，预览在 LUT 之前没有那步变换（照片模式的 HDRTransform GL 阶段）。
10. **下一步（原生路线的最后一块）**：对比照片/大师预览在 LUT 前后有没有多一步
    `HDRTransform`/`gl.o` 变换；若有，把它给大师补上，表就能在正确域里生效。
   若确认没有这步，再退回“按当前域重烘显示域 64³ 表”的校准路线。
11. **旧建议（保留）**：也可以**烘一张显示域 64³ 大师表**：
   以原厂 64³ 表为源，按“预览输入已是显示编码”重采样（我们已有 LMT 烘焙工具链），
   这样 SDR 预览就能显示正确的大师色彩，成片不受影响；需要色卡/实拍校准一轮。
12. **下一轮任务书**：`artifacts/master-mode-reverse/prompt-master-hdr-domain.md`
   （查照片模式 LUT 前那一步 HDR 变换、验收数字、设备命令、回滚与边界都写好了，可直接交给新窗口）。
   现状：marker 全删、64³ 表挂恒等（中性）、相机 force-stop。

**第五十八轮·续五（11-10 14:50—15:35）：大师表的编码域查清了——它只喂预览，而且曲线本身不适配**

按任务书 `artifacts/master-mode-reverse/prompt-master-hdr-domain.md` 做的，详细结论写进了
`artifacts/master-mode-reverse/master-mode.md` §3.5。

1. **「照片模式在 LUT 之前多走的那一步」不存在**。预览的 3D 表由 GL 着色器
   `render_3dlut_texture_fragment_shader`（APK `res/OJ-.glsl`）套，里面确实有一段
   `if (uNeedHdrTransform) { 每通道查 1024 点 1D 表 }`（SDR→HLG），曲线来自
   `IEffectProcessor.getHdrTransformData()`（`zf.u` → HashMap key 16384 → `wg.g.j()`）。
   但 `wg.g.createEngine` 里 `capMode=common`（照片）→ 字段 `I=1` → `j()` 恒返回 null；
   只有 `professional/gr/xpan` → `I=2` 才构造。**实探（新类 `MasterHdrDomain`，只读）：
   照片模式 `getHdrTransformData()` 返回 null，`gl.o.p(true,curve)` 一次没调** —— 照片的 HDR 是
   APS 原生做的。大师模式虽然 `I=2`，但 `wg.g.process` 因静态 `T`
   （`com.oplus.camera.preview.merge.hdr.transform.support`）=false、`j/k` 纹理没建而直接
   `"process, invalid params"` 返回 → **两边都拿不到那条曲线，A 路线不成立**。
2. **64³ 表只影响预览，成片完全不读**（本轮最重要的安全结论）。同一场景只换表各拍一张：
   成片整幅 **114.7（原厂）对 114.6（恒等）**、白墙 144.8/144.9、G/R 1.006/1.008；
   换成重烘表后再拍一次，成片 103（与当时恒等一致）。→ 重烘对成片零风险。
3. **表本身不是「另一个编码域的表」，是逐通道 S 曲线**：中性轴三通道完全相等
   （G/R=B/R=1.000），0.10→0.046、0.25→0.226、**0.41→0.669**、0.50→0.827、0.75→0.993，
   0.90 已削顶，最大斜率 **3.5**；彩块 `(0.2,0.45,0.2)→(0,0.619,0.285)`（强饱和）。
   预览纹理本身是 HLG 码值（恒等表 0.41 → 截图中位 105，与 HLG 递推一致），而真正的 SDR→HLG
   变换在这个亮度只把 0.394→0.384（−2.5%）；线性/PQ/sRGB 各种换域都只有 ±10% 量级
   → **补不了 +45%**，问题不在域、在这张曲线的亮度标定。
4. **B 路线（重烘）落地**：新增 `tools/bake_master64.py`，
   `T'(x)=gain·cinv(T(x))^gamma`，`cinv` 取表自身中性轴的反函数（保留三通道差异=颜色性格，
   把曝光还回中性），再乘实测补偿曲线（`gain 0.9835, gamma 0.869`：恒等表预览比普通拍照
   暗 12%，逐块 5–10%）。`k`（保留多少原厂颜色）取 0：k=0.4/0.7/1.0 会把白墙 G/R 推到
   1.084–1.095（成片 1.016–1.032，超 2% 容差）。
   产物 `module/lafa_look/payload/master/master64_display.lmt`（md5 `58dc0487b204e9b26fec75ace8215300`），
   整表无削顶（max 0.984）。`master_lmt.sh on` 现在挂它；新增 `master_lmt.sh file <路径>` 做 A/B；
   恒等表留在 `identity64.lmt`。
5. **验收（同一会话，取景器内容区 1440×1920，成片缩到同尺寸取同像素块）**：

   | 指标 | 大师取景器 | 大师成片 | 差 |
   |---|---|---|---|
   | 整幅均值 | 105 | 103 | **+1.9%** |
   | 白墙 | 149 | 146 | **+2.1%** |
   | 置物架 | 126 | 134 | −6.0% |
   | 锅盖 | 129 | 128 | +0.8% |
   | 右侧暗墙 | 123 | 120 | +2.5% |
   | 白墙 G/R | 1.027 | 1.016 | +1.1% |
   | 白墙 B/R | 0.990 | 0.989 | +0.1% |

   对照（同一场景）：原厂表+HDR 整幅 **145 vs 103（+41%）**、白墙 **223 vs 146（+53%）**、
   B/R 0.907；恒等表 整幅 91 vs 103（−12%）；普通拍照 97 vs 96（未动，无回归）。
   剩余残差是局部的（置物架 −6%、暗墙 +2.5%）：同一张全局 3D 表压不平这些块，
   属于本地色调处理的差别，不是表能修的。
6. **默认状态变化（两处）**：
   - `master_lmt.sh on` 挂的是重烘表（不再是恒等表）；恒等表用 `file` 模式切换。
   - `MasterModeUnlock` 里整套 HDR 强制的闸门从 marker `master_hdr_force` 改成 **`master_mode` 标记**
     （= 设置里的「大师模式」），`master_hdr_force` 仍可单独强开。无 marker 实测：会话
     `professional_mode` + `mbPreviewHdrTransformEnable: true` + `FORCE preview surface -> HLG/1010102 after E`，
     logcat 无 `FATAL EXCEPTION`。
7. **证据**：`artifacts/master-mode-reverse/domain_compare.png`（普通拍照 / 重烘表+HDR / 原厂表+HDR）、
   `domain_final_master.png`、`domain_final_photo.png`、`domain_final_capture.jpg`。
   模块日志：`MasterMode: FORCE ze() = true`、`FORCE preview surface -> HLG/1010102 after E`、
   `MasterHdrDomain: LUT 786432 floats, size=64 ... gray: 0.41->0.413`（恒等）与 `0.41->0.669`（原厂）。
8. **设备状态（15:35 收尾）**：marker 只剩 `master_mode`（无 `master_hdr_*`）；6 张 64³ 表挂重烘表
   md5 `58dc0487…`；本轮测试照片已删；相机 force-stop。其他窗口的 marker
   （`pop_adjust_*`、`pop_base_filter`、`hp_*`）没动。
9. **下一步**：①「置物架 −6%」这类局部残差查清是本地色调（GTM）还是 AE；②`wg.g` 的 4×1024 曲线
   （sRGB-EOTF/HLG-OETF⁻¹/OOTF）构造段已在 `classes8.txt` 0x0516–0x0605 定位，以后要接真 HDR 表可直接复刻；
   ③大师成片目前和普通拍照几乎一样（118–119 对 121），说明「大师影调」在成片侧根本没生效，
   要大师色彩得另开成片侧特性表（`master_effect` / `capture_params`）。


**第五十八轮·续六（11-10 15:57—16:20）：大师成片没有 Ultra HDR/ProXDR——不是本轮改的**

Zeku 报「大师模式下成片的 ProXDR 好像没了」。查完的结论写在
`artifacts/master-mode-reverse/master-mode.md` §3.7，这里只记要点与证据。

1. **文件层实测**：大师成片（`IMG20261110161258.jpg`）XMP 里**没有** `hdrgm:Version`、没有
   `GainMapMin`、没有 MPF 增益图；照片成片（`IMG20261110161317.jpg`）三样都有。
   MakerNote：大师 `algo=74,45,16,19`、`fType=3`；照片 `algo=69,86,78,45,87,16,19,84`、`fType=61`。
2. **根因在决策层**：logcat `NaturalMode: decision mode=professional apsMode=12720
   algos=[aps_algo_mfnr, aps_algo_cfr, aps_algo_rotate_mirror, aps_algo_upscale]` ——
   专业模式的拍摄决策链里**没有** `aps_algo_fb_hdr_convert` / `aps_algo_hdr_transform`
   （增益图与 HDR 重组节点），所以写出来就是纯 SDR；照片模式有这两个节点。
3. **不是续五造成的**：①把本轮新增强制全关（`master_hdr_off` + `master_ultrahdr_off`）再拍，
   决策与文件一字不差；②14:59（本轮未动手、marker 也没开）的 professional 会话决策**已经**是这条
   4 节点链，15:02/15:03（旧 APK）的大师成片也是 `74,45,16,19`、无增益图；③64³ 表只喂预览（§3.5 二）。
4. **试过的错路**：强答 `ProfessionalMode.onConfigure`/`updateStageParameter` 里的
   `mbUltraHdrEnable`（照片模式就是靠 `UConfigureKeys.ULTRA_HDR_ENABLE=="on"` 得到 true）→
   字段写进去了、**决策一点没变**，而且快门**静默失败**（拍完没文件，无 FATAL）。
   已改成 opt-in（`master_ultrahdr_try`），默认不装；设备上无用 marker 已删。
5. **要真做**得动决策层：`/odm/etc/camera/config/oplus_camera_algo_switch_config` 是加密的
   （153 KB 二进制），不能直接改；Muse 走的是原生 `libAlgoInterface.so` + 决策 JSON（第六十三轮）。
   另：相册 50 张近照里只有今天 4 张 `fType=3`（大师）没增益图，**没有一张旧照片是大师模式拍的**，
   所以「大师以前有没有 ProXDR」没有反例可证——要 Zeku 指一张他记得的照片。
6. **设备状态（16:20）**：marker 只剩 `master_mode`；64³ 表仍是 `58dc0487…`；本轮测试照片已删
   （16:08/16:09/16:12/16:13/16:14 六张）；相机 force-stop。照片模式的 ProXDR 复测仍在（增益图完好）。


**第五十八轮·续七（11-10 17:45—18:15）：给大师成片补 Ultra HDR —— App 层试到尽头，结论是要动原生**

Zeku 要求「大师成片也出 ProXDR」。本轮把 App 层能改的四个点全试了，**全部失败**，
详细表格在 `artifacts/master-mode-reverse/master-mode.md` §3.6。

1. **四个注入点**（都带日志证据）：
   - `CameraRequestTag.mbUltraHdrEnable` 强答真 → 决策不变，写文件那步以为有 HDR，产出
     **37.75 MB 裸数据**（正好 4096×3072×3 字节，不是 JPEG）；
   - `AlgoSwitchConfig.getSupportCaptureAlgo` 对两个 HDR 节点答真 → 只影响 App 侧清单；
   - `ApsProcessor.getAlgoFromApp` 插 `aps_algo_fb_hdr_convert` + `aps_algo_hdr_transform`
     → 清单确实变了（日志 `[rotate_mirror, upscale]` → 含两个 HDR 节点），仍是裸数据；
   - `APSClient.fillDecisionResult` 直接改决策（甚至整条照抄照片模式的 8 节点链）→ 决策日志变了，
     **仍然裸数据**，且日志出现 `apsClient_Y2J` 会话 `binderDied`、`camApsPreviewDecision error:init:-1`。
2. **另外两条旁证**：大师模式 UI 里**没有 HDR 开关**（菜单只有 画面比例/倒计时/直方图/人脸测光/
   间隔连拍）；把会话配置 `UConfigureKeys.ULTRA_HDR_ENABLE` 设成 `"on"` 后会话确实变成
   `mbUltraHdrEnable: true`，**拍出来照样是裸数据**。
3. **判断**：增益图由 native APS 管线生成，管线按 native 自己的决策表
   （`/odm/etc/camera/config/oplus_camera_algo_switch_config`，153 KB 加密二进制）建；
   App 侧只能让「写文件」这一步以为有 HDR → 裸数据。要真做只能在原生层给 `professional`
   加节点（Muse 那条路：反汇编 `libAlgoInterface.so` + 决策 JSON）。
4. **两条备选路线（未开工，等 Zeku 定）**：
   - ①自己补增益图（拍完把 SDR JPEG 包成「底图+增益图+MPF+hdrgm XMP」）：相册会显示 ProXDR、
     HDR 屏高光更亮，但增益图是从 SDR 算的，不是传感器原生。仓库已有 `artifacts/realhdr/pairlib.py`
     能**拆** Ultra HDR 容器，缺「写」的那一半。
   - ②原生层加节点：1–2 天起，要逆加密配置或打 native 补丁，成功率不确定。
5. **代码现状**：`hook/mastermode/MasterProXdr.java` 全部 marker 门控（`master_proxdr_try`
   用文件内容选变体：convert/transform/both/photolike/param/nf），**默认不装任何逻辑**，
   设备上无用 marker 已删。`MasterModeUnlock` 里旧的 `master_ultrahdr_try` 也保持 opt-in。
6. **设备状态（18:15）**：marker 只剩 `master_mode`；64³ 表仍 `58dc0487…`；本轮 9 张测试照片已删；
   相机 force-stop。屏幕当前处于**横屏**（不是我们切的；横屏下快门坐标是 (2552,720)）。
7. **Zeku 选择**：走**原生路线**。任务书已写好：
   `artifacts/master-mode-reverse/prompt-master-proxdr-native.md`
   （已确认 `libAlgoInterface.so` 里有 `aps_algo_hdr_transform` / `fb_hdr_convert` /
   `/odm/etc/camera/config/oplus_camera_algo_switch_config` 和 `professional`，可直接交给新窗口）。


**第五十八轮·续八（11-10 18:20—19:05）：原生路线第一轮——决策表查清了，卡在「HDR 变换数据」**

按 `artifacts/master-mode-reverse/prompt-master-proxdr-native.md` 做的，结论写进
`artifacts/master-mode-reverse/master-mode.md` §3.8。**大师成片仍然没有 ProXDR**，但问题定位到了根上。

1. **「配置加密改不了」要修正**：Java 侧 `AlgoSwitchConfig.initialize` → `UpdateHelper.getValidConfigData`
   → `libOplusStringJNI` 解密 → 解析**成功**。日志：`getValidConfigData, no rus, use ota, path:
   /odm/etc/camera/config/oplus_camera_algo_switch_config` → `parseConfigData, sApsVersion: 6, sApsMode: 1`
   → `configVersion: 15.001`，并列出 `professional@0` 等条目。原生侧 `libAlgoProcess.so` 导出
   `json_object_from_fd`→`_ex`→`apsDecryptBuff`，本项目**已有**这个钩子（25MP/21mm 在用），
   本轮开 dump 抓到 6 份原生解密件（aps_config / preview_decision_params / preview_decision_config 130 KB /
   gamma 等），**但 algo switch config 不在其中**（它只走 Java 的 `libOplusStringJNI`）。
2. **算法链是「case」决定的，不是配置、也不是 App 清单**。判据是每次拍照必打的
   `APSCaptureManager.cpp:1643`：
   - 照片 `case_algo_name: ALGO_HYBRIDRAW_DAYTIME_2DOL, featureType: 61` →
     `found algo: 69 86 78 45 87 16 19 84`（含 fb_hdr_convert 87、hdr_transform 84）；
   - 大师 `ALGO_OFFLINE_MFNR, featureType: 3` → `74 45 16 19`。
   `case_algo_name` 由 `ProfessionalMode.createRequestTag` 从预览决策拷贝；决策表里 professional 的自动曝光
   正好命中 `ALGO_OFFLINE_MFNR`（条件里明写 `captureMode == APS_CAPMODE_PROFESSIONAL && iso==-1 …`）。
3. **同场景请求参数实测差异**（`addFrameBuff`，142 键）：`capture_feature_type` 61/3、`ultra_hdr_enable` 1/0、
   `capture_scene` 39/9、`capture_mfnr_num` 0/6、`capture_job_type` 1/0、`logic_camera_id` 0/2、
   `sat_open` 1/0、`ui_name_is_master` 0/1；`mRequestFormat` 两边都是 37。
4. **三次实验都失败，但失败点变了**（这是本轮最重要的收获）：
   - 只换 case + 强开 `mbUltraHdrEnable`：原生收到新 case，但 `featureType` 仍 3 → 又是 **37,748,959 B 裸数据**；
   - 再强改 `mApsDecisionFeatureType=61`：BASIC_TONE / CFR / HDR 变换**真的起来了**，但报
     `inputbuffer format not support`、`Altek CFR Wrong Format: 37`、
     **`setExtenderFile() hdrTransformData is NULL`**，然后静默失败、没写文件；
   - 改决策表（新增 `patchMasterHdrCase`，把照片 case 条件里的 `STREET_PARALLEL` 等长换成
     `PROFESSIONAL`）：补丁生效（`master HDR case swapped at 26564`），但 2DOL 的门
     （`turboRawNightLimiter`/`isSupportHR2Dol`）没对 professional 打开，决策仍旧。
5. **根因（19:15 修正）**：`hdrTransformData` **不是 App 给的**，是原生 `hdrTransformProcessFinal()`
   （`libAlgoInterface.so` 0x28a2760）在 HDR 变换节点里**自己算**的（一份写 JPEG 扩展块、一份回传
   App）。所以 `hdrTransformData is NULL` 是**下游症状**——前面 `basic_tone` / `cfr` 已经因为格式
   不对失败（`inputbuffer format not support`、`Altek CFR Wrong Format: 37`），节点没跑完。
   把 `com.oplus.camera.preview.merge.hdr.transform.support` 答真也消不掉 NULL（正常，方向不对）。
6. **代码**：`MasterProXdr` 新增 `hookProfessionalTag`（`ProfessionalMode.createRequestTag` 后置改
   case/featureType/清单/HDR 标志）与 `hookTransformSupport`（`CameraConfig` 曲线开关），
   `natural_mode.cpp` 新增 `patchMasterHdrCase`；全部 marker 门控（`master_proxdr_try` 内容选
   `casehdr`/`full`/`curve`，`master_proxdr_case` 开决策补丁），**默认不动作**。
7. **回归**：marker 全开时拍照，照片成片仍是 Ultra HDR（MPF + `hdrgm:Version=1.0` + `GainMapMin`，1.95 MB）。
8. **设备状态（19:05）**：marker 只剩 `master_mode`；64³ 表仍 `58dc0487…`；本轮测试照已删；
   相机 force-stop。`pop_*`/`hp_*` marker 未动。
9. **续八补（19:00—19:20）：决策表确实是 case 源，但照片那条 case 拉不过来**
   - **证明**：把解密后 `preview_decision_config` 里 `"mode":"ALGO_OFFLINE_MFNR"` 块的
     `APS_CAPMODE_PROFESSIONAL` 换成等长 `APS_CAPMODE_UNMATCHABLE1` → 大师的
     `case_algo_name` 立刻变成 **`ALGO_MFNR`**；再摘掉 `ALGO_MFNR` 的正向 professional 分支
     → 变成 **`ALGO_NONE`**。所以 capture 的 case 就是这张表选的（不是 Java 的 `AlgoSwitchConfig`）。
   - **卡点**：把 `ALGO_HYBRIDRAW_DAYTIME_2DOL` 的 captureMode 列表加上 professional，并把
     `turboRawNightLimiter` / `isSupportHR2Dol` / `hrDebugMode` / `forceMacroMode` /
     `tiltshift_open` 五处门全部字面量化为恒真（补丁文本已 dump 核对）之后，professional **仍然**
    落 `ALGO_NONE` → 这条 case 还有不认识的门，或 `and2`/`or` 的求值语义与猜测不同。
   - **坑**：等长替换时填充空格必须在**引号外**；第一版塞进了字符串里
     （`"APS_CAPMODE_PROFESSIONAL   "`），条件永远不相等，白跑两轮。
   - **旁证**：钩子把预览 `mManualIso` 顶成 100 后，case 变 `ALGO_NONE`，**不是**
     `ALGO_HYBRIDRAW_MASTER_MODE` → lafa 的 professional（capmode 7）与决策表里的
     `APS_CAPMODE_MASTER` 不是同一个值，MASTER 那条 hybridraw case 在这台机器上不可达。
10. **下一轮建议**：先给 `ApsAlgoTraversal` 的条件求值加探针（或打开它的 DEBUG 日志），
    把 2DOL 每一项的实际取值打出来再改——比继续盲改文本省时间。备选：等长改
    `ALGO_OFFLINE_MFNR` 的 `defaultResult`（`APS_IMAGE_FORMAT_NV12` ↔ `APS_IMAGE_FORMAT_RAW10`
    都是 21 字符，可试「只换格式」）。退路仍是「自己补增益图」的离线方案。
11. **续八补二（19:20—19:35）：补丁能「删」不能「加」，机制摸清了但没打通**
    - **推翻「只能等长替换」**：解密缓冲区 **352,344 B**、JSON 只有 **130,802 B**，有 22 万字节余量。
      新增 `rewriteCondition()`：定位 `"mode":"<名字>","condition":` 到 `,"algoResult"` 的整段，
      直接换掉，不用再算长度/引号。
    - **「删匹配」生效**：把 `ALGO_OFFLINE_MFNR`、`ALGO_MFNR` 的条件改成永不匹配 →
      大师的 case 依次变 `ALGO_MFNR` → `ALGO_NONE`（文本确实被解析使用）。
    - **「加匹配」不生效**：把 `ALGO_HYBRIDRAW_DAYTIME_2DOL` 和对照用的 `ALGO_EDOF`
      都改成 `{"eq":["captureMode","APS_CAPMODE_PROFESSIONAL"]}`（JSON 已校验、dump 已核对），
      **两条都没被选中**，仍落 `ALGO_NONE`。→ 引擎不是「扫描取匹配」，更像加载时按
      prerequisites 链 + `childMode` 建索引，改文本接不进可达链。
    - **决策表结构**：13 个 `prerequisites` 用 `nextMode` 串成链
      （VIDEO→QUADCFA→MFNR_CHDR→EDOF→HYBRIDRAW→TURBO_HDR_NOLINT→FLASH→BOKEH_HR→BOKEH_NOLINT
      →FRONT_BOKEH_HR→FRONT_BOKEH_NOLINT→TIMELAPSE_PRO→NORMAL→null），每条有 `childMode`；
      46 个 `algo`，每条 `childMode` 指向 `ALGO_PARAM_*`；professional 的入口是
      `PREREQUISITES_NORMAL.childMode` = `ALGO_SUPER_RAW_NOLINT`。
    - **下一轮打法**：先加只读原生探针（`getAPSCapMode("professional")` 的 runtime 值、
      `algoTraversalCreate` 建出的链、`getTraversalResult` 选中的节点），看清再改；
      另一条不吃链的路是直接改 `ALGO_OFFLINE_MFNR` 的 `defaultResult`
      （RAW16 / APS_FEATURE_HYBRIDRAW_2EXP / APS_SCENE_HYBRIDRAW / APS_ALGO_HYBRIDRAW）。
12. **续八补三（19:35—19:48）：打通了**——**（19:54 已被 Zeku 推翻，见下一条）**
    - **两处补丁缺一不可**：
      ① 原生 `patchMasterHdrCase`（marker `master_proxdr_case`）：把解密后 `preview_decision_config` 里
      `"mode":"ALGO_OFFLINE_MFNR"` 的 **`algoResult` 整段 + `childMode`** 换成照片那条
      `ALGO_HYBRIDRAW_DAYTIME_2DOL` 的（RAW16 / APS_FEATURE_HYBRIDRAW_2EXP / APS_SCENE_HYBRIDRAW /
      APS_ALGO_HYBRIDRAW / ALGO_PARAM_HYBRIDRAW_DAYTIME_2DOL）——**条件不动**，professional 照样
      命中 OFFLINE_MFNR，只是返回值换成照片管线；
      ② App `MasterProXdr.hookProfessionalTag`（marker `master_proxdr_try` 内容 `casehdr`）：
      `mCaseAlgoName -> ALGO_HYBRIDRAW_DAYTIME_2DOL` + `mbUltraHdrEnable = true`。
    - **日志**：`case_algo_name: ALGO_HYBRIDRAW_DAYTIME_2DOL`、`featureType: 3 -> 61`、
      `frameNum: 6 -> 8`；`master HDR case: offline algoResult <- 2dol (7694 bytes)`。
    - **文件层（19:37:28，证据 `artifacts/master-mode-reverse/proxdr_master_proof.jpg`）**：
      10,122,522 B；`hdrgm:Version=1.0` + `GainMapMin` + MPF；PIL 解码 4096×3072 RGB；
      主图 2,403,608 B 之后跟一张 **2048×1536** 增益图（灰度均值 82.4、std 32.6、0–122）；
      同场景补丁关 = 3,661,359 B 纯 SDR（无 hdrgm），底图均值 159.6 vs 147.1（**+8.5%**）。
    - **照片模式无回归**：补丁全开时拍照仍是 Ultra HDR（1.89 MB）。
    - **未解决**：约 **1/4 快门静默失败**（有 `createRequestTag` 日志但不写文件）、
      1 次 `com.oplus.camera has died: fg TOP`（Java 无 FATAL，疑原生）；底图亮 +8.5% 超 ±5% 验收线。
    - **下一轮**：先查稳定性（失败那次的 APS/`AlgoInterface` ERROR、tombstone；或把参数组换成 4 帧），
      再调色调；最后把两个 marker 接到设置开关上。
13. **续八补四（19:54，Zeku 指出后复核）：上一节的「成功」是误判**
    - 19:37:28 那张 10.1 MB、带 `hdrgm`+`GainMapMin` 的 JPEG **是照片模式的实况照片**：
      文件里有 `MotionPhoto`×6 / `LivePhoto`×2 / `Container:Directory`；`addFrameBuff` 日志是
      `capture_mode, common` + `livephoto_enable, 1` + `logic_camera_id, 0`。
      大师的实况还没做，所以带实况容器的照片不可能出自大师。
    - **19:52 真大师严格复测**（UI 显示「大师」；日志 `capture_mode: professional`、`livephoto 0`；
      请求里 `case_algo_name: ALGO_HYBRIDRAW_DAYTIME_2DOL`、`ultra_hdr_enable: 1`、
      `capture_feature_type: 61` 全对）：`found algo` 仍只有 `16 rotate_mirror`/`19 upscale`，
      没有 hybridraw 链；`setExtenderFile() hdrTransformData is NULL`；成片 3.62 MB、无 `hdrgm` → 纯 SDR。
    - **结论**：决策表返回值 + App 三个标志都改对了，原生在 professional 下依旧不装配 hybridraw。
      最可疑的剩余差异是**相机 id**：照片 `logic_camera_id 0`（SAT 逻辑相机）vs 大师 `2`（主摄单相机），
      以及 `sat_open 1 vs 0`。
    - **流程教训**：以后判定「是不是大师」，必须断言日志 `capture_mode=professional` **且**
      `livephoto_enable=0`；只看启动 intent 或文件名会重演这次误判。
14. **续八补五（20:00—20:05）：`singleAlgo` 链找到了，但「改条件」三次都不生效**
    - **算法清单的真正来源**：配置里除 `multiAlgo` 还有 **`singleAlgo`**——27 个节点用 `nextMode`
      串成一条链，每个节点按条件往清单里**追加**一个算法。两个 HDR 节点就在这条链上：
      `SINGLE_ALGO_FB_HDR_CONVERT`（→ 87）和 `SINGLE_ALGO_HDR_TRANSFROM`（配置里就拼错成 TRANSFROM，→ 84），
      两者都要 `paramsHolder->ultra_hdr_enable == true`，前者的 captureMode 列表不含 professional。
    - **改条件不生效**：把这两条改成 `null` 和 `{"eq":["captureMode","APS_CAPMODE_PROFESSIONAL"]}`
      两种写法，`found algo` 依旧只有 `16 rotate_mirror`、`19 upscale`。这已经是第三次
      「改条件无反应」（multiAlgo 两次 + singleAlgo 一次），而**改值是生效的**（`featureType 3→61`）。
      → 条件在解析时被编译成独立的树，纯文本改条件这条路到头了。
    - **排除相机 id**：SAT 相机（`logic_camera_id 0`）+ `sat_open=1` + `case=2DOL` + `featureType=61`
      + `ultra_hdr_enable=1` 全部到位，`found algo` 仍不扩展。
    - **副作用**：这一串实验里大师成片仍然**写不出文件**（静默失败），说明强行把参数掰成照片模式
      反而破坏了落盘。
    - **建议**：要么打二进制补丁（改 `algoTraversalCreate` 建树 / hook 条件求值，工作量大），
      要么改走「拍完自己补增益图」的离线路线（项目已有成片重写能力，相册能显示 ProXDR，
      代价是增益图非传感器原生）。
15. **下一轮任务书（20:35 已写好）**：`artifacts/master-mode-reverse/prompt-master-proxdr-tree.md`
    —— 「改决策树编译后的结构」这一条路线的完整任务书：目标函数地址表（`findResult` 0x21c2380、
    `handlerRely` 0x21c50e0、`algoTraversalCreate` 0x21e146c、`printAllVec` 0x21aa6f8 等）、
    9 条已排除路线、三条建议路线、判据与「必须断言 professional + 非实况」的验收脚本。
    配套工具：`tools/native/so_tools.py`（反汇编/交叉引用/PLT 符号，本轮新写）。
16. **续八补七（20:18—20:22）：SDK 的节点开关接口调用成功，但节点没进管线**
    - 找到正规 API：`APSClient.setEnableAPSAlgoNode(String, boolean)` → 原生
      `camApsSetEnableAPSAlgoNode` → `APSPreviewManager::setEnableAPSAlgoNode`。
    - 从 `APSClient` 构造函数抓到实例后调用，日志
      `NODE aps_algo_fb_hdr_convert enable -> 0`、`NODE aps_algo_hdr_transform enable -> 0`（0=成功），
      但原生**没有** `camApsSetEnableAPSAlgoNode` 的任何日志，`found algo` 仍是
      `74 mfnr / 45 cfr / 16 / 19`。
    - **判断**：这是「允许/禁止节点」的闸门，不是「把节点加进管线」的入口；轴心还是决策树选不选它。
    - **至此可动的原生手段已穷举**（改值、改条件、相机 id、sat_open、模式重映射、limiter 全局字节、
      节点开关 API）。再往下只剩改编译后的条件树 / `ApsAlgoTraversal::findResult` 的输出，
      都要先逆 `DecisionResult` / `AlgoTraversalConditionNode` 的内存布局。
    - **设备（20:22）**：marker 只剩 `master_mode`；64³ 表 `58dc0487…`；20:20–20:21 两张测试照已删；
      相机 force-stop。
16. **续八补六（20:08—20:15）：原生层三种手段试完，算法清单仍不含 hybridraw**
    - ① 配置**改值**生效（`featureType 3→61`、`frameNum 6→8`）；
      ② 配置**改条件**不生效（multiAlgo×2、singleAlgo×2，`found algo` 一次没变）；
      ③ SAT 相机（`mCameraId=0`）+ `sat_open=1` 无影响；
      ④ **模式重映射**：hook `android::getAPSCapMode`，`professional` 答成 `common`
      （日志 `professional=7 -> common=0`，原生 `captureMode: 0`），**case 终于变成
      `ALGO_HYBRIDRAW_DAYTIME_2DOL`**，但决策清单仍是 `[cfr, rotate_mirror, upscale]`；
      ⑤ 打开 `sTurboRawNightLimiter`（libAlgoInterface 导出字节，日志 `0 -> 1`）仍无效。
    - **认知**：`decision ... algos=[…]` 就是 `singleAlgo` 链累加的结果；
      `SINGLE_ALGO_FB_HDR_CONVERT` / `SINGLE_ALGO_HDR_TRANSFROM` 在 professional 下始终不成立，
      文本改条件改不动，模式与 limiter 也绕不过。
    - **剩余路线**：改**编译后的条件树**——`ApsAlgoTraversal::algoTraversalCreate()` 之后遍历
      `AlgoTraversalConditionNode`，把这两个节点判定改掉。需先逆节点结构（入口
      `createSecondVariableNode` / `insertStringCondition2List` / `getTraversalResult`），多轮工作。
    - **设备（20:15）**：marker 只剩 `master_mode`；64³ 表 `58dc0487…`；20:10–20:13 三张测试照已删；
      相机 force-stop。


**第五十八轮·续九（11-10 20:37—21:30）：原生第二轮——两个 HDR 节点真的进了大师拍摄管线，卡在像素格式**

按 `artifacts/master-mode-reverse/prompt-master-proxdr-tree.md` 做的，详细证据链写进
`artifacts/master-mode-reverse/master-mode.md` §3.9。**大师成片仍然没有 ProXDR**，
但本轮第一次让原生拍摄管线真的带上了那两个 HDR 节点，并把卡点缩到一行错。

1. **注入点找到了：`ApsPreviewDecisionTree::debugParams(decisionResult_info_t&)`**（0x21879dc）。
   - `decisionResult_info_t` 的算法清单是 **`std::vector<std::string>`，偏移 +0x8**（元素 0x18 字节）：
     `ApsPreviewDecision::debugApsAlgoFlag(result&)`（0x20d16b0）清空/追加它，
     `ApsPreviewDecisionTree::updateArrParamByMap(SingleAlgoLevel const&,…)`（0x217bc40）往它 push_back
     —— `singleAlgo` 链「命中一个节点追加一个名字」就发生在这里。
   - `debugParams` **每帧决策都会被调用**，进去时清单已定型；`APSCaptureManager::doProcessImages`
     收到的**就是同一份清单**（探针实测两边逐字相同），`found algo` 与管线都从它来。
2. **注入做法**（新文件 `lafa-port/app/src/main/cpp/master_tree_probe.cpp`，marker `files/jiege/master_tree`，
   默认不动作）：在 `debugParams` 后置里，**只对大师那条链**（含 `aps_algo_mfnr`、不含两个 HDR 节点）
   往 vector 插 `aps_algo_fb_hdr_convert`（cfr 之后）和 `aps_algo_hdr_transform`（末尾），
   顺序照抄照片模式实测链 `69 86 78 45 87 16 19 84`。照片/视频/POP 不受影响（实测无回归）。
3. **判据 1 达成**（21:23，真大师）：`found algo: 74: [aps_algo_mfnr] 45: [aps_algo_cfr]
   87: [aps_algo_fb_hdr_convert] 16: [aps_algo_rotate_mirror] 19: [aps_algo_upscale]
   84: [aps_algo_hdr_transform]`，同时 `capture_mode: professional`、`livephoto_enable: 0`、
   `case_algo_name: ALGO_OFFLINE_MFNR`。
4. **判据 2 未达成**：成片 4.66 MB 纯 SDR JPEG，无 `hdrgm`/`GainMapMin`/MPF。卡点是节点自己报的
   `OCamHdrTransform.cpp: 1006 doHdrTransformRefProcess() input buffer is not P010,return error!`
   —— 大师管线是 8bit NV12，HDR 变换只吃 10bit P010（照片模式是 P010，因为链头 `aps_algo_hybridraw`
   输出 P010；大师链头是 `aps_algo_mfnr`）。
5. **为过 P010 试过四件事，全部失败**（都有日志，详见 §3.9.4）：
   - 决策表 `ApsRequestFormat` `RAW10 → RAW16`（`natural_mode.cpp: patchMasterRequestFormat`，
     marker `master_fmt16`）：决策结果 `requestFormat` 字段（+0x19c）确实 37→32，管线格式没变；
   - App 侧 `mbUltraHdrEnable` 置真（marker `master_proxdr_try` = `hdr`）→ 请求参数
     `ultra_hdr_enable` 实测 0→1，P010 错误消失，但成片变 **37,748,959 B 裸数据**（
     `OcamJpegCodec.cpp:869 [FinalBitmap] can't work: 0` + `hw_jpeg_aidl.cpp:312 jpeg encode fail!`）；
   - 原生改请求参数 `10bits_enable` 0→1（marker `master_10bit`）：同样裸数据、P010 仍在；
   - 原生加参数 `com.oplus.mfnr.10bit.uhdr.support=1`（marker `master_uhdrparam`）：无效
     （`android::isUhdr10BitEnable()` 读的不是请求参数）。
6. **顺手拿到的两个「厂商自己的调试口」**：`debugParams` 里有一套属性覆盖
   （`persist.vendor.camera.isNeedDebugParam` + `persist.vendor.camera.debugParam.apsAlgoFlag` 传算法编号
   就能**清空并重写**决策清单，还带一个全局门 byte 在 `[libAlgoInterface+0x291f6d8]`）；
   `ApsPreviewDecision::debugApsAlgoFlag` 读 `oplus.aps.forcealgo`。本轮没启用（自己插 vector 更可控）。
7. **`decisionResult_info_t` 字段表已反出**（§3.9.5，偏移 ↔ JSON key，含
   `requestFormat`/`masterPipeline`/`apsDecisionFeatureType` 等），下轮改决策结果可直接查表。
8. **下一轮唯一的问题**：让大师管线变成 10bit P010。建议先 hook `android::isUhdr10BitEnable()`
   （libAlgoProcess 0x2953e8）看清它从 `AlgoProcessData+0x8110` 读哪个 key、返回什么，
   再决定改会话/APS 配置还是退回「拍完自己补增益图」。
9. **代码**（全部 marker 门控、默认不动作）：新增 `cpp/master_tree_probe.cpp`（只读探针 +
   `master_tree` 注入）；`natural_mode.cpp` 新增 `patchMasterRequestFormat`（marker `master_fmt16`）；
   `MasterModeUnlock.TAGS` 增补 `com.oplus.mfnr.10bit.uhdr.support = 1`（随「大师模式」下发，
   本轮实测没让管线变 10bit，本身无害，保留待查）。
10. **回归事故与修复（21:26—21:44，务必记住）**：六个探针钩子全装时**照片模式被打坏** ——
    成片变成 **3,686,400 B = 1280×960×3 裸 RGB**（不是 JPEG），`hw_jpeg_aidl.cpp:312 jpeg encode fail!`。
    bisect 结果：**只装 `debugParams` → 照片模式正常**（2.05 MB JPEG + MPF + hdrgm + GainMapMin），
    一个不装也正常。现在默认**只装 `debugParams`**，其余五个诊断钩子（`updateArrParamByMap` /
    `traverseRunAlgo` / `findResult` / `doProcessImages` / `overrideDecisionAlgos`）挪到 marker
    `files/jiege/master_tree_debug` 后面。坏在哪个钩子没查到底，**下轮要用那几个探针必须先复测照片模式**。
11. **最终验证（21:41/21:42，当前构建）**：照片模式 2.09 MB JPEG + `hdrgm:Version=1.0` + `GainMapMin`
    + `MPF`，`jpeg encode fail` 0 次；大师 + `master_tree` 时 `found algo: 74 45 87 16 19 84`、
    `capture_mode: professional`、`livephoto_enable: 0`，成片 4.63 MB / 4096×3072 正常 JPEG。
12. **设备（21:44）**：marker 只剩 `master_mode`；`master_tree`/`master_tree_debug`/`master_fmt16`/
    `master_10bit`/`master_uhdrparam`/`master_proxdr_try` 全部已删；
    `persist.vendor.camera.isNeedDebugParam` 与 `...debugParam.apsAlgoFlag` 已清空；
    64³ 表仍 `58dc0487b204e9b26fec75ace8215300`（308 个 LMTLut 挂载在位）；21:2x–21:4x 测试照全删；
    相机 force-stop；`hp_*` 未动。


**第五十八轮·续十（11-10 21:50—22:11）：10bit 这道门打开了，卡点变成 `hdrTransformData is NULL`**

按上一轮的建议先查 `android::isUhdr10BitEnable()`。详细记录在 `master-mode.md` §3.9.8。

1. **这个门查清了**：`isUhdr10BitEnable(AlgoProcessData*)`（libAlgoProcess 0x2953e8）先读参数持有者
   （`AlgoProcessData+0x8110`）里的 `com.oplus.mfnr.10bit.uhdr.support`，再用
   **`0x10000033 >> captureMode` 的位测试**决定 —— 只有 captureMode ∈ **{0,1,4,5,28}** 才可能是 10bit。
   **professional = 7 永远落在集合外**，所以大师管线一直是 8bit。实探日志 `capMode=7 -> 0`。
2. **10bit 已经能强制打开**（marker `master_uhdr10`）：日志 `capMode=7 -> 0 (forced 1)`，
   `input buffer is not P010` **消失**，HDR 变换真的开始算增益掩膜
   （`odt: gainMask …, calGainMask = true`、`DownTransform_hdr2SdrCalcGainMaskPhoto_kernel 7.6 ms`）。
3. **但成片仍然不是 Ultra HDR**：`AlgoInterface.cpp:2099 setExtenderFile() hdrTransformData is NULL`
   → `jpeg encode fail!` → 整张 P010 被当裸数据落盘 **37,748,959 B**（4096×3072×3）。
   与上一轮 37.7 MB 裸数据是同一个坑，只是这次原因清楚了。
4. **顺带证实/证伪两件事**：
   - `ultra_hdr_enable=1`（App 侧 `mbUltraHdrEnable`）**就是** 10bit 的入口：置真后
     `isUhdr10BitEnable` 的原始返回值就是 1（日志 `capMode=7 -> 1`），不需要我们强制；
     但结局一样（`hdrTransformData` NULL）。
   - **`hdrTransformProcessFinal()` 在两种模式下都一次没被调用**（挂钩实测 0 次，照片模式照样出 hdrgm）
     → 上一轮「hdrTransformData 由它自己算」的结论要**修正**，它不是生产者。
   - 把 `aps_algo_basic_tone`（78）也插进大师链（marker `master_tree_bt`）无效，
     `hdrTransformData` 仍然 NULL。
5. **`hdrTransformData` 是 libAlgoProcess 的一个参数键**（strings 0xb02ed），
   `AlgoInterface::setExtenderFile` 读它（0x33a94c / 0x33ad74 / 0x33b510 / 0x33b5bc 四处）。
   `libapsultrahdr.so` / `libOPAlgoCamHDRTransformQuick.so` 里**都没有这个字符串**，
   写入方走的是另一条通道 → **下一轮从 `setExtenderFile` 的读取点反查写入者**。
6. **代码**：`master_tree_probe.cpp` 新增两个钩子（`isUhdr10BitEnable` 只读打点 + marker 强制；
   `hdrTransformProcessFinal` 只读打点）和 marker `master_tree_bt`；全部默认不动作。
7. **回归**：照片模式 2.13 MB JPEG + `hdrgm:Version=1.0` + `GainMapMin` + `MPF`（22:06 实测）；
   大师基线（无 marker）4.44 MB 正常 JPEG（22:09 实测）。
8. **设备（22:11）**：marker 只剩 `master_mode`；`master_tree`/`master_uhdr10`/`master_tree_bt`/
   `master_proxdr_try` 全删；21:5x–22:0x 测试照全删；相机 force-stop；64³ 表未动。


**第五十八轮·续十一（11-10 22:15—22:40）：`hdrTransformData` 不在算法链里产生，嫌疑转到 App 的元数据缓冲**

继续按 Zeku 的要求只走原生。详细记录在 `master-mode.md` §3.9.9。**结论：卡点没解决，但把「谁产出它」的
范围缩到了算法链之外。**

1. **排掉三条线索**：`IPUManager::mapHdrTransformKeys`、`IPUManager::resolveHdrTransformJniCopy`、
   `android::hdrTransformProcessFinal` —— 挂钩实测**大师和照片两种模式都 0 次调用**。
2. **`hdrTransformData` 是复合键**：`buildKey(<算法名>, "hdrTransformData", "_BYTE_BASIC_ARRAY_")`。
   `buildKey` 走 PLT，本轮从 GOT（`libAlgoProcess+0x6de500`）取出真实地址挂钩，结果**整次拍照 0 次调用**
   → 那段代码只是初始化时把键名注册进表，运行时用索引。**hook `buildKey` 找不到写入者。**
3. **决定性实验**：marker `master_tree_photo` 把大师的算法清单**整个换成照片模式那 8 个节点**
   （`69 86 78 45 87 16 19 84`，实测 `found algo` 完全一致）→ **`hdrTransformData` 仍然 NULL**，
   而且这次连文件都没写出来。→ **它不是链上任何节点产出的**，补节点这条路彻底到头。
   （另外把 `basic_tone` 插到正确位置 mfnr→basic_tone→cfr，也是 NULL。）
4. **新发现的真实差异**：`addFrameBuff` 的 `objInfo` 照片是
   `[…, metahwbufferobj]`，大师是 `[…, logicmetaobj]`。反编译 SDK 看清：
   `metahwbufferobj` 来自 `ApsCaptureParam.getMetadataBuffer()` 或 `getMetaBuffer()`，
   而它的源头是 `ApsCaptureAdapterImpl.addFrameAndProcessImage` 里的
   `((ApsTotalResult) metaItemInfo.get(KEY_APS_TOTALRESULT)).getMetaBuffer()` ——
   **App 必须在拍摄参数里塞一个带元数据缓冲的 `ApsTotalResult`，大师这条路径没塞**。
   实探照片模式那个缓冲：**1440×1080 / format 32 / 1 layer**（新增 `MasterProXdr` 的 `METABUF` 探针）。
5. **下一轮**：先读这个缓冲的头部字节确认它是位图还是结构体；若是元数据通道，就在 Java 侧给 professional
   的拍摄参数补一个同规格缓冲，看 `hdrTransformData` 会不会变非空。
6. **代码**：`master_tree_probe.cpp` 新增 `buildKey`（GOT 挂钩）、`mapHdrTransformKeys`、
   `resolveHdrTransformJniCopy`、`hdrTransformProcessFinal` 四个只读探针，以及 marker
   `master_tree_photo`（整条照片链）/ `master_tree_seg` / `master_tree_bt`；全部默认不动作。
7. **设备（22:40）**：marker 只剩 `master_mode`；本轮 marker 全删；21:5x–22:3x 测试照全删；
   相机 force-stop；64³ 表 `58dc0487…`（308 挂载在位）。


**第五十八轮·续十二（11-10 22:41—22:56）：元数据缓冲补上了，扩展数据仍然为空**

接着续十一的线索。详细记录在 `master-mode.md` §3.9.10。

1. **钉住事实**：`ApsTotalResult.getMetaBuffer()` 照片模式返回 **1440×1080 / format 32 / 1 layer**，
   大师模式**返回 null**（探针确认这个 getter 在拍照时确实被调用）。
2. **自己造一个补上去**（marker `master_metabuf`，`HardwareBuffer.create(1440,1080,32,1,768)`）：
   `objInfo` 立刻变得和照片模式**一模一样**（带 `metahwbufferobj`），
   但 `hdrTransformData is NULL` **照旧**，而且这次连文件都写不出来。
3. **排掉两条**：
   - `mbUseCaptureMeta` 强置 true → 大师拍照在 **App 层**就失败（`TCP_THUMBNAIL_IS_NULL`），
     根本到不了 APS；它是「App 必须提供缓冲」的契约标志，不是开关。
   - `IPUManager::init` 只在进程启动调 1 次、`processImages` **一次没调** → IPU 不参与拍照，
     `mapHdrTransformKeys` 从不被调用是正常的。
4. **结论**：大师的 APS 调用在**对象层面已经能和照片模式完全一致**（同 8 节点、同 10bit、同
   `metahwbufferobj`），`hdrTransformData` 仍是空 → 差异在 native 内部，**按 captureMode / featureType 判**。
5. **下一轮**：hook `AlgoInterface::setExtenderFile`（0x33a478）入口，把 `captureMode`/`featureType`
   和 params 持有者里跟 hdr 有关的键一次看全；或查 `APSClientCallback.fillFileExtender`
   在两种模式下是否被调用。
6. **回归**：照片模式 2.28 MB JPEG + `hdrgm:Version=1.0` + `GainMapMin` + `MPF`（22:54 实测）。
7. **设备（22:56）**：marker 只剩 `master_mode`；本轮 marker 全删；22:xx 测试照全删；相机 force-stop。


**第五十八轮·续十三（11-11 13:00—13:25）：推翻方向——`setExtenderFile` 是大师侧支路，照片模式根本不用它**

按上一轮的计划挂参数表和 `setExtenderFile`，结果把前几轮的方向推翻了一半。详见 `master-mode.md` §3.9.12。

1. **`setExtenderFile` 实测**：**大师基线**（capMode=7、无 marker）**被调用且不报错**；
   **照片模式一次都没被调用**，而成片 `hdrgm` + `GainMapMin` + `MPF` 齐全。
   → **`hdrTransformData` 是大师侧的一条支路，不是 Ultra HDR 的封装通道**；
   照片模式的增益图由**原生 JPEG 编码器**直接写进文件（`ExtenderSo` 在照片模式只写 131 字节
   watermark/emptyspace 扩展）。前面几轮追 `hdrTransformData` 的方向偏了。
2. **`APSParamsHolderImpl::set(key, value)` 整个进程 0 次调用** —— 参数表是 `update()` 之类批量填的，
   「hook set 抓写入者」也不成立。
3. **踩坑记录**：`APSParamsHolderImpl::get(std::string)` 用 **x8 传 sret**，我按 `(sret,this,key)` 声明，
   **把相机打崩了**（tombstone：`CaptureImageThr` SIGSEGV）。已删该钩子；以后挂返回
   `std::string`/容器的函数必须按 x8-sret ABI 声明。
4. **修正方向**：照片模式的 hdrgm 走**原生 JPEG 编码器**，相关参数键
   `uhdr_gainmap_addr` / `uhdr_info_addr` / `uhdr_info_size`，还有 `aps_subalgo_copy_uhdr_p010`。
   下一轮挂 `hwJpegEncodec` / `aps_hw_jpeg` 这一层，比较照片 vs 大师+10bit 的这三个键。
5. **代码**：`master_tree_probe.cpp` 新增 `setExtenderFile`（带返回值）、`APSParamsHolderImpl::set`
   三个只读探针（`get` 已删）。
6. **设备（13:25）**：marker 只剩 `master_mode`；今天 13:19/13:22 两张测试照已删；相机 force-stop；
   64³ 表 `58dc0487…`（308 挂载在位）。


**第五十八轮·续十四（11-11 13:30—14:00）：对比 X10 Pro Max 的相机 APK —— App 层不是差异所在**

Zeku 提供了 `相机_7.013.51（OPPO）.apk`（`com.oplus.camera` 7.013.51，lafa 是 7.006.120），
存到 `artifacts/x10pro/camera_7.013.51.apk`。详见 `master-mode.md` §3.9.13。

1. **Ultra HDR 的数据结构完全一致**：`CameraApsExtendData` 在两边都有
   `mHdrTransformData` / `mGainMap` / `mUltraHDRGainMap` / `mUltraHDRGainMapInfo` / `mLocalHDRData`。
   而且 X10 里**没有任何 App 代码**把这些写进 JPEG（`mUltraHDRGainMap` 只有数据类自己引用 6 处）。
2. **`hdrgm` 字符串两个 APK 里都只出现在相册的 XMP 解码器**（`com.oplus.gallery.olive_decoder.xmp`），
   App 不写 XMP → 封装在 native。
3. **特性键**：lafa 508 / X10 526，**HDR 相关差异 0**；`master.*` 只多一条录像用的
   `master.video.none.sat.recording.zoom.support`。→ 「补特性表」这条也不成立。
4. **`ProfessionalMode` / `ApsProcessor` 两个 APK 里都没有** —— 在设备的
   `/product/framework/com.oplus.camera.unit.sdk.jar` 里；APK 内置的 36 个 `.so` 也**没有一个**含
   `hdrgm`/`GainMapMin`。内置 `assets/algo_switch_config` 只有通用模式、没有 professional 条目。
5. **结论**：App 层已具备接收增益图的全部字段与代码，**差的是 native 给不给**。
   要继续对比需要那台设备的：①`/product/framework/com.oplus.camera.unit.sdk.jar`（最重要）
   ②`/odm/lib64/libAlgoInterface.so` + `libAlgoProcess.so` ③`/odm/etc/camera/config/oplus_camera_preview_decision_config.json`。
6. **设备**：本轮没动手机（只 pull 了一个文件），marker 仍是 `master_mode` 一个，相机未启动。
7. **下一轮任务书（14:05 已写好）**：`artifacts/master-mode-reverse/prompt-master-proxdr-rom.md`
   —— Zeku 正在下载 X10 Pro Max 的 ROM，新窗口按它把 ROM 里的
   `product/framework/com.oplus.camera.unit.sdk.jar`、`odm/lib64/libAlgoInterface.so`、
   `libAlgoProcess.so`、`odm/etc/camera/config/oplus_camera_preview_decision_config.json`
   解出来和 lafa 逐项对比。任务书里含：17 条已确认事实（带地址）、17 条已排除路线、
   4 个待回答问题、验收判据、7 条烧过设备的坑、现有 marker 清单。


**第五十八轮·续十五（11-11 14:10—15:05）：解 X10 Pro Max 的 ROM —— 差异找到了：它有独立的「大师」捕获模式（capmode 33）**

按 `artifacts/master-mode-reverse/prompt-master-proxdr-rom.md` 做的。Zeku 把 ROM 放在
`D:\下载\Quark\PMX110_17.0.1.202.zip`（11,316,581,331 B）。**大师成片今天仍然没有 ProXDR**
（手机没连，本轮全部是离线静态对比），但四层对比做完了，差异收敛到一条：**X10 的「大师」走的是
`APS_CAPMODE_MASTER`(33) 的混合 RAW 链，lafa 的「大师」是 `APS_CAPMODE_PROFESSIONAL`(7)，只能落 MFNR SDR 链。**
详细证据与命令写在 `master-mode.md` §3.9.14。

1. **ROM 怎么解的（工具已留在仓库，下次能直接复用）**：
   - ROM 是 **A/B OTA**：zip 里只有一个 `payload.bin`（11.3 GB）+ metadata；`post-build=OPPO/PMX110/OP659FL1:17/CP2A.260605.016/C`，
     相机 APK **7.013.51**（与 `artifacts/x10pro/camera_7.013.51.apk` 同版本）。
   - 新写 `tools/rom/payload_tool.py`（纯 python，无依赖）：直接读 zip 里的 payload、解 manifest、
     支持 REPLACE/REPLACE_XZ/REPLACE_BZ/ZERO，只读需要的 block，不用把 11 GB 全落盘。
   - 目标分区是 **EROFS**（lz4 + big pcluster），不是 ext4：`apt-get download erofs-utils libdeflate0`
     + `dpkg-deb -x` 解到本地目录，`LD_LIBRARY_PATH=… fsck.erofs --extract=<文件> --path=/lib64/xxx.so odm.img`
     可以直接单文件抽取（1 秒级）。
   - 抽出来的东西在 `artifacts/x10pro/rom/`（约 59 MB）：SDK jar、`libAlgoInterface.so`、`libAlgoProcess.so`、
     `libOplusSecurity.so`、HDR 变换/ultrahdr 两个库、全部相机配置。
2. **两份加密配置都解开了**（这是本轮最大的解锁）：`libAlgoProcess` 的 `apsDecryptBuff` 只是壳，
   真正的解密是 `dlopen("libOplusSecurity.so") → decode(buf+4, len-8, 1)`。
   用 unicorn 模拟这段 AArch64（`tools/rom/oplus_decrypt.py`：10.5 KB 的 `libOplusSecurity.so` + 一个假 malloc 就够），
   把 **X10 和 lafa 的 `preview_decision_config` / `algo_switch_config` 四份全部解成明文 JSON**，
   存在 `artifacts/x10pro/rom/config/*.plain.json`。以后不用再上机 dump。
3. **App / SDK 层：不是差异**（补充 §3.9.13）：SDK jar 3,553 vs 3,578 个类、语义差异 379 个；
   `ProfessionalMode` 只少了 unisoc 的 `setAutoIsoValueForUnisoc`；`ApsDataConvert` **一模一样**；
   `CameraRequestTag` 508→514（多 `mbPreviewP010`/`mbNeedFullUpdateParameter`/starry 三条/`mFastShotVersion`）。
4. **决策表：对 professional 的 87/84 两边几乎一样**：
   - `SINGLE_ALGO_FB_HDR_CONVERT`(87)：**两边都**不含 professional（lafa 10 个模式、X10 6 个模式 + 更多 AND 门）；
   - `SINGLE_ALGO_HDR_TRANSFROM`(84)：**两边都**无条件包含 professional（不需要 `ultra_hdr_enable`）；
   - 也就是说**把 X10 的决策表抄过来也不会多出 ProXDR** —— config 不是差异点。
5. **真正的差异（多 Algo 层）**：
   - lafa 的 multiAlgo：13 条 prerequisites / 46 个 algo 节点；X10：17 条 / **106 个** algo 节点。
   - X10 有 **15 个 `ALGO_HR_MASTER_*` 节点**（`HR_MASTER_SHUTTER/NIGHT_SE_OFF/HQRAW/UW/W1X/W2X/T3X/T6X…
     全部是 `APS_FEATURE_HYBRIDRAW_*`，RAW10/RAW16），入口是 `PREREQUISITES_HR_MASTER_NOLINT`
     （`isFromMainMenu && isHybridRawEnable && captureMode==APS_CAPMODE_MASTER`）；lafa **一个都没有**。
   - lafa 的 professional 落 `ALGO_OFFLINE_MFNR`（NV12 SDR），X10 的 professional 落 `ALGO_MFLL`
     （RAW10 MFNR）—— **两边 professional 都不是混合 RAW**。
   - lafa 的 MASTER 分支（`ALGO_HYBRIDRAW_MASTER_MODE`）要求 `captureMode==MASTER`（或 GRMODE）+
     `turboRawNightLimiter` 或手动 ISO/曝光，从 professional 进不去。
6. **旁证：X10 的 `algo_switch_config` 里有 `"mode": "master"`（2 处：拍照算法白名单 + 预览管线），lafa 0 处**
   （lafa 只有 `professional`）。而且 `getAPSCapMode("master")` 在两边都等于 **33**。
   App 侧 `ApsDataConvert` 对 `professional_mode` 的选择逻辑（两边字节码完全相同）是：
   `professionalFull` 特性支持 → `"professionalFull"`；否则 `!isSupportMasterModeV1()` 或
   `KEY_SUPPORT_MASTER_MODE_APS_PARALLEL` → **`"master"`**；否则 `"professional"`。
   → **lafa 现在走的是前两条之一（capmode 7），X10 走 `"master"`（33）。**
7. **10bit 闸门：两边一样**（补充 §3.9.8）：`isUhdr10BitEnable` 都用掩码 `0x10000033`（位 0/1/4/5/28），
   也都有「`ultra_hdr_enable` 为真就直接返回 1」的短路；X10 只是多了 fastVideoSnapshot /
   `video_live_photo_enable` 一条支路。→ 把 7 翻成 10bit 这条路本身没错，缺的是**混合 RAW 产物**。
8. **下一轮可上机的单点实验（还没做，等手机）**：先只读打印 lafa 上三个值——
   `AlgoSwitchConfig.getSupportCameraFeature("professionalFull", id)`、
   `CameraConfigHelper.isSupportMasterModeV1()`、`KEY_SUPPORT_MASTER_MODE_APS_PARALLEL`——
   看它为什么报 7；再对症 hook 让「大师」回报成 `"master"`，配合 `ultra_hdr_enable=1`。判据：logcat
   `capture_mode: master`、decision `algos=[…]` 走混合 RAW、`found algo` 出现 hybridraw、成片有 `hdrgm`。
   风险：lafa 的 `algo_switch_config` **没有 `"master"` 条目**，Java 侧特性查询会落空，
   可能要同时补配置——X10 的 master 白名单里 `aps_algo_hybridraw=1` / `aps_algo_hdr_transform=1` /
   `aps_algo_dcg_fusion=1` / `aps_algo_mfll=1`，而 lafa 的 professional **连这两个键都没有**；
   这也是任务书 §2 里「改配置条件不生效」之外的**新方向**（细节与最小补法见 §3.9.14）。
9. **设备状态（15:05）**：本轮**没有连手机**（`adb devices` 空），没有改任何 marker、没装 APK、
   没拍照片、没动 64³ 表；设备仍是上一轮收尾状态（marker 只有 `master_mode`，相机 force-stop）。
   本轮只在本地写了 `tools/rom/` 两个工具和 `artifacts/x10pro/rom/`。

**第五十八轮·续十六（11-11 15:05—15:30）：上机验证 —— 大师的 capMode 能一键翻成 master(33)，但 lafa 缺「master 配置节」，快门被 App 拦下**

手机插上了，按续十五 §8 做。详细证据与代码清单写进 `master-mode.md` §3.9.15，日志留档
`artifacts/master-mode-reverse/capmode_probe.log`。**大师成片仍然没有 ProXDR**，但把「能不能切」和「切了会怎样」都测清楚了。

1. **只读探针（不改任何东西）**：在 `ApsDataConvert.getApsModeName(String,int)` 上只读钩子，实测
   `photo_mode → "common"`、`getSupportCameraFeature("professionalFull",0) = false`、
   `isSupportMasterModeV1() = false`、`com.oplus.master.mode.aps.parallel.support = false`
   → `professional_mode → "professional"`（枚举 **7**）。
   **顺便更正续十五的一个错**：Dalvik 的 `if-nez` 是「非零才跳」，所以是「`isSupportMasterModeV1()` 为 true
   才报 master」，不是取反。已在 §3.9.14 (e) 就地改掉。
2. **切换成立**：`MasterCapModeForce`（marker `master_capmode_master`）只把 `isSupportMasterModeV1()`
   答成 true，日志立刻变成 `getApsModeName: professional_mode id=0 -> master`。
   → **模式号这一层可以纯 Java 改，不用动 native。**
3. **但被 App 拦了两处**：
   - 先是 `ApsAdapter, AlgoSwitchConfig: getPreviewConfig, preview config is null`（每帧一条）——
     lafa 的 `oplus_camera_algo_switch_config` **没有 `"master"` 节**；
   - 加 `MasterCapModeAlias`（marker `master_capmode_alias`，查表时 `"master"`→`"professional"`，
     日志 `getPreviewConfig(professional,0) -> ok`）后预览能起，但快门被 App 自己拦掉：
     `W OCAM_HSProfessionalCapMode: onCameraShutterButtonClick, return` —— 没有 `doProcessImages`、没有文件。
4. **回归（删 marker 后）**：大师正常出片，`IMG20261111152518.jpg` 4,964,366 B，
   `captureMode: 7 / ALGO_OFFLINE_MFNR / featureType: 3 / found algo: 74,16,19`，和本轮之前完全一致；
   `jpeg_probe.py` 仍 `MPF=None / hdrgm=None`。测试照（15:12、15:25）已删，相机 force-stop。
5. **新增 4 个类**（全部 marker 门控、默认不动作）：`MasterCapModeProbe`（只读打印）、
   `MasterCapModeForce`（V1→true）、`MasterCapModeAlias`（master→professional）、
   `MasterCapModeConfig`（把 professional 配置复制成 master）；另在 `natural_mode.cpp` 的
   `hookedGetCapMode` 里把 `"master"` 也纳入重映射（仍由 `master_photo_case` 门控）。
6. **当时的下一步（15:35 已按第一半做完，见第 7 条）**：在 `AlgoSwitchConfig.parseConfigData(String)` 的 before 里把解密后的 JSON
   复制一份 `"mode":"professional"` 的配置块改名 `"master"`，并按 X10 白名单把
   `aps_algo_hybridraw` / `aps_algo_hdr_transform` / `aps_algo_dcg_fusion` / `aps_algo_mfll` 置 1
   （`aps_algo_super_raw` 置 0），再叠 `master_capmode_master`。备选才是去 APK 里放行
   `HSProfessionalCapMode.onCameraShutterButtonClick`。
7. **追加实验（15:35—15:47，同一轮）**：
   - 新增 `MasterCapModeConfig`（marker `master_capmode_config`）：`parseConfigData` 后把
     `sPreviewConfigMap`/`sCaptureConfigMap` 里含 `professional` 的 3 个 key 复制一份成 `master`
     → `preview config is null` 由每帧一条降到 **0**，大师能起预览、快门不再被拦；
   - **真·master(33) 拍到原生**：`doProcessImages() captureMode: 33, case_algo_name: ALGO_NONE,
     featureType: 1, found algo: 78 basic_tone / 16 / 19`，成片 3.19 MB、无 hdrgm
     → 33 到了原生，但决策表给 MASTER 只选 `ALGO_NONE`（lafa 没有 X10 那 15 个 `ALGO_HR_MASTER_*`）；
   - 再试「大师界面 + 拍照链路」（marker `master_photo_case`，把原生 `getAPSCapMode("master")` 也答成
     common）：`master photo case: master=33 -> common=0`、决策 `mode=master algos=[rotate_mirror,upscale]`、
     拍摄 `captureMode 0 / ALGO_MFNR / featureType 3 / found 16,19`，成片 4.41 MB、无 hdrgm
     → **光改模式号借不到拍照链路**，master 还有 `isFromMainMenu`/`isHybridRawEnable`/master pipeline 那组输入。
   - 收尾：5 个实验 marker 全删（`master_capmode_probe/master/alias/config`、`master_photo_case`），
     照片模式回归正常（实况成片 9.54 MB，hdrgm+MPF+GainMapMin 齐全，属拍照模式正常行为），
     试拍照片已删；**15:31:27 那张 3,426,602 B 不是本窗口按的快门，没动**。
8. **设备状态（15:50）**：marker 恢复成开工前那组（`hp_aps_ev`/`hp_aps_nohqraw`/`hp_aps_nonzl`/
   `livecolor_tmp`/`master_mode`/`natural`/`unlock25mp` + `native_probe.log`），所有实验 marker 已删；
   64³ 表没动（仍 `58dc0487…`）；相机 force-stop。

**第五十八轮·续十七（11-11 16:00—16:05）：路线 A 第一刀 —— 应用层当大师、底层当专业 + 换 case，featureType 到了 61，算法清单还是空的**

Zeku 选路线 A（继续啃原生、把 X10 的大师流水线搬过来）。本轮先试最小组合，结果写进
`master-mode.md` §3.9.15 §8。

1. **新补丁**：`natural_mode.cpp` 的 `hookedGetCapMode` 增加 `master_case_pro` marker ——
   把 `"master"` 答成 `"professional"`(7)。这样 App 侧仍是大师（10bit P010 表面 + 大师 UI），
   原生决策却按 professional 走，能复用现成的 `master_proxdr_case`（把 `ALGO_OFFLINE_MFNR`
   的结果换成 `ALGO_HYBRIDRAW_DAYTIME_2DOL`）+ `master_ultrahdr_try`（强开 ultra hdr）。
2. **实测（16:01:07）**：`master case as professional: master=33 -> professional=7`；
   `doProcessImages() captureMode: 7, case_algo_name: ALGO_OFFLINE_MFNR, featureType: 61`；
   但 `found algo` 只有 `16 rotate_mirror, 19 upscale` → `setExtenderFile() hdrTransformData is NULL`
   → 没落盘；JPEG 层还报 `get com.oplus.aps.sat.snapshot.master.pipeline fail`。
3. **请求参数**（`addFrameBuff`）：`capture_mode=master`、`ultra_hdr_enable=1`、**`10bits_enable=0`**、
   `logic_camera_id=2`、`sat_open=0`、`capture_feature_type=61`。
4. **三条结论**：①case 交换只改 featureType、不改算法清单（老结论复现）；
   ②App 侧根本没把 `10bits_enable` 置 1；③封装层要的 master 专属元数据（`sat.snapshot.master.pipeline`、
   `fb.face.info`）在 lafa 上没人写。
5. **路线 A 下一步（三步，缺一不可）**：①按 X10 白名单给 App 补真正的 master 捕获配置
   （`aps_algo_hybridraw/hdr_transform/dcg_fusion/mfll=1`、`super_raw=0`，不要再复制 professional）；
   ②把请求里的 `10bits_enable` 弄成 1（先查写入方）；③保持 `master_case_pro` + `master_proxdr_case`，
   并补 master 专属元数据的写入方。
6. **设备（16:05）**：7 个实验 marker 全删，回到开工前那组；照片模式回归正常（2.59 MB、hdrgm+MPF+GainMapMin）；
   本轮试拍的照片已删；相机 force-stop。（15:31:27 那张 3,426,602 B 仍不是本窗口拍的，未动。）

**第五十八轮·续十八（11-11 16:06—16:35）：误判与回滚 —— 大师「带 ProXDR」的三张样片其实是坏的**

1. **16:11 的判断**：6 个开关叠加后连拍三张，日志 `case ALGO_HYBRIDRAW_NIGHT / featureType 63 /
   found algo 69,16,19,84`、`hdrTransformData NULL` 计数 0，成片 3.08–3.18 MB，
   `jpeg_probe` 三样标志齐全（MPF / hdrgm:Version=1.0 / GainMapMin），
   `addFrameBuff` 里 `capture_mode=master`、`livephoto_enable=0`。当时据此宣布「打通」。
2. **Zeku 复核打回**：①三张样片**色彩是错的**（夜拍管线 `ALGO_HYBRIDRAW_NIGHT` 拍明亮桌面）；
   ②他自己再拍一张（16:17:54）得到 **37,748,959 B 裸 P010、画面全黑、相册显示 1P**。
   → 16:11 那三张只是「元数据写对、像素是错的」，**不算打通**。
3. **教训**：判据必须三条一起过——日志 + `jpeg_probe` + **人眼/像素统计**；黑帧也能带完整 hdrgm/MPF；
   一次成功不等于稳定。已写进 `master-mode.md` §3.9.16。
4. **已回滚**：6 个 marker 全删；大师模式恢复正常（16:21:58 复测 6,013,354 B、均值 119/107/103、无 hdrgm）；
   试拍 5 张（含 Zeku 的黑片）已删；相机 force-stop。
5. **下一步（路线 A 修正）**：case 交换命中的是 **`ALGO_HYBRIDRAW_NIGHT`**（featureType 63、
   bracketMode 28、evlist [0,-19,-38]，夜拍 3 帧包），拍明亮场景必偏色且 HDR 变换不稳。
   要让大师走 **X10 的 `HR_MASTER_W1X_DCG` / `HR_MASTER_W_DAYTIME_2DOL`** 这一族
   （按 pipeline/zoom 选 DCG 或 2EXP），而不是照抄拍照的 2DOL 结果 —— 这需要把 X10 的
   master 节点真正搬进决策配置，量比本轮大。

**第五十八轮·续十九（11-11 16:30—16:45）：换成 ROM 自带的「大师结果」也不行 —— 画面白雾，但增益图是真的**

按续十八的结论继续（换 source 节点）。详见 `master-mode.md` §3.9.17，A/B 图在 `artifacts/master-mode-reverse/ab/`。

1. **做法**：`patchMasterHdrCase` 增加 marker `master_case_hrmaster` —— case 结果不再抄拍照的 2DOL，
   改抄 lafa 自己的 `ALGO_HYBRIDRAW_MASTER_MODE`（`HYBRIDRAW_2EXP` / `RAW16` / `SENSOR_2DOL`）；
   另加 `master_10bit`（给 `CameraRequestTag.mbPhoto10BitsEnable` 置真）。
2. **结果（连拍三张，16:35:55 / 16:36:41 / 16:36:59）**：文件 5.39–5.41 MB、4096×3072、
   **三张都带 MPF + hdrgm + GainMapMin**、`hdrTransformData is NULL` **0 次** → 稳定出片。
3. **但画面是错的**：实验片均值 **213/208/207**、标准差 **12/12/14**；同机同场景的正常大师成片是
   均值 **119/107/103**、标准差 **31/31/36** → **过曝 + 对比度塌掉（白雾）**。
   `10bits_enable` 仍是 0（`mbPhoto10BitsEnable` 那条 hook 没生效）。
4. **结论**：模式号、白名单、case 结果三层都通了，混合 RAW + HDR 变换能跑、增益图能写；
   但 **tuning 层没有「大师 + 主摄 + 混合 RAW」这套色调参数**，硬套必偏。
   再往下要动 odm 的 tone/CCM/LTM（另一个量级，且 X10 的 tuning 不能直接用）。
5. **设备（16:45）**：markers 全删（含 `master_case_hrmaster`/`master_10bit`），大师模式恢复正常；
   本轮 6 张试拍全删；相机 force-stop。

**第五十八轮·续二十（11-11 16:45—16:50）：把 `10bits_enable` 真打开 —— 反而回到 37 MB 裸数据；路线 A 判定受阻**

1. **找到真正的写入点**：`ProfessionalMode.createRequestTag(...)` **返回的** `CameraRequestTag.mbPhoto10BitsEnable`
   （上一版 hook 把参数当 tag，所以 `10bits_enable` 一直是 0）。改成对 `param.getResult()` 置真后，
   请求里 `10bits_enable` 变成 **1**。
2. **结果更糟**：`hdrTransformData is NULL` ×1 → 成片 **37,748,959 B 裸 P010**，没有 JPEG。
   对照上一轮 `10bits_enable=0`：JPEG 能写出来但整幅白雾。
   → 8bit 编码器 + 10bit 数据 = 色调错；10bit 编码器 + 没有 HDR 数据 = 落裸数据。**两头堵死。**
3. **判定**：卡点不在 App、不在决策表、不在 `10bits_enable`，而是**这台机器「大师 + 主摄 + 混合 RAW」
   的 APS 管线产不出 `hdrTransformProcessFinal` 的数据**。再往下只能动 odm 的 APS/HAL tuning（固件级移植），
   X10 的参数不能直接用（传感器/镜头/DCG 支持都不同）。**路线 A 到墙了。**
4. **设备（16:50）**：8 个 marker 全删；3 个 37/79 MB 裸数据文件删除；相机 force-stop；
   16:44–16:45 两张 9 MB 照片不是本窗口拍的，未动。

**第五十八轮·续二十一（11-11 17:00—17:20）：把「基础色调」找回来了，但输出变成了 HEIC —— 又一个新的墙**

1. **重要发现**：`SINGLE_ALGO_BASIC_TONE` 的条件里有 `APS_CAPMODE_MASTER`、**没有 PROFESSIONAL**。
   之前把 master 映射成 7 的那一手，正好把「基础色调」这一步弄丢了 —— 这就是成片白雾的直接原因。
2. **改法**：不再改模式号（保持 33），改成**改写 `ALGO_OFFLINE_MFNR` 的 condition** 让它也匹配 MASTER
   （marker `master_case_cond`）。日志确认 `fbHdr=1 hdrTrans=1 masterCase=1 caseCond=1`，
   `found algo` 回到 `69 hybridraw / 78 basic_tone / 16 / 19 / 84 hdr_transform`，
   case 变成 `ALGO_HYBRIDRAW_MASTER_MODE`，childMode 用大师自己的参数组 `ALGO_PARAM_HYBRIDRAW_MASTER_MODE`。
3. **新墙**：从 17:02 起成片全是 **`.heic`**（HEIF），而 HEIF 里没有 `hdrgm`/GainMap（Ultra HDR 是 JPEG 的规范）
   → 就算管线算出了增益图，也验证不到、相册也不会显示 ProXDR。
   推测是 10bit 那次把 App 切到 HEIF（`mbPhoto10BitsEnable=true` → 高画质 HEIF 路径），之后一直没切回来。
4. **稳定性**：这套配置下相机在拍摄后崩过一次（`Process com.oplus.camera has died: fg TOP`）。
5. **设备（17:20）**：markers 全删；本轮 HEIC 试拍删除；相机 force-stop。当前照片格式仍是 HEIF。
6. **下一步**：①先把照片格式强制回 JPEG（App 设置里把「照片格式」改成 JPEG，或找 `heif_enable` 的写入点）；
   ②在 JPEG 前提下复测「33 + caseCond + master 参数组」这套，看色调和增益图；
   ③若仍崩，先定位崩溃（tombstone）再谈色调。

**第五十八轮·续二十二（11-11 17:20—17:30）：HDR 链的节点全齐了（含 87），但 `hdrTransformData` 还是 NULL**

1. **Zeku 把照片格式改回 JPEG** 后重测。
2. **链条终于完整**：`captureMode 33`、`case ALGO_HYBRIDRAW_NIGHT`、`featureType 63`，
   `found algo: 69 hybridraw / 78 basic_tone / **87 fb_hdr_convert** / 16 / 19 / 84 hdr_transform`
   —— 和拍照模式只差 `86 segment`、`45 cfr`。**87（增益图的生产者）第一次进了大师链。**
3. **但仍然 `hdrTransformData is NULL`**（开/关 10bit 都一样）→ 成片 37,748,959 B 裸 P010。
   日志里能看到 `doHdrTransformRefUnregister` / `hdrTransformUnregister` 正常走完，只是**没产出数据对象**。
4. **下一步假设（可直接验证）**：该 case 的参数组
   `ALGO_PARAM_HYBRIDRAW_DAYTIME_2DOL` 里 **`isHdrFusion = 0`**、
   `aisState = AIS_STATE_2DOL_STATIC_HDR_NOT_DETECTED`；大师参数组 `ALGO_PARAM_HYBRIDRAW_MASTER_MODE`
   干脆没有 `isHdrFusion` 键。→ 试在解密配置里把对应参数组的 `isHdrFusion` 置 1（文本补丁，风险低）。
5. **设备（17:30）**：markers 全删；两张 37 MB 裸数据与 1 张试拍删除；
   正常拍照验证通过（3.93 MB JPEG、无异常）；相机 force-stop。

**第五十八轮·续二十三（11-11 17:30—17:40）：开 10bit 那套会让相机反复崩溃（4 次），成片一张都没写出来**

1. Zeku 自己按了两张（17:29:46 / 17:30:06，5.3 MB 正常 SDR）——那时实验开关是关的，所以没有 UHDR。
2. 重新开开关（含 `master_10bit`）后他再按两张：**DCIM 里一个新文件都没有**，
   而相机进程在 17:30:19 / 17:32:16 / 17:32:30 / 17:33:17 **崩了 4 次**（`has died: fg TOP`），
   相册因为拿不到文件一直转圈。
3. **结论**：`33 + caseCond + master 参数组 + 10bit` 这套不稳定，会把相机打崩；
   崩溃点大概率还是「10bit 输出 + 拿不到 hdrTransformData」那条老路。
4. **已回滚**：markers 全删；相机稳定（17:36 验证拍一张 2.2 MB JPEG，0 次崩溃）；测试照片删除；相册进程重启。
5. **下一轮**：去掉 `master_10bit`，只保留「33 + caseCond + 链路」，在**亮场景**下测；
   先把「不出崩」作为第一验收，再谈增益图。

**第五十八轮·续二十四（11-11 17:41—17:55）：增益图有了，底图却是空白的**

1. 去掉 10bit 后重测（markers：probe/master/config/ultrahdr/case/proxdr/case_cond/hrmaster，
   **不含 10bit**），Zeku 在亮场景拍两张：
   `captureMode 33`、`case ALGO_HYBRIDRAW_*`、`frameNum 12`、`hdrTransformData NULL` **0 次**、
   成片 **1.31 MB / 1.24 MB**，`jpeg_probe` 报 **MPF + hdrgm + GainMapMin**（增益图真的有了）。
2. **但底图是空白**：3072×4096、均值 220/218/221、标准差 11，缩放到缩略图看是**一整片灰白、没有任何内容**
   （不是过曝的桌面，是真的空）。证据：`artifacts/master-mode-reverse/ab/exp_blank_base_with_gainmap.jpg`。
3. 期间顺手排除一个猜测：X10 的 odm 里**也没有** `gamma_masterMode_quick_sdr_conf.json`
   （只有 hdr 版），所以「缺 SDR gamma」不是差异。
4. **当前判断**：这条 case 在相机 2 上只产出增益图，底图没内容 —— 卡在 hybridraw → SDR 底图那一步，
   仍是 tuning/管线层面。
5. **设备（17:55）**：markers 全删、试拍删除、相机 force-stop；临时目录（4.4 GB odm 镜像）已删。

**第五十八轮·续二十五（11-11 17:55—18:05）：离线复盘 —— 那张「有 UHDR 但全白」的图，其实是空场**

手机已拔，全部离线。详见 `master-mode.md` §3.9.19。

1. **拆图结论**：主图 3072×4096 均值 219/标准差 11，增益图 1536×2048 均值 116/标准差 21，
   **两张都只有噪声 + 淡淡暗角，没有任何场景结构**；而拍照模式的增益图是 1536×2048 均值 70/标准差 50，
   有真实结构。→ 不是「压白」，是**这一帧根本没拍到场景**（文件 1.31 MB 也说明主图全是噪声）。
2. **排除一条**：lafa 与 X10 的 `gamma_masterMode_quick_hdr_conf.json` 逐键比较 **2610 键、0 差异**。
3. **候选 A**：`gamma_masterMode_quick_sdr_conf.json` 两边都缺；`GammaConfigParams::parse`
   的 switch 里 `w22==11` 正是这个名字（0x2d9910 处引用的字符串）。缺文件时大师 SDR 底图可能退恒等曲线。
4. **候选 B**：请求 `frameNum 12`，而参数组写的是 `multiFrameCnt 6 / 4` —— 帧数对不上可能导致缓冲没数据。
   已离线写好 `patchMasterFrames`（marker `master_frames`，把两个参数组改成 4）。
5. **候选 C**：所有失败实验都发生在 camera 2（主摄单相机），拍照模式走 SAT(camera 0)。
   若这一条成立，就不是调参能解决的。
6. **下次上机顺序**：①只开 `master_frames`（最便宜）②不行再考虑给 /odm 补 gamma SDR（要用 overlay，风险高）
   ③拍摄目标要有纹理（键盘/文字），别对白墙，否则分不清「空场」还是「过曝」。
7. **设备**：已拔线，无改动；本地临时目录（4.4 GB odm 镜像）已删。

**第五十八轮·续二十六（11-11 18:53—19:05）：帧数补丁上机 —— 快门直接闪退，崩溃在厂商 HAL**

1. **装上新补丁**（`master_frames`，把两个参数组的 `multiFrameCnt` 改成 4）+ 原有 case 补丁，日志确认：
   `master HDR case: … child ALGO_PARAM_HYBRIDRAW_DAYTIME_2DOL, caseCond=1`、`master frames: 2 param group(s) -> 4`。
2. **Zeku 一按快门就闪退**。tombstone（`/data/tombstones/tombstone_09`）显示不是 App 崩，是
   **厂商相机 HAL** `vendor.qti.camera.provider-service_64` 挂了：
   `OemLayer::CommonLockPolicy::ProcessAidlLockFrame` → `SanpshotPolicy::RunAidlLockFrameDispatch`
   → `SetPreCaptureInfo` → `sendOplusExtCamCmd`，`SIGSEGV`（读 0xb400006f39200000）。
   → **我们拼出来的「预拍信息」底层接不住**（帧数/缓冲数量对不上是最可能的）。
3. **已回滚**：markers 全删（含 `master_frames`）；相机与 HAL 都重启正常（新进程、0 次 signal 11）；
   实测照片没产生垃圾文件（DCIM 里最新是 Zeku 17:53 自己的）。
4. **判断**：帧数这条路（以及强行改参数组）会把 HAL 打崩，**不要再试**。
   下一步回到「能出片但偏白」的那套（`caseCond` + 2DOL 参数组，不带帧数、不带 10bit），专攻色调。

**第五十八轮·续二十七（11-11 18:58—19:05）：两种参数组都试了 —— 一个落裸数据、一个 App 拦快门**

1. **A 组：2DOL 参数组**（`master_case_hrmaster` 关）→ `found algo` 多出 `45 cfr`（69/78/45/87/16/19/84），
   但 `hdrTransformData NULL` ×1 → 成片 37,748,959 B 裸数据。
2. **B 组：大师参数组**（`master_case_hrmaster` 开）→ 同一条链、`NULL` = 0，但**没有生成任何文件**，
   日志显示 `OCAM_HSProfessionalCapMode: onCameraShutterButtonClick, return` —— **App 自己把快门拦了**
   （之前 17:41 同样的组合是能拍的，说明这一拦跟预览/状态是否就绪有关）。
3. **结论**：两条路都停在「管线能跑、但产出不稳定」：
   A 组拿不到 HDR 数据、B 组拿到的数据能写出增益图但底图是空场（且 App 有时直接拒绝拍）。
4. **设备（19:05）**：markers 全删；相机正常；没有遗留垃圾文件（DCIM 最新仍是 18:58 的 3.9 MB 正常片）。

**第五十八轮·续二十八（11-11 19:10—19:30）：不管对什么场景，底图都是空白 —— 稳定复现**

1. **修了一个开关 bug**：`MasterCapModeForce` 原来在 `master_capmode_master` 不存在时提前 return，
   把新加的 `master_name` / `master_10bit` 一起关掉了。改成三个 marker 各自独立。
2. **只改名字（不强开 V1）**：`getApsModeName -> master` 生效、`captureMode 33`，
   但快门被 `HSProfessionalCapMode` 拦（`onCameraShutterButtonClick, return`）→ **V1 那一位不能省**。
3. **恢复强开 V1 + 大师参数组**，对着**有纹理的桌面（台灯、玻璃杯、反光）**拍：
   成片 1,303,940 B、3072×4096、**均值 222/220/223、标准差 10/10/10** ——
   和之前对白墙那张一模一样：**底图永远是空白，与场景无关**；增益图照写。
4. **结论收窄**：不是场景问题、不是 gamma 文件问题，而是「大师模式的写盘路径（extender）」
   和「强塞进来的混合 RAW case」对不上——底图缓冲区没人填。
   这解释了为什么 `setExtenderFile` 在 master 上会被调用、而拍照模式根本不用它（§3.9.12）。
5. **设备（19:30）**：markers 全删、试拍删除、相机 force-stop。
6. **下一轮任务书（19:35 已写好）**：`artifacts/master-mode-reverse/prompt-master-extender.md`
   —— 交接给新窗口，目标是查清「extender 写盘路径为什么让底图空白」：
   ①`setExtenderFile`（0x33a478）/ `ApsCallbackCapture::preProcess`（0x322820）读写的参数键；
   ②底图由谁生成/谁填；③三条候选修法。里面含：已确认事实表、8 条已排除路线、
   当前可复现的 marker 组合、验收判据（新增「底图必须有内容」）、10 条坑（HAL 崩溃/快门拦截/HEIC/坐标等）。

**第五十八轮·续二十九（11-11 19:35—20:15）：底图不是「空场」而是完美径向渐变；extender 查清了，它只是把参数发回 App**

按 `artifacts/master-mode-reverse/prompt-master-extender.md` 做的。**手机本轮没连**（`adb devices` 空），
全部是离线静态分析 + 已有素材。详细证据写进 `master-mode.md` §3.9.20。

1. **推翻上一轮对坏图的判断**：那张 1.31 MB 的「空白底图」不是「空场噪声」，而是**左右上下完全对称、
   沿 r² 线性下降的径向渐变**（中心 232.5 → 四角 189.5，斜率 −23.4/unit r²）；3×3 盒滤波残差 `hf` 只有 **0.19**（纯渐变判据 < 0.35），
   而 16:35 的白雾片是 **2.25**、正常大师片 **2.59**（有内容判据 > 1.2）——**差一个数量级**。EXIF 缩略图（240×320，均值 219.3/标准差 10.8）和增益图（相关度 **0.991**）
   都是同一个渐变。→ 这是「一片常数 × 一圈径向增益（镜头阴影量级：四角约 1.5×）」，
   **不是过曝、不是偏色、不是 tuning 不对**。
2. **两种失败形态要分开**（之前混在一起）：同一个 case、同一个参数组，
   - captureMode **7**（`master_case_pro`，16:35）→ **有真实像素**（`|dx|`=3.26），只是过曝；
   - captureMode **33**（`master_case_cond`，17:48）→ **像素整个没有**（`|dx|`=0.26）。
   → 「白雾」和「空底图」是两个问题，套 tuning 解释只适用于前者。
3. **extender 路径查清**：`setExtenderFile`（0x33a478）挂在 `AlgoInterface::postProcessCallback` 上，
   它**不接收 App 的图**，而是把 `AlgoProcessData` 里两个结构（+0x8290 的 UltraHDR 信息、
   +0x8668 的 JpegR 参数：`+0x18` src_image / `+0x20` size / `+0x28` scenery_src_image / `+0x30` size）
   **写成 `xxx_addr`/`xxx_size` 键值对塞进 `callback_data_t+0xc58`**；
   再由 `ApsCallbackCapture::preProcess` → `setAllExtensionData` 打成 Java `byte[]` 交给 App。
   共发布 **43 组键**（45 次调用，两组重复：`uhdr_gainmap_*`、`hdr_transform_data*`、`src_image_*`、`basictone_vig_table_*`、
   `final.quick.jpegr.*`、`master.preset.info.*`…）。`hdr_transform_data_size < 1` 就是
   `hdrTransformData is NULL` 那条分支（0x33a86c–0x33a94c）。→ **底图空白不是 extender 没拿到东西，
   是它指向的缓冲区里本来就是常数。**
4. **底图由 native 管线生成**：`postProcessStageOne` → `jpegCodecProcess`（0x69e3e8）→
   `hwJpegEncodec` / `sw_jpeg_enc` → `APSUltraHdr::jpegrCodec` 拼增益图。输入来自 `AlgoProcessData`
   的算法链输出，**不是 App 的 Bitmap**；App 侧位图走 `ApsCallbackManageFinalBitmap::fillFinalBitmap`
   （JNI `vendor.aps.final.bitmap`）另成一路，不参与成片编码。
   另外：`jpegrSrcCodec` / `generateGainMap` / `fetchGainMap` 在 **lafa 和 X10 两个包里都没有调用者**（死代码）。
5. **纠正「帧数 12 vs 6」**：大师参数组是 `multiFrameCnt 6 + preCollectFrameCnt 6 + zslFrameCnt 6`，
   日志的 `frameNum 12` = 预采 6 + 拍摄 6，**本来就是一致的**。续二十五的候选 B 不成立，
   也解释了 `master_frames` 强改 4 为什么让 HAL 在 `SetPreCaptureInfo` 崩。**这条路封掉。**
6. **新工具** `tools/native/so_scan.py`：这个包的跨函数调用全走 PLT，直接扫 `bl` 扫不到（之前误判
   「没人调用」就是这个原因）。命令：`callers` / `line` / `plt` / `callmap` / `refs`。
7. **另一个新工具** `artifacts/master-mode-reverse/yuv_probe.py`：一条命令判一段 yuv/raw 是
   「常数场」还是「有内容」（判据 `hf<0.35 && std<25`，自动从文件名猜尺寸/格式）。
8. **下一步（等手机，按成本排）**：
   ① 只留 `master_capmode_master` + `master_capmode_config`（去掉 case 相关所有 marker）拍一张，
   用 `yuv_probe` 的同一套判据看 `hf`/`std` —— **历史上从没验证过「33 + 原生 case」有没有像素**；若也没有，卡点在 capmode 33 链路本身，
   不在 extender/case；
   ② 打开 APS dump（`persist.sys.assert.panic=true` + `persist.sys.dump.aps=1`，注意第二个不能写 `true`），
   看 `/sdcard/Android/data/com.oplus.camera/files/dump/` 里的 `IMG_*_role_*.yuv`（进管线的帧）、
   `JPEG/*_finalBitmap_*.yuv`、`JPEG/*_JPEGEncodeIn.yuv`（进编码器的块）—— 用 `yuv_probe.py` 逐层量就能定位
   像素在哪一层消失。⚠️ assert.panic 有让相机 abort 的风险，拍一张立刻关掉并还原。
   ③ 只有证明「帧是好的、编码器拿错缓冲」时才改 case。
9. **设备状态**：本轮**没连手机、没改 marker、没装 APK、没拍照**；设备维持 19:30 收尾状态
   （markers 全删、相机 force-stop、照片格式 JPEG）。下一轮开工先 `adb devices` 确认。

**第五十八轮·续三十（11-11 20:15—20:30）：上机定论 —— capmode 33 在原厂链路上就不出像素，HAL 没给它「主 pipeline」和「混合 RAW 参数」**

手机插上了，按 §3.9.20 §6 的第 1 步做（**只开两个 marker、决策配置一个字节不改**）。详细证据写进
`master-mode.md` §3.9.21，日志留档 `artifacts/master-mode-reverse/exp33_device.log.md`。

1. **做法**：只建 `master_capmode_master` + `master_capmode_config`（不加 `master_proxdr_case` /
   `master_case_cond` / `master_case_hrmaster` / `master_ultrahdr_try` / `master_frames`），
   force-stop 后重启相机，Zeku 切到大师拍一张；随后切回照片模式再拍一张作对照。
2. **大师（33）那张是常数场**：`IMG20261111201638.jpg`，1,534,816 B、3072×4096、
   **均值 208.6 / 标准差 9.9 / `hf` 0.080**、无 hdrgm。日志：
   `captureMode 33, case_algo_name ALGO_HYBRIDRAW_MASTER_MODE, found algo 69/78/45/16/19/84,
   frameNum 12, imageInfos.size 12` —— **链路跑完了，就是没像素**。
3. **照片模式对照正常**：`IMG20261111202104.jpg`，2,124,620 B、4096×3072、均值 91.9 / 标准差 75.7、
   **MPF + hdrgm:1.0 + GainMapMin 齐全**（ProXDR 正常）。
4. **日志把原因指出来了**（两条链路逐项对比）：
   - `fillProcParamParallel  get master pipeline`：33 → **null ×12**；照片模式 → **1 ×8**；
   - `OCamHybridRawV3  hybridrawParseConfigV3  com.oplus.hybrid.raw.param is null`：**只有 33 有**；
   - `APSMemMgr  camApsBufferLockPlanes  imageBuffer is nullptr`：**只有 33 有**；
   - `OCamCfr  doCfrProcess  Wrong Format: 0`：**只有 33 有**；
   - `physicMetadata[0/N] is nullptr`、`convertToOfflineMetadata metaSize is zero`：**两边都有 → 不是区分点**。
   → 33 下 HAL 不给混合 RAW 的参数块、也不给主 pipeline 元数据，混合 RAW 节点的输入 buffer 是空的，
   最后编码器拿到的就是一片常数。
5. **判定**：**「大师翻成 33 → 混合 RAW → ProXDR」在这台机器上是死路**（HAL 侧没有配套，伪造
   `hybrid.raw.param` 比改 tuning 更危险）。手机原厂的大师是 capmode **7**，出片正常但没有 HDR 节点；
   唯一「有真实像素」的混合 RAW 实验是 **capmode 7 + 强行换 case**（16:35，`hf` 2.25），问题只剩色调。
6. **下一轮建议**：回到 capmode 7，先复现 16:35 的白雾，然后只改一件事 ——
   `IPUManager::convertOriginImgFmt` 在 `is_hdr=1` 时会**跳过 HDR2SDR**（§3.9.20 已挖到该分支），
   白雾很可能就是「HDR 数据当 SDR 编码」；让它真的做一次 HDR2SDR 看色调能否回来。
7. **设备收尾**：两个实验 marker 已删（回到 `hp_aps_ev` / `hp_aps_nohqraw` / `hp_aps_nonzl` /
   `livecolor_tmp` / `master_mode` / `native_probe.log` / `natural` / `unlock25mp`）；两张试拍已删
   （DCIM 最新仍是 18:58 那张）；相机 force-stop，前台已回桌面；照片格式 JPEG。
8. **证据留档**：`ab/exp33_stock_case_blank.jpg`、`ab/ctrl_photo_mode_proxdr.jpg`、
   `exp33_device.log.md`。

**第五十八轮·续三十一（11-11 20:32—20:45）：复现白雾 —— 像素是真的，败在色调与编码；裸 P010 可直接解码验证**

按续三十的下一步做（回到 capmode 7）。详细证据写进 `master-mode.md` §3.9.22。

1. **做法**：markers = `master_capmode_master` / `master_capmode_config` / `master_capmode_probe` /
   `master_case_pro` / `master_proxdr_case` / `master_case_hrmaster` / `master_ultrahdr_try`
   （不含 `master_case_cond` / `master_10bit` / `master_frames` / `master_fmt16` / `master_photo_case`）。
   补丁确认生效（**native 日志走 logcat，不在模块日志里**）：
   `master HDR case: … child ALGO_PARAM_OFFLINE_MFNR -> ALGO_PARAM_HYBRIDRAW_MASTER_MODE,
   fbHdr=1 hdrTrans=1 masterCase=0 caseCond=1`、`master case as professional: 33 -> 7`。
2. **链路**：`captureMode 7 / logic cameraId 2 / frameNum 8`，`found algo 69 hybridraw / 45 cfr / 87 fb_hdr_convert …`；
   `hybridraw stage1 output P010`、`rotateP010`、`upScaleProcessP010V3` 都正常跑完；
   然后 **`setExtenderFile() hdrTransformData is NULL`** + **`hwJpegEncodecImpl() jpeg encode fail!`**
   → 整块 P010 落成 `IMG20261111203542.jpg`（**37,748,959 B**）。
3. **把这块裸 P010 解码了**（新能力）：3072×4096，Y 取高 8 位后
   **均值 200.3 / 标准差 13.1 / `hf` 2.79**（正常照片 2.59、空白底图 0.19），92% 像素挤在 192–224。
   → **画面内容是真的**，只是整体亮了两档多、对比度被压平；按 `x^2.2` 去一层 gamma 后均值降到 150、
   `x^3.3` 降到 116，量级正好对应「多套了一层 gamma」。
4. **更本质的问题**：把续十九那张 5.4 MB 白雾拆开，它的增益图（2048×1536）**均值 124.4 / 标准差 6.2**，
   而拍照模式的增益图是 **69.7 / 49.8** → 增益图几乎是平的，`hdr_transform` 没从 HDR 数据里算出真实高光差。
   **就算把底图色调修好，ProXDR 也基本看不出效果。**
5. **设备收尾**：7 个实验 marker 全删（回到原来 8 个）；37.7 MB 裸数据文件已删（DCIM 最新仍是 18:58）；
   相机 force-stop；证据图留在 `ab/exp33b_p010_y_plane.png`、`ab/exp33b_p010_curves.png`。
6. **下一步（都还没做，二选一，要先问 Zeku）**：
   A. 开 APS dump（`persist.sys.assert.panic=true` + `persist.sys.dump.aps=1`）看 node 84 到底有没有产出、
   混合 RAW 的输入帧长什么样 —— ⚠️ assert.panic 可能让相机 abort，拍一张就要关掉；
   B. 写 hook 改 `is_hdr`，让 `IPUManager::convertOriginImgFmt` 真的做一次 HDR2SDR（导出符号
   `IPUManager::mapHdrTransformKeys` 可挂），在 capmode 7 下看白雾是否消失。
7. **本轮的判断**：技术路线已到「色调 + 增益图」这一层，属于 tuning/HAL 范围；是否继续，需要 Zeku 定。
8. **Zeku 的决定（20:47）：到此为止，保留现状。** 大师模式维持「capmode 7、出片正常、没有 ProXDR」，
   不再继续挖 HAL/tuning。下面几条**不要再试**：
   - 大师翻成 capmode **33**（原厂链路就是常数场，见 §3.9.21）；
   - 在 33 或 7 上强行换混合 RAW case 去要 ProXDR（像素能拍到但色调错、增益图是平的，见 §3.9.22）；
   - 帧数/参数组强改（打崩厂商 HAL，见续二十六）。
   要再捡起这条线，先读 §3.9.20–§3.9.22 三节，里面写了为什么每条都走不通。

**第五十九轮（11-07 09:00—11:40）：21mm 主摄解锁方案 B —— 找到请求层开关，照片模式 1x 出 21mm（PoC）**

1. **只读探针先测准**（`hook/wide/Wide21Probe.java` + `cpp/wide21_probe.cpp`，marker `wide21b`/`wide21e`，默认关）：
   - 拍照模式打开 **camera 0（SAT 逻辑相机）**：active 4096×3072、zoom 0.67–20、physicalIds `[2,3,4]`；
     camera 2 是主摄单相机（高像素/哈苏超清在用）；camera 3 超广角；camera 4 长焦。
   - 1x 请求：`CONTROL_ZOOM_RATIO=1.0` + `SCALER_CROP_REGION=Rect(0,0,4096,3072)`（预览和拍照一样）；
     HAL `CaptureResult` 回报的也是 `1.0 / 全幅`。APS tag：`photo_mode / rear_sat / id=0 / zoom=1.0 / focal=24`。
   - 两个实验（marker 开、同场景连拍）：APS tag 的 `mCurFocalLength` 24→21、`mZoomRatio` 1.0→0.875，
     **画面完全不变**（SIFT 对齐 scale=1.0005，210+ inliers），EXIF 也不变 → APS Java tag 不是裁切开关。
   - 原生层：`APSCropUtils::getCropRegion / getInputCropRegion / adjustFrameRatio`、
     `android::setCropStage / doYuvCrop` 在普通 1x 拍照里**一次都没调用**（logcat tag `Wide21Native`）。
   - 结论：1.1429 的裁切在 **HAL/ISP 的 zoom crop** 层，不在应用请求、也不在 APS tag。

2. **请求层开关找到了**：vendor tag `org.quic.camera2.ref.cropsize.DisableZoomCrop`（`0x808c0001`，int32）。
   - 请求里加 1 后，1x 成片与 GCam 21mm **同视野**（SIFT scale 1.0033，47 inliers）；
     取景器截图开/关对比 scale 1.0907 → 预览与成片一起变宽。
   - **限制**：它是「关掉全部 zoom crop」。35mm 档（zoom 1.45）加它后画面宽 1.61×；
     加它后再显式设 `SCALER_CROP_REGION=3584×2688` 会被忽略（与只加 tag 的图 scale=0.9997）。
   - 所以只在 **zoom=1.0** 的请求上加；其他焦段一律不动。

3. **PoC 实现**：`hook/wide/Wide21Crop.java`，marker `files/jiege/wide21p`（默认关）。
   - 预览/拍照请求 build 前：zoom=1.0（未设置也按 1.0）→ `DisableZoomCrop=1`，并开 30 s 的 EXIF 窗口；
     zoom≠1.0 → 清窗口、不碰请求。
   - **EXIF 是原生写的**：`CameraApsExifData` 构造器、`CameraPictureResult.get(EXIF_*)`、
     `OplusExifInterface.buildTag` 这三条 Java 钩子实测都不触发（与 ModelSpoof 注释一致）。
     改在文件字节层原地改：`hook/wide/JpegExifPatcher.java` 解析 JPEG APP1/TIFF（HEIC 走 `Exif\0\0` 扫描），
     `0xA405 FocalLengthIn35mmFilm=21`、`0xA404 DigitalZoomRatio=1/1`，长度不变；
     挂 `FileOutputStream.write` 和 `FormatConverter.writeHardwareBufferToFile`（按 fd 回写变化区间）。

4. **验收（11-32，照片模式）**：
   - 1x（marker 开）：EXIF **5.0 / 21 / 1.0**；与 GCam 21mm 对比 SIFT **1.0039**（16 inliers），
     与上一轮的 21mm 参照对比 **1.0084**（47 inliers）；与同场景 stock 24mm 对比 **1.0931**（131 inliers，
     即宽约 9.3%；按 24/21 应 14.3%，差主要来自参照图自身的裁切/对齐误差）。
   - 对照（marker 关、新进程）：EXIF **24 / 1.1429**，画面与 stock 一致 → **回滚干净**。
   - 证据图：`artifacts/wide21/evidence/`（compare_24_vs_21.jpg、21mm_poc.jpg、24mm_control.jpg、
     gcam_21mm_reference.jpg、preview_21mm.png / preview_24mm.png）。
   - POP 模式同样生效（11:23 的成片 EXIF 21/1.0）。
   - 28/35：代码只在 zoom=1.0 时动作，>1x 的请求与 stock 完全一致；本轮没做 UI 变焦复测
     （相机被并行窗口占用），下一轮补实测。

5. **限制与下一步（重要）**：
   - `DisableZoomCrop` 是「全有全无」，做不出「1.14×=24 / 1.33×=28 / 1.67×=35」的重定基；
     新方案下 1x=21mm，2× 仍是 stock 的 48mm（跳变）。
   - 要完整实现 21/24/28/35 的线性重定基，只能改 **HAL 的 zoom→crop 映射**
     （`/vendor/lib64/libcamxqsatalgo.so` 的 `QSATAlgo*`，或 `[EquivalentFocalLengthIn35mmSAT]` 配置）；
     应用层再叠只会互相打架。
   - HEIC 的 EXIF 改写已写但本轮照片都是 JPEG，未实测。
   - 探针里的实验 marker（wide21c/d/e/f/g/i/j）都保留在 `Wide21Probe` 里，默认关；
     正式 PoC 只用 `wide21p`。

6. **设备状态（11:40）**：所有 `wide21*` marker 已删；相机 force-stop；
   模块设置**镜像**未改（本轮试过直接写 `shared_prefs` 切模式，证实 LSPosed 读的是
   `/data/misc/apexdata/<uuid>/prefs/local.jiege.camera/module_settings.xml`，已还原原文件）；
   APK 已装（含 Wide21Probe/Wide21Crop，均默认关）；本轮测试照留在 DCIM（09:39–11:33 多张），
   待 Zeku 决定是否删除。

**第六十一轮（11-07 22:30—23:15）：21mm 主摄从 PoC 做成模块开关 + 多模式；24/28/35 重定基数据层实测否决**

> 编号说明：本轮是 21mm/广角那条线（任务书写的是「第六十轮」）；「第六十轮」已被同一天的 POP 调节面板窗口先用，
> 为免混淆这里记作**第六十一轮**。任务书见 `artifacts/wide21/prompt-module.md`，结果详见
> `artifacts/wide21/README.md` 第 10 节。

1. **模块开关（B）**：`ModuleSettings.WIDE_21MM_PHOTO = wide_21mm_photo`（默认关；旧的 `wide_21mm`
   语义不同、设置页仍不显示）。设置页「拍摄 → 照片」新增**「广角 1x 用主摄全画幅 21mm」**，
   说明里写明「关闭 = 原厂 24mm」。marker `files/jiege/wide21p` 优先于开关（测试用）。
   开关关且无 marker 时，请求与 EXIF 两个钩子第一行就 return，完全 stock。
2. **三重门控**：开关/marker ＋ **照片模式** ＋ `CONTROL_ZOOM_RATIO == 1.0`。
   `Wide21Crop` 重写：`installModeHook` / `installRequestHook` / EXIF 窗口 `active()` 都先过门控。
3. **模式识别（本轮最大的坑）**：相机**启动时不调** `ModeSwitch.switch`，光靠切换事件判断不到当前模式
   （第一次实测：照片模式 1x 完全没反应）。改成三个信号：
   ① `ModeSwitch.switch(from,to,caller)`（用户切换 + 启动后切到上次模式那一次）；
   ② 启动后第一次 `CaptureRequest.Builder.build` 时同步读相机自己存的模式
   `pref_camera_mode_key`（MMKV 实测值 `common`；读在相机线程、失败只导致「不生效」不会卡相机）；
   ③ APS 请求 tag 的 `mCaptureMode`（`photo_mode`→`common`、`retro_camera_mode`→`retroCamera`…）兜底。
   实测日志：`mode -> common (prefs, photo: 21mm gate open)`、`mode -> retroCamera (switch, 21mm off)`。
4. **1x 验收（新拍）**：EXIF **5.0 / 21 / 1.0000**；与 stock 24mm 同机位 SIFT 视野宽 **9.3%**
   （scale 0.9153，与第五十九轮 GCam 对齐时的 9.3% 一致）；取景器截图对比 **9.2%**（0.9158）→ 预览成片同源；
   关 marker 对照 **24 / 1.1429**。
5. **多模式实测（Zeku 操作，marker 开）**：
   - 2× → EXIF **48 / 2.2913**、3× → **72**：>1x 完全没被改；
   - 哈苏超清 50MP（6144×8192 HEIC）→ **24 / 1.1429**；人像（3072×4096 HEIC）→ **24 / 1.1429**；
   - 视频正常录制（`VID20261107230207.mp4`）；POP → **24 / 1.1429**；全程 0 崩溃。
   - 日志里模式切换依次 `common → highPixel → gr → portrait → common → commonVideo → retroCamera`，每次都能正确开/关 21mm 门控。
6. **24/28/35 重定基（C）：数据层两条路都不行，已实测否决**
   - ① `[EquivalentFocalLengthIn35mmSAT]` 按 21/24 缩放（Range[1] 19.25→21、Range[2] 21→56.875），
     `artifacts/wide21/rebase.sh on` 用 bind mount 挂到 `/odm/etc/camera/CameraHWConfiguration.config`
     （全局命名空间、chcon vendor_configs_file、不动 /odm 原文件）→ 1x 成片 EXIF 仍 **24 / 1.1429**，
     与 stock 同机位 scale **1.0013**（视野一模一样）。
   - ② 再把 `[FovAngleInfo]` 主摄 73°/58° 改成 78.7°/62.5° 一起挂 → 仍无变化（scale 1.0007）。
   - 结论：这两张表只是「显示焦距/视场角」元数据，不决定 ISP 裁切。1.1429 的基础裁切在
     `/vendor/lib64/libcamxqsatalgo.so`（`QSATAlgo*` 导出符号齐全，日志有
     `currentAppZoom / cameraBaseFov / totalRequiredCrop` 的计算），但参数是 C 结构体、没有文档，
     按任务书「没有稳定钩点就停」不硬叠。**应用侧 `Wide21Rebase`（焦段列表改 1(21)/1.1429(24)/
     1.3333(28)/1.6667(35)）已写好并装进 APK，默认关（marker `wide21r`），等 HAL 那半有解再启用。**
   - 回滚：`./rebase.sh off`（umount + 删副本 + force-stop 相机）；已确认回原厂表。
7. **工具（新增）**：`artifacts/wide21/` 下 `rebase.sh`、`rebase_config.py`、`fov_compare.py`
   （SIFT 量视野）、`exif_check.py`（JPEG/HEIC 读 EXIF）、`check_shots.py`（最近 N 张一次性对 EXIF）、
   `wide-log.sh`（抓 Wide21* 日志）。
   **坑**：`adb exec-out "su -c 'cat 大文件'"` 会被截断（实测约 2.9 MB），拉照片要用 `adb pull`。
8. **模块开关本身实测通过**：设置页打开后镜像 `wide_21mm_photo=true`、日志
   `installed, setting=true marker=off`，照片模式 1x 成片 EXIF **5.0/21/1.0000**（`IMG20261107231355.jpg`）。
9. **HEIC 限制（未解决）**：照片格式切成 HEIC 后，照片模式 1x 的 HEIC 成片 EXIF 仍是 **24/1.1429**
   （`IMG20261107231624.heic` / `IMG20261107232106.heic`）。查过：人像/哈苏超清的 HEIC 走
   `com.oplus.media.OplusHeifWriter.processPrimaryImage(px, 裸TIFF, fd)`，已按这个签名加钩子且安装成功
   （`heic writer hook installed`），但照片模式拍 HEIC 时该钩子**一次都没被调用**；
   `FileOutputStream.write` 那条只改到了别的东西。判断照片模式的 HEIC 是 native 编码器直接写 fd，
   本轮时间不够没继续挖。**画面已核对**：HEIC（23:21）与已验证 21mm 的 JPEG（23:13）同机位 SIFT
   **scale 0.9993 / 809 inliers** → **画面确实是 21mm，只有 EXIF 标签写 24mm/1.1429**。
   **影响面**：只有「照片格式=HEIC」时标签错（画面对），相册读 EXIF 会显示 24mm；JPEG 完全正常；
   人像/哈苏超清的 HEIC 在门控之外，本来就不该改。
10. **当天 00:0x 发现的回归（重要，功能已关）**：Zeku 反馈成片 EXIF 写 21 但画面比取景框窄。
   实测：同一机位同场景，`marker 开` 与 `marker 关` 两张成片 **scale 1.0032（视野一样）**，
   而「取景器 vs 同一时刻成片」= **1.1371**（取景器 21mm、成片 24mm）；
   探针显示 `STILL build zoom=1.0 crop=全幅` + `DisableZoomCrop=1`、我们日志也有 `tag applied to STILL request`。
   22:43 同样的 A/B 是 **0.9153**（当时成片确实宽 9.3%）。最可疑：亮度/场景让 HAL 换了 sensor mode 或
   snapshot 路径，那条不吃 DisableZoomCrop（夜里只测了暗场景，样本不够，需要白天亮场景复测）。
   **在这个状态下会「标签 21 / 画面 24」，所以功能和 marker 全部关掉**，相机回原厂 24mm。
   另外「卡」：① 23:39—23:51 几版里的「拍完扫相册改 EXIF」后台线程（每 0.7 s 扫 DCIM）已删除；
   ② 设备温度实测 **79 °C**，连续测试两小时后热降频也是卡的主因。
11. **设备状态**：marker `wide21p`/`wide21z` 已删；HAL 表已 umount 回原厂；相机 force-stop；
   **模块开关 `wide_21mm_photo` 留在「开」**（Zeku 测完没关，这就是他要的效果）；
   POP 窗口遗留的 `pop_adjust_probe`/`pop_adjust_cmd` 已按上一节要求删除；
   本轮测试照留在 DCIM（22:40—23:02 十余张 + 一段视频），待 Zeku 决定是否删。

**第六十一轮补3（11-09 12:0x—12:30）：相机卡顿定位并修好（主线程被 Settings 锁憋死）**

Zeku 报：预览很久才出画、点什么都慢；**把整个模块关掉就流畅**。实测复现并定位：

1. **量化（模块开 vs 关）**：
   - 相机进程 CPU：**181 % → 52 %**；
   - UI 帧：`dumpsys gfxinfo` **2 帧 / 50 分位 4950 ms → 11 帧 / 18 ms**（模块开时界面基本冻死）；
   - 快门→落盘：**4.2–6.6 s → 0.74–0.83 s**。
2. **定位手段**：`su -c 'debuggerd -b <pid>'` 抓全线程栈。主线程与 `CameraUnitCallb` 都卡在
   `art::Monitor::Lock` → `local.jiege.hook.common.Settings.get+80`（monitorenter），
   调用者是 `VideoFilterHighSpec.enabled()`（在某个高频钩子的 after-hook 里）。
3. **根因**：`Settings.get/getInt/getString` 都是 `synchronized`，而**每次取设置都会
   `XSharedPreferences.hasFileChanged()` + 必要时 `reload()`（读文件 + 解析 XML）**。
   相机里几十个钩子（每帧/每请求）都在调它 → UI 线程排队等这把类锁，一帧几秒。
4. **修法（三处，全部只减开销、不改功能语义）**：
   - `Settings`：镜像文件**最多 1 秒重读一次**，热路径只做一次 map 查询（设置改动 1 秒内生效）；
     另加 `mirror reloaded xN` 日志便于以后确认。
   - `Wide21Probe`（只读探针）：**只有 marker `wide21b` 存在时才安装钩子**；以前它无条件挂
     `CaptureRequest.Builder.set` 和 `CaptureResult.get`，等于每个请求键/每个结果读取都过一遍。
   - `PopAdjustPreview`（POP 调节面板，`gl.o.y0` **每帧**）：Class/Field 只在安装时解析一次、
     OFF marker 改成每秒查一次；以前每帧 `Class.forName` + 4 次 `getDeclaredField`。
5. **修后复测**：UI **67 帧 / 5 ms**；CPU **97 %**（模块关 52 %，余下是各功能自身的工作量）；
   快门 **0.87–1.31 s**；启动→取景器出画 **2.55 s**（模块关 3.94 s，噪声内）。
6. **A/B 脚手架（保留）**：`files/jiege/no_*` marker 可以按组跳过安装（`no_probe` / `no_crop` /
   `no_rebase` / `no_popadjust` / `no_native` / `no_natural` / `no_pop_rest` / `no_live` / `no_ui` /
   `no_hp`），`module_off` 仍是整模块关闭。工具：`artifacts/wide21/measure_shutter.py`、
   `measure_preview.py`、`measure_fps.sh`。
7. **教训**：`Settings.get` 这种「全局 synchronized + 每次 IO」的工具方法，**绝不能出现在每帧/每请求
   的钩子里**；以后新写的钩子只在变化时取设置，或者用这里的一次/秒缓存。

**第五十八轮·续三十二（11-11 21:10，答疑）：关于「解密 `oplus_camera_config` 再补特性」这条路**

1. **大师模式解锁用的就是「补特性」，但没改盘上文件**：hook SDK 的
   `UpdateHelper.getValidConfigData`，在**已解密**的 JSON 里追加两条 vendor tag
   （`com.oplus.feature.master.mode.version=2.0`、`com.oplus.feature.master.hq.raw.support=1`），
   再交回相机。OP Camera PRO 用的是同一处。盘上 `/odm/etc/camera/config/oplus_camera_config`
   一直是密文原样，没挂载、没回写。
2. **为什么不按「解密文件再写回去」做**：文件是 `01 01` 密文（`libOplusSecurity.so::decode`），
   改它要解→改→加密回写，还得挂 `/odm`，写坏有开不了机的风险；运行时注入可开关、可回滚、
   升级不怕，效果等价（相机读到的就是同一张特性表）。
3. **边界（重要）**：「补特性」只打开大师入口 / 标题 / 影调 UI，**补不出 ProXDR 增益图**。
   续十五～三十一已定论：X10 的大师是独立 `capmode 33` + `master` 配置节，lafa 两样都没有；
   两边特性表 HDR 差异为 0；硬切 33 后 HAL 报 `master pipeline null`、出常数场。
4. **大师 64³ LMT 不用补**：lafa `/odm` 自带，我们只是修了预览发白（重烘表 `58dc0487…`）。
5. **状态未变**：marker 只剩 `master_mode`；大师维持 capmode 7、无 ProXDR；相机未启动。

**第五十八轮·续三十三（11-11 21:55，可行性评估）：一加 15 的 ROM 值不值得搞——同平台参照物，但先验证「它的大师是不是 HDR 大师」**

1. **为什么它比 X10 有参考价值**：同 SoC（第五代骁龙 8 至尊版 / SM8850）、同代系统（ColorOS 16）、
   主摄同源（1+15 为 LYT-700 1/1.56"，lafa 为 IMX906 1/1.56"，业内普遍视为同一颗）；
   1+15 官网参数把「大师」列在后置拍摄模式里 → 大师模式不绑哈苏标，是 OPPO 的软件能力。
2. **新证据（离线翻 lafa 自己的 HAL）**：`artifacts/libAlgoInterface_lafa.so` 里已有
   `ApsCapDecisionRearMaster24624`、`…2462415updatePipelines`、`…2462432addMasterModeUhdrCommonPipelines`，
   而 lafa 的 `lib_sat` 日志自报 `Branch:Dev_24624` —— 即**本机项目分支的 master 管线代码本来就在**；
   `preview_decision_config` 里也有 `APS_CAPMODE_MASTER` / `ALGO_HYBRIDRAW_MASTER_MODE` 的条件。
   → 修正旧结论：lafa 不是「没有大师管线」，而是「管线没被选中 / 输入没给」。
3. **关键细节**：`CameraConfigHelper.isSupportMasterModeV1()` 在 lafa 与 X10 的 SDK 里都是
   **只有版本 == 1.1 或 2.1 才为 true**（V20 = 版本 < 2.0，V21 = 版本 == 2.1）。
   我们一直填 2.0 → App 永远报 `professional`(7)，只能靠 `MasterCapModeForce` 强改。
   2.1 是更接近原生的入口，还会多开 `isSupportMasterModeV21()` 的几处分支
   （`ApsProcessor.updateUpscaleSize` / `HighPixelMode` / `AISceneryMode`）；值得先做 10 分钟实验。
4. **风险**：一加的大师模式历史上偏「色彩优先」，普通模式 HDR 反而更好；1+15 的大师不一定带 ProXDR。
   先验证再投入，别假设「有大师 = 有增益图」。
5. **下一步**：① 手机插线后把 `master.mode.version` 改 2.1 实测（本轮 `adb devices` 为空）；
   ② 1+15 全量 OTA（`payload.bin`）离线解，只看 `/odm/etc/camera/config/`、`/odm/lib64/` 六个库、
   SDK jar、相机 APK、`build.prop`；③ 先回答两个问题：它是不是 33 + 混合 RAW + `hdrgm`，
   以及 `ApsCapDecisionRearMaster` 被选中的条件是什么。
6. **红线**：不要整包拷 1+15 的 HAL 库；先离线 diff、只补最小项。上次 33 的实验已崩过 HAL，
   教训是不要伪造 HAL 元数据。
7. **设备**：本轮未连接手机，未改任何 marker / 配置 / 文件，纯离线分析。

**第五十八轮·续三十四（11-11 22:02—22:20）：2.1 上机——App 自然报大师（33），但快门被 App 自己拦下**

1. **设置**：建 marker `master_mode_v21` + `master_capmode_probe`，重启相机。
   日志链路：`installed, version=2.1` → `CameraConfig com.oplus.feature.master.mode.version = 2.1`
   → `isSupportMasterModeV1: true` → 进「大师」后 `getApsModeName: professional_mode -> master`。
   **不用 `MasterCapModeForce` 外挂，App 自己就报 33 了**——这是本轮最实的一条。
2. **会话**：`capture_mode: master`、`is_aps_parallel_mode:1`、`mbPreviewHdrTransformEnable:true`，
   但 `ultra_hdr_enable:0`、`10bits_enable:0`。
3. **按快门无效（22:05:05）**：不是没反应，是 App 主动返回：
   `OCAM_HSProfessionalCapMode: onCameraShutterButtonClick, return`。
   反编译定位 `um.n.Gf(I)Z`（`HSProfessionalCapMode.onCameraShutterButtonClick`）：
   `if (Ce() && !wp.c.m()) { log; return true; }`；`Ce()` = `super.Ce()` + `i9.q.b(activity)` 的
   Long 值 + `E1()`（同来源的布尔）+ `Jc()`。`wp.c` 是 TalkBack 那一组。
   **`Ce()` 读的到底是哪个配置键还没定**，这是 1+15 ROM 对比的第一目标。
4. **一次退出崩溃（22:12:57）**：`Process 28603 exited due to signal 4`，
   breakpad `sig=11`，栈停在 `AlgoInterface::uninit`；无成片。怀疑是僵住的 master 会话没清干净，
   稳定性明显比 2.0 差。
5. **别误读**：22:12 那几条 `get master pipeline: 1` 是 photo/portrait 的 bokeh master，
   **不是**大师模式；大师模式这次根本没拍成，所以「2.1 修好了 HAL 管线」不成立。
6. **回滚（22:19）**：删 `master_mode_v21` / `master_capmode_probe`，重启后
   `installed, version=2.0` → `CameraConfig ... = 2.0`；相机正常，已 `force-stop`。
   marker 只剩原有的 `master_mode` + `hp_aps_*`；测试照片 0 张。
7. **证据**：`artifacts/master-mode-reverse/v21_test_20261111.md`（含快门拦截与崩溃原文）。
8. **下一步**：① 等 1+15 全量 OTA，离线先查 `Ce()` / `isSupportMasterModeV21` 的配套条件；
   ② 在拿到 ROM 前不要再开 2.1 上机（会拦快门 + 退出崩）。

**第五十八轮·续三十五（11-11 22:30—23:05）：一加 15 ROM 解包 + 大师三段上机——App 能请求，HAL 直接 abort**

Zeku 提供 `PLK110_17.0.1.201.zip`（9.58 GB，payload，ColorOS 16 / Android 16，项目号 **24831**）。
详细配置与证据放 `artifacts/plk110/`（README + 四份配置 + tombstone_17 摘录）。

1. **解包**：`tools/rom/payload_tool.py` 抽 `odm`（3.0 GB）/ `product` / `system_ext` / `system` /
   `my_product`；`erofs-utils` 1.9.1 用 `apt-get download` + `dpkg-deb -x` 装到本地（`LD_LIBRARY_PATH`）；
   五份加密配置用 `tools/rom/oplus_decrypt.py` + 1+15 的 `libOplusSecurity.so`（同样 0x1280）解开。
   相机 APK 和 `com.oplus.camera.unit.sdk.jar` 这次没找到（product/system_ext/system 都没有），
   **可能在 `my_stock`（4.7 GB）**，下次再解。
2. **关键差异（配置层）**：
   - 1+15 的 master 版本也是 **2.0**；差的是 `com.oplus.master.mode.aps.parallel.support = 1`
     （lafa = 0），另有 `feature.master.mode.sat.support`（lafa 0）、
     `master.mode.disable.fallback.support`、`camera.master.captureparam.version`、
     `camera.master.preset.function.flags`、滤镜表/水印/实况大师等共 10 条。
   - 1+15 的 `algo_switch_config` 有 **2 份 `"mode":"master"`**（拍照 + 预览），lafa 0 份。
     1+15 的 master 拍照算法白名单与 lafa `professional` **完全一致**；预览一个用
     `preview_default`、一个用 `preview_rectify`。
   - 两边 `libAlgoInterface` / `libAlgoProcess` 体积几乎相同（78.9 vs 79.3 MB、7.33 vs 7.28 MB）；
     lafa 的库里也带 `ApsCapDecisionRearMaster24831`（1+15 项目号）那一套。
3. **实验 A（2.0 + 五条 1+15 tag）**：App **自然报 `master`(33)**，会话 `capture_mode: master`、
   `is_aps_parallel_mode:1`，**不需要 2.1、也不需要外挂**。这是本轮最实的进展。
   但快门仍被 App 拦：`HSProfessionalCapMode: onCameraShutterButtonClick, return`。
4. **实验 B（marker `master_shutter_bypass`）**：只在 `um.n.Gf()` 调用的第一次 `Ce()` 上答假
   （ThreadLocal 限定，不影响其它调用）。放行成功，但 `AlgoSwitchConfig: getPreviewConfig,
   preview config is null`——lafa 没有 master 配置节，拍照不启动。
5. **实验 C（运行时注入 1+15 的 master 拍照/预览节）**：请求到达 HAL，
   **相机 provider SIGABRT**：`camera.oemlayer.v2.so::NodeBase::ForwardDeterminConfigInfo`
   → `OsUtils::RaiseSignalAbort`；`tombstone_17`，相机 app 被杀、provider 重启，无成片。
   → **结论：App 层能走到「发大师拍照请求」，但 lafa 的 HAL 没有对应 deterministic config /
   master pipeline；硬请求会 abort。补 tag / 补配置节到此为止，不是 App 层能解决的。**
6. **代码**：`MasterModeUnlock` 新增 `TAGS_15`（五条，marker `master_tags_15`）、
   `patchAlgoSwitch`（master 拍照/预览节，同一 marker）、`master_shutter_bypass` 的 Gf/Ce 钩子；
   **全部 marker 门控，默认不动作**。APK 已安装，device 上 marker 全部删除。
7. **设备状态（23:04）**：marker 只剩 `master_mode` + `hp_aps_*`；
   相机 `COLD` 重启后 `installed, version=2.0` → `patched 2 vendor tags` → `CameraConfig = 2.0`；
   预览正常、HAL alive（`vendor.qti.camera.provider-service_64` 9836）、相机已 `force-stop`；
   本轮 0 张测试照片。
8. **下一步（只做离线，不动 HAL）**：① 解 `my_stock` 找 1+15 的相机 APK / SDK，确认它
   `ApsDataConvert` 与 `HSProfessionalCapMode` 的版本差异；② 对比两边 `camera.oemlayer.v2.so`
   里 master deterministic config 是数据驱动还是写死；③ 若写死，本项目到此为止（换 HAL 风险过高）。

**第五十八轮·续三十六（11-11 23:07—23:29）：HAL 对比 + SAT 配置实验——会话第一次进「SAT + master」，但 App 不稳**

详细记录与文件：`artifacts/halcompare/README.md`。

1. **HAL 对比**（lafa `camera.oemlayer.v2.so` 2,993,872 B / 1+15 3,043,024 B，同代）：
   两边都有 `ForwardDeterminConfigInfo` 与字符串 `com.oplus.aps.sat.snapshot.master.pipeline`；
   都没有 `master.mode` / `aps.parallel` 字符串；调参 XML 两边都没有 master 段；
   `CameraHWConfiguration.config` 两边都有 `master = 50; 3200 #1X professional Mode`。
   → **HAL 里看不到「master 专属代码块」**，差异更像在配置/请求组合。
2. **找到数据层的真差异**：`camera_unit_config` 里
   - 1+15 的 `mode_type_list.rear_sat` **有 `professional_mode`**，lafa 没有；
   - 1+15 的 `professional_case` 走 **`rear_sat`**（capture_meta / raw16_output / raw_output /
     capture_raw_dol / preview_in_preview），lafa 的 professional 全走 `var_camera`（单摄）；
   - `professional_hqraw_case` 同样一边 SAT、一边单摄。
3. **实验（已回滚）**：把 lafa 的 `camera_unit_config` 改成「professional_mode 挂 rear_sat +
   1+15 的 professional_case」+ `master_tags_15`，mount 到 `/odm/etc/camera/config/camera_unit_config`。
   结果：会话 **`mCameraType='rear_sat'`**（之前 `rear_main`）、`capture_mode: master`、
   `is_aps_parallel_mode:1`，预览算法表变成 `raw2yuv/super_raw/hdr_transform/mfnr` 那一套。
   **第一次让 lafa 走进「SAT + master」组合。**
   但 App 随后不稳：23:25 `am_proc_died reason=4`、23:27 `reason=2`；**没有新的 HAL tombstone**，
   也没有 master 成片，快门测试无效。
4. **旧结论修正**：23:01 那次 SIGABRT 是「var_camera 的 professional + 强塞 master 算法节」
   这个组合触发的；**SAT 组合下 HAL 没有再 abort**。所以 SAT 方向有戏，但 App 层还有东西没配齐。
5. **回滚（23:27）**：umount、删 `master_tags_15` / `master_shutter_bypass` / `master_capmode_probe`；
   stock `camera_unit_config` 19,272 B；2.0 基线、预览正常、相机 force-stop。
   设备上 marker 只剩 `master_mode` + `hp_aps_*`；23:04—23:27 的试拍（含 Zeku 自己的）未删。
6. **下一步（受控窗口，别再随手开 UI）**：① 重做 SAT 实验，只观察会话稳定性；
   ② 抓 App 崩溃栈（`am_crash` / breakpad dmp），确认缺的是 algo 配置还是 HAL 元数据；
   ③ SAT 下再试一次 `algo_switch_config` 的 master 节（上次 abort 是 var_camera 组合）；
   ④ 稳定后再按快门，看 `get master pipeline` 与成片 `hdrgm`。
7. **代码**：`MasterModeUnlock` 的 `TAGS_15`、`patchAlgoSwitch`、`master_shutter_bypass` 都还在，
   但**全部 marker 门控、设备上 marker 已删**；`lafa_unit_master_sat.json` 留在
   `artifacts/halcompare/`，下次可直接复用。

**第五十八轮·续三十七（11-12 16:07—16:25，离线）：找到一加 15 的相机 APK/SDK；feature 表差异补齐**

手机未连（`adb devices` 空），本轮只做离线。记录在 `artifacts/halcompare/README.md` §5–6。

1. **1+15 相机 APK / SDK 找到**：在 `my_product` 的
   `product_overlay/framework/com.oplus.camera.unit.sdk.jar`（5,353,636 B）和
   `app/OplusCamera/OplusCamera.apk`（36 个 dex）；`my_stock`（4.76 GB）里没有相机，只有提示音。
2. **SDK 对比**：1+15 的 `isSupportMasterModeV1()` 与 lafa **逻辑完全一样**
   （版本 1.1 / 2.1 才 true）；它 master 2.0 能走 33 是靠 `aps.parallel.support=1`
   让 `ApsDataConvert` 走并行分支。
3. **快门门对比**：1+15 的 `HSProfessionalCapMode.Df(I)` 与 lafa 的 `Gf(I)` **结构相同**：
   `if (ze() && !talkback) return true;`。所以不是 1+15 没有这道门，是它的 `ze()` 为假；
   lafa 上 `ze()`（la 版叫 `Ce()`）为真——根因还是状态/配置差异，不是代码版本。
4. **feature protobuf 差异**（`tools/feature_config.py` 解析，stock lafa / POP lafa / 1+15 三份对比）：
   - `professional_mode` / camera_type **0（common）**：1+15 多
     `com.oplus.camera.feature.capture_defer`、`com.oplus.camera.feature.live_photo`；
   - `professional_mode` / camera_type **49**：1+15 多 `com.oplus.camera.feature.hdr_all_route`；
   - 其余 professional 桶一致；lafa 的 86/87 与 1+15 的 89/90 是同一组 feature 的不同编号。
   `capture_defer` 是「延迟拍照」，很可能就是 master/SAT 链路缺的那块。
5. **已生成 `artifacts/halcompare/feature_prof_extra.protobuf`**：以 POP 版为底
   （保留 retro），给 professional/common 补 `capture_defer` + `live_photo`，给 ctype 49 补
   `hdr_all_route`；池子没动（三个字符串本来就在 pool，索引 88 / 229 / 103）。
6. **已写 `artifacts/halcompare/sat_test.sh`**：一键 `apply` / `cleanup`，默认
   `master_hdr_off`（关掉我们自己的预览 HDR 强制钩子，隔离变量），`--features` 加 feature 文件，
   `--bypass` 才开快门放行；自动抓 events/exitinfo/camera 日志到 `logs/<时间>/`。
7. **下次上机顺序**：① 纯 SAT config + tags（HDR 钩子关）观察稳定性；
   ② 加 `--features`；③ 加 `--bypass` 按快门；④ 任何一步死掉立刻 cleanup 留日志。
8. **设备状态**：本轮未连手机、未改任何设备文件；上一轮回滚后的基线未动。

**第五十八轮·续三十八（11-12 16:25—16:40，上机）：lafa 第一次拍出「大师」成片（capMode 33）**

证据：`artifacts/halcompare/README.md` §7–9、`artifacts/halcompare/logs/20261112-163104_success/`、
成片 `artifacts/halcompare/master_sat_163104.jpg`（4096×3072，2.67 MB，画面正常）。

1. **成功配置**（`sat_test.sh apply --bypass` 的等价状态）：
   - `camera_unit_config` = `lafa_unit_master_sat.json`（`professional_mode` 挂 `rear_sat`，
     `professional_case` 用 1+15 的 SAT 组合）；
   - `master_tags_15`（parallel/sat/fallback/captureparam/preset 5 条）；
   - `master_hdr_off`（关掉我们自己的预览 HDR 强制钩子，这是稳定性关键）；
   - `master_shutter_bypass`（只在 `Gf()` 内第一次 `Ce()` 答假，放行快门）。
2. **日志证明**：`capture_mode, master`、`sat_open, 1`、`ui_name_is_master, 1`、
   `doProcessImages: captureMode: 33, frameNum: 1`、`found algo: 78/45/16/19/84`。
   **第一次以 APS_CAPMODE_MASTER(33) 真正出片**；此前 2.1 只到「App 报 33」就崩。
3. **实况**：再叠 `feature_prof_extra.protobuf`（professional/common 补 `capture_defer`+`live_photo`，
   ctype49 补 `hdr_all_route`）后，大师下 `livephoto_enable, 1`，成片 9.5 MB（带视频轨）。
4. **ProXDR 仍未成功**：
   - `master_ultrahdr_try`：请求参数变成 `ultra_hdr_enable, 1`，但 JPEG 无 `hdrgm`/GainMap；
   - `master_proxdr_try`：决策仍只有 `hdr_transform`，没有 `fb_hdr_convert`（87），无增益图；
   - `isUhdr10BitEnable capMode=33 -> 1` 出现过，但 native 不写 GainMap。
   → **缺的是 native 决策/编码那一步，不是 App 开关；与之前的结论一致，只是现在链路已经走到
   master 出片，ProXDR 是唯一剩下的缺口。**
5. **稳定性**：关掉 HDR 强制钩子后，SAT master 预览 45 秒+ 稳定；拍照成功、App 未崩。
   之前 23:25/23:27 的 instability 很可能就是 HDR 强制钩子与 SAT 冲突。
6. **收尾（16:40）**：`sat_test.sh cleanup` + 手动删 `master_ultrahdr_try` / `master_proxdr_try`；
   POP 三件套用 `su -M sh /data/adb/modules/lafa_look/bin/pop.sh` 恢复
   （unit 19,272 B / feature 67,119 B，49 层）；相机回到 2.0 基线、预览正常、已 force-stop。
   4 张试验片与日志留在 `artifacts/halcompare/`，未删。
7. **下一步（二选一）**：
   - **A（可用优先）**：把 SAT master 做进 root 模块（开机挂 `lafa_unit_master_sat.json` + feature
     文件 + 建 `master_tags_15`/`master_hdr_off`/`master_shutter_bypass`），让大师模式日常可用
     （无 ProXDR）；需要先跑一段时间稳定性。
   - **B（继续攻 ProXDR）**：从 native 决策表/`fb_hdr_convert` 入手，让 master 决策带上 87；
     之前在 professional 上试过，现在 SAT 链路已通，值得在 SAT 上重试一次。

**第五十八轮·续三十九（11-12 16:45—16:55，上机）：补 87 条件仍然出不了 ProXDR——原厂大师本来就不跑它**

详细记录：`artifacts/halcompare/README.md` §10–11。

1. **决策表事实**（三份原厂配置对比）：`SINGLE_ALGO_FB_HDR_CONVERT`（87）的 `captureMode`
   白名单里，lafa / X10 / 1+15 **都没有** `APS_CAPMODE_MASTER` 或 `PROFESSIONAL`；
   84 `HDR_TRANSFROM` 反而有 MASTER/PROFESSIONAL。
   → **原厂大师模式从设计上就不跑 `fb_hdr_convert`，不是我们少开关。**
2. **新增原生补丁**（marker `master_hdr87`，默认关）：在解密后的 `preview_decision_config` 里
   只给 87 的条件加一条 `"eq10":["captureMode","APS_CAPMODE_MASTER"]`，其它不动。
   `natural/dump` 验证补丁确实写进去了（87 条件里能看到 `eq10`；dump 留档
   `logs/20261112-hdr87/dec_2_patched.bin`）。
3. **上机结果**：SAT master + tags + hdr_off + bypass + ultrahdr_try + hdr87 + feature 文件。
   - 能出片：`master_hdr87_165217.jpg` / `165335.jpg`，4096×3072、1.8 MB；
   - **仍无 `hdrgm` / MPF / GainMapMin**；
   - 拍照后 APS 报 `APS_UNINIT_TIMEOUT`（原生链路不接受这个组合）。
   → 结论：加 87 条件不足以让 master 产出增益图；原生编码链路没给 master 留这条路。
4. **建议到此为止**：大师模式本体已经可用（SDR，续三十八）；ProXDR 属于照片模式，
   普通拍照本来就能出。继续硬改原生决策收益低、风险高（会 APS 超时/崩相机）。
5. **代码**：`natural_mode.cpp` 新增 `patchMasterFbHdr`（marker `master_hdr87`），
   `hookDecryptBuff` 里调用；全部 marker 门控、默认不动作。APK 已装，marker 已删。
6. **收尾（16:55）**：`sat_test.sh cleanup`、删 `master_hdr87`/`master_ultrahdr_try`/
   `master_proxdr_try`/`natural/dump`；POP 用 `su -M sh pop.sh` 恢复 49 层；
   相机 2.0 基线（2 条 tag）、预览正常、已 force-stop；测试片与日志留在 `artifacts/halcompare/`。

**第五十八轮·续四十（11-12 17:05—17:12，修复）：大师预览偏色——POP 的 basictone 整目录挂载盖掉了 master LMT**

Zeku 反馈：大师模式预览框色彩不对。查下来不是大师坏了，是**挂载顺序**。

1. **根因**：`pop.sh` 把 `/data/adb/pop/basictone` 整个目录 bind 到 `/odm/etc/camera/basictone`，
   而 `master_lmt.sh` 是在这个目录**下面按文件** bind 6 张 64³ 表（`lmt/LMTLut0..5`）。
   目录挂载一上来，就把下面的文件挂载全盖住 → 大师表退回原厂 `ad7cd9e7…` → 预览发白/偏色。
   今天为了收尾多次手动跑了 `pop.sh`，所以必现。
2. **修复**：
   - 重新 `su -M sh master_lmt.sh on`，6 张表 md5 回到 `58dc0487…`（重烘显示表）；
   - `module/lafa_look/bin/pop.sh` 末尾新增：只要相机侧 `files/jiege/master_mode` 还在，
     POP 挂完后自动再跑一次 `master_lmt.sh on`；已推到设备
     `/data/adb/modules/lafa_look/bin/pop.sh`（755）。
3. **验证**：重跑 `pop.sh` 后 `md5sum /odm/etc/camera/basictone/lmt/LMTLut0` 仍是 `58dc0487…`；
   相机重启进大师，预览正常（截图 `artifacts/halcompare/master_preview_fixed.jpg`）。
4. **注意**：`pop.sh` 的 `drop()` 每次只卸 4 层，多次手动运行会叠挂（今天 49→77 层）。
   重启清零；日常只开机跑一次，不受影响。
5. **设备状态（17:12）**：相机 force-stop；master_mode 标记在；大师表 `58dc0487…`；
   POP 配置在位；2.0 基线。

**第五十八轮·续四十一（11-12 17:20，交接）：写「SAT 大师 + 大师实况默认开启」任务书**

Zeku 决定：不做模块开关，默认开启；把 SAT 大师 + feature 补丁 + 大师实况一起做。
任务书写在 **`artifacts/master-mode-reverse/prompt-master-sat-live.md`**，新窗口从它开始。

要点：
1. **Root 模块**：新增 `payload/master_sat/`（`lafa_unit_master_sat.json` + `feature_prof_extra.protobuf`）
   和 `bin/master_sat.sh`；在 `pop.sh` / `hp.sh` 之后、`master_lmt` 之前挂载；
   `pop.sh` 末尾（master_lmt 修复之后）与 `service.sh` 都要调用，防止 POP 重挂时被清掉。
2. **App 侧**（`MasterModeUnlock`）：TAGS_15 常开、`patchAlgoSwitch` 常开、快门放行常开；
   `hdrForce()` 改为**只认 `master_hdr_force` marker**（默认不再由 `master_mode` 打开）。
   版本仍 2.0。
3. **实况**：feature 文件已带 `live_photo` + `capture_defer`；验证大师顶部出现实况、
   成片 9–10 MB、相册能播。
4. **最大风险**：64³ 重烘表是在「预览 HDR 强制」开着时标定的；新默认关掉 HDR 强制后，
   必须重新核大师预览颜色（判据见任务书 §5.C）；超差就停，不要上线。
5. **红线**：ProXDR / `fb_hdr_convert` / `master_hdr87` / 换 HAL 全部不碰；
   三份原厂配置一致证明大师本来就不跑 87。
6. **设备状态（17:20）**：相机 force-stop；master_mode 在；master LMT `58dc0487…`；
   POP 在位（pop.sh 末尾已有自动重挂 master_lmt 的修复）；无实验 marker；2.0 基线。
   新窗口按任务书 §4 改代码、§5 验证、§6 回滚、§8 交接。

**第五十八轮·续四十二（11-12 17:21—18:30，实施）：SAT 大师 + 大师实况做成开机默认（无开关）**

任务书：`artifacts/master-mode-reverse/prompt-master-sat-live.md`。Zeku 要求默认开启、不做模块设置开关。
证据目录：`artifacts/master-sat-live/`（截图、成片拆分、对比图、测量脚本输出）。

1. **Root 模块**
   - 新增 `payload/master_sat/camera_unit_config`（30,421 B，md5 `2aacfd077d523b082b80242ed0b25e47`）
     和 `camera_unit_feature_config.protobuf`（67,163 B，md5 `e2dd27f9cdb2f00e49f45fb3b8f815b6`），
     就是续三十八的两份实验文件。
   - 新增 `bin/master_sat.sh on|off`：幂等；先 drop 目标（最多 4 层、和 pop.sh 的 `drop()` 同款）
     再 bind；挂之前清掉 payload 自己身上的误挂；挂完用 md5 校验，不一致重试一次；每次运行的
     动作/尺寸/md5 写进 `config/master_sat.log`。
   - `pop.sh` 末尾（master_lmt 修复之后）调用 `master_sat.sh on`；`service.sh` 开机段（pop/hp 之后）
     再调一次；daemon 里 pop 关着、只跑 hp.sh 的分支也补一次。
2. **踩坑（本轮最关键的一条）：toybox 的 `mount --bind` 在“目标已经是文件 bind 挂载”时，
   会同时在**被挂文件的源路径**上再挂一层。**
   - 开机顺序里 `service.sh` 原本在 pop.sh 之后又跑了一次 `hp.sh`，于是 hp 的 feature 被挂到
     `/data/adb/modules/lafa_look/payload/master_sat/camera_unit_feature_config.protobuf` 上，
     把 SAT 的 feature 就地盖成 HP 版 → 开机后目标尺寸 67,119（应为 67,163）。
   - 复现证据：`/proc/self/mountinfo` 里出现两条：
     `root=/…/payload/hp/… mountpoint=/odm/…/camera_unit_feature_config.protobuf` 和
     `root=/…/payload/hp/… mountpoint=/…/payload/master_sat/camera_unit_feature_config.protobuf`。
   - 修法：① pop 开着时不再单独跑 hp.sh（pop.sh 内部已经跑过，逻辑相同）；
     ② `master_sat.sh` 开头清 payload 上的误挂；③ 挂完 md5 校验 + 重试 + 记日志。
     修复后两次重启：两份配置均为单一挂载、源为 `payload/master_sat`、md5 正确。
3. **App 侧（`MasterModeUnlock`）**
   - 5 条 1+15 tag 常开（删 `master_tags_15` 判断），日志 `patched 7 vendor tags, master version 2.0`；
   - `aps_capture_configs` 无条件补 master 拍照/预览节（删同一 marker 判断），
     日志 `patched algo_switch_config: master capture + preview sections`（新增独立 `algoLogged`，两处日志都能看到）；
   - 快门放行常开（删 `master_shutter_bypass` 判断），日志 `shutter bypass installed`、
     按快门时 `shutter bypass: Ce() -> false`；
   - `hdrForce()` 改为只认 `master_hdr_force`（`master_mode` 不再打开旧预览 HDR 强制钩子）；
   - 版本仍 2.0、`master.hq.raw.support=1` 保留；ProXDR 相关（`MasterProXdr`/`master_hdr87`/
     `master_ultrahdr_try`）未动。
4. **验证 A（开机）**：重启两次（17:40、18:02），每次都是
   `camera_unit_config` 30,421 / feature 67,163、各 1 层挂载、源 `payload/master_sat`；
   `master_sat.log` 有开机记录；POP 49 层正常；`LMTLut0..5` = 恒等表 `1216fe47…`。
5. **验证 B（大师 + 实况）**：Zeku 上机拍出 17:59 / 18:04:27 / 18:04:56 三张实况
   （9.95 / 9.26 / 10.9 MB）；JPEG 尾部 `ftyp/moov/mdat` 视频轨在（3.2 s、HEVC 1728×1296、AAC），
   相册能播。日志 `decision mode=master apsMode=12720`、`shutter bypass: Ce() -> false`、
   `LivePhotoColor: keep camera default for mode='professional'`。**大师实况默认可用。**
6. **验证 C（预览颜色）——Zeku 决定“大师预览不要 HDR，用恒等表”**
   - 色域与曲线（ICC 实测，两图一致）：都是 Display P3（rXYZ/gXYZ/bXYZ 到小数第 5 位相同）；
     传递曲线都是 sRGB（para g=2.4、a=0.94786、b=0.05214、c=0.07740、d=0.04045，预览只多两个 0 参数）。
     **所以不是“色域/曲线不一致”，差在内容 tone。**
   - 同一场景对齐（ρ=0.979）后：恒等表预览整幅 +2.9% / +9.9%（两对），白桌面 +2.6% / +6.3%，
     白面 G/R 差 0.2%；橙色高饱和区预览更淡（G 44 vs 25/18）。
   - 旧“重烘显示表”（`master64_display.lmt`，`58dc0487…`）是 HDR 强制开着时标定的；HDR 关掉后
     它偏亮 +7.1%，恒等表 +3.0% → `master_lmt.sh` 默认改为 `payload/master/identity64.lmt`
     （`1216fe47…`），旧表保留，可用 `master_lmt.sh file …` 挂回对照。
   - 64³ 表只喂预览（续五已证成片不读），换表不影响成片。
7. **验证 D（稳定性）**：多次大师会话、3 张实况成片；整晚 `am_crash`/`am_anr` 0 条、
   `reason=4/5` 0 条、无新 tombstone。
   - **第一次“10 分钟驻留”是被相机自己的闲置熄屏打断的，不是崩溃**：进程每 ~127 秒被回收重启，
     日志显示是相机自己拉起 `com.oplus.camera/.setting.ScreenOffActivity`（ColorOS 相机的
     “闲置约 2 分钟自动熄屏”），随后 exit-info 记 `reason=2 SIGNALED / status=4`（和 `am force-stop`
     的记录同型，无 tombstone）。
   - 第二次驻留改为每 40 秒一次角落空点击（不触发拍摄）+ 每 40 秒一次，10 分钟同一 pid 存活，
     见续四十二验证 D 的补充记录；结论：**相机在有人操作时稳定，闲置熄屏是系统相机行为**。
8. **设备状态（18:2x）**：相机 force-stop；unit 30,421 / feature 67,163（单层）；
   master LMT = 恒等表 `1216fe47…`；POP 在位；无实验 marker（`master_tags_15`/`master_hdr_off`/
   `master_shutter_bypass` 已写死，`master_hdr87`/`master_ultrahdr_try`/`master_proxdr_try` 不存在）。
9. **已知遗留**：① 大师预览与成片仍有“预览偏亮 + 高饱和色偏淡”，要彻底对齐得按 SDR 预览域
   重烘一张表（用“恒等预览 → 成片”的实测曲线），下一轮做；② 调节栏与快门重叠是旧问题，未处理。

**第五十八轮·续四十三（11-12 18:25—21:15，回归修复）：普通照片被写成 37.7 MB 裸数据——真凶是 APK 里的原生诊断钩子**

Zeku 反馈「POP 和普通照片都成不了片」。查下来跟 SAT 大师、POP 挂载、64³ 表都无关，
是 **`MasterTreeProbe` 那组原生钩子**把普通照片的 JPEG 编码打坏了。

1. **现象**：快门瞬间文件是正常 2.0–2.8 MB JPEG，**1–2 分钟后被覆写成 37,748,736 / 37,748,959 B**
   （= 4096×3072×3，P010 裸数据），没有 JPEG 头（`ff d8` 只在最初那一瞬间有），相册打不开。
   日志对照到的是同一个流程：`hw_jpeg_aidl.cpp:312 hwJpegEncodecImpl() jpeg encode fail!`
   → `APSClientAdapter.cpp:1688 app_cmd_executeDeferJob() params not found`
   → `OCAM_Storage: writeDataByPath … data size: 0` → 把 P010 当字节流落盘。
2. **为什么“延迟一分钟”**：开头那份 2 MB 是相机的 **quick JPEG**（随手可见的预览版），
   真正的 APS 处理版是 `capture_defer` 延迟作业，几十秒后才完成并覆盖同名文件。
   所以看上去像“拍好了，过一会儿坏了”。
3. **bisect（每次只动一个变量，跑满 200 s 等覆写窗口）**：
   | 变量 | 结果 |
   |---|---|
   | 全默认（SAT + POP + 原生钩子） | 覆写成 37.7 MB ❌ |
   | 换回 POP 的 feature 配置 | ❌ |
   | 换回原厂 unit + 原厂 feature | ❌ |
   | 关掉 25MP / 哈苏超清 / POP 高像素 / 自然化 / 柔光 / video live | ❌ |
   | 打开旧「强制预览 HDR」（`master_hdr_force`） | ❌ |
   | `no_native`（不加载 `libjiege_native.so`） | **✅ 连续 3 张正常** |
   | `no_hp` / `no_crop` / `no_live` / `no_ui` / `no_pop_rest` / `no_popadjust` / `no_probe` / `no_rebase` | ❌（都还会坏） |
   → 唯一变量就是原生层。
4. **根因**：`master_tree_probe.cpp` 的 `installMasterTreeProbe()` **无条件挂钩**了
   `APSParamsHolderImpl::set`、`AlgoInterface::setExtenderFile`、`IPUManager::processImages/init/mapHdrTransformKeys`、
   `isUhdr10BitEnable`、`buildKey`(GOT) 等一串 libAlgoProcess/libAlgoInterface 符号。
   这批钩子是当初查 ProXDR 用的只读探针，但**实测会破坏 APS 的 JPEG 落盘**：
   探针日志里 `setExtenderFile #0 capMode=0` 在失败那一次有记录、`hdrTransformProcessFinal` 也在跑，
   而关掉它们以后同一台机、同一套配置、同一个快门流程连拍 3 张全部正常。
   项目里更早的记录（续九第 10 条）已经踩过一次同样的坑（当时坏的是 1280×960 裸 RGB），
   那次只把「诊断钩子」挪到 marker 后面，没发现 `setExtenderFile` 这一批仍在无条件安装。
5. **修法（本轮代码改动）**：`installMasterTreeProbe()` 开头加一道总闸 ——
   只有存在 `files/jiege/master_tree_debug` 时才安装任何探针（连 `debugParams` 一起），
   否则整个函数直接 return。要再做 ProXDR 诊断时：建 marker → 重启相机 → 记录 → 删 marker。
6. **验证（21:12，native 照常加载、探针已关）**：连拍 3 张，等 4 分钟：
   2,689,762 / 2,693,800 / 2,695,080 B，`ff d8` 头正常，**没有被覆写**；
   `hdrgm` / `MPF` / `GainMapMin` / `hdrgm:Version` 全在（ProXDR 没丢）。
7. **教训（写给自己）**：只读探针不等于无害。原生层这类 hook 一旦挂在 APS 落盘路径上，
   必须以「拍一张、等 4 分钟、看文件头」作为验收，而不是看日志说 hook ok。

8. **E 回归（21:20，Zeku 亲手验证）**：POP 模式 + 普通照片模式各拍一张，
   `IMG20261112212020` 8.33 MB / `IMG20261112212018` 10.64 MB / `IMG20261112212004` 10.91 MB，
   等 4 分钟全部仍是 `ff d8` 合法 JPEG（POP 带着滤镜条与实况、普通照片带 ProXDR）。
9. **设备状态（21:25）**：相机 force-stop；unit 30,421 / feature 67,163（单层）；
   master LMT 恒等表 `1216fe47…`；POP 在位；marker 只剩 `master_mode` + `hp_*` 基线；
   无 `no_*` 测试标记、无 `master_tree*` 诊断标记。装上即用：大师可用、大师实况可用、
   POP 可用、普通照片可用。

**第五十八轮·续四十四（11-12 21:30—22:05，离线为主）：大师「色彩方案」溯源，找到原厂表的正确用法**

Zeku 指出：大师的精髓是这套色彩方案，不能拿恒等表顶掉；但他不想靠人眼校色，
要求用 X10 Pro Max / 1+15 的 ROM 当参考。记录与产物：`artifacts/master-gamma/`。

1. **先纠正上一轮的错话**：我说「六张 `LMTLut0..5` 是同一份数据」——**那是我们自己挂载造成的假象**
   （`master_lmt.sh` 把同一张 identity 表 bind 到六个槽位）。撤挂载后看原厂文件，
   六张 md5 各不相同，已存档 `artifacts/master-gamma/stock/`。六张中性轴几乎重合
   （中段斜率 2.36–2.90），差异在彩度处理，是**同一风格的六个细调版**。
2. **X10 Pro Max 的 master gamma 与 lafa 逐字节相同**：`gamma_masterMode_quick_hdr_conf.json`
   五组 sensor × Noface/Face 共 10 张 257 点表，逐点一致。影调骨架没有差异。
3. **1+15 的 master 64³ 表是 lafa 的姊妹版**（从 `~/tmp_plk110` 的 odm 取出，
   存 `artifacts/master-gamma/plk110/`）：中段斜率 2.87 vs 2.71、灰阶 0.51 处 0.799 vs 0.827、
   橙红饱和 0.92 vs 0.91。同一设计，1+15 略陡。**且 1+15 六张全同，lafa 六张各异。**
4. **关键判断：这张表不是为「显示编码」的预览写的。** 原厂表把 0.38 灰推到 0.59、0.75 以上削平；
   当输入是显示编码时这就是过曝（+45%，白墙发白）；当输入是**线性光**、经
   `enc(T(dec(x)))` 之后，变成 0.38→0.28、0.51→0.45、0.63→0.76、0.76→0.95 ——
   一条强度正常、暗部压、高光收的 S 曲线，整表均值 0.557。**1+15 能跑对，说明它喂给表的是这个域；
   lafa 喂的是显示域，所以必然过曝。我们缺的不是色彩方案，是域转换这一步。**
5. **新工具 `tools/bake_master_domain.py`**：把原厂 64³ 表按 `enc(T(dec(x)))` 重烘到预览域
   （gamma 默认 2.2，`--blend` 可只保留部分 S 曲线）。产物：
   - `master64_domain.lmt`（md5 `8ddd2882…`）：保留 S 骨架 + 彩度，整表均值 0.557；
   - `master64_fit.lmt`（`aa9b147d…`）：另一种思路，按实测「预览→成片」差拟合（+gain/sat），
     不还原原厂 S；
   - 旧 `master64_display.lmt`（`58dc0487…`）、`identity64.lmt`（`1216fe47…`）保留。
   三张都已推到设备 `/data/adb/modules/lafa_look/payload/master/`。
6. **发现并清掉一个挂载污染**：`master_lmt.sh` 在「目标已是 bind 挂载」时用 toybox 叠挂，
   会把挂载同时落到源路径 `/data/adb/pop/basictone/lmt/LMTLut*` 上，导致：
   ① 我们从 pop 目录读到的「原厂表」其实是 identity 假象；② pop.sh 重建 basictone 时可能把
   自己的表拷成错的。已 `umount` 清除（`/tmp/clean_strays.sh`，设备上 `/data/local/tmp/`）。
   **下一轮建议在 `master_lmt.sh` 里加同样的自检**（bind 前先清源路径上的误挂）。
7. **A/B 待办（被搁置）**：Zeku 说另一个窗口在查别的问题，暂时搁置。
   恢复后要做的只有一件事：在大师模式下依次挂 `identity64` / `master64_display` /
   `master64_domain` 三张表，同一场景同一曝光截取景器，让他肉眼定「哪张像大师」。
   命令：`su -c 'sh /data/adb/modules/lafa_look/bin/master_lmt.sh file <路径>'`，
   每换一张前先 `am force-stop com.oplus.camera`，换完再开相机等 12 秒。
8. **设备状态（22:05）**：相机 force-stop；当前载入**恒等表**（`1216fe47…`，六槽一致）；
   unit 30,421 / feature 67,163 单层；POP 在位；无 `no_*` / `master_tree*` marker；
   pop basictone 源路径无残留挂载。

9. **大师 HDR 预览：查清是「原厂就没有」，不做**（Zeku 的判断成立）。三台机器的
   `SINGLE_ALGO_FB_HDR_CONVERT`（87，出增益图那条）白名单里**都没有 MASTER/PROFESSIONAL**
   （lafa: GRMODE+REAR_NORMAL；1+15: 空；X10: REAR_NORMAL）；84 `HDR_TRANSFROM` 虽然含 MASTER，
   但它在 SDR 会话里跑的仍是 SDR 内容。lafa 实测 `mbPreviewHdrTransformEnable=false`。
   → **成片本来就是 SDR，预览也做 SDR 才对**；续四那次把 HDR 管道打通到 `hdrSdrRatio 3.2`
   的结果是"SDR 内容当 HLG 显示 → 偏绿"，已被证明是错向。**明确不做大师 HDR 预览框。**
10. **1+15 的大师 gamma 是直线**（`gamma_masterMode_quick_hdr_conf.json` 归一化后 = y=x，
    `_sdr_` 版与它逐字节相同）；lafa 与 X10 是同一条 S 曲线（5 组 sensor × Noface/Face 逐点一致）。
    → 1+15 把影调全放进 LMT 表，lafa/X10 分成 gamma + LMT 两层。这解释了 1+15 的 LMT 表更陡
    （中段斜率 2.87 vs 2.71）。归档在 `artifacts/master-gamma/plk110/`。

**第五十八轮·续四十五（11-12 22:00—23:45）：「查看成片后相机就没了」查清——不是我们的 hook，是相机退到后台必然退出**

Zeku 报告：大师模式刚做出来时，拍完点快门左边的成片（缩略图）按钮，点进去会闪退；
现在普通照片模式、POP 模式也一样。本轮把它测准了。

1. **复现（可脚本化）**：竖屏 1440×3136，UI 坐标 `shutter=(2552,720)`、`thumbnail=(2552,1200)`。
   流程：`am start -n com.oplus.camera/.Camera` → 等 9 s → 点快门 → 等 5 s → 点缩略图。
   观测：`dumpsys activity activities | grep topResumedActivity` 变成
   `com.coloros.gallery3d/…ViewGallery`（相册正常打开），**6 秒后 `pidof com.oplus.camera` 变空**，
   新的相机进程被拉起；此时按 BACK 落在 `com.android.launcher`（不是相机）——**这就是 Zeku 看到的"闪退"**。
2. **死因（不是 Java 异常）**：logcat 同一秒三条连在一起：
   `APS_CORE … APSThreadPool.cpp:164 waitAllWorkDone() APSThreadPool JobEmpty` →
   `APSRefFrameProcessor.cpp:1705 workingThread() cmdType: APS_UNINIT` →
   `media_breakpad_handler: HandleSignal sig = 11` → `Zygote: Process … exited due to signal 4`。
   即**厂商 APS 原生层在拆除会话时 SIGSEGV**（breakpad 抓走后进程退出）。没有 Java 堆栈、没有新 tombstone。
3. **A/B（每次只动一个变量，各 3 次）**：

   | 状态 | 结果 |
   |---|---|
   | 模块全开 + SAT 挂载（当前日常状态） | 6 s 死 ❌ |
   | 建 `files/jiege/module_off`（相机内所有 hook 跳过） | 6 s 死 ❌ |
   | 再 `master_sat.sh off`（unit/feature 回原厂） | 6 s 死 ❌ |
   | **卸载 `local.jiege.camera` + `touch /data/adb/modules/lafa_look/disable` + 重启** | 6 s 死 ❌（3/3） |
   | **再 `touch /data/adb/modules/zygisk_lsposed/disable` + 重启（无任何注入）** | 6 s 死 ❌ |
   | 上面任一状态，**不拍照直接按 HOME** | 同样 6 s 死 ❌ |

   最后一行是决定性的：**与"查看成片"无关，相机只要离开前台约 6 秒就会退出**，
   而且退出路径上有厂商原生库的 SIGSEGV。**我们所有 hook 都不在这个链条上。**

4. **结论**：这是 lafa 相机的原厂行为（离开就释放会话），拆会话时厂商 APS 库自己崩一下。
   我们做不了"修这个崩溃"（在厂商 so 里），能改的只有"要不要让它退"。
   对 Zeku 的观感来说，表现就是"看完照片返回，相机没了"。
5. **本轮事故与恢复（重要，别再犯）**：为了做纯净 A/B 我卸载了 `local.jiege.camera`，
   连带把 LSPosed 里的模块记录和设置都清掉了（模块记录在 `modules_config.db`，
   设置在应用 SharedPreferences + LSPosed 镜像两份）。恢复步骤（已验证）：
   - 备份：`cp /data/adb/lspd/config/modules_config.db /sdcard/`；`lspctl stop`（不停守护进程，WAL 会盖回来）；
   - 在 `modules(module_pkg_name,apk_path)`、`modules_state(...,enabled=1)`、
     `scope(...,'com.oplus.camera' / 'com.coloros.gallery3d' / 'system')` 三张表插回 `local.jiege.camera`；
   - 推回后 `chown root:root`、`chmod 600`、删 `-wal` `-shm`，重启；
   - 设置写两份：`/data/user/0/local.jiege.camera/shared_prefs/module_settings.xml`
     （owner 10420:10420）与镜像 `/data/misc/apexdata/2be53315-762d-499f-9476-10e2516088ea/prefs/local.jiege.camera/`
     （owner 10420、`chcon u:object_r:lsposed_file:s0`）。只写应用那份**不生效**（LSPosed 读镜像）。
   - 重启后开相机验证：日志 `MasterMode: installed, on=true, version=2.0`，
     `files/jiege/master_mode` 由 `MasterModeUnlock.refresh()` 自动重建。
6. **设备状态（23:45）**：模块已启用、scope 三处都在、APK 已装、设置已按 16 个键恢复；
   `/odm` 挂载 49 处、unit 30,421 / feature 67,163（md5 `2aacfd07…` / `e2dd27f9…`）；
   marker 只剩 `master_mode` + `hp_*` 基线；相机与相册均已 force-stop。
7. **下一步（等 Zeku 定）**：三个方向，按代价从低到高——
   ① 不改，接受"看完照片回桌面"（原厂就这样）；
   ② 让相机退后台时**保留进程**（hook 生命周期不释放会话），返回时直接回取景器；
   ③ 只处理"点缩略图"这一条：拦 `startGallery` 的 intent，改成先让相机让位再打开相册。

**第五十八轮·续四十六（11-13 00:00—00:20）：按 Zeku 要求查「厂商图像处理库为什么在拆会话时崩」——已拿到崩溃现场**

Zeku 不接受「原厂就这样」，要求查清崩溃本身。给 `libjiege_native.so` 加了一个**崩溃栈记录器**
（`app/src/main/cpp/crash_trace.cpp`，marker `files/jiege/crash_trace` 才启用；装在自己进程里，
先于 breakpad 收到信号，把寄存器和栈写进 `files/jiege/crash_trace.log`，然后原样转交给 breakpad，
**不改变进程怎么死**）。

1. **崩溃现场（可复现，每次都一样）**：
   ```
   === signal 11 tid 12187 fault 0x4348 pc 0x…b58b0 ===
   x0 0x4348  x21 0x4348  x19 0xb40000751d6ff900  x29 == sp（帧指针链断）
   #00 libc.so pthread_mutex_lock+0x10
   ```
   `x0` 就是传给 `pthread_mutex_lock` 的锁地址 = **0x4348**，不是内存里的合法对象地址
   （fault addr 与 x0 相同）。也就是说：**代码把「一个变成了 0x4348 的东西」当对象，
   去锁它里面的互斥锁，于是当场段错误。**
2. **同一次崩溃前，APS 自己打了这一行**：
   `APSRefFrameProcessor.cpp:1705 workingThread() cmdType: APS_UNINIT, cmdQueueSize: 0,
   procQueueSize: 0, semval: 0, params: 0x0` —— **拆除指令送到工作线程时，参数对象是 0**。
   紧接着同一线程就崩在锁上。栈上还能看到 `APSRefFrameSelector::sFreeBuffers`、
   `APSCaptureModeManager`、`libalog` 等 APS 拍摄链路符号。
   → 判定：**拆会话时，APS 的工作线程拿一个「已经被销毁/根本没给」的参数对象继续干活**，
   典型 use-after-free / 空对象解引用，发生在厂商 `libAlgoProcess` / `libAlgoInterface` 里。
3. **排除「我们造成的」和「相机数据残留造成」**：
   - 模块与挂载全部关掉、APK 卸载、重启后同样 6 s 崩（续四十五已记）；
   - 本轮把相机自己的数据目录整个挪走（`mv /data/user/0/com.oplus.camera`，全新空数据），
     开机进相机再按 HOME，**同样崩**（exit-info `reason=2 SIGNALED`）。→ 不是我们写进去的状态。
4. **厂商代码里的线索（反汇编 `/odm/lib64/libAlgoProcess.so`，md5 `ff4ad7e2…`）**：
   `APSCaptureManager` 有一整套「拆除参数」队列：`pushDeinitParams(AlgoProcessData*)` /
   `popDeinitParams()` / `removeFrontDeinitParams()` / `onUninitTimeOut(sigval)`，
   而 `getAlgoUninitDelayTime()` 编译成 `mov w0, wzr; ret`（**返回 0，没有延迟**）。
   即：拆除是立即发生的，工作线程不等待；这与「params 为 0 就被送去干活」的现象吻合。
5. **结论（对 Zeku 的说法）**：这是**厂商相机在退出时把会话拆早了**的 bug——工作线程还在收尾
   （释放 ref frame 缓冲），主线程已经把参数对象销毁并把一个空参数塞进拆除队列；工作线程按
   「对象还在」去加锁，锁地址取成了 0x4348，直接段错误。进程因此被带走，相机界面记录一起没了，
   从相册返回就落到桌面——看起来就是「查看成片闪退」。
6. **下一步（要动手时从这三条里挑）**：
   ① **拦住拆除指令**：hook `APSRefFrameProcessor::workingThread`（导出符号，`0x3afb80`）——
      当 `cmdType==APS_UNINIT && params==0` 时直接返回，别让它走到加锁；风险是 APS 线程不退出；
   ② **推迟拆除**：hook `APSCaptureManager::deinit(...)` 让它等 worker 空闲再走；
   ③ **不让相机退出**：相机退后台 6 s 会自己结束（`exit-info reason=2`），
      改这一条就同时解决「返回落在桌面」和「崩一次」。
7. **设备状态（00:20）**：诊断开关已删（`crash_trace` 标记与日志都不在），相机数据目录已从备份
   还原（`/data/local/tmp/camdata.tgz` 仍留着）；模块启用、挂载 49 处、`master_mode` 在、
   `MasterMode: installed, on=true`；相机已 force-stop。

**第五十八轮·续四十七（11-13 00:10—00:25）：真凶找到——是 11-10 实验留下的「孤儿延迟拍照任务」，已清除并加开机自清**

Zeku 不接受「不是模块的问题」，指出卸载可能不干净，并提议用 git 回退上一版验证。两条都做了，
结论是：**他说对了一半——确实是我们的实验留下的东西，但不是代码、也不是模块挂载，是厂商相机
自己写在 `/data/vendor` 里的一份残留任务。**

1. **先否定"这几天改的代码"**：`git worktree add /tmp/omnicam_prev be5eb43`（11-10 那个提交，
   大师模式刚起步之前）单独编 APK 装到机器上，退后台照样 t+6 s 死（3/3）。
   → 不是这几天新增代码造成的。
2. **痕迹审计**：`/odm` 是只读 erofs（从未被写）；`getprop` 里没有我们设的属性；
   挂载随模块停用全部消失；相机数据目录整个挪走重测仍崩。看起来"干净"，但——
3. **在 `/data/vendor/camera_process/0/` 找到残留**：
   `job_0_0_33482005938734/`（11 个文件，时间戳 **2026-11-10 21:29**，正是做大师 ProXDR 实验那晚）。
   这个号正是崩溃日志里反复出现的 `identity=33482005938734`：
   `getAlgoCaptureProcessDataInfo() not found captureProcessDataInfo, identity=33482005938734`。
   机制：APS 延迟作业的参数只活在内存里；进程一退，参数没了，但目录还在。下次开相机 APS 去
   "恢复/取消"这份任务，取不到参数 → 把空参数塞给工作线程 → 工作线程按"对象还在"加锁 →
   `pthread_mutex_lock(0x4348)` 段错误（续四十六的现场）。所以它跟模块是否安装、
   相机数据是否清空都无关，**只跟这个目录在不在有关**。
4. **验证（关键）**：
   | 状态 | 退后台 6 s 后 |
   |---|---|
   | 删除前（任何配置） | 进程消失 ❌ |
   | `rm -rf job_0_0_33482005938734` 之后 | **存活 20 s，3/3 ✅** |
   | 再连测 3 次（装回正式版 APK） | **存活 15 s，3/3 ✅** |
   完整流程实测：拍照 → 点缩略图 → 相册打开、相机 pid 不变 → 按返回 → **回到相机取景器**
   （`topResumedActivity=com.oplus.camera/.Camera`，同一个 pid）。
5. **防复发**：`module/lafa_look/service.sh` 开头加了一段开机清理——把
   `/data/vendor/camera_process/*/job_*` 里 **10 分钟没动过**的目录删掉（相机正常收尾时几秒内
   自己会删，超过 10 分钟就是孤儿）。已在设备上跑过一遍演练：造一个旧目录 → 被清掉 → 语法 ok。
   设备上的 `/data/adb/modules/lafa_look/service.sh` 已同步更新。
6. **教训**：厂商相机的"延迟作业"会在 `/data/vendor/camera_process/` 留目录；**实验把相机进程
   弄死一次，就可能留下一份会持续引发崩溃的残留**。以后凡是大改相机链路，收工前都看这个目录，
   有 `job_*` 就删（备份在 `/data/local/tmp/camproc_backup.tgz`，本次已备份）。
7. **设备状态（00:25）**：正式版 APK 已装回；相机正常、拍照正常、看完成片能返回相机；
   挂载 49 处；`master_mode` 在；无诊断 marker；相机已 force-stop；
   临时 worktree 已删除；相机数据与 vendor 目录的备份留在 `/data/local/tmp/`。

**第五十八轮·续四十八（11-13 11:50—12:30，上机）：用色卡把「取景器 vs 成片」量准了**

Zeku 提出用显示器上的色卡测（`pop_color_chart.png`，4×4 纯色块），比随手场景严谨得多。
记录：`artifacts/chart-ab/README.md`；工具：`tools/chart_compare.py`。

1. **方法**：SIFT 特征点把参考色卡的 12 个格位映射到手机画面（单应矩阵），
   透视/距离/角度都不影响；带 `_sane` 校验（白块最亮、黑块最暗、彩块差异足够）防误匹配。
   取景器与成片各自按 ICC 转 sRGB 后逐格比 ΔE。
2. **实测（恒等表做基线）**：ΔE 均值 **51.8**；取景器整体比成片亮 **+12.3%**；
   彩色块平均饱和度 取景器 **0.815** vs 成片 **0.990**。
   最刺眼的是「串色」：纯绿块成片 (0,204,0)、取景器 (106,210,0)，红通道多 106；
   纯青 / 蓝 / 深蓝同样。**这不是 64³ 表造成的**（基线是恒等表 = 没有表），
   是查表之前那条 8bit SDR 预览链路的行为。
3. **各表客观打分**（ΔE，越小越好）：恒等 52.4 / 拟合 1.12 与 1.30 约 51.5 /
   旧重烘 display 62.8 / **原厂 stock 直上 115.8** / **域换算 domain 131.9**。
   → **续四十四里「域换算」的假设是错的**：那条思路把线性域解码再套表，
   实测把橙色推成品红（色向 0.82/0.29/0.50 vs 原始 0.90/0.37/0.21），已废弃。
4. **新表 `master64_chart.lmt`**（md5 `779845ac…`）：亮度 gamma 1.16（白仍是白，不会把高光压灰）
   + 色度按「越鲜艳加得越多」的权重放大（k = 1.0 + 1.2·sat），超界时只压缩色度不硬裁剪。
   离线打分：**ΔE 35.5，灰块 8.4（原来 19.3），亮度偏移 +7.0（原来 +23.2）**。
5. **还没解决的**：彩块 ΔE 仍约 50。取景器的串色是**逐通道、逐色相**的
   （蓝块 R 偏高、紫块 B 偏高），整体饱和度模型描述不了；只用 12 个色块硬拟合会过拟合，
   毁掉日常场景。要彻底对上得拿更多色块（24 色以上）或做逐色相 3D 修正。
6. **下一步**：把 `master64_chart.lmt` 挂上、重拍色卡做闭环验证（预期 ΔE 52→35），
   再由 Zeku 用真实场景定观感。**Zeku 说需要拍色卡时再叫他，当前他打开了别的窗口。**
7. **设备状态（12:30）**：相机开着（大师模式、如此前），64³ 表仍是**恒等表**
   `1216fe47…`；`master64_chart.lmt` 已推到 `/data/adb/modules/lafa_look/payload/master/`；
   unit 30,421 / feature 67,163 单层；相机实况开关被本轮关掉（不敢留测试状态）。

8. **决定性实验（12:32）：原厂表根本做不出成片的颜色。**
   不做任何域假设，直接把原厂 64³ 表的全部输出点摊开，对每个成片颜色找最近邻：
   **12 格里 7 格不可达**——红 ΔE≥41.8、绿 52.3、蓝 65.6、黄 41.4、品红 60.4、橙 40.3、紫 70.7。
   能凑上的几格（白/黑/灰/青/深蓝）需要的输入彼此不自洽：白要 0.43、灰 0.38，
   青要 (0,0.52,0.56)，像是要求一个"比现在暗得多、饱和得多"的信号。
   → **「给原厂表补域换算」这条路到此为止**：不是参数没调对，是这张表的可产出颜色范围
   就与成片对不上。它原本要吃的是**色调映射之前**的信号；我们的预览已经过完色调映射，
   按像素反推是做不到的。
   → 但**「自己按实测做一张表」这条路是通的**（`master64_chart.lmt`：ΔE 52.4→35.5）。
   区别：原厂表是为别的用途调的（压饱和、抬中间调），我们要的是"预览色域 → 成片色域"的映射。

**第五十八轮·续四十九（11-13 12:30—13:05，收尾）：定案——大师取景器只校亮度，默认表换成 master64_luma**

1. **色域问题有答案了：P3，不是 sRGB。** 判定方法：拿"只改亮度、不改颜色"的表当探针，
   把**屏幕上的原始码值**（不做任何 ICC 转换）喂进表，预测值和屏幕实测值几乎重合
   （12 格平均误差 **2.6/255**，含鲜艳的绿/青/红）。→ **表直接吃 Display P3 码值，中间不插换算。
   我此前"按 sRGB 写表"的假设是错的。**
2. **但这张表基本改不动颜色。** 色度增强要求 ×2.2，实测只兑现 **×1.18**（绿/青/黄/品红都在 1.0–1.1）。
   所以"靠这张表把取景器调浓"是不成立的；能改的只有亮度。
3. **三张表最终打分**（同一张色卡、同一张成片）：

   | 表 | ΔE 均值 | 白 | 中灰 | 绿 | 青 |
   |---|---|---|---|---|---|
   | identity64 | 52.4 | 39.9 | 12.0 | 105.9 | 110.9 |
   | master64_display（旧重烘） | 62.8 | 28.8 | — | — | — |
   | master64_chart（亮度+色度） | 65.5 | 2.6 | 21.2 | 140.2 | 155.1 |
   | **master64_luma（只校亮度）** | **42.9** | 32.0 | **2.4** | 90.3 | 95.1 |

   luma 表每一格都比 identity 好或持平，没有变差的。
4. **定案（Zeku 同意）**：`bin/master_lmt.sh` 的默认 SRC 改为 `payload/master/master64_luma.lmt`
   （md5 `3ad228e9…`，γ=1.16 的亮度曲线，色度系数 1.0 即不动颜色）。
   identity / display / chart 三张继续留在 payload 里，用 `master_lmt.sh file <路径>` 可随时挂回对照。
5. **顺带查清一个挂载陷阱（重要）**：`/odm/etc/camera/basictone` 是 POP 的整目录 bind，
   所以往 `/odm/.../LMTLutN` 上 bind 时，**同一个挂载也会出现在源路径
   `/data/adb/pop/basictone/lmt/LMTLutN` 上**——实测 umount 任一路径，两层一起消失（它们是同一个挂载）。
   后果：`/data/adb/pop/basictone/lmt/LMTLutN` 看起来"被改成了我们的表"，**文件本身没动，只是被挡住**。
   已给 `master_lmt.sh` 加 `clear_src()`：每次挂之前先把源路径上的残留 mount 清掉，**不再累积**。
   注意：挂着的期间，pop 的 basictone 源目录视图会被我们的表挡住；pop.sh 的重建分支有 `.built` 保护，
   开机时序里 pop.sh 又跑在 master_lmt 之前，所以实际无风险。
6. **为什么不再追饱和度**：取景器只跑 BasicTone 的第一步（64³ 影调表），
   而成片跑的是全套六步（LMT + SC + CWCM + ODT + Vig + Merge，见续四十八第 3 条），
   再加上这道"改不动颜色"的限制，**结构上就到不了**。要做只能动取景器着色器，是另一件事。
7. **设备状态（13:05）**：相机在**大师模式**、可见正常预览（取景区均值 95，无过曝）；
   `/odm/.../LMTLut0..5` 六张全部 = `3ad228e9…`（luma 表）；
   unit 30,421 / feature 67,163 单层；POP 在位；无 `no_*` / `master_tree*` marker；
   **实况照片开关在前一轮被关掉**（拍干净样张需要），Zeku 下次开相机可自行打开。
8. **遗留（下一轮可做）**：亮度曲线还能再准一档——三个中性点需要的倍数不一致
   （中灰 ×0.99 已达标，白需要 ×0.89），把曲线改成"中间不动、高光多压"的 S 形，预期 ΔE 再降 5–8。

**第五十八轮·续五十（11-13 13:15—13:30）：清表 + 实况视频轨实测（结论：不受这张表影响）**

1. **手机里只保留在用的那张表**（Zeku 要求）：删掉 `identity64` / `master64_chart` /
   `master64_display` / `master64_domain` / `master64_fit` / `master64_master`，
   只留 `payload/master/master64_luma.lmt`（md5 `3ad228e9…`）。
   被删的六张已在仓库留底：`artifacts/master-gamma/generated/`，需要 A/B 时 push 回去即可
   （`master_lmt.sh file <路径>`）。`master_lmt.sh` 的注释也同步改了，不再指向已删除的文件。
2. **六个槽位为什么挂同一张表**：`LMTLut0..5` 是相机的六个"条件槽位"（不是六种风格、也不是六个镜头：
   一加 15 只有 4 个槽位也一样跑）。相机按当前条件挑一个槽位读，我们不知道具体挑哪个，
   所以六个槽位都填同一张表，保证**不管挑到哪个，看到的都一样**。
   原厂六张是"六套细调"，我们只有一套标定，所以退化成一张——这是简化，不是错误；
   代价是极端光照下（比如原厂的某个暗光槽位）拿不到针对性的微调。
3. **实况视频轨会不会被这张表影响？实测：不会。**
   做法：同一机位、大师模式、实况开启，分别用「只校亮度表」和「恒等表」各拍一张实况，
   各抽出封面静帧与实况帧（1 s / 2 s）比对：

   | | 封面均值 | 实况帧均值(1s) | 实况帧均值(2s) | 帧/封面比 |
   |---|---|---|---|---|
   | 恒等表 | 119.6 | 141.9 | 141.9 | **1.187** |
   | 只校亮度表 | 101.2 | 120.3 | 120.2 | **1.189** |

   两次拍摄整体亮度差 15%（那是环境和自动曝光变了，不是表造成的），
   但**"实况帧 / 封面"的比值两次只差 0.2%**——如果表影响了视频轨，这个比值会明显变化。
   → 结论：**64³ 表只作用于取景器，实况片段和封面都不读它。**
   （顺带再次确认：这张表连成片都不影响，之前的对照实验已有同样的结论。）
4. **设备状态（13:30）**：相机在**大师模式**、预览正常；六张槽位全部 = luma 表；
   手机里只剩这一张表；unit 30,421 / feature 67,163 单层；POP 在位；无 `no_*` marker；
   实况照片开关 **已开启**（本轮测试需要，保持原样）。

**第五十八轮·续五十一（11-13 13:35—13:50，交接）：大师界面还差什么——已摸清，任务书写好**

Zeku 反馈：大师模式的「调节选项」和快门挤在一起，而且「我记得大师模式的调节选项不长这样」。
本轮只做探查和交接，没动代码。任务书：`artifacts/master-mode-reverse/prompt-master-ui.md`。

1. **实测坐标**（13:36）：预览内容区 x 440–2360；参数栏整列 `hs_main_bar_item_*` x **2120–2360**
   （压在预览右下角），快门 `shutter_button` [2420,588]–[2684,852]，中间只剩 **60 px**。
2. **「调节」出来的东西不对**：现在是**专业参数栏**（WB / AF / EV / S / ISO / 重置），
   不是大师效果（饱和度 / 对比度 / 暗角 / 锐度 / 冷暖 / 色调）。
3. **最重要的结论：素材不用做，全在 APK 里。** 用 `aapt2 dump resources` 逐项对比
   lafa 7.006.120 与 X10 7.013.51：master/effect 相关 **layout 完全一致（0 差异）**，
   **string 只差 1 条**（`camera_master_style_intensity`）。
   lafa APK 里确有 `master_effect_layout` / `master_effect_menu_item(_v2)` / `master_style_layout` /
   `master_main_bar_item_layout`，以及 `camera_master_effect|saturation|contrast|vignette|sharpness|
   cold_warm|cyan_magenta|filter_intensity` 全套文案和 `master_*_value` 值键，
   面板容器 `EffectPanelUIContainer`、状态消息 `EventMessageEffectMenuStatus`（expand/collapsed）都在。
   → **不是"素材没做"，是"入口没打开"。下一步别画界面，去找开关。**
4. **三个待验证假设**（写进任务书）：
   - **H1（最可能）**：lafa `professional_mode` 的 **camera_type=0 特性表里没有
     `com.oplus.camera.feature.capture_params`**（只有 86/40/48/49/87 有），而我们的 SAT 方案
     把 professional_case 换成了 `rear_sat`。需确认大师会话实际落在哪个 camera_type。
   - **H2**：版本号可能要是 **2.1** 而不是 2.0（`isSupportMasterMode` 只在 1.1/2.1 为真，
     `isSupportMasterModeV2` 走 `Lla/l0;.Z:()`）。改一个字重装即可验证，成本最低。
   - **H3**：`com.oplus.camera.master.preset.function.flags` 的位含义未知（现照抄 1+15 的 3）。
5. **1+15 比 lafa 还多 6 条 master tag 没补**（film.filter.label、new.master.watermark、
   focus.peaking.params、need.migrate.filter.db、filtertype.filterindex.map、
   livephoto.mastermode.support），值都记在任务书第六节。
   `feature.master.mode.guide` 两边都是 0，**引导弹窗本来就不该有，别去追**。
6. **设备状态（13:50）**：本文写完后相机已 force-stop（不在前台）。
   本轮最后几次点击把模式切成了**照片模式**、实况开关变成**关闭**——
   下轮开始前请 Zeku 自己切回大师模式并把实况打开。
   SAT 配置与 64³ 表（luma）均未改动。

**第五十八轮·续五十二（11-13 13:48—13:55，任务书返工）：大师效果面板才是缺的东西**

Zeku 读完续五十一的任务书后纠正了我的理解，两句话说清：

> 「你说的调节选项（如 ISO 等）：现在的显示是没有问题的，也就是说说不存在'挤'的问题，所以不用改。」
> 「我说的调节选项（饱和度、对比度、暗角、锐度）：现在看来应该是大师模式专属的这些调节选项还没做出来，
> 导致现在的显示有问题，所以需要做出来。」

1. **我上一版判断错了**：我把「专业参数栏压在预览右下角、距快门 60px」当成了问题，
   还让下一个窗口去改它的位置。**Zeku 明确说专业参数栏没问题、不用动。**
   任务书已重写，第〇节专门写了这条纠错，防止下一个人照着旧版乱改。
2. **真正缺的**：大师模式专属的「效果」调节（**饱和度 / 对比度 / 暗角 / 锐度**，可能还有冷暖/色调）
   **整套都没有**。现在在大师模式里能调的只有相机参数（ISO/快门/曝光/白平衡/对焦），
   没有任何一处能调大师风格本身。
3. **路线改成三条**（任务书第三节）：
   - A 先试着打开内置面板（素材都在，见下），按成本从低到高验三个假设：
     A1 版本号 2.0 → **2.1**（最便宜，改一个字重装）；A2 camera_type=0 的特性表缺 `capture_params`；
     A3 `preset.function.flags` 的位含义。
   - B 补 1+15 还没补的 6 条 master tag。
   - C 自己挂一套面板（工期完全不同，需先跟 Zeku 确认）。
4. **加了一节比界面更要紧的先决问题**：这四项在 lafa 的拍照管线上到底认不认？
   大师成片走 BasicTone，饱和度/对比度=SC、冷暖/色调=CWCM、暗角=Vig、锐度不在 BasicTone 里。
   建议**先做最便宜的实验**：临时把 `SimTool_Master.ini` 的 `SC` 改成 0 挂上去拍一张对比，
   如果成片没变化，说明界面做出来也是白搭，得另想办法。**这个实验要在画界面之前做。**
5. **设备状态（13:55）**：相机已 force-stop。当前是**照片模式**、实况**关闭**，
   下轮开工前请 Zeku 切回大师模式并打开实况。SAT 配置与 64³ 表（luma）未改动。

**第七十二轮（11-13 13:35—14:25）：变焦是连续的；HAL 配置的读取时机；换镜头点能挪到 0.875（Zeku 方案验证成功）**

Zeku 观察到"轮盘显示 0.9 却有超广角/广角两种"，从这条线查出四件事：

1. **变焦是连续的，0.1 只是显示精度**：他同一"0.9"位置的两张照片，
   `digitalZoom` 反推出的真实比例是 **0.934（主摄 5.0）** 和 **0.905（超广角 2.31）** →
   换镜头点就在两者之间，即 `[SATSwitchRatio]` 的 **0.9186**（= 22mm）。
2. **HAL 配置是 HAL 进程启动时读的**（`vendor.qti.camera.provider-service_64`），
   只重启相机 App **不会**让新表生效。11-07 那轮"改表无效"的结论是因为没重启 HAL。
   正确做法：`adb shell su -c 'killall vendor.qti.camera.provider-service_64'`（init 自动拉起）。
3. **`[SATSwitchRatio]` 确实控制换镜头**：把它从 0.9186 改成 **0.875** + 重启 HAL 之后，
   Zeku 两张"0.9"照片**都是主摄 5.0**（比例 0.915 / 0.957；0.915 以前是超广角）；
   他自己滑动手感也变成"**0.8 附近才切镜头**"。→ **Zeku 的方案（换镜头点挪到 0.875）成立**。
   反证：把该表设成 1.05（让 1x 也归超广角）会让相机 App 起不来，卸掉即恢复 → HAL 确实用它。
4. **显示焦距表（`[EquivalentFocalLengthIn35mmSAT]`）只改 EXIF、不改画面**：
   按 21/24 缩放 + 重启 HAL 后，1x 成片 EXIF 变成 **21 / 1.0000**（原厂 24 / 1.1429），
   但两张同机位照片画面**完全一样**（SIFT 0.987 / 肉眼一致）。**不能拿它当实现**（会"标 21 拍 24"）。

**卡住的一步**：让相机"一打开就是 0.875"。试过但没成：
- `pref_custom_wide_zoom_value_key` 实际存的是**裸比例**（日志 `= 1`，不是 `1(24)`），
  我们把它改成 `0.875` 后相机仍开在 1.0；
- `Camera2Impl.setZoomRatio` 在启动时**根本没被调用**（只有用户动变焦才调）；
- `CameraConfig.i(float,String)` 的 `com.oplus.default.current.zoom.value` 也没被读到。
下一步要在 CameraEntry 初始化那条链上找"初始 zoom 从哪里来"（可以先把启动阶段读到的
DataKey 全打出来，再挑 zoom 相关的）。

**顺手修掉的坑（重要）**：`/data/user/0/com.oplus.camera/files/jiege` 的 SELinux 标签漂成了
`app_data_file`，相机域只认 `opluscamera_app_data_file` → **模块所有 marker 测试开关静默失效**
（`dir exists=true canRead=false`）。修法：`chcon -R u:object_r:opluscamera_app_data_file:s0`
+ `chown -R 10195:10195`。以后 root 手工建的 marker 都要做这两步。

**设备状态（14:25）**：HAL 配置已 `./artifacts/wide21/rebase.sh off` 卸载回原厂，
marker `wide21sat/wide21z/wide21p/wide21b` 全删，相机 force-stop；相机是原厂 24mm。

**第七十三轮（11-13 13:56—14:35）：POP 高像素支持人脸（Muse 同款）——测错两次，根因是光照不是人脸**

Zeku 要求：Muse 的 POP 有人脸也能高像素；lafa 版人脸退回 12.5MP（第五十一轮有意为之的边界）。

1. **改法**（`hook/pop/PopHighPixel.java`）：`highPixelWanted` 不再看 `mbIsDetectFace`；
   在 `createMetaItemInfo` 之后，对人脸 + 后置（`mRearFrontCameraId==0`）的 retro 请求，
   从 `KEY_CAPTURE_ALGO_LIST` 移除 `aps_algo_facebase_retouch`，并把 `KEY_FACEBASE_RETOUCH_ENABLE` 置 0
   （该节点按 POP 的 12.5M 8-bit 缓冲写的，25M 会越界 → Muse 上就是这个 SIGSEGV），然后照旧置
   `mbScaleEnable`。前置、12.5MP 路径完全不动。设置页文案同步更新。
2. **两次"以为是人脸"的错测**（教训）：
   - 11-11 16:54：无人脸那张 12.5MP、日志 `face=false`，但文件带 MotionPhoto（**实况开着**）；
     第二张写坏成 37.7 MB 原始像素（无 JPEG 头），已删。条件不对，什么也证明不了。
   - 11-13 13:54：无人脸 4416×5888、人脸 4096×3072。但 EXIF：无人脸 **ISO160 / BV4.16**，
     人脸 **ISO1250 / BV2.09** → 两张场景差约 **2 EV**（显示器壁纸自发光，照度远低于台灯桌面）。
     25M 是被照度门槛挡掉的（老数据：57 lux→12.5M、138 lux→25M），**不是人脸**。
3. **控制变量后的成功验证（14:22）**：同桌面、台灯不变、脸凑进画面、关实况 →
   `IMG20261113142242.jpg` = **5888×4416（26.0 MP）**，JPEG 有效 + Ultra HDR（`hdrgm`）；
   模块日志：`face retouch node dropped` / `face retouch switch off` / `asking APS for the upscale (face=true)`；
   APS 元数据 `fType 77`（放大计划），algo 里留着 face_info/face_restore，被移除的只有 facebase_retouch。
   相机进程没崩，成片正常。
4. **机制补全（第五十一轮的空白）**：25M 的最终尺寸来自 HAL/APS 写进 capture result 的
   `KEY_UPSCALE_INPUT_SIZE` / `KEY_UPSCALE_OUTPUT_SIZE`（`ApsCaptureResult.mUpscaleInputSize/OutputSize`），
   `ApsProcessor.updateUpscaleSize` 只负责应用；`aps_algo_upscale` 进不进清单由决策配置
   `SINGLE_ALGO_UPSCALE` 的 `paramsHolder->upscale_open` 决定。**人脸不在任何一条 25M 判定里**，
   真正卡的是照度/ISO；人脸场景 fType 会显示 61（普通计划）而放大计划是 77，那也是光照的结果。
5. **排查方法（下次直接用）**：判断"人脸是否挡 25M"必须同场景同光照；最快的照度证据就是两张照片的
   EXIF ISO + BrightnessValue；实况开着时文件带 MotionPhoto，不能拿来当无人脸基线。
6. **与本轮无关的噪声**：14:10—14:13 的 HAL `SATLPMPolicy::GetCameraId` abort 来自另一窗口的
   21mm/SAT 实验（`SATSwitchRatio=1.05` 时相机起不来），14:25 已回滚，不要记到 POP 头上。
7. **设备状态（14:35）**：APK 为 14:22 构建并已安装（含本轮 + 工作区里的 master/wide 改动），
   相机 force-stop；POP 高像素开关 on（LSPosed mirror `pop_high_pixel=true`），
   `files/jiege/unlock25mp/enabled` 在；POP 配置三件套挂载 md5 与 `/data/adb/pop` 一致。
8. **存档**：`PopHighPixel.java` 已单独 commit；`ModuleEntry.java`（注释）与 `SettingsActivity.kt`（文案）
   留在工作区（工作区还有别的窗口的改动，别 `add -A`）。文档同步：`docs/lafa-features.md` 的 POP 行。

**第七十二轮·续（11-13 14:30—14:45）：找「快捷焦段」的数据源——三个候选列表都不是**

目标：把轮盘上排第二的「1× 圈」换成 0.875（21mm）。做法是钩 `CameraConfig.u(String)`，
把列表里的 `1(24)` 换成 `0.875(21)`。**替换确实生效**（日志逐条确认），但轮盘纹丝不动。

已排除的三个数据源（**一次只改一个**，其它不动，每次重启相机看轮盘）：

| 列表 | 内容 | 改它以后轮盘 |
|---|---|---|
| `com.oplus.street.default.zoom.focal.length.config` | `0.6(16),1(24),2(48),3(72),6(144)`（**和轮盘五个圈完全一致**） | 不变 |
| `com.oplus.available.sat.all.zoomvalues` | `0.6(16),1(24),1.16(28),1.45(35),2(48),3(72),3.53(85),6(144),12(289)` | 不变 |
| `com.oplus.sat.zoom.marked.zoomvalues` | `0.6(16),1(24),3(72),6(144)` | 不变 |

更强的反证：把 street 列表里的 `2(48)` 换成 `2.5(60)`，轮盘第二档**照样显示 2** →
轮盘上的五个圈**不是直接读这些配置列表**（很可能是按"变焦范围 + 固定档位"算出来的）。

其它已排除：
- `Camera2Impl.setZoomRatio` 启动时**没被调用**（只有用户点/滑变焦才调）→ 想"开相机自动 0.875"
  不能靠拦这个入口；
- `pref_custom_wide_zoom_value_key` 存的是**裸比例**（日志 `= 1`），改成 0.875 也不影响初始变焦；
- 反编译里 `yl.i` 是这个 street 列表的解析类，它只对 **0.6 和 1.0** 做特殊处理（`iget vl/g->a`），
  没有硬编码档位字符串（搜 `"6(144)"` 无命中）。

**下一步（离线查代码）**：找"轮盘五档是怎么算出来的"——从 `zoom` 相关的 Presenter/UI 类入手
（`omnicam` 里 `yl/g` 包、`zoom` 关键字），确认是"按范围生成"还是"读另一个键的标位"，
再决定是钩生成函数还是找那个键。**在此之前不要再在设备上试列表替换。**

设备状态（14:45）：HAL 配置已卸、HAL 已重启回原厂 0.9186；marker `wide21sat/z/p/b/list` 全删；
相机 force-stop；成片原厂 24mm。

**第七十二轮·续2（11-13 14:45—14:56）：在请求层把 1x 改成 0.875 会让相机**打不开**（已回滚）**

想给方案 2（1x 实际走 0.875）找一条最省事的路：在 `CaptureRequest.Builder.build` 前
把 `CONTROL_ZOOM_RATIO` 从 1.0 改成 0.875（marker `wide21x`），配合 HAL 换镜头点 0.875。

- 第一次启动**能开**，日志 `zoom 1.0 -> 0.875 (native 21 mm path)`，预览与 1x 一致；
- 但之后再打开相机就**闪退**（Activity 起一下就回桌面，logcat 里没有 Java FATAL、也没有 native crash）；
- **A/B 定位**：
  | 状态 | 相机能否打开 |
  |---|---|
  | 原厂配置、无 marker | ✅ 正常，成片 24/1.1429 |
  | 只挂 HAL 表（换镜头点 0.875）+ 重启 HAL | ✅ 正常，成片 24/1.1429 |
  | 再打开 `wide21x`（请求层改 0.875） | ❌ **打不开** |
  | 删掉 marker（HAL 表仍在） | ✅ 恢复 |
- 结论：**应用/相机会话把"自己请求的 zoom"和内部状态绑在一起，背着它改请求会让启动失败**。
  方案 2 必须改在**应用的变焦 API**（`Camera2Impl.setZoomRatio`，用户点快捷焦段时才会调），
  这样 App 内部状态和 HAL 看到的一致；请求层这条路不要再走。

设备状态（14:56）：HAL 表已卸、HAL 已重启回原厂；`wide21*` marker 全删；
相机可正常打开，成片 24/1.1429。

**第七十二轮·续3（11-13 14:58—15:03）：改"启动时那次 zoom 请求"同样会让相机起不来**

按"方案 2 应该改在应用变焦 API"的想法，钩 `Camera2Impl.setZoomRatio`（**变焦参数是 args[1]，不是 args[0]**，
之前没生效就是拿错了参数位），把 1.0 改 0.875：

- 补齐参数位后钩子**确实命中**：日志 `EXPERIMENT zoom 1.0 -> 0.875`（启动时那次就被改了）；
- 结果和请求层那次一样：**相机起不来**（Activity 起一下回桌面，无 Java FATAL、无 native crash、进程直接没了）；
- 删掉 marker + 卸 HAL 表 + 重启 HAL 后立即恢复（成片 24/1.1429）。

**结论（重要）**：这台相机会检查"自己请求的变焦"和"实际生效的变焦"是否一致；
在**启动阶段**偷偷改（无论是请求层还是 SDK 的 setZoomRatio）都会让它退出。
所以 21mm 只能让**相机自己请求 0.875**——也就是必须改"1x 快捷焦段 / 默认变焦"这一层，
`setZoomRatio` 拦截这条路到此为止，不要再试。

**下一步（离线查代码）**：反编译里变焦 UI 的 presenter 是 `com.oplus.camera.feature.zoom.ui.e2`
（字段 `i1` 是当前 zoom，`V` 是 `feature.zoom.view.f`），它读
`com.oplus.available.lens.bag.zoomvalues`（镜头包档位）和 `com.oplus.telephoto.zoom.click.zoomvalues`。
但我们的 `CameraConfig.u` 钩子在实机上从没看到它读 `lens.bag` → 说明那份列表可能在别的时机/别的方法里取。
下次直接钩 `zoom.ui.e2` 的相关方法，把"五个圈是怎么组装出来的"打出来，再决定改哪。

设备状态（15:03）：HAL 表已卸、HAL 已重启回原厂；`wide21z` 等 marker 全删；相机正常，成片 24/1.1429。

**第五十八轮·续五十三（11-13 14:00—15:25，被并行窗口两次打断，搁置）：大师效果面板——面板进不去，而且大师成片链没有影调层**

Zeku 要的是大师模式专属的「效果」调节（饱和度/对比度/暗角/锐度），任务书 `artifacts/master-mode-reverse/prompt-master-ui.md`。
本轮只做到"把问题钉死 + 准备好最小实验"，**没有验收任何功能**。完整分析见
`artifacts/master-effect/README.md`（含每一个门控的 dex 行号）。

1. **面板代码在，但大师模式走不到**：`kf.n.E2()`（日志名 `openBasicEffectMenu`）会建 `nf.a3`（大师效果菜单：
   重置/滤镜/饱和/对比/[冷暖/色调]/锐度/暗角）。**`E2()` 全 APK 只有一个调用点**
   （`com.coui.appcompat.seekbar.core.d.run()` 的某个 case），而那道门是 `la.l0.x()` =
   当前模式字符串等于 `"gr"`（`q9.e.k`）→ **只有理光 GR 能进**。
   值存在 DataKey：`P0/Q0/T0/U0` = `key_master_mode_effect_saturation|contrast|sharpness|vignette`
   （`q9.f` 的 `<clinit>`），`R0/S0` 是冷暖/青洋红（只在 `la.l0.Z()`=version<2.0 时出现）。
2. **更要紧：大师成片链里没有 basic_tone**。大师拍照的 `found algo` 一直是
   `74 mfnr → 45 cfr → 16 rotate_mirror → 19 upscale`，**没有 78 basic_tone**；而 SC（饱和/对比）、
   CWCM（冷暖/色调）、Vig（暗角）、ODT 全在 BasicTone 里。所以任务书 §四 的答案 = **不生效**，
   原因不是"配置没打开"，是这一层根本不在链上。取景器侧 HANDOFF 续四十八/四十九也量过：只跑第一步 LMT。
3. **上机实测的旁证**（15:16 大师模式拍一张，`IMG20261113151612.jpg` 4096×3072 / 2,688,619 B）：
   `CombineLut` 日志 `iSaturation,iContrast: 0_0`、`iCoWa,iCyMa: 0_0`、`LMT SC CWCM, but No need SC CWCM!!!`
   → **App 现在给这四个值传的是 0**，即使把 basic_tone 接进成片链，不解决"谁来定值"也等于没效果。
4. **本轮改的代码（唯一一处）**：`lafa-port/app/src/main/cpp/master_tree_probe.cpp`
   - 新增 marker `files/jiege/master_bt_only`：**只**把 `aps_algo_basic_tone` 插到 `mfnr` 之后，
     不带上次会把成片变 37 MB 裸数据的 `87 fb_hdr_convert` / `84 hdr_transform`；
   - 探针安装门从"必须 `master_tree_debug`"放宽成"`master_tree_debug` **或** `master_bt_only`"，
     且 `master_bt_only` 只装 `debugParams` 一个钩子（不装那组会打坏照片模式的诊断钩子）。
   - 已编译、已装进手机（`install -r`；APK 内含 `master_bt_only` 字符串已核对）。
5. **还没验证的三件事**（下次上机第一件事）：① `found algo` 里出现 78；② 成片仍是正常 JPEG
   （不是 37 MB 裸数据）；③ 画面有可见变化（`artifacts/master-effect/ab.py` 可直接比两张图）。
6. **被搁置的原因**：期间另一个窗口在改 `PopBeautyProbe` / 21mm（我构建时撞上一次 Java 编译错误），
   两次切到大师模式后相机又被别的窗口带成 POP/照片模式；Zeku 说先让那个窗口干完。
7. **设备状态（15:25）**：相机停在 **POP 模式**、在前台（另一个窗口在用）；`master_bt_only` marker **已删**；
   本次装的 APK 含上面的新代码但默认不动作；没有改挂载、没有改 SAT 配置、64³ 表未动。
8. **下次接手的顺序**：切大师 → 先拍基线（无 marker）→ `touch master_bt_only` → 再拍一张
   （marker 每次决策现读，**不需要重启相机**）→ 看 `logcat | grep MuseSoftLight` 里
   `master chain +basic_tone`、`found algo`、JPEG 是否正常 → `python3 artifacts/master-effect/ab.py 基线.jpg 测试.jpg`。
   过了这一步再谈"谁给这四个值赋值"（面板那条链要经过 master preset，见 README §三候选 1/2）。

**第七十三轮·续（11-13 15:10—15:50）：五个「快捷焦段」的数据源找到了——1x 换成 0.875 成功**

Zeku 要的是「轮盘第二格（1×）换成精确 0.875，点它就是主摄满幅 21mm」。上一轮改三个配置列表都
不动轮盘，这一轮用只读探针（`Wide21Wheel`，marker `files/jiege/wide21w`）把整条链打出来，找到了。

1. **五个圈 = 变焦 presenter `e2` 的「点档」列表**（`e2.b`，最多 6 个），不是任何配置列表：
   | 圈 | 来源 |
   |---|---|
   | 0.6 | `com.oplus.ultar.wide.zoom.point.value` = 0.6 |
   | 1.0 | **代码里写死的 1.0f**（`e2.G` 走到 018e 那条分支） |
   | 2.0 | `com.oplus.dual.zoom.value` = 2.0 |
   | 3.0 | `com.oplus.second.zoom.point.specific.value` = 3.0 |
   | 6.0 | `com.oplus.more.tele.zoom.point.value` = 6.0 |
   - 全部经 `e2.i(F)`（addClickPoints）/ `e2.j(F)`（addZoomPoints）进 `e2.b` / `e2.c`，再交给
     `ZoomSeekBar` 画。探针实测：`e2.E(seekbar params) | b=[0.6,1.0,2.0,3.0,6.0] | c=[…]`。
   - 轮盘上「0.6/1/2/3/6」的数字是比例（`yl.i` 用 DecimalFormat("0.0") 格式化）；**21/48/72/144
     这类 mm 数是另一张表** `com.oplus.available.sat.all.zoomvalues`（`yl.g.l` → `vl.f` 里
     `vl.g.b` = 焦距），只决定标签，不决定变焦。
   - 上一轮改 `street/sat.all/marked` 不动轮盘的原因就在这：那三张表不参与「点档」。
2. **改法（应用侧，`hook/wide/Wide21Stop.java`，正式开关 `wide_21mm_stop`，默认关）**：
   - 钩 `e2.i(F)` / `e2.j(F)`：参数 1.0 → **0.875**，于是第二格变成 0.875（显示 0.8）；
   - 钩 `CameraConfig.u`：往 `com.oplus.available.sat.all.zoomvalues`（标签表）和
     `com.oplus.available.wide.zoomvalues`（相机设置「默认广角焦段」的候选）插入 `0.875(21)`，
     原 `1(24)` 保留。没有这条，0.875 那一格没有焦距标签。
   - **不动启动变焦**（上一轮证过的红线）：启动仍是相机自己请求的 1.0。
3. **HAL 半固化成 root 模块**（`module/lafa_look/bin/wide21.sh` + `post-fs-data.sh` + `service.sh`）：
   - 开关 `config/wide21`（有=开）**或** 自动跟随应用设置页那个开关（读
     `/data/user/0/local.jiege.camera/shared_prefs/module_settings.xml` 里的 `wide_21mm_stop`）；
   - 把 `/odm/etc/camera/CameraHWConfiguration.config` 复制到 `/data/adb/lafa_look/wide21/`，
     awk 改 `[SATSwitchRatio]` 的 `CameraMinRatio`/`CameraSwitchRatio`（0.9186→0.875）和
     `[UltraWideStrategy]`/`[WideStrategy]` 的 `ratioRange`，再 bind mount 回 /odm（全局命名空间）；
   - `post-fs-data.sh` 先挂（HAL 起来之前），`service.sh` 再兜一次；`sh bin/wide21.sh auto|on|off|status`
     可手动。实测 `auto` 两向都对：flag 在→mounted，flag 删→unmounted（回原厂表）。
4. **验收证据（15:33，真机）**：
   - 标记开、HAL 表 0.875：相机里从 2× 点那一格 → 轮盘变 `0.6 / 0.8 / 2× / 3 / 6`（0.875 显示 0.8），
     拍下 `IMG20261113153330.jpg`：**3072×4096，FocalLength 5.00，FocalLengthIn35mmFilm 21，
     DigitalZoomRatio 1.0000** —— 主摄满幅 21mm，正是任务书要的 5.0/21/1.0。
   - 同一轮 2× 点击正常（换成 2× 高亮）、0.6/3/6 没动；相机反复开关不崩。
   - 对照（标记关、HAL 回原厂）：`IMG20261113153505.jpg` = 24 / 1.1429，即关开关回原厂。
5. **已知限制（下一轮的第一件事）**：相机默认停在 1.0 时，轮盘第二格显示的是「当前倍率」胶囊
   （`1×`），把这个 0.875 档盖住了 —— 也就是说**开着机就直接点第二格点不动**，要先滑到 2× 再点
   0.8。要让「开机就是 0.875」得改应用自己的启动变焦，这一轮试了两条（`vl.f.e(mode)` 返回值、
   `pref_custom_wide_zoom_value_key` 读值）**都没生效**：探针显示 pref 读取确实被问到了，但
   `vl.f.e` 没返回我们的档，相机仍开在 1.0（不是崩，是不生效）。下一个候选：找真正的「当前变焦」
   状态来源（`wl.i0` 里 setZoomRatio 之外那条），或让相机设置里的「默认广角焦段」自己选 21mm
   （候选表已经能选到了）。
6. **设备状态（15:50）**：marker 全清（`wide21sat/wide21w/...` 都删了）、HAL 表已卸回原厂
   （`mount: stock`）、相机 force-stop；APK 已装最终版（`wide21_stop` 开关在设置页「照片」卡里）；
   模块脚本已同步到 `/data/adb/modules/lafa_look/`，开关默认关。
7. **回滚**：设置页关掉开关（或删 `config/wide21` + `sh bin/wide21.sh off` + 重启 HAL）→ 24mm/1.1429。

**第七十三轮·续2（11-13 15:55—16:25）：删掉旧的「广角 1X 用主摄全画幅 21mm」开关；「开机就 21mm」这条路被相机拒绝（已回滚，相机正常）**

Zeku 要的新形态：进相机默认 21mm，点那个倍率按钮在 21 / 24 / 28 / 35 之间循环。

1. **旧开关整条删除**：`hook/wide/Wide21Crop.java`（DisableZoomCrop + EXIF 改写）与
   `hook/wide/JpegExifPatcher.java` 一起删了；`ModuleSettings.WIDE_21MM_PHOTO`、设置页
   「照片」卡里那一行、`ModuleEntry` 的 import/安装、`Wide21Rebase` 的 javadoc 引用都清掉。
   设置页现在只剩「1x 快捷焦段 = 主摄满幅 21mm」（`wide_21mm_stop`）。
2. **「开机就 21mm」实测走不通**（又一次撞上第七十二轮那条红线，这次有日志）：
   - 探针确认相机开机确实会问「默认广角焦段」：`Wide21Stop: vl.f.e(common) = 1(24)`；
   - 把 `vl.f.e` 的返回值换成我们的 `0.875(21)` 后，**相机能开起来、第一帧就停在 0.8×（21mm）**
     （截图：轮盘 `0.6 / 0.8× / 2 / 3 / 6`，0.8 高亮）——但**下一次打开就闪退**（Zeku 实测
     「一点就闪退」）。和第七十二轮一样：相机要求"自己请求的变焦 = 实际变焦"，在启动阶段改它
     就会被拒。
   - **已回滚**：`installDefaultZoomHook` / `installDefaultStopHook` / `installForModeHook` 全删
     （`forMode` 只影响标签缓存、本身无害，但为了不留下任何"启动期改焦段"的路径也一起去掉）。
     回滚后相机连续开关正常，1x = 24mm。
3. **当前实际行为（真机验过，16:1x）**：进相机 1x（24mm）；点那个倍率按钮 →
   **0.8×（21mm） → 1.1×（28mm） → 1.4×（35mm） → 0.8×（21mm）**，即 21/28/35 循环、24 只是入口态。
   和 Zeku 描述一致。要改成「21 → 24 → 28 → 35」还得知道这个循环表是哪份数据（它还排除了 24），
   下一轮从 `e2` 的"点倍率按钮"分支入手（`e2` 里 `i(F)/j(F)` 之外的点击入口）。
4. **HAL 半的开关改为单一来源**：`bin/wide21.sh` 的 `auto` 现在读 **LSPosed 镜像**
   `/data/misc/apexdata/*/prefs/local.jiege.camera/module_settings.xml`（相机进程读的就是它），
   不再要手工 `config/wide21`；设置页关掉开关 + 重启 HAL/手机即回 24mm。实测：
   开关 on → `mounted SAT switch at 0.875`；关 → `unmounted (stock table)`。
5. **设备状态（16:25）**：APK 已装回滚版（`installed v74`、无默认焦段钩子）；HAL 表按设置页开关
   挂着 0.875（Zeku 的 `wide_21mm_stop` 现在是开）；marker 全删；相机正常打开/关闭。

**第七十三轮·续3（11-13 16:00—16:50）：把「1x 那一档改成 0.875」落地；「进相机默认 21mm」被相机拒绝，设置页那条路没走通（已回滚到稳定态）**

Zeku 的新目标：进相机默认 21mm，点倍率按钮在 21 → 24 → 28 → 35 之间循环。

1. **旧开关已整条删除**（本轮早先）：`Wide21Crop` + `JpegExifPatcher` + `WIDE_21MM_PHOTO` + 设置页那一行。
2. **「进相机默认 21mm」实测被拒**（第二次验证，有日志）：
   - 探针确认相机开机读的就这一处：`Wide21Stop: vl.f.e(common) = 1(24)`；
   - 把这个返回值换成 `0.875(21)`：**第一次开机会停在 0.8×/21mm（轮盘 0.6/0.8×/2/3/6，成片也可出 21mm），
     但下一次打开就闪退** → 与第七十二轮同一条红线：相机要求「自己请求的变焦 = 实际变焦」。
   - 已全部回滚（`installDefaultZoomHook` / `installDefaultStopHook` / `installForModeHook` 都删了），
     相机恢复正常。
3. **相机设置页「镜头焦段」那条链（这轮读清楚的）**：
   - 页面：`com.oplus.camera.setting.l2.updateWideLensFocalLengthListCategory`；
   - 「更多焦段」四个开关 ← `com.oplus.available.more.lens.focal.length`；
   - 「广角镜头默认焦段」单选 ← `ZoomValues.forMode`（`wide.zoomvalues` 的解析缓存）当条目，
     选中态来自 DataKey `vl.c.A` = **`pref_wide_lens_focal_length_list`**；
   - 最后交给 `CameraSingleMarkListPreference.w0(titles, values, marks)` 显示。
4. **三种注入 21mm 的尝试都没让页面上出现第 4 项**（每次都有日志确认钩子命中）：
   | 钩的位置 | 结果 |
   |---|---|
   | 补 `CameraConfig.u("…wide.zoomvalues")` | 日志 `added 0.875(21)`，页面仍 3 项 |
   | 补 `pref_wide_lens_focal_length_list` 的读取值 | 日志 `wide lens list += 0.875(21) (was: 1(24),1.16(28),1.45(35))`，页面仍 3 项（紧接着 `ZoomValues.n([1(24),1.16(28),1.45(35)])` 用原串重新解析） |
   | 直接改 `CameraSingleMarkListPreference.w0` 的三个数组 | 日志 `settings radio += 0.8x (21 mm)` 命中，页面仍 3 项 → **该页不是这个控件画的**（或它另有一份数据源） |
5. **下一步（离线做，不再在手机上试）**：设置页打开时 dump 一次 View 树找真正的控件类；或用 `findAndHookMethod` 全量枚举
   `l2` 里所有 set 条目的方法（`setEntries`/`setEntryValues`/`setSummary`）看谁被调到；或直接写它的偏好存储
   （MMKV `com.oplus.camera_preferences` 里 `pref_wide_lens_focal_length_list` / `pref_custom_wide_zoom_value_key`）。
   **注意**：即使让页面出现 21mm，选中后「开机 0.875」仍可能触发第 2 条的闪退——所以这条路的收益要重新评估。
6. **当前设备状态（16:50）**：APK = 稳定版（只剩「点击点 1.0→0.875」+「标签表插入 0.875(21)」两个钩子，
   md5 `0dae0d12…` 已核对设备与本地一致）；marker 全清（`wide21sat/wide21w` 都删了）；相机能正常开关；
   HAL 表按设置页开关挂着 0.875（`sh bin/wide21.sh status` 可查）；相机偏好备份在
   `/data/local/tmp/cam_prefs_backup{,2}`。
7. **现在实际可用的行为**：进相机 1×(24mm)；轮盘第二格在「当前倍率」不是 1.0 时显示 0.8×，
   点它 → 主摄满幅 21mm（EXIF 5.0/21/1.0000，已验）；点倍率按钮 21 → 28 → 35 循环（24 只是入口态）。

**第七十三轮·续4（11-13 16:50—17:10）：倍率按钮循环——加了 21，但 24 还是进不去（原因已定位）**

Zeku 选 B：让点「倍率按钮」的循环变成 21 → 24 → 28 → 35（不改启动变焦）。

1. **现状（真机实测，四次连点）**：进相机 1×(24) → 点按钮 → **0.8×(21) → 1.1×(28) → 1.4×(35) → 0.8×(21)**。
   循环里**没有 24**，24 只是入口态。
2. **试过的补救（失败）**：往「广角档位表」里加一项 `1.0001(24)`（与 1.0 同一裁切、只是比值不同，
   理论上 24mm 会重新回到循环）→ 实测**照样被跳过**，序列还是 21 → 28。说明这个循环不是简单按
   `wide.zoomvalues` 的比值列表走，而是按「档位/焦距」判重（把与当前档同为 24mm 的都跳过）。
3. **抓到了点击调用链（只读探针 TRACE e2.*）**：点一下按钮，e2 依次被调
   `V()` → `r0(0.875)` → `M/Q/Z/s/z0/q/o/p(...)`；也就是说**最终落点是 `e2.r0(F)`（应用 zoom）**，
   但**"下一档算谁"在上层**（`e2.V()` 那个点击回调里/它的调用者），这一层还没定位到。
   调用 `e2.r0` 的地方共 5 处：e2 自己两处（滑动手势结束 `e2.X`、另一处）、`wl.i0` 两处、另一个类一处。
4. **要真正做到 21→24→28→35**，下一步应离线读 `view.f` / `ZoomSeekBar` 的点击处理，找到那个
   "取下一个档位"的方法（大概率读 `e2.c`/`e2.d` 或 `yl.g.f` 的结果并做 `skip current`），
   在那一层的返回值上补 1.0/24 —— **这一层是纯 UI 交互，不碰启动变焦，是安全的**。
5. **设备状态（17:10）**：APK = 最终版（只有点击点 + 标签表两个钩子 + forMode/设置页那几个都删了），
   md5 `1b485314…` 设备与本地一致；TRACE 探针已删、marker `wide21w` 已删；相机正常开关；
   HAL 换镜头点按设置页开关挂着 0.875。

**第七十三轮·续5（11-13 18:15—18:35）：24 进循环——三个入口都试过，被相机自己过滤掉（已回滚到干净态）**

Zeku 说「还是没有」。这轮把「点倍率按钮时轮换的那张表」彻底查清并用探针实测：

1. **探针实测（18:26 / 18:31，pid 6922）**：`e2.b`（点档）= `[0.6, 0.875, 2.0, 3.0, 6.0, 10.0]`；
   `e2.c`（全部刻度）= 点档 ∪ 更多焦段 ∪ 长焦值；`e2.d`（= 循环用的那张表）= `[1.16(28), 1.45(35), 3.53(85), 12(289)]`。
   循环 0.875 → 1.16 → 1.45 → 0.875 正是沿 `e2.d` 往上走、到头回「广角最小档」。
2. **三个入口都试过，全被过滤**（每个都单独编译装机、日志确认钩子命中）：
   - ① 往 `com.oplus.available.sat.more.lens.focal.length` 前插 `1.0001(24)` → 日志
     `more lens stops += 1.0001(24) via …`，但 `yl.g.f` 仍返回 4 项（`ZoomValues.n([1.0001(24),1.16,…])`
     解析成功却被丢掉）；
   - ② 把 `com.oplus.available.sat.all.zoomvalues` 里的 `1(24)` **替换**成 `1.0001(24)`（不是新增）→
     `e2.c`/`e2.d` 都不变；
   - ③ 直接 hook `yl.g.f(ZZZLjava/lang/String;)` 的返回、在列表头 append 一个 `vl.g("1.0001","24")` →
     日志 `more lens cycle += 1.0001(24)` 命中（18:31:45.382），但 77 ms 后的 `e2.E` dump（18:31:45.459）
     `d` 仍是 4 项 → **e2.d 取的不是 f() 当次返回**，另有缓存/来源。
3. **结论**：`e2.d` 里的档位是「按焦距去重」的，24mm 一旦已作为入口档存在，任何第二个 24 都会被丢掉；
   要加 24 必须改「取下一档」那一层（`ZoomSeekBar`/`view.f` 的点击处理，或 e2 内部那个算下一档的方法），
   而不是改配置表。这一层还没定位，需要再一轮离线反编译 + 一次真机验证。
4. **设备状态（18:35，干净态）**：APK 只保留「点击点 1.0→0.875」+「wide/sat.all 标签表插 0.875(21)」两个钩子；
   所有 `1.0001(24)` 相关代码与 `yl.g.f` 钩子已删除（`grep -c` = 0）；md5 `1b4853147b82135a6b27ae25121500bf`；
   探针 marker `wide21w` 已删；相机正常开关（`mCurrentFocus=com.oplus.camera/.Camera`，轮盘 0.6/1×/2/3/6）；
   HAL 换镜头点 0.875 仍挂着（`wide21.sh status` = mounted）。
5. **仍未解决**：① 点倍率按钮循环只有 21→28→35，没有 24；② 默认停在 1.0 时，0.875 档被「当前倍率」
   胶囊盖住，要先滑到 2× 才点得到（老问题）。

**第七十四轮（11-13 18:40—19:00）：把从不显示的 10× 名额回收成 0.8×——轮盘变六档升序 0.6/0.8/1/2/3/6**

Zeku 提了新思路：「既然十倍从来不显示，那能不能让它显示出来改成 0.8？按从小到大排序，0.6、0.8、1、2、3、6。」

1. **机制（反编译确认）**：`com.oplus.camera.feature.zoom.ui.e2.i(F)`（addClickPoints）有硬上限 6 个
   —— 字节码 `10a2dc iget v0, v2, e2;.P:I` / `10a2e0 const/4 v1, #6` / `10a2e2 if-lt v0, v1`，
   超了就打 `addClickPoints, clickpoints count is max, cancel add clickpoint : `（classes12.txt:305984）
   并 return。实测 `e2.b` = `[0.6, 0.875, 2.0, 3.0, 6.0, 10.0]`：**10.0 一直占着第 6 个名额、实机从不画**。
   → 把 `e2.i(10.0)` 改写成 1.0 回收名额，再把 `e2.b` 按比值升序排。
2. **实现**（`lafa-port/app/src/main/java/local/jiege/hook/wide/Wide21Stop.java`）：
   - 新常量 `UNUSED_SLOT = 10.0f`；before 阶段原有 `1.0 → 0.875` 之外，新增 `10.0 → 1.0`
     （**只改点档 `i()`；`j()` 灌的是全量刻度 `e2.c`，保持原样**）；
   - after 阶段（仅点档）调 `sortClickPoints()`：取 `e2.b`，`Collections.sort` 按 `Float.compare` 升序；
   - 日志：`e2 i 10.0 -> 1.0 (recycled slot)`、`click points sorted: [0.6, 0.875]`、`installed v74`。
3. **真机证据（11-13 18:44—18:51，横/竖屏都看）**：证据存 `artifacts/wide21/evidence/r74/`
   - 竖屏 1440×3136：轮盘 `0.6 / 0.8 / [1×] / 2 / 3 / 6`（六档、升序，正是 Zeku 要的样子）
     → `wheel6_portrait_1x.png`；
   - 横屏 3136×1440：竖排轮盘自下而上 `0.6 / 0.8 / 1 / 2 / 3 / 6`（`wheel6_land_1x.png`、`screen_landscape_08.jpg`）；
   - 点 **0.8×** → 胶囊变 `0.8×`（`wheel6_land_08.png`）；拍 `IMG20261113185016.jpg`
     = 4096×3072、focal **5.00**、focal35 **21**、digitalZoom **1.0000**（`photo_21mm.jpg`）；
   - 点 **1×** → 胶囊 `1×`（回 24mm 档）；拍 `IMG20261113185108.jpg`
     = focal35 **24**、digitalZoom **1.1429**（`photo_24mm.jpg`，证明 1× 仍是原厂裁切、没被改坏）；
   - 点 **2× / 3×** → 胶囊 `2×` / `3×`，其余档显示正常（`wheel6_land_2x.png`、`wheel6_land_3x.png`）。
4. **结论**：24mm 这一档**以独立圆圈回归**（不再需要塞进循环）；0.8×(21mm) 也不再是「被当前胶囊盖住」
   的隐藏档，随时可点。第七十三轮·续4/续5 追的「24 进循环」这条线可以停——目标已用另一种方式达成。
5. **设备状态**：APK 含 v74 钩子；marker `wide21sat` 开、设置页 `wide_21mm_stop` 开；
   HAL `wide21.sh status` = mounted（`CameraSwitchRatio 0.875;2.7`）；相机正常开关，测试后已 `am force-stop`，
   `/sdcard` 临时截图已清，手机租约已还。
6. **备注**：盲点坐标容易误触模式栏（本轮一次进了「理光 GR」模式，轮盘临时变 16/28/40mm，非缺陷）；
   长流程必须 `tools/phone.sh acquire` 后逐步 `tools/phone.sh adb …`，因为 `run` 结束时 release 会 force-stop 相机。

**第七十五轮（11-13 19:04—19:15）：把 6× 快捷焦段换成 2.7×——轮盘变 0.6/0.8/1/2/2.7/3**

Zeku 看了上一轮的长焦结论（长焦物理 15.38mm、等效 65mm、HAL 换镜头点在 2.7×）后要求：
「把 6 倍快捷焦段去了，换成 2.7 倍，同样是从小到大排序。」

1. **为什么是 2.7**：HAL `[SATSwitchRatio] CameraSwitchRatio = 0.875; 2.7`，2.7 就是 wide→tele 分界；
   长焦原生倍率 = 3 ÷ 1.1128 = 2.70（今天 19:01 的 3× 样张 `photo_3x_tele_72mm.jpg` 反推）。
   点 2.7 应该是「刚换到长焦、数码变焦 1.0、最清楚」的那一档。
2. **实现**（`lafa-port/app/src/main/java/local/jiege/hook/wide/Wide21Stop.java`，v75）：
   - 新常量 `TELE_SLOT = 6.0f`、`TELE_RATIO = 2.7f`；
   - `e2.i(F)` before 增加分支：`6.0 → 2.7`（只动点档 `i()`，`j()` 的全量刻度 `e2.c` 不动）；
     原来的 `1.0 → 0.875`、`10.0 → 1.0`（回收废格子）保持不变；
   - after 仍调 `sortClickPoints()` 升序排 `e2.b`；
   - 日志：`e2 i 6.0 -> 2.7 (tele native)`、`click points sorted: [0.6, 0.8…]`、`installed v75`。
3. **真机证据（19:08—19:14，横屏 3136×1440）**，证据存 `artifacts/wide21/evidence/r75/`：
   - 轮盘竖排自下而上 `0.6 / 0.8 / 1 / 2 / 2.7 / 3` —— 六档、升序，6× 已消失（`wheel_v75_1x.png`）；
   - 点 **2.7** → 胶囊变 `2.7×`，其余档照常显示（`wheel_v75_27.png`、`wheel_v75_27_crop.png`）；
   - 拍 `IMG20261113190928.jpg` = 4096×3072、focal 5.00、focal35 **65**、digitalZoom 3.0952
     （`photo_27_main_65mm.jpg`）→ 相机确实按 65mm 出片，但因场景原因仍用主摄（见第 4 点）。
   - 回归：1× = focal35 **24 / 1.1429**（`photo_1x_24mm.jpg`）、2× = **48 / 2.2913**（`photo_2x_48mm.jpg`）、
     0.6× = **16mm / focal 2.31（超广角）**（`photo_06_uw_16mm.jpg`）—— 都没被这轮改动影响。
4. **没验到的一点（环境限制，不是改动问题）**：19:10 这台机正躺在桌上、镜头几乎贴着东西（成片是一片模糊的近景，
   均值亮度 186，肉眼可辨 5cm 级别），此时 **3× 也退回主摄**（focal 5.00 / focal35 72 / DZ 3.4392，
   `photo_3x_main_72mm_now.jpg`），而 19:01 对着房间时 3× 是长焦（15.38 / 72 / 1.1128）。
   即：近距场景下相机会自动留在主摄，2.7 是否切到长焦**必须在「对着远处」时再看一次**。
5. **设备状态**：APK = `dc2ea4f35a8a261ecc8d8ea72d8b81b8`（设备 base.apk md5 一致）；marker `wide21sat` 开、
   设置 `wide_21mm_stop` 开；HAL mounted（`CameraSwitchRatio 0.875; 2.7`）；测试后 `am force-stop com.oplus.camera`、
   手机租约已还。注意：本轮遇到一次「装机后相机进程仍是旧 dex」——base.apk 已被更新（19:07:05）但 19:06:45 起的
   进程日志仍是 `installed v74`，force-stop 重开即变 `v75`；以后装完包先 `force-stop` 再启动，并核对日志版本号。

**第七十六轮（11-13 19:17—20:15）：两档新倍率的过渡动画 + 大师模式补齐 0.8× / 1×**

Zeku 反馈两件事：① 新增的 0.8× 与 2.7× 与其他档互切是硬切、没有取景框缩放动画；
② 大师模式的快捷焦段少了 0.8，且「1×」显示成 1.1。

1. **动画：先排除「配置表」这条路**。反编译 `com.oplus.camera.feature.zoom.ui.e2`（`classes12.txt:296280-314617`）
   找到 `ZoomAnimatorUtil = Lcom/oplus/camera/feature/zoom/ui/w;`（`classes27.txt:310669`），但全包只有两处调用
   （`AndroidTestAdapter` 的测试 lambda 和 `u1.h`），`u1.h` 无人调用 → 正常点档不走这条 app 侧动画。
   HAL 侧把 `0.875`/`2.7` 塞进 `[DivideZoomRatio] pointZoomRatio_Default` 后重启 HAL，逐帧测下来 0.8 仍是硬切 → 不是这张表。
   只读探针（`Wide21AnimProbe`，本轮已删）实测：一次点档 App 只发**一个**变焦值（`i0.I3(TAPZOOM_DOWN)` →
   `i0.I3(TAPZOOM_UP)` → `e2.r0` → `i0.D3`），原生档与自定义档时序完全一样，App 侧没有任何 ramp。
2. **自建 ramp（保留并已并入功能）**：`lafa-port/app/src/main/java/local/jiege/hook/wide/Wide21Anim.java` ——
   钩 `e2.r0(F)`：目标 ∈ {0.875, 2.7} 且与当前值差 >0.01 时吞掉原调用，用 `ValueAnimator` 200ms +
   `DecelerateInterpolator` 逐帧调 `wl.i0.D3(v)`，结束再补跑原 `r0(目标)`；其他档位的点击会取消正在跑的 ramp。
   起点用 `view.f.getCurrentZoom()`（`getObjectField(presenter,"V")`），失败才回退 `f2()`——一开始用 `f2()` 读到 0.6，
   动画从错误起点开始。开关与轮盘改档共用：marker `wide21sat` / 模块设置 `wide_21mm_stop`（`Wide21Stop.enabled()`）。
   Zeku 亲手点了 0.8↔1、2.7↔3 后确认「效果理想」。
3. **大师模式 = professional**：Zeku 报的「1 倍显示 1.1」根因是 `vl.f.e("professional") = 1.16(1.16/28mm)`
   （探针实测），于是轮盘点档基准是 1.16 而不是 1.0，`1.0 -> 0.875` 规则根本轮不到，0.8 也就整档消失；
   且大师模式没有 10× 那一格可回收，1× 会彻底不见。日志证据（pid 6885）：
   `ZoomValues.m(professional) = [1(24), 1.16(28), 1.45(35)]`、
   `e2.addClickPoint(0.6)/(1.16)/(2.0)/(3.0)/(2.7)`、`click points sorted: [0.6, 1.16]`。
4. **改法（v76，`Wide21Stop.java`）**：
   - 新增 `installDefaultStopHook`：钩 `vl.f.e(String)`，仅当 mode 含 `professional` 且返回值 ratio≈1.16 时，
     换成一个 `new vl.g("1","24")` → 大师模式的默认广角焦段回到 24mm，相机进门就停在 1×；
   - 新增 `addBackOne`：`1.0` 被换成 `0.875` 后，若列表里还没有 1.0 且未满 6 个，就补调一次 `e2.i(1.0f)`
     （用 `ThreadLocal PASSTHROUGH` 防止再被 1.0→0.875 规则吃掉）。照片模式本来靠 10× 废格子得到 1×，行为不变。
   - 日志：`installed v76`、`default wide stop 1.16 -> 1(24) in professional`、
     `click point 1.0 kept next to 0.875`、`click points sorted: [0.6, 0.875, 1.0]`。
5. **真机证据**（竖屏 1440×3136，20:00—20:15）：
   - 大师模式轮盘 `0.6 / 0.8 / 1× / 2 / 2.7 / 3`，进门就停在 1×（`/tmp/m11.png`）；
   - 大师 0.8× → `IMG20261113200022.jpg` = 3072×4096、focal **5.00**、focal35 **21**、DZ **1.0000**；
   - 大师 2.7× → `IMG20261113200101.jpg` = focal **15.38**、focal35 **65**、DZ **1.0000**（长焦原生，这次场景有距离，验证通过）；
   - 大师 1× → `IMG2026111320010x` = focal35 **24**、DZ **1.1429**；
   - 照片模式重启后仍是 `0.6 / 0.8 / 1× / 2 / 2.7 / 3`，无回归。
6. **清理**：`Wide21AnimProbe` 类删除（连 ModuleEntry 的 import/安装）；探针 marker `wide21w`/`wide21zp`/`wide21anim` 已删，
   设备只剩 `wide21sat`；`module/lafa_look/bin/wide21.sh` 里上一轮「往 HAL 点变焦表塞 0.875/2.7」的实验**已回滚**
   （脚本 `git checkout` 回 v75 版并重新 push，设备上重跑 `on` 后 `pointZoomRatio_Default` 恢复原厂，SAT 仍是 `0.875; 2.7`）。
7. **设备状态**：APK md5 `1e4c6091a0e2a50b1d89cc06aed80ff1`（设备 base.apk 一致）；marker `wide21sat` 开、设置开；
   HAL mounted；相机重启正常（`mCurrentFocus=com.oplus.camera/.Camera`）。

**第七十六轮·续（11-13 20:30—20:45）：动画改走 HAL 原生平滑，自建 ramp 删除**

上一轮「HAL 点变焦表无效」的结论是错的：那次录屏里胶囊一直停在 `1×`，说明测试那一下根本没点中 0.8。
本轮重做，结论反过来 —— **相机自己就能滑，只要 `0.875` / `2.7` 在 `[DivideZoomRatio] pointZoomRatio_Default` 里**。

1. **先证明自建 ramp 不够用**。开诊断日志（`frame v=… cur=… t=…`）实测：420ms 的 ramp 只渲染出 4–13 帧，
   且 `cur`（`view.f.getCurrentZoom()`）几乎不跟着变，典型是
   `frame v=0.875 cur=0.875 t=59` → `frame v=2.7 cur=2.7 t=438` → `done 0.875 -> 2.7 frames=6 cur=2.7`。
   逐帧 `wl.i0.D3(v)` 期间相机没有提交中间变焦值，所以肉眼看仍是硬切（大师模式预览约 12–15fps，更明显）。
2. **静态线索**：`wl.i0` 的变焦相关方法有 `D3(F)`/`R3(FZ)`/`U3(FZ)`/`i3(FFZ)`（`classes12.txt:1177268/1180972/1182522/1188258`），
   其中 `i3` 是 `CameraTest change zoom`（测试路径）；`e2.r0(F)`（`classes12.txt:309890`）通篇只有 AI-HD/SDSR 提示，
   **不调 `D3`** —— 真正的变焦提交不在 App 侧这条链上，这也是自建 ramp 只能「改目标值」却改不动逐帧画面的原因。
3. **重做 HAL 表实验**：`wide21.sh` 的 `WIDE21_POINTZOOM` 从实验开关改成**默认开**（`pz="${WIDE21_POINTZOOM:-1}"`，
   设 `0` 可关）。`killall vendor.qti.camera.provider-service_64` 后新 HAL pid 10723（STIME `20:36:01`），
   设备 `/odm/etc/camera/CameraHWConfiguration.config:1945` 实测：
   `pointZoomRatio_Default = 0.6; 0.875; 1.0; 1.2; 1.48; 1.6666; 2.0; 2.7; 3.0; 3.49; 6.0; 10.0; 12.0; 20.0; 30.0; 60.0; 120.0`。
4. **对照实验（关键）**：临时 `touch` marker `files/jiege/wide21noramp` 关掉自建 ramp（日志里连 `tap target=` 都不再出现），
   由 Zeku 亲手点 `0.8 → 1 → 2.7 → 0.8`（大师模式），他回「**都有**」——四步都有平滑过渡。
   → 动画来源确认是 HAL，不是我们的 ramp。
5. **删掉自建 ramp**：删除 `lafa-port/app/src/main/java/local/jiege/hook/wide/Wide21Anim.java`
   （350+ 行、含 `ValueAnimator`/`ThreadLocal`/`OFF_MARKER` 那一整套），`ModuleEntry.java` 去掉 import 与
   `if (!skip("no_anim")) Wide21Anim.installCamera(classLoader);`，`wide21noramp` marker 一并删除。
   以后动画只靠 HAL，App 侧不再插帧。
6. **验证与状态**：APK md5 `d1b63ab3cf7c8ece034d6f3f69a5d2e7`（设备 base.apk 一致）；重启后日志只有
   `Wide21Stop: installed v76, marker=on`，**没有** `Wide21AnimRamp`；相机正常打开
   （`mCurrentFocus=com.oplus.camera/com.oplus.camera.Camera`）；照片模式轮盘 `3 / 2.7 / 2 / 1× / 0.8 / 0.6`
   （`artifacts/wide21/evidence/r76/wheel_photo_noramp.png`）。
   marker 只剩 `wide21sat`；相机已 force-stop；`/sdcard` 临时图已清。

**教训**：上一轮把「没动画」归因给 HAL 表，是因为验证时**没确认点击真的落在 0.8 上**（胶囊还在 1×）。
点档类实验必须先看胶囊/日志确认目标档位切换成功，再谈现象；否则结论会整个反过来。

**第七十八轮（11-13 21:50—22:40）：哈苏超清（highPixel）里 0.8×=21mm、2.7×=65mm**

1. **机制**：这个模式里每颗镜头只有一个「合法最广档」——超广 0.6、主摄 1.0、长焦 3.0；请求比它更广的比例
   （0.875 / 2.7 / 2.72 / 2.9）会被相机会话重建拒绝（logcat `Camera 3: Unsupported set of inputs/outputs provided`
   → `com.oplus.original.zoomRatio = 1.0`），UI 弹回 1×。关掉我们的 HAL 表（原厂 `CameraSwitchRatio 0.9186; 2.7`）
   重测同样弹回 → **与我们改的 SAT 表无关**，是 50MP 会话组合的限制。
2. **实现**（`Wide21Stop.java` v82 + `Wide21HiRes.java` v87）：
   - highPixel 轮盘只保留相机登记的 `0.6 / 1 / 3` 三档（`e2.i` 里 1.0 不再换 0.875；2.7 与 10.0 两个槽整档跳过）；
   - 显示层把 1.0 写成 `0.8`、3.0 写成 `2.7`（`yl.i.a` / `ZoomSeekBar.e6` / 绘制层），只改文字、不动请求；
   - 拍照请求对这些合法档加 `org.quic.camera2.ref.cropsize.DisableZoomCrop=1`，成片即该镜头满幅（21mm / 65mm）；
   - EXIF 按「这张照片是哪颗镜头拍的」补：读文件自身 `FocalLength`，5.00 → 21、15.38 → 65、2.31（超广角）不动。
3. **两个坑（都已修）**：
   - 50MP 成片不是一次写完：先写约 2.2–2.5MB 的中间 JPEG，再由 `FormatConverter.writeHardwareBufferToFile`
     写正式文件。「一次快门只补一张」的门槛 `MAIN_FILE_MIN` 必须设在两者之间（3MB），否则名额被中间文件用掉、
     正式文件错过窗口（现象：0.8 照片仍是 24mm）。
   - 判断「当前是哪一档」不能读轮盘视图：`view.f.getCurrentZoom()` 在请求构建那一刻不可靠（点 0.6 后仍读到 1.0），
     曾把超广角照片也写成 21mm。改记 `e2.r0(F)` 的入参（用户点档的目标比例）；最终仍以文件自身 `FocalLength` 为准。
4. **验证**（2026-11-13 22:34–22:36，哈苏超清，真机竖/横屏）：
   - 1× → `hp_21mm_1x.jpg`：8192×6144、focal 5.00、35mm **21**、DZ **1.0000**；
   - 0.6× → `hp_16mm_06x.jpg`：4096×3072、focal 2.31、35mm **16**、DZ 6.9264（不再被误写 21）；
   - 2.7× → `hp_65mm_27x.jpg`：8192×6144、focal **15.38**、35mm **65**、DZ **1.0000**（真长焦）；
   - 轮盘 `2.7 / 0.8× / 0.6`（`artifacts/wide21/evidence/r78/hp_wheel_0827_final.png`）。
5. **状态**：APK md5 `ad86862153288505deaaee062a2e016f`（设备 base.apk 一致）；marker 只剩 `wide21sat`；
   HAL mounted（`pointZoomRatio_Default` 含 0.875/2.7、`CameraSwitchRatio = 0.875; 2.7`）；相机正常开关。

