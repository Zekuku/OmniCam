# 交接 Prompt：从 OPPO 原厂 ROM 继续查大师 JPG MAX / RAW MAX

请接手 OmniCam 的大师 MAX。目标机是 realme GT8 Pro（RMX5200 / lafa，相机 7.006.120）。参考 Find X10 Pro Max（PMX110）和 Find X9 Ultra（PMA110）的原厂 ROM。最终要让「大师 → 格式」里的 JPG MAX 稳定出约 50MP、颜色正常的 JPG，RAW MAX 稳定出可解析、颜色正常的 DNG，并保住普通大师 RAW 的焦段和 DNG、普通大师 JPG 的 0.9× / 2.7× 切镜。

## 从哪里继续

工作树 `~/.codex/worktrees/maxfmt/OmniCam`，分支 `codex/maxfmt`，最近实机记录为 HANDOFF 第 151 轮（`50846eb`）。大素材在主仓 `~/OmniCam`。先读工作树的 `AGENTS.md`、`docs/max-formats-task.md` 和 HANDOFF 第 142、144、148、151 轮。任务书里「单摄未测」已经过时，第 142 轮两种 MAX 都用 lafa 原厂主摄用例单独试过。手机目前已恢复原 APK 和配置，普通 JPG 已选回，租约空闲。

- 两个 MAX 菜单都验证过可以出现。快门都在相机服务准备拍摄元数据时崩溃，栈为 `CreateCaptureRequestInputMeta → OfflineMetadataCreateWithUsage → GetFreeHolder`，还分不清池满、追加失败、追加后取到空记录。第 151 轮实际确认正式版门控挡住 CamX INFO/VERB，这轮从原厂链路对照入手。
- lafa 的 JPG MAX 已声明 8192×6144 RAW16（主摄物理 ID 2），首段实机只提交 preview 和 picture_metadata。选流实现在 `/product/framework/com.oplus.camera.unit.sdk.jar`。SDK 的 `ProfessionalMode.needAddToTarget` 在 MAX 下只放行 featureType 60/64 的 RAW16 picture。第 144 轮没有直接采到这一字段。扩展命令日志的 `featuretype 3` 是另一处字段，尚未证实同源。
- PMA110 / PMX110 原厂 MAX 用例分别为四摄 / 三摄声明了 `capture_raw10_fullsize`、`raw_output`、`capture_raw10_dol`。lafa 原厂同用例只有一条主摄 `raw16_output`，其他用例里存在 `capture_raw10_fullsize`。该流在 SDK 映射到 `CAPTURE_FULL_SIZE`，与 RAW16 picture 的门槛不同。X9 Ultra 的两处拍摄元数据函数已与 lafa 对照，已比对的行为一致，整条流程仍待比对。

## 这一轮做什么

1. **先找参考机 SDK，再对照 APS。** 在现有 ROM 素材里找 PMX110/PMA110 自己的 `com.oplus.camera.unit.sdk.jar`。优先用 REA，按文件核对 ROM 版本、包路径和 SHA-256。已有输入位于主仓 `artifacts/x10pro/camera_7.013.51.apk`、`artifacts/x10pro/rom/config/`、`artifacts/pma110/rom/`。PMA110 本地 ROM 路径见 `artifacts/pma110/pma110-rom-findings.md`。先用输入最齐的一台做完整对照，再用另一台校验。缺 jar 就优先从现有原厂镜像补取，APK 中已有菜单代码可作为线索。
2. **逐层对齐一张 JPG MAX 和一张 RAW MAX 的原厂路径。** 从格式值到 APS 决策节点及其子分支，核对 featureType 名称和数值、决定它的条件、逻辑/物理相机、传感器模式、首段实际选择条件、内部全尺寸 RAW10 与最终输出的分工。重点对照参考 SDK 的 `ProfessionalMode.needAddToTarget`、`BaseMode.buildTargetSurface`、`Camera2Impl.takePicture`，以及 `professional_hqraw_case` 和对应 APS 决策表。测试照片或日志能证明运行时命中，静态代码和配置只能证明候选路径。
3. **找出一处最早的差异，给出一个可证伪试验。** 先看参考机原厂实现，再看 Muse。若现有材料仍缺 lafa 的现场判定，准备一个默认关闭的只读探针，记录 `mRawValue`、`mPreviewResult` 是否为空、`containsKey("com.oplus.preview.feature_type")`、APS 值、sensor mask 和首段目标流。区分真值 0 与缺值回退 0。拟用同场景同焦段的普通 JPG、普通大师 RAW 和一次 JPG MAX 对照。进入装包、配置覆盖或试拍前，按 AGENTS 对齐具体操作和回滚预案。

## 交回什么

先交一张 **PMA110 / PMX110 / lafa 对照表**，每项补证据路径、函数或地址，并标明静态证据、运行证据和未知。再给出一句最早的可证实差异、一个最小试验和成功/失败判据。若缺输入，写明缺哪台机的哪个文件或哪一行日志。

保留普通大师 RAW 的 `BaseMode.la()`、`ApsDataConvert.getApsModeName` 和大师 SAT 路径。用原生菜单和原厂通道，保留正常失败处理。手机实验每次只动一个变量，出现崩溃先回滚。系统分区和现有 XPAN/POP 挂载按 AGENTS §9 处理。
