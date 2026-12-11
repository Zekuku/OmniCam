# OmniCam Hydrogen

realme GT8 Pro（RMX5200 / lafa）相机扩展模块。

- 大师色彩在 OmniCam Hydrogen App 的「大师色彩」页切换，由相机按取景时的色温等数据生成色表。GT8 Pro 的 JPG 成片接入尚在验证。
- 打包脚本从同一工作区的 `OmniCam-Muse/module/payload/master_color/` 收入 Muse 原始色彩资源。
- 还原大师色彩时选择「OPPO → 本机默认」。KernelSU 模块停用后，其挂载在重启时撤销。
- 体检：`su -c 'sh /data/adb/modules/lafa_look/bin/status.sh'`（App 主页「注入状态」也是读它）。
  每个功能一行，`ok` / `warn` / `bad`：先看挂载点有没有真的在 `mountinfo` 里（挂没挂），再跟
  `payload/` 比 md5（挂得对不对）。判断走 `/proc/1/root`，因为 App 里的 `su` 是私有挂载命名空间，
  直接 `stat /odm` 会把「看不见」当成「没挂」。

## 自检：`bin/status.sh`（第八十五轮）

输出 `key<TAB>ok|warn|bad<TAB>说明`，覆盖：

| key | 查什么 |
|---|---|
| `daemon` | 守护进程 pid 还活着没（`config/daemon_pid`） |
| `look` | 32 个 `Photo/Sensor*/LMTLut*` 挂了几处 + 内容是不是 `looks/<current>.lmt` |
| `master` | 6 个根槽：开着应为 `payload/master/master64_luma.lmt`，关着应为原厂副本 |
| `sc` | 9 张 `SC32Lut*` 与 `payload/sc_lut/` 一致否 |
| `luts` | `/odm/etc/camera/meishe_lut` 挂着，供 POP 使用，旧的 8 张普通滤镜表已移除 |
| `config` | `camera_unit_config` / `feature_config.protobuf` 的内容认领（SAT / HP / POP 三份 payload） |
| `pop` | 开关开着时四件套是否齐、`setting_Retro/SimTool_Master.ini` 在不在 |
| `wide21` | 21mm 换镜头点是否挂上、内容是否我们的表 |

`config/daemon_stop`（一键还原）存在时，「什么都没挂」按正常处理，不报红。

## POP（retroCamera）配置层：`bin/pop.sh`

POP 需要四个挂载同时在位（`/odm/etc/camera/` 下的 `config/camera_unit_config`、
`config/camera_unit_feature_config.protobuf`、`basictone`、`filters_lut`）。这些挂载重启就没了，
但相机的私有 `mode_data.db` 里仍留着 `retroCamera` 行 —— 结果是模式栏照旧列 POP、进去却冻结且切不走。

因此本模块带一个 `bin/pop.sh`，`service.sh` 在 mslut 之后按 `config/pop` 开关调用它：

- 重建并挂 `basictone`（stock 树 + `setting_Retro/`，**强制**用 POP 的 `SimTool_Master.ini`，
  否则 stock 那份 LMT/ODT/Merge 全开会把预览顶到过曝）；
- 挂 `camera_unit_config` / `camera_unit_feature_config.protobuf`（源在 `/data/adb/pop/`）；
- 挂 `filters_lut`；
- 给相机真正读到的合并 LUT 目录覆盖 `payload/pop_lut/` 的表、把 17³ 的 MS-LUT v3/v4 就地改成 v1：
  - `polaroid_sdr.mslut` = normal→flash（`tools/pop_lut_chain.py`）；
  - `ccd_promist_neutral.bin` = 四张 CCD 表串联后再做保中性/橙色校准；
  - `glow_sdr_gen_0_1.bin` = `_normal` + 校准；
  - 富士三款 / Portra 末表 / 正片末表 = 原表 + 按“相册显示截图 vs 取景器截图”做的保中性校准；
  - 七张 `*_preview.bin` 是同一批表的原始副本，配合 APK 侧的 `PopPreviewSplit` 把**预览**分流过去，
    这样校准原文件不会改到取景器。
  详见 `docs/HANDOFF.md` 第二十三轮。`/data/adb/pop/meishe_lut` 只作旧安装的兜底。

关闭：删 `config/pop`，再跑一次仓库里的 `tools/pop_rollback.sh`（它会撤挂载并删掉模式行）。
