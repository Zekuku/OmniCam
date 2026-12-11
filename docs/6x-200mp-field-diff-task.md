# 任务书：6× 真高像素 A5 —— 打出 6× 与 2.7× 的请求字段，做「字段口径纠正」

> 交接给新窗口（2026-11-30 深夜，第 232 轮后）。开工按 AGENTS.md：读 AGENTS.md → git status --short → HANDOFF §0 + 第 229–232 轮 → tools/phone.sh status（只读不借租约）。
> **不要重做**第 229–232 轮已经证伪/已完成的实验（见 §2）。本任务只做「字段对比 → 纠正一个字段 → 判决 60 → 实拍」。

## 0. 一句话

6×（144mm）在哈苏超清里是我们模块用「焦段拓展」强开的档位；现在它和 2.7× 在 APS 判决树里拿到的字段口径不一致，导致 200M 判决出不来。
**先把 6× 与 2.7× 这一拍的请求字段逐项打出来对比，找出哪个字段是强开档没补对的，只修那一个；判决稳定读到 60 之后，才拍照验收 40.9MP。**

## 1. 现状（截至第 232 轮，可直接引用）

- **目标**：普通 6×（不选 2 亿）按 200MP 会话/流采集，APS 用 200M 计划按 DZ 裁切，落成 ≥40MP 真实像素（理论 7384×5539 裁切 → 输出 6144×8192）。
- **会话侧已通**：hook `com.oplus.ocs.camera.CameraDeviceConfig$Builder#setPictureConfig / #setPreviewConfig`，在 marker 下把 tele 的 picture 8192×6144→16384×12288、preview 4096×3072→1920×1440。OCS 实测按 16384×12288 建流（`capture_raw10_size_200m` / `raw_output` / `raw10_high_output`），**预览正常不卡**。证据：`artifacts/6x-200mp/evidence/rewritten-session-6x.txt`、`session-streams.md`。
- **判决在另一个进程**：APS 判决由独立进程执行，相机 App 里 hook 不到判决入参（`APSClient.previewDecision`、`ApsPreviewDecisionParam` 构造/设值、AIDL Proxy 都试过，不触发）；**但判决结果可读**：`CameraPreviewCallbackAdapter$PreviewResult#get` 的 `KEY_PREVIEW_FEATURE_TYPE` / `KEY_PREVIEW_SENSOR_MODE`（探针 `HighPixel200mDecision` 已有，限流 2 s）。
- **判决的变焦口径（重要）**：
  - 2.7×（长焦原生）→ 判决树/请求标签是 **1.0**（`com.oplus.original.zoomRatio=1.0`）；原厂 200M 节点要求 `zoomRatio < 1.01`，就是按这个口径写的。
  - 6× → 请求标签 `display.zoom.ratio.value=6.0`、`original.zoomRatio=2.0`；而 EXIF 的真实 DZ 是 **2.2187**（按真实镜头 2.7 算：6/2.7044）。
  - 结论：**App 内部按 3.0 算长焦原生（6/3=2.0），真实镜头是 2.7（6/2.7=2.22）**——这就是强开 6× 档可能没对齐的口径。
- **判决实验（只读，全部未拍摄）**：
  - 200M 节点窗口放宽 + 剥人脸/lux/drc 门槛 + 会话 200M：**2.7× 判决能读到 60/sensor5**（200M 计划可被选中）。
  - 6×：即使把变焦条件**整个删掉**（只留 logicCameraId=4 + captureMode=AI_HIGH_PIXEL），仍不出 60（回退 91；把节点改要求 logicCameraId=5 时回退 63）。
  - 把 200M 节点提到决策链最前也没用。
  - → **6× 的卡点不是变焦值，而是 logicCameraId / captureMode（或同类身份字段）在 6× 时与 2.7× 不一致。**
- **崩溃教训（红线）**：会话是 200M、判决是 63 时拍一张 → 相机进程 SIGABRT（`libAPSClient-cmd-jni.so actionNewArray: java_array == null`，tombstone_24）。**判决读到 60 之前，绝对不要按快门。**
- **第 230 轮的卡死**：那次是实验状态（T9 钩子 + 决策补丁组合）引起的；无 marker 基线 6× 正常（6144×8192 / fType 63 / 8 MB）。不要再复现那条路。

## 2. 已经证伪，别再重做

1. 只改决策配置窗口（2.0–2.3）不行；窗口 `gt 2.0` 连 2.0 本身都排除。
2. 只把拍摄请求 `mPictureSize` 提成 200M（`createMetaItemInfo`）不行。
3. 改 `HighPixelMode.T9`（会话 picture size 的静态入口）——实测开会话时根本没被调用。
4. 放宽 200M 变焦范围把入口做进 200MP —— Zeku 明确否掉。
5. 判决配置里继续加窗口/剥条件/调顺序 —— 已证明 6× 不是变焦值问题。

## 3. 本任务要做的（一次只改一个变量）

### A5-1（只读，主证据）：把 6× 与 2.7× 的请求字段打出来

在**相机 App 进程**里（OCS SDK 的 producer 模式，类名稳定）hook 预览/拍摄请求打标签的位置，逐帧/限流打印 `CameraRequestTag` 的字段，然后在同一场景下分别停在 **2.7×** 和 **6×** 采两组：

需要打印的字段（`com.oplus.ocs.camera.common.util.CameraRequestTag`，已确认存在）：
- `mCameraId`、`mCameraType`、`mLogicCameraType`、`mProperCameraId`、`mRearFrontCameraId`
- `mZoomRatio`、`mZoomDisplayRatio`、`mZoomScale`、`mZoomValue`
- `mCaptureMode`、`mApsDecisionFeatureType`（若在请求期已写入）
- `mApsRequestTag` 的 `mPictureSize` / `mPreviewSize` / `mModeName`

建议 hook 点（按优先级）：
1. `com.oplus.ocs.camera.producer.mode.PhotoMode#updateStageParameter(Parameter, String, String, CameraRequestTag)`
2. `com.oplus.ocs.camera.producer.mode.PhotoMode#updateCaptureRequestTag(PreviewParameter$Builder, CameraRequestTag, String)`
3. `com.oplus.ocs.camera.producer.mode.BaseMode#createRequestTag(...)`

输出一张对比表：`字段 | 2.7× | 6× | 是否一致`。**这是本任务的主证据。**

### A5-2（只读，辅证）：判决入参

若 A5-1 的表里看不出差异，再尝试拿到 APS 判决真正的入参：
- hook `com.oplus.ocs.camera.consumer.apsAdapter.APSClient` 的 **native** `previewDecision(ApsPreviewDecisionParam, Object)` 与 `previewDecision(ApsPreviewDecisionParam, String[], CameraMetadata)`，打印 `param.toString()`（它包含 mZoomRatio / mCameraId / mLogicalCameraId / mCaptureMode 等）。
- 同时看 `com.oplus.ocs.camera.consumer.apsAdapter.APSClientWrapper$Stub$Proxy#previewDecision(String[], CameraMetadata)` 是否被调用（AIDL 跨进程）。
- 若都不触发：在 App dex 里找 `ApsPreviewDecisionParam` 的构造/调用点，顺着找到真正跨进程入口。

### A5-3（单点修改）：只修不一致的那个字段

按 A5-1/A5-2 的结论，只改一个字段（marker 门控、默认关）。方向（按可能性排序，**先验证再改**）：
1. **变焦口径**：让 6× 档上报的「相对镜头倍率」= 2.2187（真实镜头 2.7 基准），而不是 2.0（App 内部 3.0 基准）。若判决看的是这个字段，改了之后 200M 节点 `zoom<1.01` 仍不成立，需要用「相对倍率 2.2187」的窗口（如 2.0–2.3）——但注意这属于原厂语义外的扩展，必须单独说明。
2. **logicCameraType / mProperCameraId**：如果 6× 时它和 2.7× 不同（例如强开档没登记，落到了别的值），把它纠正成 2.7× 的值。
3. **captureMode**：如果 6× 时 `mCaptureMode` 不是 `high_pixel_mode`/AI_HIGH_PIXEL，纠正成同一个值。

### A5-4（验收）：判决 60 之后才拍

1. 先用已有判决探针（`hp_6x_200m_decision`）确认 6× 下 `featureType=60` 且 `sensorMode=5`（稳定 ≥3 秒，不是一闪而过）。
2. 再拍一张（哈苏超清、6×、实况关、2 亿开关关）。
3. **等文件稳定**（大小不再变，>6 MB）再 pull；检查：尺寸 6144×8192、fType 60、DZ 2.2187、真实像素 ≥40MP（用 `tools/hp_verdict.py`）、画面不黑不死白、相机不崩、无新 tombstone。
4. 回归：0.6× / 1× / 2.7× 输出不变；2× 拍一张不崩（历史上有 HAL SIGTRAP，2× 一律不动）。

## 4. 红线

- 不写 /odm；只内存补丁/决策副本/模块后处理。
- 所有开关 marker 门控、**默认关**；删 marker + force-stop 即回原厂。
- **判决没读到 60 之前不许按快门**（第 231 轮已崩过一次）。
- 2× 一律不动；0.6×/1×/2.7× 只回归。
- 全黑/死白/崩溃立即停手回滚并写 HANDOFF。
- 不在相机 App 里自建 UI。

## 5. 代码与证据位置

- 实验 worktree：`../OmniCam-wt/6x`（分支 `wt/6x`），提交：
  - `97d138d` 决策配置补丁（A）
  - `e5189f3` 请求提权 + 字段探针（A2）
  - `a2083d8` T9 会话钩子（已证伪，保留供参考）
  - `8c92473` **会话配置钩子（有效）** `HighPixel200mSession.java`
  - `650bd7d` 第 232 轮判决探针 + 决策节点诊断（`HighPixel200mDecision.java`、`hasselblad_tags.cpp`）
- 主要文件：
  - `lafa-port/app/src/main/java/local/jiege/hook/highpixel/HighPixel200mSession.java`（会话改写，有效）
  - `.../HighPixel200mDecision.java`（判决结果探针）
  - `.../HighPixel200mRequest.java`（A2 请求提权）
  - `lafa-port/app/src/main/cpp/hasselblad_tags.cpp` → `patchAps6x200m`（决策配置补丁：窗口/剥条件/节点前置/相机号诊断）
- 证据：`artifacts/6x-200mp/README.md`（S0–S3、A/A2/A3、L1/L1'、判决实验）、`artifacts/6x-200mp/evidence/`（`session-streams.md`、`rewritten-session-6x.txt`、`decision-timeline-232.txt`、`camera-id-notes.md`、`crash-231.txt`）。
- ISSUE/交接：`docs/HANDOFF.md` §8 第 229–232 轮。

## 6. 设备状态（2026-11-30 23:00）

- 手机 RMX5200，装主树 APK `d416a885…`（设备内 base.apk sha256 核对一致）；相机已停、租约已还。
- marker 只剩 `hp_force_hqraw`（原有）+ 哈苏超清自带三枚；6× 实验 marker 全清。
- 最新 tombstone 是 22:22 那次 APS JNI 崩溃（`/data/tombstones/tombstone_24`），留作证据；之后无新崩溃。

## 7. 一句话交接

**不要再调判决条件。先把 6× 和 2.7× 的请求字段（mCameraId / mLogicCameraType / mProperCameraId / mZoomRatio / mZoomDisplayRatio / mCaptureMode / mPictureSize）打成一张对比表，找出强开 6× 档没补对的那一个字段，只修它；判决读到 60 再拍，验收 40.9MP。判决不是 60 就绝不开快门。**
