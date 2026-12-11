# 交接：哈苏超清 0.9×（21mm）与 1.7×（42mm）

> 一句话：哈苏超清里两档要做成「0.9× 请求原生 1.0 + 关裁切、成片 EXIF 写 21mm」「1.7× 请求原生 2.0、成片 EXIF 写 42mm」。画面口径已经验证，**缺的是把 EXIF 写成 21 / 42** 且不改坏保存流程。

## 0. 先读

1. `AGENTS.md`、`docs/HANDOFF.md` §0 与第 299–307 轮（本专题全过程都在那儿）
2. `tools/phone.sh status`（只读），租约规则见 `AGENTS.md` §七

## 1. 工作树与提交

| 用途 | 位置 | 提交 |
|---|---|---|
| 本专题主工作树 | `../OmniCam-wt/hp54`（分支 `wt/hp54`） | `53434b5` |
| 今晚验证过「五档都能落盘」的稳定基线 | `../OmniCam-wt/hp54good` | `dc34033`，APK `_builds/hp54good-dc34033.apk`（sha256 `89429227…`） |
| 当前手机上装的 | `_builds/hp54-0d7b65f-dirty.apk`（sha256 `719a1353…`） | — |

**别动主树**：那里有别的窗口的未提交改动。所有改动只在 `hp54` 里做。

## 2. 目标（Zeku 原话口径）

- **0.9×**：请求**原生 1.0** + 关裁切（`DisableZoomCrop=1`），画面是主摄满幅；**成片 EXIF 的等效焦距写 21mm**。
- **1.7×**：请求**原生 2.0**（相机自己认的那格），**成片 EXIF 写 42mm**。
- 轮盘：拓展开时 `0.6 / 0.9 / 1.7 / 2.7 / 5.4`，拓展关时 `0.6 / 0.9 / 2.7`。
- 其余档不动：2.7×（EXIF 65mm，已验）、5.4×（130mm，已验）。

## 3. 已经做成、别重做的

- **5.4× = 130mm**：真机反复验证 `fType 63 / bkMode 28 / DZ 1.9968 / hdrStat 2`。做法 = 原厂 6× 那格 + 显示写 5.4 + `vl.f.g(6.0)→1.8`。
- **2.7× = 65mm**：靠 `DisableZoomCrop=1` + **HEIC EXIF 补丁**把 72 改成 65；该补丁已验证有效（`IMG20261204205908` 65mm / DZ 1.0）。
- **轮盘登记**：不注入新点，只把原厂 `2.0` 显示成 `1.7`、`6.0` 显示成 `5.4`；点档列表保持相机原值。
- **模块开关接线**：`hpExtra()` = 哈苏超清 + 焦段拓展；native 侧只认 marker `hp_tele54_binning`（`HasselbladHighPixel` 自动同步）。

## 4. 卡在哪（新窗口从这里开始）

### 4.1 1.7× 想要真 42mm 会崩 HAL
- 42mm 需要请求 `1.75`。放在 `CaptureRequest.CONTROL_ZOOM_RATIO` 上改、或在 `vl.f.g` 里改，都会让 `vendor.qti.camera.provider-service_64` 在 `libcamxtintlessalgo.so`（`OFEIQModule::Execute`）`SIGTRAP`，App 收到 `CAMERA_ERROR(3)` 退出。
- **不稳定**：同一个包 19:51 能拍出 42mm，后来又崩 —— 与场景有关，不是纯配置。
- **互斥**：0.9 若请求 `0.875`（能直接出 21mm / DZ 1.0），1.75 必崩（1.75 正好是 0.875 的 2 倍，落在 ISZ 边界）。改成原生 1.0 后 1.75 才不崩。
- 现状：`hpWide17()` 默认返回 false，1.7 档按原生 2× 出 **48mm**，不崩。要试 1.75 需建 marker `files/jiege/hp_zoom17`。

### 4.2 0.9× 的 EXIF 还是 24mm
- 现在 0.9 请求原生 1.0 + `DisableZoomCrop=1`，相机自己写 `24mm / DZ 1.1429`。
- **重要发现**：这一拍最近一次是 `fType 60 / bkMode 35`（真 remosaic）、保留率仅 10.7% —— 关裁切会改变 APS 判决，跟以前的 63/28 放大路径不同。
- 要的是 EXIF 写 21mm。`Wide21HiRes` 里已有这套逻辑（ratio∈[0.8,1.05] → `FOCAL_WIDE=21` → `HeicFocal.arm(21)`）。

### 4.3 HEIC EXIF 补丁会卡住保存（本轮踩的坑）
- `HeicFocal`（302 轮）用「dup fd + 关闭时补字节」和「rename 后按文件补」两种方式改写 HEIF 里的 Exif item（复用 `HeicModelPatcher.patchFocal`）。
- 真机出现「照片正在保存中」永不结束、不出片（`OCAM_HighPixelMode: cancelDeferSaveEndTimeoutFor200m` 反复出现）。
- 现在两处都默认关闭，只有 marker `files/jiege/hp_heic_exif` 存在才启用。
- **结论**：不能在保存路径上同步改文件字节。要重做：等文件真正 close 之后，用独立线程/延迟几百毫秒再补，或改在 MediaStore 的 finalize 之后。

## 5. 建议的下一步（一次一个变量）

1. 先把 HEIC EXIF 补丁改成**异步、不阻塞**（或干脆改用「另写一份」的离线方式验证思路），确认不再卡保存。
2. 用它在 0.9× 上写 21mm，验证：能落盘 + EXIF 21mm + 画面满幅。
3. 再决定 1.7×：要么接受 48mm（画面），要么继续攻 HAL 对 1.75 的断言（这条要单开一轮，先离线看 `libcamxtintlessalgo.so` 的断言条件，别在真机上反复崩）。

## 6. 验收标准

- 0.9×：成片 `eqmm=21`、画面满幅、能正常落盘
- 1.7×：`eqmm=42`、能正常落盘、**不闪退**
- 2.7×：`eqmm=65 / DZ 1.0`；5.4×：`eqmm=130 / DZ 1.9968`
- 判读脚本：`python3 artifacts/hp50-check-1202/heic_verdict.py <file>`；**别只看 EXIF，要同时看画面**

## 7. 红线

- 200MP、`/odm`、既有挂载不要碰
- 只在哈苏超清范围内改；真 50MP / QBC 实验保持隔离
- 装机与操作相机走 `tools/phone.sh` 租约；实际快门请 Zeku 按
- 收工写 HANDOFF（第 308 轮起）、清调试注入、还租约
