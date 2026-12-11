# 任务书：1× 为什么拿不到真 25MP（fType 77 放大），3× 却可以（fType 60）

> 交给新窗口执行。开工三步：读 `AGENTS.md` → `git status --short` → `docs/HANDOFF.md` §0 与第 259 / 260 轮。
> 本文档里的「已查实」都有当轮证据；「假设」要自己先验证。

## 0. 一句话

同一台手机、同一次相机会话、同一盏灯、间隔 2 秒：**3× 出真 25MP（fType 60、算法链无 45），1× 出的是 12.5MP 放大到 25MP（fType 77、算法链含 45）**。
第 260 轮已经做过 1× 的真 25MP（`artifacts/25mp-1x/tmp/main25a.jpg`，15:10，fType 60），现在又退回 77 —— 要查清 **1× 为什么选不到 fType 60 的采集计划**，并让它稳定走 60。

## 1. 现场证据（2026-12-01 16:04，室内，Zeku 开灯后连拍两张）

| 文件 | 时间 | 焦距 | 尺寸 | fType | bkMode | algo | nightFlag | iso | 判定 |
|---|---|---|---|---|---|---|---|---|---|
| `IMG20261201160455.heic` | 16:04:55 | 5.0mm / 等效 **24mm**（主摄，f/1.8） | 4416×5888 | **77** | 28 | `69,86,78,10,45,87,16,19,108,84` | 0 | 9045 | **放大 25MP**（含 45 = `aps_algo_upscale`） |
| `IMG20261201160457.heic` | 16:04:57 | 15.38mm / 等效 **72mm**（长焦，f/2.6） | 4416×5888 | **60** | 35 | `69,86,78,10,16,19,84` | 0 | 5941 | **真 25MP**（50MP 采集 → ÷2） |

- 两张都**没有**放大链的差别只在 1× 那一张多了 `45`；3× 那张连 45 都没有。
- 原始文件（本地副本，可直接量）：`artifacts/25mp-1x-vs-3x/IMG20261201160455.heic`（1×）、`.../IMG20261201160457.heic`（3×）。
- 判读方法（**HEIC 没有 Exif MakerNote 标签**，要直接搜字节）：
  ```python
  b = open(path, "rb").read(); i = b.find(b'"fType"')
  seg = b[max(0,i-700):i+400].decode("utf-8","replace")  # 里面有 fType/bkMode/algo/iso/nightFlag
  ```
  JPEG 仍按老办法读 tag 37500（`artifacts/25mp-zoom-q0/round215/ftype_scan.py`）。
- 判真假只说一句话：**fType 60 且算法链无 45 = 真；77 / 63 且含 45 = 放大**。尺寸一样（都是 4416×5888），只看分辨率会判错。

## 2. 这台机器上「真 25MP」的机制（已查实，smali + 实测）

1. **落盘尺寸在 `ApsProcessor.updateUpscaleSize(ApsCaptureResult, MetaItemInfo, CameraRequestTag)` 里定**（smali 13387 起，÷2 在 14257–14286）：
   ```java
   Size high = Util.getHighPixelPictureSize(cameraType, masterPipeline); // 长焦/主摄各自读配置
   if (high != null && tag.mbOutputSizeDownScaleEnable) size = new Size(high.w/2, high.h/2);
   ... setParameter(KEY_OUTPUT_WIDTH / KEY_OUTPUT_HEIGHT, size);          // 14540–14561
   ```
2. 所以「真 25MP」的两步固定是：**让采集计划是 fType 60（真 50MP）** + **把 high 覆写 11776×8832**，÷2 落 5888×4416。
3. 3×（第 259 轮 `Tele25Mp`）：pipeline==2 时覆写 11776×8832，并给 `mApsDecisionFeatureType==60` 的请求打开 `mbOutputSizeDownScaleEnable`。**实测稳定**。
4. 1×（第 260 轮 `Main25Mp`）：同一套，只是 pipeline==1。**但它只在采集计划真的是 60 时才生效**；这次计划是 77（12.5MP 分箱 + `aps_algo_upscale` 放大到 4416×5888），`markDownscale` 因为 featureType!=60 直接 return，落盘就是放大图。
5. 第 260 轮 15:10 那张 1× 真 25MP（`artifacts/25mp-1x/tmp/main25a.jpg`，fType 60）证明 **1× 能选到 60**；第 260 轮的 HANDOFF 自己也把「77 路径的条件仍未定位」列进了下一轮。

## 3. 要回答的问题（按优先级）

- **Q1（主问题）** 这次 1× 为什么是 77 不是 60？
  是 25MP 决策节点 `ALGO_HR_REAR_50M` **没命中**（差哪一项条件：`currentIso` / `currentexposuretime` / `currentdrcGain` / `thermalLevel` / `paramsHolder->full_bining_qbc_open` / `mLimitedQBC` / zoom 窗口），还是**命中了但节点的 `algoResult` 本身就是 77**？
- **Q2** 第 260 轮 15:10 的真 25MP（fType 60）和这次 16:04:55（fType 77）差在哪？
  同 APK、同开关、同场景；要对比 APS decision 的输入（captureMode / zoom / ISO / 快门 / drcGain / thermal / QBC）与返回的 featureType，以及请求 tag 的 `mPictureSize` / `mbHighPictureSizeEnable`。第 260 轮用的探针（`Main25Probe`）已经从代码树删掉，可按 HANDOFF 第 260 轮重建。
- **Q3** 如果节点命中了却还是 77：说明要动的是节点的 **algoResult / sensorMode**（把 12.5MP+upscale 换成 QBC/remosaic 计划），不是条件。参考哈苏超清 50MP 的请求 tag 与计划。
- **Q4** 3× 为什么稳定 60？长焦的计划路径与主摄差在哪（是否走另一条节点、是否天然跳过 45）？把这条搞清楚，1× 就有模板。
- **Q5（附带谜题）** 暗场（16:02:53，ISO 10000）3× 出现 **fType 60 但落 3072×4096**（= 8192÷2，不是 11776÷2）：
  downscale 生效了、但 `getHighPixelPictureSize` 的 11776 没进尺寸计算。第 263 轮在暗场反复出现过同一现象（亮场就正常）。如果 Q1 卡住，这条也值得顺手解释。

## 4. 已经排除 / 踩过的坑（别再走）

- **配置层补 `com.oplus.down.scale.custom.imagesizes` 无效**（第 261 轮）：表确实投进去了、也被读到了（staged 自检 + md5 一致），但 3× 仍 3072×4096；探针实测一次拍摄里 `com.oplus.down.scale.*` 被读 **0 次**。根因写在 `artifacts/25mp-table/25mp-table.md`。
- **删焦段窗口会把 2× 也卷进来**（第 214 轮）：窗口只放宽不删；1× 现在 0.9999–1.05、3× 2.95–3.05。
- **暗场会整体退化**：同一台机器在暗房间（ISO 10000+）1× 出 fType 61/12.5MP、3× 也是 12.5MP；开灯（ISO 6000–9000）后 3× 恢复真 25MP。**所以任何 A/B 都必须在同一亮场做**，否则会把「场景判决」当成代码问题。
- **拍完立刻拉文件会读到临时 12MP**（2026-12-01 16:30，Zeku 复现）：`adb pull` 太早拿到的是相机先落的临时件（fType 60/61、algo 长链多 `22,37,84,89`、hdrStat -1），**等 10–15 秒**才会被替换成最终 25MP（fType 60、短链 `69,86,78,10,16,19,84`、hdrStat 2）。**判读前一定要等**，否则会把真 25MP 误判成 12.5MP（第 263 轮就是这么误判的）。
- **微距/近摄会掉主摄**（2026-12-01 16:13 实测）：2.7× 拍近处时相机切到主摄，成片 `FocalLength=5.0`（主摄），而 `FocalLengthIn35mmFilm` 会被 `Wide21HiRes` 改写成 65，**只看等效焦距会被骗**。判镜头请用 `FocalLength`（15.38 = 长焦，5.0 = 主摄）或 `FNumber`（2.6 vs 1.8）。拍 1×/3× 对比前确认 `macro_switch_button` 是「微距已关闭」。
- 第 263 轮试过把长焦窗口放宽到 2.69–3.05 让 2.7× 也走 60：2.7× 确实变成 fType 60、并拍到过一张 4416×5888，但后续拍又退回 12.5MP，改动**已回滚未验收**（详见 `docs/HANDOFF.md` 第 261 轮与 `artifacts/25mp-table/`）。这条与 1× 无关，不要混。

## 5. 线索与假设（未验证，供参考）

- **H1**：3× 走长焦自己的计划，不受主摄「高像素会话 / QBC」状态约束；1× 的 60 依赖 `paramsHolder->full_bining_qbc_open`（节点 eq1 条件）与会话的 high-resolution 状态，这个状态在亮场/暗场、超清优先开合时会变。
- **H2**：1× 的 25M 节点命中了，但结果就是 77（12.5MP 上采样 25MP 是 OPPO 给主摄的默认 25MP 方案），所以要在**结果层**让它变成 60。
- **H3**：请求尺寸影响：1× 25MP 时 app 请求的 pictureSize 可能是 4416×5888（25MP），计划据此选 12.5MP+上采样；3× 请求的是 50MP 采集计划。第 263 轮的探针在 1×/2.7×/3× 都读到 `aps.mPictureSize=4096x3072, mbHighPictureSizeEnable=false`，但这组值在「能出真 25MP」和「出 12.5MP」两种情况下都出现过，**不能单独当作判据**。

## 6. 工具与入口

| 内容 | 位置 |
|---|---|
| 1× 真 25MP 实现 | `lafa-port/app/src/main/java/local/jiege/hook/unlock25mp/Main25Mp.java` |
| 3× 真 25MP 实现（模板） | `.../unlock25mp/Tele25Mp.java` |
| 决策配置投放 + 焦段窗口 | `.../unlock25mp/Unlock25mp.java`（`ZOOM_MAIN` / `ZOOM_TELE` / BAN 列表） |
| 决策配置 staged 副本 | 设备 `/data/user/0/com.oplus.camera/files/jiege/unlock25mp/oplus_camera_preview_decision_config.json` |
| SDK smali | `artifacts/6x-200mp/evidence/sdk_jar/sdk_smali/`（`ApsProcessor` / `Util` / `CameraConfigHelper`） |
| 真假判定 | `tools/hp_verdict.py`（JPEG）；HEIC 用上面的字节搜 |
| 日志 | `/data/adb/lspd/log/modules_*.log`，标签 `Main25Mp` / `Tele25Mp` / `Unlock25mp` |
| 探针重建参考 | HANDOFF 第 260 轮（`Main25Probe`）、第 263 轮（`Tele25Mp.probeRequestTag`，已随改动回滚） |

## 7. 红线

- **不要动 3×**（第 259 轮的 `Tele25Mp`）与第 214 轮的决策放宽；本任务只针对 1×。
- **不拿放大图充数**：fType 77 / 算法链含 45 的一律算没做成。
- 相机 UI 归 Zeku；装包前先 `tools/phone.sh status`，装完 `force-stop` 再 `release`。
- 拿不到就停：写清试了哪些条件、SDK 哪一步没走到，不要用别的凑法。
- 收工清 marker / 临时探针，把结论写回 HANDOFF。

## 8. 当前设备与代码状态（2026-12-01 16:10 记录）

- 手机 APK：`5fd9594…`（干净 HEAD 包，16:02 装；没有第 263 轮的临时改动）。
- markers：`files/jiege/unlock25mp/` 下 `enabled`（25MP 开关）、`main25`（1× 功能）、`tele25`（3× 功能）都在。
- 相机：25MP 开关开、「超清优先」开、实况关；Zeku 已把室内灯打开（ISO 6000–9000，这个亮度下 3× 稳定真 25MP）。
- 源码树：本轮没有任何未提交的 1×/3× 改动（第 263 轮的窗口实验已回滚）。
