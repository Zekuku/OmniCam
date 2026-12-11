---
name: omnicam-phone-ui
description: OmniCam 操作手机界面的高效流程：优先用 uiautomator 文本拿控件和坐标（不截图 OCR）、用 uiflow 一次调用跑完整串步骤（省模型往返）、先探前台包名再动手、租约怎么借还、失败时怎么留证据。触发场景包括 点屏、点坐标、操作手机界面、找控件、uiautomator、截图看界面、切模式、翻页、跑一串点击、UI 自动化、adb input。
---

# OmniCam：操作手机界面

## 一句话

**别截图猜坐标，也别一步一问。** 用 `uiautomator` 读控件树拿真实坐标，用 `uiflow` 把整串操作压进一次调用。

## 为什么（这是全项目最贵的两笔开销）

1. **模型往返**：`tools/ui.py` 一次只干一件事，每点一下都要回一轮模型。真正慢的不是 adb，是"每步一次对话"。
2. **截图 + OCR**：慢、贵、还只能猜。uiautomator 直接给 `bounds`，取中点就是能 `input tap` 的坐标，**零猜测**。

实测（本机 1440×3136 / Android 17）：

| 动作 | 耗时 |
|---|---|
| `uiflow.py fg`（前台包名） | 0.15 s |
| `uiflow.py snapshot`（全界面控件） | 2.3 s |
| `uiflow.py run` 4 步（断言+点+sleep+断言） | 1.5 s |

## 三层工具，按需选最小的

### 1）`tools/uiflow.py fg` —— 先确认在哪个 App（0.15 s）

动手前第一件事。前台不是预期 App，后面全是白点。

```bash
tools/uiflow.py fg          # com.oplus.camera
```

### 2）`tools/ui.py` —— 单个动作 / 看界面

```bash
tools/ui.py                       # 控件表 + 中心坐标（约 2.3 s）
tools/ui.py --grep 快门            # 关键字过滤（text/desc/id，忽略大小写）
tools/ui.py --clickable           # 只看能点的
tools/ui.py --tap 设置             # 唯一匹配才点；多匹配会拒绝并列出候选
tools/ui.py --save artifacts/x.xml # 顺手留 XML 当证据
```

### 3）`tools/uiflow.py run` —— 一串动作（首选）

```bash
tools/uiflow.py run --steps "tap:更多;wait:专业;tap:专业;shot:artifacts/x.png;key:back"
tools/uiflow.py run --steps-file /tmp/flow.txt
tools/uiflow.py run --steps "..." --dry-run    # 只检查查询能不能唯一定位，不点
```

**步骤语法**（`;` 或换行分隔）：

| 步骤 | 含义 |
|---|---|
| `wait:<query>` / `waitgone:<query>` | 等出现 / 等消失（默认 15 s，`--timeout` 调） |
| `tap:<query>` | 唯一匹配才点；多匹配或没匹配 **中止并打印候选** |
| `tapx:<x>,<y>` | 直接点坐标（只在刚 dump 确认过时用） |
| `longtap:<query>` | 长按 800 ms |
| `swipe:<x1>,<y1>,<x2>,<y2>[,<ms>]` | 滑动 |
| `key:<back\|home\|enter\|...>` | 按键 |
| `text:<ASCII>` | 输入 ASCII |
| `shot:<路径>` | 截图（自动借还租约） |
| `assert:<query>` / `assertpkg:<包名>` | 断言，失败即停 |
| `sleep:<秒>` | 等待 |

**退出码**：0 全成功 / 2 查询歧义或未命中 / 3 等待超时 / 4 adb 失败。失败时自动打印当时的界面（前 12 个有名字的控件）——**不用再补一次 dump**。

## 硬规矩

1. **先 `fg` 再动手**；前台不对就先切过去，别对着错误界面点。
2. **不猜坐标**。要坐标就先 `snapshot`/`--grep`；`tapx` 只用于刚确认过的位置。
3. **`tap` 的 query 要唯一**。多匹配时工具会拒绝——这时候换更长的关键字，**不要**改成 `tapx` 硬点。
4. **一串操作写完再跑**，不要点一下回一轮。
5. **失败先读诊断**：工具已经打印了当时的界面，直接看，别重复 dump。
6. **留证据**：需要给 Zeku 看的界面用 `shot:` 落 `artifacts/<主题>/`（原始 XML 用 `tools/ui.py --save`）。

## 租约（多窗口共用一台手机）

- **只读**（`fg`/`snapshot`/`wait`/`pkg`、`ls`/`cat`/`logcat`/`dumpsys`）→ **不用租约**，直接跑。
- **会动界面**（`tap`/`swipe`/`key`/`text`/`shot`/`am start`/`install`）→ 走 `tools/phone.sh`，**没有租约会被直接拒绝**（这是设计，不是 bug）。
- 借还：`tools/phone.sh acquire --purpose "..."` → 干活 → `tools/phone.sh release`。**干完立刻还**，别带着租约去读日志或编译。
- 整串跑用 `tools/uiflow.py run` 一次做完，比"借一次租约点一下"省得多。

## 直接跳到指定模式（别点模式栏）

相机所有模式都是**同一个 Activity**（`com.oplus.camera/.Camera`），靠 intent 的 `mode` 整数切换。
**不用**先开相机再左右滑模式栏——一条 `am start` 直接进。

```bash
tools/phone.sh adb shell "am start -a com.oplus.camera.action.SHORTCUT_TYPE_MENU \
  -n com.oplus.camera/com.oplus.camera.Camera \
  --ei mode <ID> --ez rear true --ez front false"
```

**实测模式 ID**（2026-11-28，GT8 Pro / lafa，逐个上机核对 `preview_talkback` 文案）：

| 模式 | ID | 模式 | ID |
|---|---|---|---|
| 照片 | `0` | 超级文本 | `11` |
| 夜景 | `1` | 证件照 | `14` |
| 人像 | `2` | 多景录像 | `15` |
| 全景 | `3` | 星空 | `18` |
| 大师 | `4` | XPAN | `21` |
| 视频 | `6` | 哈苏超清 | `24` |
| 延时摄影 | `7` | 长曝光 | `27` |
| 慢动作 | `8` | 移轴 | `28` |
| 风光 | `30` | 美食 | `31` |
| 理光GR | `32` | POP | `34` |
| 专业视频 | `36` | | |

**注意**：
- `mode` 是「快捷方式类型」这**一套**枚举，跟 `GrModeArrange` 里 ModeItem 的 20/21/39/41 **不是一套**，别混。
- 不认识的 ID 会**静默落到照片模式**（5/9/10/12/13/16/17/19/20/22/23/25/26/29/33/35/38–45 都是这样），不会报错——所以「启动成功」不等于「ID 对」，要读 `preview_talkback` 确认。
- 相机已经在跑时再 `am start` 是**热切换**（约 2.8 s），不用 force-stop；冷启动约 5–6 s。
- 前置自拍用 `--ei mode 0 --ez rear false --ez front true`。

**确认进了哪个模式**（唯一可靠的判据）：

```bash
tools/uiflow.py snapshot --grep preview_talkback   # 「哈苏超清模式后置摄像头预览」
```

## 换包名别靠猜

要找某个 App 的包名，**别用拼音猜**（`com.tencent.mm` 这种猜不出来）：

```bash
tools/uiflow.py pkg 相册        # 列出包含"相册"的包，多个时用更长关键字收窄
tools/phone.sh adb shell pm list packages | grep -i photo
```

## SELinux 标签红线（2026-12-07 事故，必读）

**禁止对整棵树改标签**：`chcon -R <ctx> /`、`restorecon -R /data`、`restorecon -R /data/adb/modules/**` 一律不许跑。
一次 `chcon -R` 打到 `/` 上，就把 `/data` 下大量文件标成 `vendor_configs_file`；system_server 读不了 `/data/system`、`/data/misc`，手机开机卡第二屏。事后 `restorecon -R /data` 也救不回——`/data` 是挂载点，工具直接 `Skipping restorecon on directory(/data)`。

- 只保留**单文件**入口：`tools/phone.sh relabel-file <绝对路径> vendor-bind`（要租约；路径白名单；拒绝 `-R`、`/`、`/data`、`..`）。
- 直接跑 `chcon`/`restorecon` 会被网关 `tools/device_gateway.py` 拒绝；所以手机命令必须走 `phone.sh` 或 `tools/device_client.py`，**不要直接调 adb**。
- **引号坑（本次事故根因）**：`adb shell "su -c '... $M/$d ...'"` 外层是双引号，`$M/$d` 会在电脑侧先展开；变量为空就变成 `chcon -R ... /`。远端命令用单引号传，或先 `printf '%q'` 转义，发之前 `--check` 看一遍计划。
- 恢复模块文件标签**不要手动 chcon**：模块开机脚本在 bind 前会自己 `chcon` 源文件，重启让模块重新 apply 即可。

## 常见坑

| 现象 | 原因 | 处理 |
|---|---|---|
| `could not get idle state` | 界面在动（相机预览刷新/动画） | 工具已自动重试 3 次；仍失败就等预览稳定 |
| 取不到 XML / 空输出 | 屏幕锁着、黑屏、或无障碍被占用 | 先解锁；过几秒重试 |
| `input tap` 报"没有相机前台租约" | 没借租约 | `acquire` 后再跑 |
| `grep -m1` 报 `Broken pipe` | toybox grep 提前退出 | 别用 `-m1`，用 `grep ... \| head -1` 或让 `fg` 处理 |
| `am start` 报 "intent has been delivered to currently running top-most instance" | 相机已在前台，属热切换 | 正常，不是失败 |

## 相关

- 租约详解：`artifacts/pop/parallel-work.md`、AGENTS.md §7
- 截图只用于"看画面"（取景/颜色/成片/黑屏），找控件不用它
