# Agent 细节手册（AGENTS.md 的配套文件）

> AGENTS.md 只放铁律、路标和红线（≤14 KB，上限见文件开头）；这里放展开的命令、案例和操作细节；操作流程在 `.agents/skills/omnicam-*`。
> 冲突时以 AGENTS.md 的铁律为准；项目事实以 [`HANDOFF.md`](HANDOFF.md) 为准。

## 0. 对齐需求：为什么这么严

**两条信息差（Zeku 亲口说的）：**
1. AI 没深度用过这台手机：界面按钮、模式名、菜单位置可能对不上。
2. Zeku 没有代码基础：AI 说的 hook / LUT / 挂载 / 注入，可能被理解成另一个意思。

**"每个字都听懂"不等于"知道对方指哪个东西"。** 不确定就问。

**两个真实例子：**
- "大师模式颜色不对" → 先问：取景器/成片/实况？和哪台机/哪张图比？偏亮/偏饱和/偏灰？
- "把柔光关掉" → 先问：设置页开关还是相机某一档？只关预览还是连成片？看到什么算对？

必须问的 5 种情况、怎么问、复述模板以 AGENTS.md §零 为准（那儿是权威版），这里只补理由和例子。

## 1. Git 常用命令

```bash
cd ~/DSHWorkspace/OmniCam
git status --short                 # 现在有哪些改动（M=改过，??=新文件）
git diff -- <文件>                 # 这个文件还没存档的改动
git diff HEAD -- <文件>            # 和上次存档比，改了什么
git log --oneline -10              # 最近 10 次存档
git log --oneline -- <文件>        # 某个文件的存档历史
git show <commit> --stat           # 某次存档动了哪些文件
git restore -- <文件>              # 丢弃这个文件没存档的改动（危险，先确认）
git stash push -- <文件>           # 临时收起，之后 git stash pop 取回
git add <文件> && git commit -m "第 XX 轮：现象 / 根因 / 改法 / 验证"
```

提交备注给下一个窗口看：`第 XX 轮：<修好了什么 / 证明了什么>`，一行说清，细节写 HANDOFF。
不要写 "update"、"fix"、"改了一下" 这种过两天自己都看不懂的话。

**遇到看不懂的仓库状态**（冲突、rebase 到一半、不知道哪来的改动）：先 `git status` 看清楚，
不要硬敲命令；把输出和判断写进 HANDOFF，再用白话告诉 Zeku 风险，让他决定。

**Git 的边界**：退回某个 commit 不会卸载 APK、不会取消模块挂载、不会让相机恢复原样。
手机侧的回滚要用 `tools/pop_rollback.sh`、`module/lafa_look/bin/` 里的脚本，再重装 APK + force-stop。

## 2. Git 场景速查

| 场景 | 做法 |
|---|---|
| 开工 | `git status --short` + `git log --oneline -5`；有并行窗口时不要 `git add -A` |
| 动"不要碰"清单前 | 先 `git diff` 确认现状；必要时 commit 一个检查点或 `git stash` |
| 一次假设验证完 | 只 `git add` 本次改的文件 → commit；失败也值得存，备注写清排除了什么 |
| 查"哪次改坏的" | `git log --oneline -- <文件>`、`git diff HEAD -- <文件>`、`git show <commit>` |
| 并行试两条互斥方案 | 开分支或 `git worktree`；手机只有一台，编译/上机仍要走 `tools/phone.sh` 租约 |
| 收工 | 单窗口 `./save.sh "第 XX 轮：……"`；有并行窗口时手动 `git add` 自己的文件再 commit |

## 3. 第一性原理：四个完整案例

### 流光条带上下颠倒

没有反复调强度，而是量了右带上/中/下三段的亮度，确定方向后再改旋转——现象测准了，改法自然唯一。

### 大师 ProXDR

先把决策表、白名单、`hdrTransformData` 的数据流查清，证明"补丁能删不能加"这条路是死的，
才转原生探针；不是继续在死路上加参数。

### 实况开头"割裂"

逐帧/逐块比对，证明文件里没有错帧，于是**停手**——不为一个复现不了的现象引入新问题。

### 37.7 MB 覆写

bisect 到"不加载原生库就正常"，再定位到探针无条件挂钩 APS 落盘路径；
现象 → 机制 → 最小修复，一步没跳。

## 3.1 三道自检与停手信号

**三道自检（动手前后各问一遍）：**
- 能用一句白话说明"为什么会这样"吗？
- 搬的是参考机的原实现，还是"看起来像"的近似？（lafa、1+15、Muse 链路不同，先验证前提。）
- 失败时下一步排除什么？说不出来说明假设不够小。

**不是从零造轮子**：HANDOFF 已验证的结论可直接用；要重验的是"它在我们这条链路上还成立吗"。

**出现这些念头就停：**
- "先加个开关/多改几处，总有一个中。"
- "别的项目的经验硬套本机。"（移植只照参考机原样搬。）
- "重启后好了，应该没事了。"（要找到为什么。）
- "编译通过/日志没报错就是好了。"（没上机不算。）
- "结论我记住了。"（没写进 HANDOFF = 没发生。）

## 4. 六条操作硬规矩（展开）

1. **先把"现象"测准，再动手。** 是预览、成片还是实况片段？分不清就截图/取日志对比；
   能用数据就别靠肉眼。
2. **一次只改一处，改完马上验证。** 不要"多点都改一下碰运气"——改多了就不知道哪一处起作用。
3. **每步都要有证据，并留在交接文档里。** 日志一行、文件大小、截图、两张照片的像素差都算；
   没有证据的"应该没问题"要明确标成猜测。
4. **判不准时不动手，也不要"猜着叠上去"。** 例：漏光只在确实拍到流光时才叠；名字读不出来就不叠。
   错叠比漏叠更让 Zeku 难受。
5. **改完必须上机验证一次**（至少看日志），别只信编译通过。
6. **收尾要干净**：临时开关、临时进程、放大的变焦、`svc power stayon` 之类全部恢复；
   调试注入按 §5 清理；释放手机租约（§6）；设备状态写进交接文档。

## 5. 调试注入清理 / 临时文件清理

完整清单（清理顺序、保留名单、命令、验收标准）已收进 skill `omnicam-wrapup`，**以 skill 为准**；这里只留"为什么"和最常忘的判据。

- **调试注入**（日志钩子、marker、prop 开关、native 探针、临时脚本）：不是功能，是脚手架，验收后必清——留着占 CPU/IO、改时序、把真问题盖住。完成标准 = 功能可用 + 注入已清 + 回归通过；只读诊断且默认不加载的可以留，但要写进 HANDOFF。
- **手机 `/data/local/tmp`**：共享工作台不是仓库。2026-11-20 实测 647 MB / 178 项一次性残留。一次实验一个目录、用完即删（24 小时是上限不是额度）；回滚备份单独放 `omnicam-rollback/` 并在 HANDOFF 登记 md5；禁止 `rm -rf /data/local/tmp/*` 一刀切。
- **工作区 `artifacts/`**：曾 9.8 GB（ROM 镜像、录像、日志、DNG、反编译中间件）。只走 `python3 tools/cleanup.py`：默认 dry-run，`--apply` 是移到 `.trash/`（7 天可捞回），不是 `rm`。证据在 HANDOFF 里要写**完整文件名（带扩展名）**，脚本才认得出、不误清。

## 6. 相机前台租约（多窗口）

**只锁相机，不锁整台手机。** 只读命令不需要租约；会动相机（点屏、开停相机、装 APK、改配置）才需要。

**只读（不需要租约）**：

```bash
tools/phone.sh adb shell "su -c 'ls -l /data/...'"
tools/phone.sh adb shell "su -c 'logcat -d | grep ...'"
```

脚本内部用 `/tmp/omnicam_phone.cmd.lock` 短锁串行化，读完即走，不续租。

**相机前台（需要连续操作时）**：

```bash
tools/phone.sh acquire --purpose "大师效果 A/B"
tools/phone.sh adb shell input tap 500 500
# 相机活一干完立刻释放，不要等到闲置超时：
tools/phone.sh release                   # 只还租约，不关相机
# 要关相机：
tools/phone.sh release --stop-camera
```

租约不设固定时长：拿到后一直持有，干完相机活**即刻 `release`**。相机 `adb` 命令会自动刷新活动时间，只读命令不刷新；
仅当连续 20 分钟无相机操作时才作为崩溃兜底自动失效。

**短任务 / 成批操作（自动借还，结束即刻释放）**：

```bash
tools/phone.sh shot artifacts/shot.png --purpose "看大师面板"
tools/phone.sh run --purpose "..." -- <命令...>
```

`shot`/`run` 自动借还；结束不关相机。

**识别不了但会动相机**：加 `--camera`。

```bash
tools/phone.sh adb --camera shell "su -c 'sh .../master_lmt.sh off'"
```

**状态**：`tools/phone.sh status` 显示“相机前台”谁在持有、目的、已持有时长与上次操作时间。

**规则**：
- 只读直接 `adb`；动相机才 `acquire`，用完立刻 `release`（不要带着租约去读日志、分析代码或编译）。拿不到做离线，绝不直接 `adb force-stop` 抢。
- 装 APK 要 `acquire`；装完 `force-stop` 后立刻 `release`。
- 编译不占手机，但抢 build 目录：`flock -w 900 /tmp/omnicam_build.lock -c './gradlew ...'`。
- 旧教训（2026-11-14）：A 窗口为“只读排查”拿了租约，只读 adb 一直续租，B 窗口等 66 分钟没拿到相机。只读不要 acquire。

## 7. 多窗口工作树（源码不互相覆盖）

**同一文件夹下两个窗口改代码会互相污染**：`assembleDebug` 会把两边所有未提交改动一起编进 APK；
APK 包名都是 `local.jiege.camera`，后装覆盖先装，A 的测试被打断。

**一人一棵树**：

```bash
tools/wt.sh add A                 # ../OmniCam-wt/A，分支 wt/A，从 main 起
tools/wt.sh list                  # 分支 / 未提交项 / 最近产物 / 手机上装的是谁
tools/wt.sh build A               # 产物 ../OmniCam-wt/_builds/A-<commit>[-dirty].apk
tools/wt.sh install A             # 编译 + 装手机（自动借相机租约 + 记录 sha256）
tools/wt.sh sync A                # 把 main 的新提交合进 wt/A
tools/wt.sh merge A               # wt/A 合回 main（主树要干净）
tools/wt.sh remove A              # 删树，分支保留
```

**要点**：

- 每个窗口在自己的 `cd ../OmniCam-wt/<名字>` 里改；主树只用来合并与发版。
- `local.properties` 自动复制；`symbols_work/`、`OmniCam-Muse/` 是软链（写进 `.git/info/exclude`，不显示为未跟踪）。
- gradle 缓存共享，`build` 内部统一拿 `/tmp/omnicam_build.lock`，两个窗口同时编也只会排队。
- 产物按 `<树>-<commit>[-dirty]` 命名并留 `.txt` 元数据（分支、commit、dirty、sha256、时间），能追溯手机里装的是哪棵树的哪个提交。
- 手机同一时刻只能跑一个 APK：`tools/phone.sh status` 会打印 `/tmp/omnicam_phone.installed`（谁装的、sha256、用途）。
- 两个功能要同时在手机上 → 先 `merge` 出合并提交，再从主树装。

**首次建立时的坑**：主树里已有的未提交改动**不会**进入新工作树（工作树从 commit 起）；
如果 HEAD 缺了未跟踪的源文件，新树会编译失败（本次实测：`ModuleEntry.java` 已提交引用了未跟踪的 `MasterCapMode*.java`）。
处理：先在主树把缺的文件提交（或单独 cherry-pick），再 `tools/wt.sh sync`。

## 8. 看手机界面：先 uiautomator 文本，再截图

**规矩**：要**找控件 / 拿坐标 / 确认当前在哪个界面**，用 `tools/phone.sh ui`（uiautomator dump 的封装）；
**截图只留给“看画面”**（取景框内容、颜色、成片效果、黑屏判断）。别走“截图 → 视觉模型念字 → 猜坐标”这条路，又慢又不准。

**为什么**：截图要靠视觉读文字、按比例估坐标；dump 直接给 `text` / `content-desc` / `resource-id` / `bounds`，
取 bounds 中点就是 `input tap` 的坐标，一次往返约 2 秒、输出几十行文本。

```bash
tools/phone.sh ui                     # 有名字/可点的控件 + 中心坐标
tools/phone.sh ui --grep 快门          # 关键字过滤（text / content-desc / id，不区分大小写）
tools/phone.sh ui --clickable         # 只看能点的
tools/phone.sh ui --all --limit 200   # 连无名容器也要（排查层级时）
tools/phone.sh ui --json              # 给脚本用
tools/phone.sh ui --save artifacts/<主题>/ui.xml   # 留 XML 当证据
tools/phone.sh ui --tap 快门           # 唯一匹配才点（点击要持租约）
```

输出一行一个控件：

```
  3  View                     ( 720,2552)  [588,2420][852,2684]   xpan_textured_shutter_btn      desc=快门 [click]
   #  编号(缩进=层级)  class      中心坐标      bounds 左上/右下        resource-id                   text/desc + 状态
```

**dump 看不到的东西（这时必须截图）**：

- 预览画面本身：相机预览是 `SurfaceView` / `gl_root_view`，dump 里只是一个空节点，没有像素。
- 颜色、亮度、对焦是否清晰、成片效果、是否黑屏——这些是图像，不是控件。
- Toast、部分浮层、动画过渡中的状态；界面在动时还可能报 `could not get idle state`（`ui.py` 会自动重试）。

**常见失败与处理**：

| 现象 | 含义 | 处理 |
|---|---|---|
| 根节点是 `com.android.launcher*` | 相机不在前台 | 先拉起相机（要租约）再 dump |
| 只有 `tip_layout` / “点击屏幕恢复显示” | 相机预览休眠（超时/无操作） | 点一下唤醒，不是界面坏了 |
| `ERROR: could not get idle state` | 界面动画没停 | 等 1 秒重试，或加 `--compressed` |
| 屏幕锁着 / 全黑 | 无 UI 可取 | 先解锁 |
| 节点太多刷屏 | 容器层级也列了 | `--clickable` 或 `--grep` 收窄 |

**相机常用控件（竖屏 1440×3136，XPAN 实测；id 随模式变，以 dump 为准）**：

- 快门 `xpan_textured_shutter_btn` `[588,2420][852,2684]` → 中心 `(720,2552)`
- 最新相片 `thumbnail` `[205,2479][351,2625]`；设置 `setting_top_right` `[1253,169][1381,297]`
- 变焦条 `zoom_seek_bar`；滤镜条 `xpan_filter_recycler_view`

**规矩**：

- dump 是只读的，不要租约；`--tap` 会点屏幕，走 `phone.sh adb`，**必须持租约**（§6）。
- 点之前先 `--grep` 确认关键字唯一；`--tap` 匹配多个会拒绝并列出候选（防点错）。
- 坐标跟当前方向绑定，手机横过来要重新 dump。
- 要留证据就 `--save` 到 `artifacts/<主题>/`，别在 `artifacts/` 根散落。

## 9. 项目地图（每个目录里有什么）

| 文件夹 | 里面是什么 |
|---|---|
| `lafa-port/` | **主力代码**：App 全部源码；`app/src/main/java/local/jiege/hook/` 按功能分目录；`app/src/main/cpp/` 是 C++（流光漏光）；`assets/` 放符号表。改完要重编译 APK。 |
| `module/lafa_look/` | **root 模块**：`bin/` 开机脚本（`apply.sh`/`pop.sh`/`mslut.sh`）；`payload/` 滤镜表和贴图；`looks/`、`looks_mslut/`；`config/` 开关；产物是 `lafa_look.zip`。 |
| `looks/` | 8 个 `.lmt` 滤镜数据（3D 色彩查找表），所有 look 的颜色配方。 |
| `docs/` | 文档区，**交接文档**在这里（`HANDOFF.md` / `HANDOFF-archive.md` / `commands.md`）；另有 `lafa-features.md`、`mslut-format.md`、`agent-playbook.md`。 |
| `tools/` | 小工具：改相机配置、拆/查代码、验证符号、挂载/回滚（`pop_rollback.sh`）、验证滤镜；`phone.sh` 管相机前台租约，`wt.sh` 管多窗口工作树。 |
| `artifacts/` | **实验现场**：截图、测试照片、相机 APK、反编译素材；`artifacts/pop/` 是 POP 实验材料。图是给 Zeku 看的证据。 |
| `symbols_work/` | **查代码索引**（3.6G）：`cam_txt/` 搜相机，`gal_txt/` 搜相册。别改，只查。 |
| `OmniCam-Muse/` | **参考项目**（876M）：只读，用来对照；**不要改**。 |

## 10. 动系统分区：防砖规则

**核心：不一刀切禁止，但每次改动必须能一键退回来。** 变砖多是"改坏回不去"，不是"改了"本身。

1. **能挂载就别真写**：优先 KSU 模块 / bind mount（贴膜，删掉即恢复；`lafa_look` 就是这么做的）；挂载实在做不到，才真写分区（刷墙，要重新粉刷）。
2. **三道保险（真写分区前缺一不做）**：
   - 改前留后路：确认当前 A/B 槽位，只改当前槽、**另一槽保持干净能开机**；原文件 pull 留底 + 记 md5。
   - 回滚先写好并复核：别等改坏才写；需重启生效的，先确认 recovery / fastboot / KSU 能进。
   - 出问题第一动作：立即停手，**别连续重启**（可能把好槽也烧掉），先走预案。
3. **风险分级**：低（临时文件/用户数据）直接做；中（bind mount、KSU 模块）做完验证、删模块能恢复即可；高（真写 system/vendor/product、改 boot、动挂载三件套）先对齐 + 备份 + 回滚预案 + Zeku 点头，缺一不做；极高/不可逆（刷 boot、改分区表、关 dm-verity、双槽都写）停下讲清风险和退路，Zeku 不点头绝不动。
