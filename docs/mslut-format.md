# 相机滤镜 LUT（MS-LUT）格式与 lafa 实测

把模块的 LMT look 做成**真·相机滤镜**（A 路线）需要写 `/odm/etc/camera/meishe_lut/` 下的 LUT 文件。
本文件记录格式、坑和已验证的做法。工具：`tools/mslut.py`。

## 1. 文件格式

`/odm/etc/camera/meishe_lut/*.bin`，两种网格混用：

| 网格 | 大小 | 轴向 flag | 例子 |
|---|---|---|---|
| 17³ | 14,855 B | 0（b 最快） | `mountains.cube.rgb.bin`、`800t_master.bin` |
| 32³ | 98,480 B | 1（r 最快，.cube 序） | `Cold.cube.rgb.bin` |

```
0   ".MS-LUT "      magic
8   u32 1           version
12  u32 N           grid
16  u32 0
20  u32 1
24  u32 flag        0: index = r*N² + g*N + b（b 最快）
                    1: index = b*N² + g*N + r（r 最快）
28  u32 0
32  u32 48          域表偏移
36  u32 0
40  u32 48 + 4N     头长度
44  u32 0
48  f32 × N         域表 0 .. 1，步长 1/(N-1)
48+4N                u8 × N³ × 3，R,G,B
```

- 17³ 文件用 `tools/mslut.py` 读出来再写回，**逐字节相同**（已验证），所以格式判断可靠。
- 32³ 文件的域表有极少数 float 末位差异（不同生产者），不影响解码。
- `filters_lut/` 下还有另一种：32³ × 4 字节（第 4 字节恒 0，无头，131,072 B），那是另一条链路用的，别混。

## 2. 两个必踩的坑

1. **挂载必须在全局 mount namespace**。KernelSU 的 `su` 默认给的是应用/调用方命名空间，`mount --bind` 只落在那里，相机进程（自己的 mnt ns）看不到 →
   日志 `E meicam: Failed to open lut file …`，卡片渲染成**纯黑**。要用 `su -M`（`--mount-master`）做挂载；模块的 `service.sh` 本来就在全局命名空间。
2. **SELinux 标签**：目标文件必须是 `u:object_r:vendor_configs_file:s0`，否则同样是打不开（黑卡）。绑定源文件先 `chcon`，绑完在**目标路径**上 `ls -Z` 复核。
   注意 bind 会**叠挂**（HANDOFF §4.3.3）：重复挂载后要 `umount` 多次才能回到原厂文件，判断标准是 `md5sum` 与备份一致。

## 3. 烘表

Muse 的 X10 滤镜（`payload/meishe_lut/qing_tou.bin`、`hu_po.bin`）是 33³/version 4 的同格式文件，
用 `convert` 重采样成 lafa 的 17³/version 1 即可（轴向按 version 1 的 flag 判断；version 4 恒为 b 最快）：

```bash
python3 tools/mslut.py convert OmniCam-Muse/module/payload/meishe_lut/qing_tou.bin \
        module/lafa_look/looks_mslut/lafa_x10_qing_tou.bin 17 0
```

```bash
# LMT（32³ float，显示域）→ MS-LUT；17³/flag0 与原厂照片滤镜同规格
python3 tools/mslut.py bake looks/film_portra400.lmt module/lafa_look/looks_mslut/lafa_film_portra400.bin 17 0
python3 tools/mslut.py show module/lafa_look/looks_mslut/lafa_film_portra400.bin
python3 tools/mslut.py cube /tmp/lut/Cold.bin /tmp/cold.cube   # 想用外部工具看时
```

六张表已烘好放在 `module/lafa_look/looks_mslut/`（每个 14,855 B，17³/flag0，与原厂照片滤镜同规格）。

**为什么用 17³ 而不是 32³**：拿一张实拍（`artifacts/A_stock.png`）对比「LMT 直接套」与「烘成 MS-LUT 再套」：

| 网格 | MAE | p99 | max |
|---|---|---|---|
| 17³ | 0.37 / 255 | 1.6 | 6.1 |
| 32³ | 0.12 / 255 | 0.4 | 0.5 |

17³ 的误差约 0.14%，肉眼无差别，文件只有 14,855 B 且与原厂一致；32³ 好 3 倍但体积 6.6 倍，不值得。

## 4. 已验证到什么程度（2026-10-24 19:14）

把 `lafa_film_portra400.bin` 用 `su -M` + `chcon` 绑到 `mountains.cube.rgb.bin` 上，重启相机：

- 滤镜条里「山野」卡片从黑卡变成**实时渲染的 Portra 预览**（卡片图就是当前场景过 LUT）；
- 选中后**取景器整体变色**，即滤镜链真的套上了我们的表；
- logcat 不再有 `Failed to open lut`。

结论：**把 look 做成真滤镜可行**，卡片预览与实时预览都是相机自己渲染的（和 Muse 一致），不需要自绘卡面。
设备已恢复原状（`mountains.cube.rgb.bin` md5 回到 `89e68506…`）。

## 5. 接线（已实现，待上机验证）

采用**目录合并法**（原厂 114 个滤镜一个不丢）：

1. **模块**（`module/lafa_look/bin/mslut.sh`，`service.sh` 开机调用；手动跑要 `su -M`）：把 `/odm/etc/camera/meishe_lut` 的原厂文件复制进
   `$MODDIR/meishe_lut`（`/data` 侧，一次，`.stock_copied` 标记），再把 `looks_mslut/*.bin` 放进去，
   `chmod 644` + `chown root:root` + `chcon -R u:object_r:vendor_configs_file:s0`，最后
   `mount --bind $MS_MERGE /odm/etc/camera/meishe_lut`。service.sh 本来就在全局命名空间，所以相机能看到。
2. **应用**（`hook/filters/LafaFilterLooks`）：hook `FilterGroupManager.initFromIpu`，在相机按 IPU 清单建好组之后，
   把 6 个类型 `addFrontAndBack` 进 `sFilterGroup` / `sPortraitFilterGroup` / `sNightFilterGroup`。
   类型就是 LUT 文件名 `lafa_<look>.bin`（渲染器按类型去 `meishe_lut` 取文件）。
3. **条里的条目**：lafa 上**不再替换滤镜条列表**（`LegacyFilterPanel` 的 looks 模式关闭），
   卡片由相机按类型自己渲染；名字由 `cardNames` 按类型从目录取
   （`NormalFilterDefaults` → `LafaFilterLooks.entries()`，标题用 `InCameraEntry.LABELS`）。
4. **选中**：走相机原生路径（滤镜组下标），预览与成片都套 LUT，不再写 `lafa_request`。
5. **与 LMT 引擎共存**：挂 `FilterPresenter.showMenu`（点按和上滑两条路径都会经过），条一打开就检查
   `lafa_applied`，不是 `stock` 就写 `lafa_request=stock`；守护进程等相机离开前台后卸载 LMT，避免滤镜与 LMT 叠色。

**一键验收**：`python3 tools/verify_looks.py`（推模块文件 → `su -M` 跑 `bin/mslut.sh` 并断言 6 张表 → 装 APK →
起相机、按 UI dump 找到滤镜入口并点开 → 抓日志里的 `LafaLooks: … +6 looks` → 存 `artifacts/looks_strip.png`）。

**已验证（2026-10-24 21:39，`tools/verify_looks.py`）**：
- `mslut merged: 118 luts, 6 looks`，`/odm/etc/camera/meishe_lut/lafa_*.bin` 6 个；
- 注入日志 `LafaLooks: sFilterGroup: +6 looks`（人像/夜景组同样）；
- 条尾出现 `标准 / 哈苏 HNCS / Leica M9`，名字与卡片预览都是我们的，选中后取景器整体变色；
- logcat：`IPU_FilterProcessUnitSDK … filter_type, lafa_film_gold200.bin`，滤镜进了处理流水线。
- 成片实拍待补（当时相机贴桌面、提示「移远一点」快门被拒）。
