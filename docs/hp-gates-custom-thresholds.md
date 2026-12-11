# 哈苏超清「放宽真50MP成片限制」——五个门槛滑块（机制说明）

> 2026-12-05，分支 `wt/gate`（从 `wt/ft60` 起）。实机验证尚未做，等相机租约。
> 任务书/背景：[`hasselblad-50mp-task.md`](hasselblad-50mp-task.md)、[`hqraw-live-cover-task.md`](hqraw-live-cover-task.md)。

## 1. 它改的是哪几条判定

HQRAW 节点（`ALGO_HYBRIDRAW_MASTER_HQRAW`）原来的固定门槛：

| 门槛 | 原厂值 | 旧「强制真 50MP」 | 现在（滑块默认值） |
|---|---|---|---|
| `currentdrcGain`（drc_gain） | < 4.0 | 999.0（全放开） | 不限制 = 999.0 |
| 主摄 `fwkLuxIdx` | ≤ 300 | 99999 | 不限制 = 99999 |
| 主摄 `fwkDrcIso` | < 2000 | 999999 | 不限制 = 999999 |
| 长焦 `fwkLuxIdx` | ≤ 320 | 99999 | 不限制 = 99999 |
| 长焦 `fwkDrcIso` | < 3200 | 999999 | 不限制 = 999999 |

滑块往左拖 = 收紧（更容易掉回 fType 63），最右 = 「不限制」（等于旧的强制真 50MP）。

## 2. 1.7× / 5.4× 怎么跟随

打开开关后，native 同时把 HQRAW 的 **zoomRatio 窗口**和 **plan[0].planCondition 上界**从
`1.6 / 1.05` 抬到 **2.05**：

- 主摄分支 `logicCameraId=2`：1.7× 给 APS 的 `zoomRatio` 实测是 **2.0**（轮盘原生 2× 槽；拍照请求 tag 写的是 1.75），落在 2.05 内 → 用主摄那套门槛；
- 长焦分支 `logicCameraId=4`：5.4× 的请求相对倍率是 **1.8**，落在 2.05 内 → 用长焦那套门槛；
- 2×（2.2857）和 6×（2.2187）仍被挡在 2.05 外，保持 fType 63（2× 的 QBC 读出实测是坏图，见 `artifacts/hp-2x-qbc/`）；
- 0.9× / 1× / 2.7× / 3× 仍在窗口内，行为不变。

> 注：1.7× 目前成片是 49mm 而不是 42mm（第 310 轮查到的请求倍率基准问题），与门槛无关；本功能只保证「1.7× 用主摄的门槛」。

## 3. 值怎么传到 native

1. 设置页开关 = `hasselblad_hp_force_hqraw`（沿用旧键，老用户开关状态不丢）。
2. 相机进程启动时（`HasselbladHighPixel.installCamera`）如果开关开，就把五个值写成
   `/data/user/0/com.oplus.camera/files/jiege/hp_gates`，每行 `key=value`：

   ```
   gain=999.0
   lux_main=99999
   iso_main=999999
   lux_tele=99999
   iso_tele=999999
   ```

3. `hasselblad_tags.cpp::patchApsHqrawForce` 在 `apsDecryptBuff` 解密后读这个文件，把值替换进
   决策配置；文件不存在 = 旧行为（但旧行为也不会出现，因为开关关时 `installCamera` 会删文件）。
4. 文件先写 `.tmp` 再改名，native 不会读到半截内容；解析失败/缺键时该门槛退回「不限制」默认值。
5. 打开开关时同时跳过 `hp_tele54_binning` 的「5.4× 一律踢出 HQRAW」回退（否则 1.8 会被排除）。

## 4. 滑块范围与存储

| 滑块 | 设置键 | 范围（最小=原厂） | 步长 | 存储/显示 |
|---|---|---|---|---|
| 增益上限 | `hp_gate_gain` | 40–160 | 5 | 存 ×10（40 = 4.0），160 = 不限制 |
| 主摄亮度阈值 | `hp_gate_lux_main` | 300–5000 | 50 | 5000 = 不限制 |
| 主摄 ISO 上限 | `hp_gate_iso_main` | 2000–20000 | 100 | 20000 = 不限制 |
| 长焦亮度阈值 | `hp_gate_lux_tele` | 320–5000 | 50 | 5000 = 不限制 |
| 长焦 ISO 上限 | `hp_gate_iso_tele` | 3200–20000 | 100 | 20000 = 不限制 |

方向说明：相机内部这个数是 **亮度指数上限**（`fwkLuxIdx ≤ X`，数值越大越允许暗场景），物理效果是「亮度高于某个下限才出 50MP」。UI 用中性的「亮度阈值」，不写「上限/下限」以免方向误解。

## 5. 怎么验

只读（不需要租约）：

```bash
tools/phone.sh adb shell su -c 'cat /data/user/0/com.oplus.camera/files/jiege/hp_gates'
tools/phone.sh adb shell su -c 'grep -a -e hasselblad_hp -e hp_gate /data/misc/apexdata/2be53315-762d-499f-9476-10e2516088ea/prefs/local.zk.camera/module_settings.xml'
```

相机日志（LSPosed）：

```bash
tools/phone.sh adb logcat -d -s HasselbladHP | grep -E 'custom HQRAW gates|HQRAW forced'
```

期望：`HQRAW forced: 7 gate(s) custom=1 gain=... zoom=2.05/2.05 plan0=1 ...`。

成片判定（每档）：

- 1.7×：`fType 60 / bkMode 35 / algo 无 45`（当前可能 49mm，见第 2 节注）；
- 5.4×：`fType 60 / bkMode 35 / 130mm / DZ 1.9968`；
- 0.9×/1×/2.7×/3× 回归真 50MP；
- 2×/6×/0.6× 仍 63，不崩、不黑片。

A/B 方法：把「增益上限」或某一颗 ISO 拉到很低（例如主摄 ISO 200），同一场景再拍一张，应掉回
`fType 63`——证明滑块真的参与了判决，而不是写了个文件没人读。

## 6. 上机验证（2026-12-05）

包 `gate-713804a.apk`（sha256 `3e1deb88…`），室内亮场、实况关、2 亿像素关：

| 档位 | 尺寸 | fType/bkMode | 等效焦距 | 判定 |
|---|---|---|---|---|
| 0.9× | 6144×8192 | 60/35 | 21mm | 真 |
| 1.7× | 6144×8192 | 60/35 | 37mm | 真 |
| 5.4× | 6144×8192 | 60/35 | 130mm | 真 |
| 0.9×，增益上限拉到 0.5 | 6144×8192 | 63/28 | 21mm | 放大（A/B） |

A/B 证明滑块参与判决：增益 0.5 → fType 63，拖回「不限制」→ fType 60。
分支归属 A/B：主摄亮度/ISO 拉到 0、长焦保持「不限制」→ 1.7× 掉 63、5.4× 仍 60，证明两套门槛互不影响。
完整样张与哈希见 [`artifacts/gate-1205/README.md`](../artifacts/gate-1205/README.md)。

**关键修正**：1.7× 给 APS 的 `zoomRatio` 是 **2.0**（轮盘原生 2× 槽），不是拍照 tag 的 1.75；
所以窗口从 1.9 改成 **2.05** 才能装下 1.7×，同时仍把 2×（2.2857）/6×（2.2187）挡在外面。

## 7. 已知限制 / 回滚

- 1.7× 成片是 37mm（不是 42mm），属 1.7× 请求/基底的老问题（第 294/310 轮）；本功能只保证它走主摄那套门槛。
- 2×/6× 的 QBC 不在本功能范围（2× 的 QBC 读出是坏图，已判定不可行）。
- 实况开着时仍按 `eq1115` 回退到 63（防 50MP 实况黑封面）。
- 回滚：关掉开关（删 `hp_force_hqraw` 与 `hp_gates`）→ force-stop 重开相机，回原厂判断。
