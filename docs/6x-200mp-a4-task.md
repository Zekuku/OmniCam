# 任务书：6× 真高像素 A4 —— 让普通 6× 这一拍按 200MP 开会话/开流

> 交接给新窗口（2026-11-30 晚，第 229 轮）。开工按 AGENTS.md：读 AGENTS.md → git status --short → HANDOFF §0 + 第 220–229 轮 → tools/phone.sh status（只读不借租约）。
> 本任务只做 A4；S0–S3 与 A/A2/A3 已经做完并有证据，**不要重做**。

## 0. 一句话

现在 6×（144mm）真实像素约 **10.2MP**（长焦 8192×6144 分箱读出、裁 2.2187×、再放大到 6144×8192）；
目标是让**普通 6× 这一拍**（用户不选「2 亿像素」）在 App 侧就按 **200MP 会话/流**去采，APS 用 200M 计划按 DZ 裁切，
落成 6144×8192（约 **40.9MP 真实像素**）。**不要把入口做进 200MP**（Zeku 明确否掉）。

## 1. 已查实的事实（可直接引用）

- 6× 真实像素：4:3 输出 6144×8192，真实区 3692×2769 = **10.22MP**；3:2（相机画幅设 3:2 时）输出 6144×9216，真实区 3692×2461 = 9.09MP。EXIF 15.38mm / 等效 144mm / DZ 2.2187。
- 200MP 只有长焦原生 2.7× 能拍：16384×12288、fType 60 / bkMode 35、DZ 1.0、65mm、约 35MB。入口 = 哈苏超清顶栏「2 亿像素」开关（关实况后可见）。
- 200MP 中心裁 1/2.2187 = 7384×5539 = **40.9MP**（4:3）；3:2 为 36.4MP。
- 同场景 A/B（200MP 裁切 vs 6× 50MP 放大到同尺寸）：lap 6.4 / 保留率 48.4% vs lap 3.7 / 61.1%；1:1 看 200MP 明显更实。证据 artifacts/6x-200mp/s3/compare_50mp_same_scene.png。
- **拍完立刻 pull 到的是 quick JPEG（~2.2MB / 3072×4096）**；等它处理完同一文件才变 **~8MB / 6144×8192（50MP）**。判定前必须等文件稳定（看 size 不再变），否则会误判成 12MP。

## 2. 已经试过、别再重做（全部未打通，代码在 worktree wt/6x）

### A（提交 97d138d）：只改决策配置
- 改两处（marker hp_6x_200m，默认关）：
  1. 决策节点 ALGO_HYBRIDRAW_MASTER_HQRAW_200M：去掉 high_pixel_200mp_enable 项，zoomRatio 从 <1.01 改成 2.0–2.30；
  2. 参数节点 ALGO_PARAM_HYBRIDRAW_MASTER_HQRAW_200M 的唯一 plan：去掉同一 enable 门。
- dump 证明两处都改上了（dec_2 130089→130037 B），但 6× 实拍仍 **6144×8192 / fType 63**，不崩。

### A2（提交 e5189f3）：拍摄时把请求提成 200M
- 字段测量结论：200M(2.7×) 与 6× 的 ApsRequestTag **只有 mPictureSize 不同**（16384×12288 vs 8192×6144）；mbHighPictureSizeEnable / mbAiHighPixelEnable 两边都是 true。
- hook ApsProcessor.createMetaItemInfo（before）：把 8192×6144 改成 16384×12288（marker hp_6x_200m_req）。
- 日志确认 promoted，请求也是 16384×12288，**但成片仍 fType 63** → 卡点在「会话/流仍按 50MP 开」，不是 meta。

### A3（同提交）：放宽 200M 的变焦范围（已被 Zeku 否掉，不要做）
- hook CameraConfig.g("com.oplus.camera.high_pixel.200m.support.zoom.values") 返回 [1.0,2.30]：200M 下变焦条确实出现 2.7× / 6，能点亮 144mm，但快门后仍是 65mm / DZ1.0 成片 —— 变焦锁在更下层。
- **Zeku 明确：不想把入口做在 200MP 里面。这条线停止。**

## 3. A4 的目标与判据

- 用户操作：哈苏超清 → 6×（144mm）→ 快门；**不碰 2 亿像素开关**。
- 期望成片：6144×8192（或 3:2 对应尺寸），EXIF 15.38mm / 等效 144mm / DZ 2.2187，**fType 60**，真实像素 ≥40MP（按 7384×5539 超采样）；不黑、不死白、不崩。
- 2× 一律不动；0.6× / 1× / 2.7× 只做回归；新开关默认关。

## 4. 切入点（按优先级查）

1. **oplus_camera_config（密文）**：com.oplus.high.pixel.mode.raw6x.picturesize=8192x6144、raw3x=16384x12288、com.oplus.200m.supported.picturesize=16384x12288。实测这份文件**不经过** apsDecryptBuff（6 份 dec dump 里都搜不到 raw6x），所以要么 Java 侧 hook CameraConfig，要么另找解密/读取点。
2. **App 的会话/流配置**：请求 dump 里有 mAddTargetSurfaces={rear_tele&surface_key_capture_full_size&37&8192...}，从这里反查「会话开流时谁决定 8192×6144」。目标：6× 时让它按 16384×12288 开（UI/质量仍显示 5000 万）。
3. **现有可复用钩子**：ApsProcessor.createMetaItemInfo（已在用）、CameraConfig.x(String)->Size / g(String,float[]) / getConfigBooleanValue、q9/e.Q 质量 DataKey（pref_camera_200m）。
4. 决策配置补丁（A 的 hp_6x_200m）在 A4 里**继续保留**：它负责让 200M 节点接受 zoomRatio 2.2187；A4 负责让会话真的给出 200MP 流。

## 5. 实验顺序（一次只动一个变量）

- **L0（只读，先做）**：量清 6× 50M 与 2.7× 200M 的会话/流差异。用现有 hp_req_dump 探针（反射 dump ApsRequestTag）+ mAddTargetSurfaces；必要时加一个 marker 门控的会话配置日志（debug only）。目标：找到「谁把 size 定成 8192×6144」。
- **L1**：新 marker（默认关）下，只改这一处让 6× 会话/流按 16384×12288 开；UI 与质量状态不动。
- **L2**：开着 A 的决策补丁 + L1 marker，6× 拍一张；等文件稳定再 pull；看 size/fType/DZ/黑片/崩溃/tombstone。失败删 marker + force-stop 即回原厂。
- **L3**：回归 0.6× / 1× / 2.7×（应完全不变）；2× 拍一张确认不崩（历史上有 HAL SIGTRAP）。
- **L4**：做成模块设置开关（默认关）+ 文案；清所有 debug marker；写 HANDOFF。

## 6. 红线

- 不写 /odm；只内存补丁 / 决策副本 / 模块后处理。
- 新开关默认关，删 marker 能一键回现状。
- 2× 一律不动；0.6×/3× 只回归。
- 全黑/死白/崩溃立即停手回滚并写 HANDOFF。
- 不在相机 App 里自建 UI。

## 7. 已知坑（含这两天新踩的）

1. **quick JPEG**：拍完立刻 pull 的是 ~2.2MB/3072×4096；等文件稳定（~8MB/6144×8192）再判定。
2. adb 变焦点不稳：用 1px 微拖（input swipe x y x+1 y 120）或请 Zeku 手点；200M 下 6× 点不动是原厂锁，别硬试。
3. 原生 __android_log_print 在本机相机进程的 logcat 里看不到；Java 日志看 /data/adb/lspd/log/modules_*.log。
4. 决策配置是解密后的紧凑副本（约 130KB），改动要压紧重排、尾部补空格保长度；字面量兼容 4 与 4.0000。
5. 看解密后的配置：touch files/jiege/natural/dump → force-stop 相机再开 → dec_*.bin 在 /data/user/0/com.oplus.camera/files/jiege/natural/（root 拷到 /sdcard 再 pull）。
6. 不要 hook __android_log_print（第 219 轮把相机打崩过）。
7. REA 在 79MB 的 libAlgoInterface.so 上会超时；用 NDK llvm-nm/objdump（脚本在 artifacts/hqraw/evidence/）。
8. 相机前台租约：动相机先 acquire，干完立刻 release；只读 adb 不需要。
9. 变焦/200MP 入口都要先关实况（4K 实况会干扰）。
10. 200MP 是 7fps 单帧、约 127MB 内部 buffer，别按连拍设计。

## 8. 证据与代码位置

- 总证据：artifacts/6x-200mp/README.md（S0/S1/S2/S3 + A/A2/A3 全过程）。
- 样张：artifacts/6x-200mp/samples/（200MP 原始）、artifacts/6x-200mp/s3/（6× 50MP、200MP、对比图）。
- 实验代码：worktree ../OmniCam-wt/6x，分支 wt/6x，提交 97d138d（决策补丁）、e5189f3（请求提权 + 字段探针 + 变焦范围）。**未入 main**，全部 marker 门控默认关。
- 现有工具：tools/hp_verdict.py（fType/保留率）、tools/6x_s2_measure.py、tools/6x_s2_tile.py。

## 9. 交接时设备状态（2026-11-30 21:22）

- 手机 RMX5200，装主树当前 APK d416a885…（21:22 还原），相机已停，租约已还。
- 实验 marker 全部已删（hp_6x_200m*、hp_request_log、hp_req_dump）。
- /data/tombstones 最新仍是 19:05，无新崩溃。

## 10. 一句话交接

「普通 6× 想吃 200MP，只改 meta 不够（A2 已证）；要让 App 在 6× 就按 200MP 开会话/开流（A4），决策补丁 97d138d 继续用。先 L0 只读量清 6× 与 200M 的流差异，再单点改，一次一变量；入口绝不能做进 200MP。」
