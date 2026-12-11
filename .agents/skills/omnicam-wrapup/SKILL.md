---
name: omnicam-wrapup
description: OmniCam 的收工流程：写 HANDOFF（§8 本轮记录 + §10 时间线）、清掉调试注入、清理手机 /data/local/tmp 与工作区 artifacts/ 的中间产物、还相机租约、收工六项自检。触发场景包括 收工、收尾、结束这一轮、这轮做完了、写 HANDOFF、交接文档、清调试注入、清临时文件、清理 artifacts、cleanup.py、/data/local/tmp、还租约、phone.sh release、git 存档 save.sh。
---

# OmniCam：收工（一轮结束必须走完）

## 一句话

**做完功能不算完**：证据齐、HANDOFF 写了、调试注入清了、手机临时文件删了、租约还了、仓库存了——六样缺一样都不算完。

## 收工六项自检

| # | 检查 | 判据 / 命令 |
|---|---|---|
| 1 | 证据齐 | 截图/日志/前后对比在 `artifacts/<主题>/`，HANDOFF 里引用了完整文件名 |
| 2 | HANDOFF 写了 | `docs/HANDOFF.md` §8 加"第 XX 轮" + §10 加时间线 |
| 3 | 调试注入清了 | 见 §2，默认关或删除，HANDOFF 记明 |
| 4 | 租约还了 | `tools/phone.sh status` 里没有自己持有 |
| 5 | 中间产物清了 | 见 §3 / §4；`ls -lt /data/local/tmp \| head` 只剩余当轮目录 + `omnicam-rollback/` |
| 6 | 仓库存了 | `./save.sh "第 XX 轮：…"`，或手动 add 本次文件 → commit |

**尤其别漏第 5 项里的这一问：自己 push 进 `/data/local/tmp` 的东西删了没。**

## 1. 写 HANDOFF（`docs/HANDOFF.md`）

- 文件 2900+ 行，**别整篇读**，每轮**追加**；历史全文在 `docs/HANDOFF-archive.md`，命令清单在 `docs/commands.md`。
- **开工时读三处**：`## 0. 一句话现状`（含"已作废结论"）、§8 最后两轮、§10 时间线。
- **收工时写**：在**文件末尾**追加 `## 第 N 轮（MM-DD HH:MM，标签）· 一句话`，写清 **时间 / 现象 / 根因 / 改法 / 验证 / 设备状态**，再更新 §0。
- **满了就转**：末尾超过 30 轮跑 `python3 tools/handoff_index.py --rotate`——把最旧的一轮搬进 `HANDOFF-archive.md` 并重生成 `HANDOFF-index.md`。
- 临时材料可放 `artifacts/<主题>/<主题>.md`，但**结论必须回到 HANDOFF**。
- **必须写**：没写进 HANDOFF 就等于没发生，下一轮（可能是别的窗口）会重犯同一个错。

## 2. 清调试注入（验收后必须清）

**什么算调试注入**：日志钩子（插一段代码把信息打到日志）、marker 文件、调试开关（prop/prompt）、native 探针、verbose 日志、临时测试 Activity / LUT / 脚本——就是"能记日志、能开关实验"的东西。它们不是功能，是脚手架；相机预览/拍照一直在跑，留着会占 CPU/IO、改时序、让真问题更难查。

**清理顺序：**

1. **代码**：删掉或默认关闭本轮加的钩子、探针、日志；确认默认构建不含 debug-only 代码。
2. **设备**：删掉 `/data/...` 下的 marker、临时 prop、临时脚本；恢复被改的设置。
3. **模块**：撤掉临时挂载/临时配置；涉及 POP 的先跑 `tools/pop_rollback.sh` 预案。
4. **验证**：force-stop 相机 → 重开 → 功能还在、日志不刷屏、相机不卡；拍照/预览回归。
5. **记录**：HANDOFF §8 写"加了什么 / 清到什么程度 / 还剩什么（默认关）"。

**默认关**：调试注入放在 marker/编译开关后面，默认不生效；不要"先开着再说"。
**判断"能不能留"**：只读诊断、默认不加载、不影响每帧性能 → 可留（写进 HANDOFF）；会记日志 / 改时序 / 常驻 → 必须清。
**别留"以后查"**：确需保留的诊断能力，放 debug-only 路径，默认不加载。

**完成标准：功能可用 + 调试注入已清 + 回归通过**；只做到前两条不算完。

## 3. 清设备临时目录 `/data/local/tmp`

**为什么**：这是手机的共享工作台，不是仓库。只放**当轮正在用**的文件；实验结束（验收/回滚/放弃）就清，**最长 24 小时**。2026-11-20 实测 **647 MB / 178 项**，多为一次性残留。

**硬规则：**

1. **一次实验一个目录**：`/data/local/tmp/omnicam-<日期>-<主题>/`，结束整目录删。禁止在根目录散落 `*.bin/*.xml/*.png/*.log`。
2. **自己传的，用完全马上删**：`adb push` 进去的脚本/配置/APK/so/日志，下一步不需要时就删；能并在同一条命令里就一起删（`cp …; 跑 …; rm -f …`）。**24 小时是上限，不是额度。**
3. **删前检查**：`mount | grep /data/local/tmp` 有引用、或当前实验/脚本正在用的，不许删；不确定就留到下一轮并写 HANDOFF。
4. **回滚备份**单独放 `/data/local/tmp/omnicam-rollback/`，在 HANDOFF 登记文件名 + md5 + 轮次 + 电脑副本路径；确认电脑有副本后才可删。
5. **禁止** `rm -rf /data/local/tmp/*` 一刀切，只按明确路径删；不许删别人窗口正在用的文件，不许把回滚备份当垃圾清掉。
6. **删后验收**：`du -sh /data/local/tmp` 明显下降；force-stop 相机 → 重开，功能/挂载/模式库无缺失；HANDOFF 写"清了什么/留了什么/为什么"。

**当前保留名单（2026-11-28 清理后实测 116 MB / 20 项，删前核对 HANDOFF）：**

| 文件/目录 | 为什么留 |
|---|---|
| `camdata.tgz` | 相机数据备份 |
| `camproc_backup.tgz` | 相机进程/vendor 备份 |
| `cam_prefs_backup/`、`cam_prefs_backup2/` | 相机 shared_prefs/mmkv 备份 |
| `wide21/CameraHWConfiguration.stock` | 原厂宽幅配置 |
| `r62-feature-before.protobuf` | 特性配置恢复前副本 |
| `pre-xpan.apk` | XPAN 回滚 APK |
| `xpan/camera_unit_config`、`xpan_camera_unit_config` | XPAN 实验配置副本 |
| `mode_data.db`、`mode_data2.db`、`mode_data_new.db`、`m.db`、`md.db`、`popswitch/` | 模式库备份 |
| `module_settings.bak`、`mirror.bak`、`ms.new`、`ms_mirror*` | 模块设置/镜像备份 |
| `omnicam-rollback/` | 本轮回滚备份（如 `algo_switch_config.before184`） |

**优先清（一次性产物）**：UI dump / 截图（`u*.xml`、`ui*.xml`、`*.png`）；LUT / 配置变体（根目录 `*.bin`、`*.mslut`、`*.cube`、`SC32Lut*`，`lutv3/`、`lutv4/`、`looks_mslut/`、`pop_lut/`、`sc_boost/`、`modpush/`）；大素材 `livecolor/`、`probe/`、`camkiller_models/`（确认电脑有副本后）；旧包/日志 `cmfa-*.zip`、`l1.txt`、`lc*.txt`、`sim_export/`；系统缓存 `dalvik-cache/`。

**命令模板：**

```bash
# 先看
tools/phone.sh adb shell 'ls -la /data/local/tmp; du -sh /data/local/tmp'
tools/phone.sh adb shell 'mount | grep /data/local/tmp'

# 删明确路径（示例；不要用通配符扫根目录）
tools/phone.sh adb shell "su -c 'rm -rf /data/local/tmp/lutv3 /data/local/tmp/lutv4'"
tools/phone.sh adb shell "su -c 'rm -f /data/local/tmp/ui*.xml /data/local/tmp/u*.xml'"

# 回滚备份先归档到电脑，再删设备副本
mkdir -p artifacts/device-backups/2026-11-20
tools/phone.sh adb pull /data/local/tmp/camdata.tgz artifacts/device-backups/2026-11-20/
```

## 4. 清工作区中间产物 `artifacts/`

**为什么**：曾实测 **9.8 GB**（`xpan/` 4.5G、`opengate/` 1.2G、`gr-all-cameras/` 1.1G），大头是 ROM 镜像、测试录像、日志、DNG 和反编译中间件。它们和"支撑结论的证据"混在一个目录就越堆越难分辨。

**三档分开，处理方式不同：**

| 档 | 扩展名 | 默认清理 | 说明 |
|---|---|---|---|
| 脚手架 | `.png/.jpg/.heic/.mp4/.mov/.log/.dng/.raw/.dex/.class/.flat/.len/.o` | ✅ 是 | 测试截图、ui dump、临时日志、测试录像、反编译中间件 |
| 证据 | 任意，但被 HANDOFF 或 `artifacts/**/*.md` 引用 | ❌ 否 | 脚本按 HANDOFF 里出现过的文件名自动跳过 |
| 素材 | `.apk/.so/.bin/.img/.tgz/.zip/.aar/.jar` | ❌ 否（需 `--materials`） | 原厂 APK、ROM、大 so，重新获取成本高 |
| 知识 | `.md/.sh/.py/.java/.kt/.cpp/.h/.json/.xml/.txt/.lmt/.cube` | ❌ 永远不删 | 与 `.gitignore` 放行规则一致 |

**写入纪律（每条回复都守，不是清理动作）**：临时文件写 `/tmp` 或 `artifacts/<主题>/tmp/`，不在 `artifacts/` 根和项目根散落。

**命令：**

```bash
cd ~/DSHWorkspace/OmniCam
python3 tools/cleanup.py              # 默认 dry-run，只列候选和大头
python3 tools/cleanup.py --apply      # 移到 .trash/<时间戳>/（不是 rm）
python3 tools/cleanup.py --device     # 顺带看手机 /data/local/tmp 占用
python3 tools/cleanup.py --materials  # 把素材也列入候选（慎用，先看清单）
```

**触发点（按事件，不按消息）**：一轮收工跑一次 dry-run，看一眼就 `--apply`；`artifacts/` 超过 **8 GB** 或 Zeku 说"清一下"时大扫，并报释放量。

**硬规则：**
- 清理只走 `tools/cleanup.py`：默认 dry-run；`--apply` 是移到 `.trash/`（7 天可捞回），**不是 `rm`**。捞回：`mv .trash/<时间戳>/<相对路径> <原位置>`；超过保留期的旧回收站内容会在下次 `--apply` 时真删。
- **证据要写完整文件名（带扩展名）**：只写 `03-palette-panel` 保护不了 `03-palette-panel.png`。
- 不删 `symbols_work/`、`OmniCam-Muse/`、别人的工作树（`OmniCam-wt/<树>/`）、正在跑的实验的输入文件。
- 不每轮都跑 `--materials`，不为清理中断正在进行的推理；**清理是收工动作，不是思考动作**。
- 删完发现相机/构建异常 → 先从 `.trash` 捞回，再排查。

## 5. 还租约 / 关相机

```bash
tools/phone.sh status
tools/phone.sh release                 # 只还租约，不关相机
tools/phone.sh release --stop-camera   # 顺便关相机（别让相机长时间在前台）
```

租约细则（哪些命令免租约、`run`/`shot` 自动借还、拿不到怎么办）见 skill `omnicam-phone-ui`。

## 6. 存 Git

单窗口 `./save.sh "第 XX 轮：…"`；多窗口只 add 自己的文件。判断该不该提交、备注怎么写见 skill `omnicam-git`。

## 收工后怎么跟 Zeku 说

一句话：**这轮做完了什么、还差什么、要他做什么**。不要贴自检清单本身；他不问设备状态就不要报设备状态（见 AGENTS.md §10）。
