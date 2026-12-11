# 大师 RAW 左下角小缩略图方向修复｜新窗口任务书

请在 OmniCam 项目修复 realme GT8 Pro 大师模式普通 RAW 竖拍后，**左下角小缩略图第一次显示时横着**的问题。交接时会附上相机反编译报告。请结合报告和真机证据，定位实际更新小缩略图的入口，完成修复、上机验收和收尾。

## 从哪里开始

- 设备是 realme GT8 Pro（RMX5200 / lafa），原厂相机 `com.oplus.camera` 7.006.120。原厂 APK 在 `~/OmniCam/artifacts/OplusCamera_7.006.120.apk`，SHA-256 为 `1158f9ab63d4e063c153a7337d5d285880c3f49bd56b677256fee4be423dac59`。
- 已验收源码基线为 `88adfdd`，分支 `codex/master-raw-parity`，交接工作树在 `~/.codex/worktrees/master-raw-parity/OmniCam`。新窗口若另建工作树，以包含该提交的版本为基线。开工先看 `AGENTS.md`、`git status --short --branch`、`docs/HANDOFF.md` 第 139 轮和 `tools/phone.sh status`。交接时工作树还有两份旧文档的本地改名，提交时只选本任务文件。
- 本任务的回退包是 `~/OmniCam/dist/OmniCam-master-raw/OmniCam-master-raw-review.apk`，SHA-256 为 `cbeff05e58a8be8ca09d1f01b9dbde9d6e79c8674c2f79962cded75f484f7243`。这个包已修好竖 RAW 首次点开放大时的闪动，并通过横 RAW 与竖 JPG 回看验收。
- 优先读随任务附来的小缩略图反编译报告。其输入和所需证据见[反编译提示词](master-raw-camera-thumbnail-prompt.md)。背景及此前的相机位图链路分别见[交接记录](HANDOFF.md)第 139 轮和主仓库 `7d30380:artifacts/master-raw-review/report5-camera-payload.md`。

## 复现与目标

1. 打开相机 → 大师模式 → 普通 RAW → 手机竖着拍一张新照片。取景中选能分辨朝上的物体，例如一行字或有明显竖边的物体。
2. 等左下角换成新照片，先观察小缩略图。当前它显示的是横转过的内容。真正的验收点是**还没点开大图时，新出现的小图内容已经朝上**。小图本来有自己的裁切范围，按物体方向判断。
3. 点开同一张新照片，确认首次回看保持竖直、无闪动。返回相机后，确认小图仍朝上。测试时用新照片，已拍照片的重开结果只作对照。

## 证据与改动范围

- 已测首开 `xp.s0.kc` 时 `cq.e.i=90,j=true,k=false,y=false`，`g=1280×960`、`h=960×1280`、`m=null`。返回后重开时 `i=90,j=false,y=true`，`g=192×256`、`h=960×1280`、`m=864×1152`。这些值采自在回看入口，第一次小图实际取的是哪张还要用报告和真机确认。
- 优先对照「新拍完成 → 首次换小图」和「退出大图 → 再次换小图」两个原厂分支。报告如果指向多个候选，最多加两处默认关闭的只读探针。用同一张照片关联入口、位图对象、宽高、实际方向角和写入时机。先找到首个给左下角写错朝向的调用，再做一次只改该路径的实验。
- 复用原厂 `ThumbImageView` 及已有换图行为，把改动限定在新拍竖版普通 RAW 的缩略图显示。保留 `RawReviewOrientation`（`lafa-port/app/src/main/java/local/jiege/hook/mastermode/RawReviewOrientation.java`）的首开回看修复，以及 DNG 文件、方向标签、MediaStore 和相册原有行为。全局修改 `cq.e.i` 会波及多个入口，只有报告和真机都证明改动能限定在目标场景时才考虑该字段。
- 安装、启动、停止与恢复用 `tools/phone.sh` 和租约。复杂拍摄操作请 Zeku 做。出现崩溃先记录时间及栈并检查恢复，回退时用上面的已验收回退包。

## 验收与交付

| 场景 | 通过标准 |
|---|---|
| 新拍竖 RAW，尚未点开 | 左下角第一次换成新照片时就朝上 |
| 同一张竖 RAW 首次点开，再返回 | 大图一直竖直、无闪动。返回后小图保持朝上 |
| 横拍 RAW | 拍后小图和点开大图的方向与拍摄一致 |
| 竖拍 JPG | 拍后小图和点开大图方向正常 |

确认后移除探针和设备标记，重新构建并用去掉探针的包复验。提交本任务源码和交接记录，给出代码提交、APK 路径与 SHA-256、实测结果和手机状态。归还租约，关闭相机，并按仓库约定清理本轮临时产物。
