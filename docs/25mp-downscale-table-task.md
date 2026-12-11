# 任务书：用「配置层」补下采样尺寸表，替掉 11776 这个反推（长焦 3× 真 25MP 的正规做法）

> **已作废（2026-12-01 第 261 轮）**：实测这条路在本机 SDK 上不存在——表能投进去、也能被读到，
> 但落盘尺寸由 `ApsProcessor.updateUpscaleSize` 硬编码「高像素尺寸 ÷ 2」写 `KEY_OUTPUT_WIDTH/HEIGHT`，
> `setCropSize` 的「按表」分支只改 crop 且 fType 60 走不到。**11776 覆写保留**。
> 证据与根因见 [`docs/HANDOFF.md`](HANDOFF.md) 第 261 轮、[`artifacts/25mp-table/25mp-table.md`](../artifacts/25mp-table/25mp-table.md)。

> 交给新窗口执行。开工三步：读 `AGENTS.md` → `git status --short` → `docs/HANDOFF.md` §0 与第 259 轮。
> 标「已查实」的是当轮用 smali 或运行时探针验过的；标「假设」的必须自己先验证再动手。

## 0. 一句话

第 259 轮让 3× 出了「真 50MP 采集 → 缩到 5888×4416」，但尺寸是靠**给 11776×8832 让 SDK 的固定 ÷2 落回来**的。
本任务改成**正规做法**：把「下采样目标尺寸表」写进相机配置，让 `setCropSize` 走「按表输出」分支，
`getHighPixelPictureSize` 回到原厂值，不再靠反推。

## 1. 已查实（第 259 轮）

- 落盘尺寸在 `ApsProcessor.setCropSize` 里定：先取目标尺寸表，取不到就**硬编码 `高像素尺寸 / 2`**。
- 目标尺寸表的两个来源：
  1. `CameraConfigBase.KEY_SAT_STREAM_USE_TARGET_CAMERA` 为真时 → `Util.getBiningPictureSize(cameraType, pipeline)`；
  2. 否则 → `KEY_DOWN_SCALE_CUSTOM_SIZE`（对应字符串 `com.oplus.down.scale.custom.imagesizes`）；
  两者都**按 `tag.mSizeRatioType` 从 `Size[]` 里取一项**（0=4:3、1=16:9、2=1:1 …）。
- lafa 的 `oplus_camera_config` **没有**任何 `com.oplus.down.scale.*` 键（Muse 有）。
- **运行时探针对这两条分支挂了 hook，拍一次全程零调用** → 说明它们不是在拍摄时逐次读取的。
  **假设（要验）**：这些配置在相机启动时就被读进缓存，所以只能在启动前把值写进配置文件。
- 现在只重定向了决策配置（`unlock25mp.cpp` 的 `kNames`），`oplus_camera_config` 没有投放。
- 调色盘（palette.sh）开着时会把 `oplus_camera_config` bind mount 成它自己的副本，本任务的投放必须叠加在**当前生效的那份**之上。

## 2. 步骤

**S1. 先确定要补哪个键、值是什么格式**（这一步不过，后面全白做）
- 取 `CameraConfigBase.KEY_SAT_STREAM_USE_TARGET_CAMERA` 与各 `KEY_DOWN_SCALE_*` 常量的**真实字符串**（`<clinit>` / 字符串池）；
- 查 lafa 上 `KEY_SAT_STREAM_USE_TARGET_CAMERA` 的实际值（`CameraConfigHelper.getConfigValue` 读一次即可），决定补 `getBiningPictureSize` 那套键还是 `custom.imagesizes`；
- 找一份 `Size[]` 类型配置的**现成写法**（Muse 的 `oplus_camera_config.plain.json` 或任意数组型键），确认分隔符与顺序，照抄格式；
- 确认 `oplus_camera_config` 是明文 JSON（不是密文），以及它的顶层结构。

**S2. 投放链路**（复用第 214 轮的 staging + open() 重定向，不要另造）
- Java 侧：读当前进程能看到的 `/odm/etc/camera/config/oplus_camera_config`，**插入或改写目标键**，写副本到 `files/jiege/unlock25mp/oplus_camera_config`；
  - 写盘后自检：`json.loads` 等价校验（Android 侧用 `org.json`）、键数量与原文件一致 +1、记录字节数与 md5 到日志；
  - **读原文件前必须先删 marker**（第 214 轮踩过：marker 会让读数被自己的重定向命中，读到上次副本）；
  - 失败就删副本（回落原厂）。
- native 侧：把 `oplus_camera_config` 加进 `unlock25mp.cpp` 的 `kNames`。
- 门控沿用：25MP 开关 + marker `files/jiege/unlock25mp/tele25`；另加一个独立 marker 控制这次的新投放，便于 A/B。

**S3. 验证「表生效」**（关键判据）
- 先**去掉** `Tele25Mp` 里 `getHighPixelPictureSize` 的 11776 覆写（保留 `mbOutputSizeDownScaleEnable` 那段），
- 拍 3×：若仍是 **4416×5888 / fType 60 / 无 45**，说明表生效、正规路径打通；
- 若仍是 4096×3072，说明表没被读到：回到 S1 查键名/格式，或验证「启动期缓存」假设（可在相机启动后 hook 一次缓存对象的值）。

**S4. 收尾**：表生效后把 11776 覆写**删掉**（不要留两套逻辑），更新 HANDOFF，重跑回归。

## 3. 验收

| 项 | 期望 |
|---|---|
| 3× 尺寸 / fType | 4416×5888 / **60**，algo **不含 45** |
| 是否还依赖 11776 | `Tele25Mp` 里已无该覆写，仍能出 25MP |
| 配置自检 | 日志有「staged … B, md5 …」，且 JSON 可解析 |
| A/B | 删 marker → 3× 回 50MP；加回 → 25MP |
| 回归 | 1×（25MP 放大图，保持现状）、2×、哈苏超清 50MP、录像 各一张正常 |

## 4. 红线 / 风险

- `oplus_camera_config` 同时被 palette.sh 挂载：投放只做**进程内 open() 重定向**，不写 `/odm`、不动 palette 的挂载。
- 拿不到 `当前生效的那份` 就会丢 palette 的改动 → 先看 `mount | grep oplus_camera_config` 再决定读哪里。
- 改坏这份配置可能连带影响 50MP / 200MP / 调色盘：每步都要能**删 marker 立刻回滚**，并在手机上留一份原文件备份（md5 记进 HANDOFF）。
- 不要动第 214 轮的决策配置放宽、第 259 轮的门控语义；本任务只加一份配置副本。
- 拿不到就停，把「试了哪个键、格式长什么样、SDK 在哪一步没读到」写清楚，**不要用别的凑法**。

## 5. 证据与工具

| 内容 | 路径 |
|---|---|
| 长焦实现（要改的对象） | `lafa-port/app/src/main/java/local/jiege/hook/unlock25mp/Tele25Mp.java` |
| 决策配置投放（照抄） | `lafa-port/app/src/main/java/local/jiege/hook/unlock25mp/Unlock25mp.java`、`lafa-port/app/src/main/cpp/unlock25mp.cpp` |
| SDK 方法索引 | `symbols_work/sdk_txt.txt`（搜 `setCropSize` / `getBiningPictureSize` / `KEY_DOWN_SCALE`） |
| Muse 参考配置 | `artifacts/pma110/rom/oplus_camera_config.plain.json` |
| lafa 当前配置 | `module/lafa_look/payload/palette/config/oplus_camera_config`（palette 开着时即设备上那份） |
| 读尺寸 / 真假 | `artifacts/25mp-decision/tmp/jsize.py`、`ftype.py`、`compare3.py` |

## 6. 工程约定

- 相机 UI 交给 Zeku；租约走 `tools/phone.sh`（只读 adb 免租约）。
- 装包前 `tools/phone.sh status`：手机现装第 259 轮包 `59052625…`。
- 探针 marker 化、默认关；收工删干净并写 HANDOFF 新的一轮。
