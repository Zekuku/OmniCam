"""Build the lafa symbol spec: Muse's symbols.json plus a structural overlay for the lafa camera.

Target build: **7.006.424** (2026-12-11 OTA, system RMX5200_17.0.2.300). The pre-OTA 7.006.120 index
is still in symbols_work as the historical baseline used to replay the Muse asset; set
OMNICAM_CAM_TAG=lafa_cam only when replaying that build.


The Muse asset (OmniCam-Muse/app/src/main/assets/symbols.json) stays the read-only base; this tool
replaces only the keys in PATCH and writes the result to lafa-port/app/src/main/assets/symbols.json.

Do NOT regenerate the asset from OmniCam-Muse/tools/symbols/sym_*.py: those sources are 65 camera
symbols behind the shipped asset (the whole FilterMenu / FilterStrip / StylePager family that the
legacy filter panel needs), so sym.py would delete them. The overlay is the only way to change the
spec until the sources are brought back in sync.

  python3 tools/spec_lafa.py            build in memory + verify (writes nothing)
  python3 tools/spec_lafa.py --write    write the asset, then verify what was written
  python3 tools/spec_lafa.py --check    verify the asset on disk is exactly the built spec
  python3 tools/spec_lafa.py --diff     show the overlay (old vs new definitions)

Verification is offline against symbols_work/idx_lafa_cam.pkl:
  * camera 313 keys, gallery 37 keys (drift sentinel: the Muse base has 309 / 31)
  * no missing symbol in the camera section
  * every symbol that resolved on the Muse base still resolves (no regression)
  * the 20 patched symbols land on the exact members found by hand (EXPECT)

The evidence for every entry is in docs/symbols-lafa.md; the shorthand used below:
  gg.p        FilterPresenter        ig.k        FilterMenuHolder (the static menu holder)
  T/Handler   com.oplus.camera.feature.filter.view.h (the page indicator's Handler, message 3)
"""
import json
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MUSE = os.path.join(ROOT, "OmniCam-Muse", "app", "src", "main", "assets", "symbols.json")
ASSET = os.path.join(ROOT, "lafa-port", "app", "src", "main", "assets", "symbols.json")
os.environ.setdefault("SYMBOLS_WORK", os.path.join(ROOT, "symbols_work"))
sys.path.insert(0, os.path.join(ROOT, "OmniCam-Muse", "tools", "symbols"))

S = "java.lang.String"
FILTER_MENU = "@FilterMenu"
# The page indicator's Handler: the only class whose code says this, so no class name is needed.
PAGE_INDICATOR_STRINGS = ["handleMessage, unknown message: "]
DATA_MANAGER_GET = "Lcom/oplus/camera/data/DataManager;->g(Lcom/oplus/camera/data/DataKey;Ljava/lang/Object;)V"
DATA_MANAGER_READ = "Lcom/oplus/camera/data/DataManager;->b(Lcom/oplus/camera/data/DataKey;Ljava/lang/Object;)Ljava/lang/Object;"
FILTER_GROUP_TYPES = "Lcom/oplus/camera/filter/FilterGroup;->getTypeList(Z)Ljava/util/List;"
FILTER_GROUP_MANAGER = "Lcom/oplus/camera/filter/FilterGroupManager;"

# The 20 overlaid definitions. New keys: StylePageIndicator*, FilterPresenter.quickVideoGuard.
PATCH = {
    "PopRatio.readForMode": {
        "kind": "method",
        "params": ["com.oplus.camera.data.DataKey", "java.lang.String", "java.lang.String"],
        "ret": "java.lang.String",
        "static": True,
        "strings": ["masterVideo", "telephotoVideo", "retroCamera"],
    },
    # --- POP shutter geometry (M2.5 plan B): structural symbols, no obfuscated field name --------
    # 7.006.424 reshuffled MainShutterButton: b3 is a Bitmap, t4 a boolean, H4 a PathMeasure and j1
    # is gone, and the h3/l3 (RectF) and k1/l1 (int) pairs have identical read/write sets, so no
    # single-point field symbol can be written without a name. The groups below are anchored on
    # methods instead; evidence: artifacts/pop-port/round5-m25/proposal/rea/evidence.md
    # (JADX ev_a4703d29..., ev_150c23a7..., ev_bf848907..., ev_7cfe97b3...).
    "Shutter.draw": {
        "kind": "method",
        "in": "com.oplus.camera.control.MainShutterButton",
        "name": "onDraw",
        "params": ["android.graphics.Canvas"],
        "ret": "void",
    },
    "Shutter.geometry": {
        "kind": "method",
        "in": "com.oplus.camera.control.MainShutterButton",
        "params": ["android.graphics.Canvas"],
        "ret": "void",
        "strings": ["button_color_ring_default", "button_color_ring_theme"],
        "calledBy": ["@Shutter.draw"],
    },
    "Shutter.drawRounded": {
        "kind": "method",
        "in": "com.oplus.camera.control.MainShutterButton",
        "params": ["android.graphics.Canvas", "boolean"],
        "ret": "void",
        "calledBy": ["@Shutter.geometry"],
        "invokes": ["Landroid/graphics/LinearGradient;-><init>(FFFF[I[FLandroid/graphics/Shader$TileMode;)V"],
    },
    "Shutter.ringDraw": {
        "kind": "method",
        "in": "com.oplus.camera.control.MainShutterButton",
        "params": ["android.graphics.Canvas"],
        "ret": "void",
        "calledBy": ["@Shutter.geometry"],
        "invokes": ["Landroid/graphics/PathMeasure;->setPath(Landroid/graphics/Path;Z)V"],
    },
    "Shutter.rects": {
        "kind": "field",
        "in": "com.oplus.camera.control.MainShutterButton",
        "type": "android.graphics.RectF",
        "multi": True,
        "writtenBy": ["@Shutter.geometry"],
    },
    "Shutter.linears": {
        "kind": "field",
        "in": "com.oplus.camera.control.MainShutterButton",
        "type": "android.graphics.LinearGradient",
        "multi": True,
        "readBy": ["@Shutter.drawRounded"],
    },
    "Shutter.sweep": {
        "kind": "field",
        "in": "com.oplus.camera.control.MainShutterButton",
        "type": "android.graphics.SweepGradient",
        "multi": True,
        "readBy": ["@Shutter.geometry"],
        "writtenBy": ["@Shutter.geometry"],
    },
    "Shutter.ringPaint": {
        "kind": "field",
        "in": "com.oplus.camera.control.MainShutterButton",
        "type": "android.graphics.Paint",
        "readBy": ["@Shutter.geometry", "@Shutter.ringDraw"],
    },
    # --- POP 流光 still: the picture writer --------------------------------------------------------
    # e0(File, byte[], HardwareBuffer, long, long) writes the still by file path when data is null
    # and the buffer is a BLOB; it is the only writer that also takes a byte[] and a buffer.
    # 7.006.424: xn.n now names an unrelated one-method class, so the writer is anchored by its
    # signature instead of the class name; the class follows the method (ownerOf, no cycle).
    "StillWriter": {"kind": "class", "ownerOf": "@StillWriter.e0"},
    "StillWriter.e0": {
        "kind": "method",
        "params": ["java.io.File", "byte[]", "android.hardware.HardwareBuffer", "long", "long"],
        "ret": "boolean",
        "static": True,
        "strings": ["writeDataByPath, path: "],
    },
    # --- the page indicator (lafa: view.h), the anchor of the whole style-page family -------------
    # The stock message 3 path is clamp -> store -> apply(styleFilter()) -> syncPalette -> pager;
    # LegacyFilterPanel.selectPage() repeats exactly that sequence, so these anchors are the same
    # methods the stock camera calls when a page of the strip is selected.
    "StylePageIndicator": {"kind": "class", "strings": PAGE_INDICATOR_STRINGS},
    "StylePageIndicator.handleMessage": {
        "kind": "method",
        "in": "@StylePageIndicator",
        "name": "handleMessage",  # framework override name, not obfuscated
        "params": ["android.os.Message"],
        "ret": "void",
    },
    # --- the filter menu holder (lafa: ig.k, a static holder; the Muse one was an instance) --------
    # The old fingerprint (strings "FilterEffectUIManager") also matches gg.p itself, so the holder
    # is anchored by what it hands out instead: the one class with a method returning @FilterMenu.
    "FilterMenuHolder": {"kind": "class", "ownerOf": "@FilterMenuHolder.menu"},
    "FilterMenuHolder.menu": {"kind": "method", "params": [], "ret": FILTER_MENU},
    "FilterMenuHolder.title": {"kind": "method", "in": "@FilterMenuHolder", "params": [S], "ret": "void"},
    # menus: name "P" matched gg.p.P, a static AtomicBoolean. Anchor on the type instead.
    "FilterPresenter.menus": {"kind": "field", "in": "@FilterPresenter", "type": "@FilterMenuHolder"},
    # --- the style pages (palette filters / master presets) --------------------------------------
    # syncPalette: the only FilterPresenter method that sets the menu title.
    "FilterPresenter.syncPalette": {
        "kind": "method",
        "in": "@FilterPresenter",
        "params": [],
        "ret": "void",
        "invokes": ["@FilterMenuHolder.title"],
    },
    # palette: the single boolean syncPalette asks ("is the palette in play").
    "FilterPresenter.palette": {
        "kind": "method",
        "in": "@FilterPresenter",
        "params": [],
        "ret": "boolean",
        "calledBy": ["@FilterPresenter.syncPalette"],
    },
    # styleMode: the boolean gate of the message 3 branch.
    "FilterPresenter.styleMode": {
        "kind": "method",
        "in": "@FilterPresenter",
        "params": [],
        "ret": "boolean",
        "calledBy": ["@StylePageIndicator.handleMessage"],
    },
    # clampStyle: the only (int,int)->boolean in FilterPresenter. It no longer lists styleTarget as a
    # field constraint: styleTarget is defined from it, and the two would wait for each other.
    "FilterPresenter.clampStyle": {
        "kind": "method",
        "in": "@FilterPresenter",
        "params": ["int", "int"],
        "ret": "boolean",
    },
    # styleTarget: the int clampStyle writes; handleMessage then reads it as storeStyle's argument.
    "FilterPresenter.styleTarget": {
        "kind": "field",
        "in": "@FilterPresenter",
        "type": "int",
        "writtenBy": ["@FilterPresenter.clampStyle"],
    },
    # storeStyle: the handler's other int argument, the one that persists the page (same data key
    # that styleCurrent reads); applyFilter is called from the same place but stores nothing.
    "FilterPresenter.storeStyle": {
        "kind": "method",
        "in": "@FilterPresenter",
        "params": ["int"],
        "ret": "void",
        "calledBy": ["@StylePageIndicator.handleMessage"],
        "invokes": [DATA_MANAGER_GET],
    },
    # styleCurrent: current index, overridden by the stored style. Requiring only currentIndex and
    # the data read would also match groupIndex, which builds its answer from FilterGroup types.
    "FilterPresenter.styleCurrent": {
        "kind": "method",
        "in": "@FilterPresenter",
        "params": [],
        "ret": "int",
        "invokes": ["@FilterPresenter.currentIndex", DATA_MANAGER_READ],
        "notInvokes": [FILTER_GROUP_TYPES],
    },
    # styleFilter: the Muse constraints already fit; it only failed because styleCurrent was missing.
    "FilterPresenter.styleFilter": {
        "kind": "method",
        "in": "@FilterPresenter",
        "params": [],
        "ret": "int",
        "strings": ["com.oplus.camera.feature.capture_params"],
        "invokes": ["@FilterPresenter.styleCurrent", "Ljava/lang/Math;->max(II)I"],
    },
    # paletteList: reloadStrip branches on it to list the style pages (fg.e.k + currentIndex) instead
    # of the filters (fg.e.q + video/group index). "A" is the video/group index flag, excluded by the
    # one writer that touches it but not the style flag; quickVideoGuard exists only for that.
    "FilterPresenter.quickVideoGuard": {
        "kind": "method",
        "in": "@FilterPresenter",
        "name": "onQuickVideoStateChanged",
    },
    "FilterPresenter.paletteList": {
        "kind": "field",
        "in": "@FilterPresenter",
        "type": "boolean",
        "readBy": ["@FilterPresenter.reloadStrip"],
        "notWrittenBy": ["@FilterPresenter.quickVideoGuard"],
    },
    # --- the mode name the hooks read through the presenter --------------------------------------
    # The Muse softLightIndex read the field directly; lafa's calls getCameraMode() instead, so the
    # readBy link is gone. The class com.oplus.camera.feature.arch.mvp.x keeps its source names.
    "FeaturePresenter.modeName": {
        "kind": "field",
        "in": "@FeaturePresenter",
        "name": "mModeName",
        "type": S,
    },
    # --- GR / soft light / zoom, for the hooks that are not installed on lafa yet ------------------
    # "refresh the effect entry, and return at once when GR is supported": the one ()V in
    # CaptureParams that both asks GrSupport and posts a UI task.
    "CaptureParams.refreshEffectEntry": {
        "kind": "method",
        "in": "@CaptureParams",
        "params": [],
        "ret": "void",
        "invokes": [
            "@GrSupport.supported",
            "Lcom/oplus/camera/common/thread/ThreadManager;->m(Ljava/lang/Runnable;)V",
        ],
    },
    # The per-mode soft light lists: lafa takes the listener explicitly and is no longer static, so
    # the parameters keep only the int and the mode name. Both matches are the pair the Muse spec
    # described (type list and name-id list).
    "SoftLight.typesForMode": {
        "kind": "method",
        "params": ["int", None, S],
        "ret": "java.util.List",
        "multi": True,
        "fields": [
            FILTER_GROUP_MANAGER + "->sSoftLightFilterGroup:Lcom/oplus/camera/filter/FilterGroup;",
            FILTER_GROUP_MANAGER + "->sLightingFilterGroup:Lcom/oplus/camera/filter/FilterGroup;",
        ],
    },
    # fadeLabels: the label animator's listener calls it to apply alpha/colour to the label paints;
    # the base class's version is an empty method, which is why ZoomBase overrides it.
    "Zoom.fadeLabels": {
        "kind": "method",
        "in": "com.oplus.camera.feature.zoom.view.ZoomSeekBar",
        "params": [],
        "ret": "void",
        "invokes": ["Landroid/graphics/Paint;->setAlpha(I)V"],
    },
    # --- the stock flash/torch default reset (mode memory) ----------------------------------------
    # jd.d.H runs on capture-session creation (every mode switch that reopens the camera) and writes
    # the flash preference back to its default, which undoes ModeStateSplit's per-mode restore. The
    # hook re-applies the mode's value after this returns. The exact log string is unique in the dex.
    "Flash.resetDefaults": {
        "kind": "method",
        "params": [],
        "ret": "void",
        "strings": ["resetFlashAndTorchDefaultToData"],
    },
    # --- camera 7.006.424: the ringer check moved into its own helper -----------------------------
    # 7.006.120 had the "checkRingerModeReady" path and ConditionVariable.block inside unsilence
    # itself; 7.006.424 moved them into a no-arg helper that unsilence now calls. Field order did
    # not change, so ringerMode is still the int written by refresh and read by unsilence.
    "SoundPlayer.checkRinger": {
        "kind": "method",
        "in": "@SoundPlayer",
        "params": [],
        "ret": "void",
        "strings": ["checkRingerModeReady"],
    },
    "SoundPlayer.unsilence": {
        "kind": "method",
        "in": "@SoundPlayer",
        "params": ["long"],
        "ret": "void",
        "invokes": ["@SoundPlayer.checkRinger"],
    },
    "SoundPlayer.silence": {
        "kind": "method",
        "in": "@SoundPlayer",
        "params": ["long"],
        "ret": "void",
        "strings": ["com.oplus.blockVibration.delay"],
        "notInvokes": ["@SoundPlayer.checkRinger"],
    },
    "SoundPlayer.ringerMode": {
        "kind": "field",
        "in": "@SoundPlayer",
        "type": "int",
        "writtenBy": ["@SoundPlayer.refresh"],
        "readBy": ["@SoundPlayer.unsilence"],
    },
    # ShutterSound reads the camera's own sound switch through this DataKey class (round 309).
    "Keys.shutterSound": {
        "kind": "class",
        "clinitStrings": ["pref_camera_sound_key"],
        "staticFieldTypes": ["com.oplus.camera.data.DataKey"],
        "multi": True,
    },
    # --- camera 7.006.424: the LUT manager gained a field, so the fields moved by one slot --------
    # 7.006.120: L=helper, M=int(index), N=bool, O=int(camera cache), P=String(mode).
    # 7.006.424: L=inner class, M=bool, N=helper, O=int(index), P=bool, Q=int(camera cache), R=String.
    # Bytecode: load() compares arg0 (type) with the index and arg1 (camera) with the other int, then
    # writes them back; in 424 that is O(arg0) / Q(arg1). So the int the GR redirect resets is O.
    "Lut3d.mode": {
        "kind": "field",
        "in": "com.oplus.camera.common.utils.Lut3dDataManager",
        "type": "java.lang.String",
        "readBy": ["@Lut3d.update"],
        "writtenBy": ["@Lut3d.load"],
    },
    "Lut3d.index": {
        "kind": "field",
        "in": "com.oplus.camera.common.utils.Lut3dDataManager",
        "name": "O",
        "type": "int",
    },
    # --- camera 7.006.424: the palette helper moved out of Lut3dDataManager ----------------------
    # Same shape, strings and call count as the old g (static, (String)->boolean, palette key), now
    # in the config class; only that feature key keeps it unique among the 167 static (String)->Z.
    "Lut3dData.paletteMode": {
        "kind": "method",
        "params": ["java.lang.String"],
        "ret": "boolean",
        "static": True,
        "strings": ["com.oplus.feature.color.palette.support"],
    },
    # --- camera 7.006.424: the seek bar methods were renamed, the bodies did not change ----------
    # select: the (int,boolean) that bounces the change to the main thread; scrollTo: the plain
    # (int) that animates nothing else (x(I)V also posts invalidate but runs HSScaleBar.l()V first).
    "ScaleBar.select": {
        "kind": "method",
        "in": "com.oplus.camera.coui.seekbar.HSScaleBar",
        "params": ["int", "boolean"],
        "ret": "void",
        "invokes": ["Lcom/oplus/camera/common/thread/ThreadManager;->m(Ljava/lang/Runnable;)V"],
    },
    "ScaleBar.scrollTo": {
        "kind": "method",
        "in": "com.oplus.camera.coui.seekbar.HSScaleBar",
        "params": ["int"],
        "ret": "void",
        "invokes": ["Landroid/view/View;->postInvalidate()V"],
        "notInvokes": ["Lcom/oplus/camera/coui/seekbar/HSScaleBar;->l()V"],
    },
    # --- camera 7.006.424: the gallery editor launcher gained one boolean parameter --------------
    # The GR hook only rewrites args[1] (the picture path), so the extra argument needs no Java change.
    "Util.openEditor": {
        "kind": "method",
        "in": "com.oplus.camera.util.Util",
        "params": ["android.app.Activity", "java.lang.String", "boolean", "boolean", "java.lang.String", "boolean"],
        "ret": "boolean",
        "static": True,
        "strings": ["android.intent.action.EDIT"],
    },
    # --- POP 调节面板喂值（M2.2）------------------------------------------------------------
    # 7.006.424 删掉了 120 版的面板类 nf.o2 与 coui 读值助手，这里改成结构指纹：
    # menu = 唯一 (int,boolean)void 且用 "retro_0" 的方法（它把每个条目的当前值写回条目）；
    # host = 它的 owner（单向 ownerOf，menu 不带 in，避免环）；
    # items = host 里被 menu 读取的唯一 ArrayList；
    # panel = canonical 监听器 (int, DataKey)void，全局只定义这一份（M2.1 只引用）。
    "POP.adjust.menu": {
        "kind": "method",
        "params": ["int", "boolean"],
        "ret": "void",
        "strings": ["retro_0"],
    },
    "POP.adjust.host": {"kind": "class", "ownerOf": "@POP.adjust.menu"},
    "POP.adjust.items": {
        "kind": "field",
        "in": "@POP.adjust.host",
        "type": "java.util.ArrayList",
        "readBy": ["@POP.adjust.menu"],
    },
    "POP.adjust.panel": {
        "kind": "method",
        "params": ["int", "com.oplus.camera.data.DataKey"],
        "ret": "void",
        "strings": ["applyEffect: FilterPresenter is null"],
    },
    # --- POP 调节 capture request 写入口（M2.1）---------------------------------------------
    # 7.006.424 删掉了 120 版的 eb.s、BaseMode.{y6,N4,Y3,i4} 与 store 的 v(Key,Object,boolean)：
    # keys = <clinit> 造四个 com.oplus.manualTone.* Key 的类（运行期按 key.getName() 取四个对象）；
    # setter.* = BaseMode 里唯一写对应预览 key、且只被 canonical 监听器调用的 (int)void；
    # storeWrite = 唯一 (Key,Object,boolean)void 且用 "OneCameraImpl" 的写方法（无 in）。
    "POP.adjust.keys": {
        "kind": "class",
        "clinitStrings": [
            "com.oplus.manualTone.saturation",
            "com.oplus.manualTone.contrast",
            "com.oplus.manualTone.cold.warm",
            "com.oplus.manualTone.cyan.magenta",
        ],
        "staticFieldTypes": ["android.hardware.camera2.CaptureRequest$Key"],
    },
    "POP.adjust.setter.sat": {
        "kind": "method",
        "in": "com.oplus.camera.module.BaseMode",
        "params": ["int"],
        "ret": "void",
        "strings": ["func_support_video_basic_tone"],
        "fields": ["Lcom/oplus/ocs/camera/CameraParameter;->KEY_MASTER_MODE_SATURATION:Lcom/oplus/ocs/camera/CameraParameter$PreviewKey;"],
        "calledBy": ["@POP.adjust.panel"],
    },
    "POP.adjust.setter.light": {
        "kind": "method",
        "in": "com.oplus.camera.module.BaseMode",
        "params": ["int"],
        "ret": "void",
        "strings": ["func_support_video_basic_tone"],
        "fields": ["Lcom/oplus/ocs/camera/CameraParameter;->KEY_MASTER_MODE_CONTRAST:Lcom/oplus/ocs/camera/CameraParameter$PreviewKey;"],
        "calledBy": ["@POP.adjust.panel"],
    },
    "POP.adjust.setter.tone": {
        "kind": "method",
        "in": "com.oplus.camera.module.BaseMode",
        "params": ["int"],
        "ret": "void",
        "strings": ["func_support_video_basic_tone"],
        "fields": ["Lcom/oplus/ocs/camera/CameraParameter;->KEY_MASTER_MODE_CYAN_MAGENTA:Lcom/oplus/ocs/camera/CameraParameter$PreviewKey;"],
        "calledBy": ["@POP.adjust.panel"],
    },
    "POP.adjust.setter.temp": {
        "kind": "method",
        "in": "com.oplus.camera.module.BaseMode",
        "params": ["int"],
        "ret": "void",
        "strings": ["func_support_video_basic_tone"],
        "fields": ["Lcom/oplus/ocs/camera/CameraParameter;->KEY_MASTER_MODE_COLD_WARM:Lcom/oplus/ocs/camera/CameraParameter$PreviewKey;"],
        "calledBy": ["@POP.adjust.panel"],
    },
    "POP.adjust.storeWrite": {
        "kind": "method",
        "params": ["android.hardware.camera2.CaptureRequest$Key", "java.lang.Object", "boolean"],
        "ret": "void",
        "strings": ["OneCameraImpl"],
    },
    # --- POP 成片 palette 参数容器（M4.3，7.006.424）---------------------------------------
    # EventMessageCaptureRequestStage has two ib.u$e implementants: C (ib.u$f, the request
    # callback interface selected by Stage.request) and D (ib.u$h, the parameter container that
    # jg.u.onPrepareCaptureRequest actually writes). The hardware type ib.u$h is unique among
    # the stage's fields, so select D by type without hard-coding the obfuscated field name.
    "Stage.parameters": {
        "kind": "field",
        "in": "com.oplus.camera.protocal.event.message.deviceProtocol.deviceControlRequest.EventMessageCaptureRequestStage",
        "type": "ib.u$h",
    },
    # POP 基础滤镜（M2.3，REA 证据见 artifacts/pop-port/round5-m23/proposal/rea/）。
    # 7.006.424 只有一个类实现 com.oplus.camera.filter.IEffectProcessor（DexKit replay 与
    # 38/38 dex 的 dexdump 接口表扫描双向一致）；getSupportEffectFlags() 是预览门控的唯一来源，
    # 渲染器用 flags & preview.getEffectFlag() 决定是否跑该 preview。类锚点只用 ifaces，
    # 方法只用 in/params/ret/strings——不写 name，也没有 class↔method 互指。
    "EffectProcessor": {
        "kind": "class",
        "ifaces": ["com.oplus.camera.filter.IEffectProcessor"],
    },
    "EffectProcessor.supportFlags": {
        "kind": "method",
        "in": "@EffectProcessor",
        "params": [],
        "ret": "int",
        "strings": ["pref_filter_process_key"],
    },
}

# Where each patched symbol must land on camera 7.006.120. A symbol that is unique but wrong is the
# failure this catches (the Muse spec's own FilterMenuHolder bug was exactly that).
# Gallery overlay: the watermark symbols added for gallery 17.24.84 (round 336). They live here so the
# shipped asset can still be rebuilt from the Muse base alone (spec_lafa.py was the only entry until
# those rounds edited the asset directly; keeping them here restores that guarantee).
GALLERY_PATCH = {
    "Section.generalPage": {
        "kind": "method",
        "in": "com.oplus.gallery.photoeditor.editingvvm.watermarkCamera.WatermarkCameraSection",
        "params": [],
        "ret": "void",
        "fields": ["Lcom/oplus/gallery/photoeditor/R$id;->camera_style_lumo_item_title_image:I"],
    },
    "Section.showXpanStyle": {
        "kind": "method",
        "in": "com.oplus.gallery.photoeditor.editingvvm.watermarkCamera.WatermarkCameraSection",
        "params": [],
        "ret": "kotlin.Pair",
        "strings": ["WatermarkMasterVM/ShowHasselXpanStyle"],
    },
    "Personalized.style": {
        "kind": "field",
        "in": "com.oplus.gallery.photoeditor.editingvvm.watermarkpersonalized.WatermarkPersonalizedEditSection",
        "type": "java.lang.String",
        "writtenBy": ["@Personalized.setup"],
    },
    "Personalized.labels": {
        "kind": "field",
        "in": "com.oplus.gallery.photoeditor.editingvvm.watermarkpersonalized.WatermarkPersonalizedEditSection",
        "type": "java.util.List",
        "readBy": ["@Personalized.setup"],
        "notWrittenBy": ["@Personalized.setup"],
    },
    "MasterVM.realmeBrand": {
        "kind": "method",
        "in": "com.oplus.gallery.photoeditor.editingvvm.watermarkmaster.WatermarkMasterVM",
        "static": True,
        "params": [],
        "ret": "boolean",
        "strings": ["is_realme_brand"],
    },
    "MasterVM.seriesList": {
        "kind": "method",
        "in": "com.oplus.gallery.photoeditor.editingvvm.watermarkmaster.WatermarkMasterVM",
        "static": True,
        "params": ["com.oplus.gallery.photoeditor.editingvvm.watermarkmaster.WatermarkMasterVM", "boolean"],
        "ret": "java.util.ArrayList",
        "strings": ["feature_is_support_hassel_watermark"],
    },
    "MasterVM.videoHasselStyles": {
        "kind": "method",
        "in": "com.oplus.gallery.photoeditor.editingvvm.watermarkmaster.WatermarkMasterVM",
        "params": [],
        "ret": "java.util.ArrayList",
        "invokes": ["Lcom/oplus/gallery/framework/abilities/watermark/masterstyle/WatermarkMasterStyle$Companion;->getBuiltInVideoHasselTextStyles()Ljava/util/List;"],
    },
    "MasterVM.hasselStyles": {
        "kind": "method",
        "in": "com.oplus.gallery.photoeditor.editingvvm.watermarkmaster.WatermarkMasterVM",
        "params": ["boolean"],
        "ret": "java.util.List",
        "invokes": ["Lcom/oplus/gallery/framework/abilities/watermark/masterstyle/WatermarkMasterStyle$Companion;->getBuiltInHasselStyles(ZZ)Ljava/util/List;"],
    },
}

# Muse base symbols dropped on purpose:
# - SoundPlayer.refreshedInts: the 7.006.424 DataKey class moved (Keys.shutterSound).
# - Shutter.b3/t4/H4/j1: 7.006.424 no longer has geometry fields under those names (b3 is a
#   Bitmap, t4 a boolean, H4 a PathMeasure, j1 is absent). M2.5 rebuilt the shutter geometry on
#   structural symbols (Shutter.draw/geometry/drawRounded/ringDraw/rects/linears/sweep/ringPaint),
#   so the four bare names stay out; PopShutterGeometry never asks for them any more.
REMOVED_CAMERA = {
    "SoundPlayer.refreshedInts",
    "Shutter.b3", "Shutter.t4", "Shutter.H4", "Shutter.j1",
}

# Where each patched symbol must land on camera 7.006.424 (2026-12-11 OTA). The 7.006.120 labels
# this table used before the OTA are in docs/symbols-lafa.md; the structural constraints did not
# change, only the obfuscated names. A symbol that is unique but wrong is still the failure this
# catches (the Muse spec's own FilterMenuHolder bug was exactly that).
EXPECT = {
    "PopRatio.readForMode": "pa.v0.b",
    # M2.5 plan B landing members (REA-confirmed; proposal/replay.txt reproduces every line).
    "Shutter.draw": "com.oplus.camera.control.MainShutterButton.onDraw",
    "Shutter.geometry": "com.oplus.camera.control.MainShutterButton.k5",
    "Shutter.drawRounded": "com.oplus.camera.control.MainShutterButton.b6",
    "Shutter.ringDraw": "com.oplus.camera.control.MainShutterButton.f6",
    "Shutter.rects": [
        "com.oplus.camera.control.MainShutterButton.c3", "com.oplus.camera.control.MainShutterButton.d3",
        "com.oplus.camera.control.MainShutterButton.e3", "com.oplus.camera.control.MainShutterButton.f3",
        "com.oplus.camera.control.MainShutterButton.g3", "com.oplus.camera.control.MainShutterButton.h3",
        "com.oplus.camera.control.MainShutterButton.i3", "com.oplus.camera.control.MainShutterButton.j3",
        "com.oplus.camera.control.MainShutterButton.k3", "com.oplus.camera.control.MainShutterButton.l3",
        "com.oplus.camera.control.MainShutterButton.m3", "com.oplus.camera.control.MainShutterButton.n3",
    ],
    "Shutter.linears": ["com.oplus.camera.control.MainShutterButton.I4", "com.oplus.camera.control.MainShutterButton.J4"],
    "Shutter.sweep": ["com.oplus.camera.control.MainShutterButton.u4"],
    "Shutter.ringPaint": "com.oplus.camera.control.MainShutterButton.t3",
    "StylePageIndicator": "com.oplus.camera.feature.filter.view.m",
    "StylePageIndicator.handleMessage": "com.oplus.camera.feature.filter.view.m.handleMessage",
    "FilterPresenter.quickVideoGuard": "jg.u.onQuickVideoStateChanged",
    "FilterMenuHolder": "lg.i",
    "FilterMenuHolder.menu": "lg.i.c",
    "FilterMenuHolder.title": "lg.i.k",
    "FilterPresenter.menus": "jg.u.c",
    "FilterPresenter.palette": "jg.u.V2",
    "FilterPresenter.styleMode": "jg.u.L2",
    "FilterPresenter.clampStyle": "jg.u.A1",
    "FilterPresenter.styleTarget": "jg.u.Y0",
    "FilterPresenter.storeStyle": "jg.u.o3",
    "FilterPresenter.styleCurrent": "jg.u.b2",
    "FilterPresenter.styleFilter": "jg.u.a2",
    "FilterPresenter.syncPalette": "jg.u.t1",
    "FilterPresenter.paletteList": "jg.u.A",
    "FeaturePresenter.modeName": "com.oplus.camera.feature.arch.mvp.x.mModeName",
    "CaptureParams.refreshEffectEntry": "nf.q.L2",
    "SoftLight.typesForMode": ["ig.c.s", "ig.c.u"],
    "Zoom.fadeLabels": "com.oplus.camera.feature.zoom.view.ZoomSeekBar.a4",
    "ZoomBase.fadeLabels": "ab.q.a4",  # follows Zoom.fadeLabels through overrideOf
    "StillWriter.e0": "yn.p.e0",
    "Flash.resetDefaults": "md.e.H",
    # POP 调节（M2.2，REA 证据见 artifacts/pop-port/round5-m2x/proposal/m22-landing.json）
    "POP.adjust.menu": "qf.l2.X",
    "POP.adjust.host": "qf.l2",
    "POP.adjust.items": "qf.l2.p",
    "POP.adjust.panel": "yq.y$d.a",
    # POP 调节 capture request（M2.1，REA 见 artifacts/pop-port/round5-m2x/proposal/m21-rea.md）
    "POP.adjust.keys": "ib.r",
    "POP.adjust.setter.sat": "com.oplus.camera.module.BaseMode.x6",
    "POP.adjust.setter.light": "com.oplus.camera.module.BaseMode.B3",
    "POP.adjust.setter.tone": "com.oplus.camera.module.BaseMode.W3",
    "POP.adjust.setter.temp": "com.oplus.camera.module.BaseMode.h4",
    "POP.adjust.storeWrite": "ib.v0.w",
    "Stage.parameters": "com.oplus.camera.protocal.event.message.deviceProtocol.deviceControlRequest.EventMessageCaptureRequestStage.D",
    # POP 基础滤镜（M2.3）：REA 解出的类 cg.p / 方法 cg.p.getSupportEffectFlags（EffectHandler.java）
    "EffectProcessor": "cg.p",
    "EffectProcessor.supportFlags": "cg.p.getSupportEffectFlags",
}

# The 16 symbols that were missing on the Muse spec before the overlay (HANDOFF §7).
MISSING_BEFORE = {
    "CaptureParams.refreshEffectEntry", "SoftLight.typesForMode", "FeaturePresenter.modeName",
    "Zoom.fadeLabels", "ZoomBase.fadeLabels", "FilterMenuHolder.menu", "FilterMenuHolder.title",
    "FilterPresenter.palette", "FilterPresenter.styleMode", "FilterPresenter.styleTarget",
    "FilterPresenter.paletteList", "FilterPresenter.storeStyle", "FilterPresenter.styleCurrent",
    "FilterPresenter.clampStyle", "FilterPresenter.styleFilter", "FilterPresenter.syncPalette",
}

# POP M2.2 新增 {POP.adjust.panel, POP.adjust.menu, POP.adjust.host, POP.adjust.items}，len=4；
# POP M2.1 新增 {POP.adjust.keys, setter.sat/light/tone/temp, storeWrite}，len=6。
# POP M2.5 新增 {Shutter.draw/geometry/drawRounded/ringDraw/rects/linears/sweep/ringPaint}，len=8。
# POP M2.3 新增 {EffectProcessor, EffectProcessor.supportFlags}，len=2。
# POP M4.3 新增 {Stage.parameters}，len=1。
# 公式：合并前实测 camera 数 + len(新 fragment)。没有手抄总数，--check 会自己数。
CAMERA_KEYS = 313 + 4 + 6 + 8 + 2 + 1 + 1  # Includes the POP M5 per-mode ratio resolver.
# 313 = 309 in the Muse base - 5 dropped symbols (refreshedInts, 4 POP shutter fields)
#                  + the overlay additions (anchor family, still writer, flash reset, shutter key,
#                  ringer mode) + SoundPlayer.checkRinger (7.006.424 split the ringer check out)
GALLERY_KEYS = 37  # 31 in the Muse base + the six watermark symbols from round 336


def build():
    """Muse's spec with the camera and gallery overlays applied."""
    spec = json.load(open(MUSE, encoding="utf-8"))
    for key in REMOVED_CAMERA:
        spec["camera"].pop(key, None)
    spec["camera"].update(PATCH)
    spec["gallery"].update(GALLERY_PATCH)
    return spec


def render(spec):
    """The asset text, byte-identical to the Muse file apart from the overlaid keys."""
    return json.dumps(spec, ensure_ascii=False, indent=1) + "\n"


def label(hit):
    """Symbol target as "class.member" (class only for a class symbol)."""
    if isinstance(hit, dict):
        return hit["class"][1:-1].replace("/", ".") + ("." + hit["name"] if "name" in hit else "")
    raise TypeError(hit)


CAM_TAG = os.environ.get("OMNICAM_CAM_TAG", "lafa_cam_424")


def replay(spec, section="camera", tag=None):
    """Resolved / missing buckets for one section, with the same rules as replay_lafa.py."""
    import spec_eval

    tag = tag or (CAM_TAG if section == "camera" else "lafa_gal")
    results = spec_eval.Replay(tag, spec[section]).run()
    resolved, multi, missing = {}, {}, {}
    for sid, hits in results.items():
        if isinstance(hits, str):
            missing[sid] = hits
        elif spec[section][sid].get("multi"):
            (multi if hits else missing)[sid] = hits
        elif len(hits) == 1:
            resolved[sid] = hits[0]
        else:
            missing[sid] = hits
    return resolved, multi, missing


def verify(spec, quiet=False):
    """The four offline checks; returns the number of failures."""
    failures = []
    report = print if not quiet else (lambda *a, **k: None)

    def check(ok, message):
        report(("  ok   " if ok else "  FAIL ") + message)
        if not ok:
            failures.append(message)

    report(f"== keys: camera {len(spec['camera'])}, gallery {len(spec['gallery'])}")
    check(len(spec["camera"]) == CAMERA_KEYS, f"camera has {CAMERA_KEYS} symbols")
    check(len(spec["gallery"]) == GALLERY_KEYS, f"gallery has {GALLERY_KEYS} symbols")

    base = json.load(open(MUSE, encoding="utf-8"))
    base_resolved, _, base_missing = replay(base, tag="lafa_cam")
    report(f"== Muse base: {len(base_resolved)} resolved, {len(base_missing)} missing")
    check(set(base_missing) == MISSING_BEFORE,
          f"the Muse base misses exactly the {len(MISSING_BEFORE)} documented symbols")

    resolved, multi, missing = replay(spec)
    report(f"== lafa: {len(resolved)} resolved, {len(multi)} multi, {len(missing)} missing")
    check(not missing, "no symbol is missing" + ("" if not missing else ": " + ", ".join(sorted(missing))))
    lost = sorted(set(base_resolved) - set(resolved) - REMOVED_CAMERA)
    check(not lost, "every symbol resolved on the Muse base still resolves" + ("" if not lost else ": " + ", ".join(lost)))

    wrong = []
    for sid, want in EXPECT.items():
        if sid not in spec["camera"]:
            wrong.append(f"{sid}: absent from the spec")
            continue
        got = [label(h) for h in (multi.get(sid) or [resolved[sid]] if sid in multi or sid in resolved else [])]
        want_list = want if isinstance(want, list) else [want]
        if sorted(got) != sorted(want_list):
            wrong.append(f"{sid}: {got} != {want_list}")
    check(not wrong, f"all {len(EXPECT)} patched symbols land on the intended members"
                     + ("" if not wrong else ": " + "; ".join(wrong)))

    gallery_resolved, _, gallery_missing = replay(spec, "gallery")
    check(not gallery_missing, f"gallery still resolves all {len(gallery_resolved)} symbols")

    report(f"== {len(PATCH)} patches, {len(failures)} failure(s)")
    return len(failures)


def diff():
    base = json.load(open(MUSE, encoding="utf-8"))["camera"]
    for key, definition in PATCH.items():
        old = base.get(key)
        print(f"\n### {key}")
        print("  old:", json.dumps(old, ensure_ascii=False) if old else "(new symbol)")
        print("  new:", json.dumps(definition, ensure_ascii=False))


def main():
    if "--diff" in sys.argv:
        diff()
        return 0
    spec = build()
    text = render(spec)
    if "--write" in sys.argv:
        with open(ASSET, "w", encoding="utf-8") as out:
            out.write(text)
        print(f"wrote {os.path.relpath(ASSET, ROOT)} ({len(text)} bytes)")
    if "--check" in sys.argv:
        on_disk = open(ASSET, encoding="utf-8").read()
        if on_disk != text:
            print("FAIL the asset on disk differs from the built spec; run --write")
            return 1
        print("  ok   the asset on disk is the built spec")
    return 1 if verify(spec) else 0


if __name__ == "__main__":
    sys.exit(main())
