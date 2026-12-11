# lafa 符号指纹（camera 7.006.120）

HANDOFF §8 的符号层。目标机 realme GT8 Pro（RMX5200 / lafa），相机 **7.006.120**。
本文件记录 `lafa-port/app/src/main/assets/symbols.json` 相对 Muse 原版资产改了什么、为什么、以及相机再升级时怎么重找。

## 0. 现状

| | camera ok | multi | miss | camera 键 |
|---|---|---|---|---|
| Muse 原版资产（7.006.119） | 279 | 14 | 16 | 309 |
| lafa 资产（7.006.120） | **297** | 15 | **0** | 312 |

- 16 个失配全部收敛，**无回归**（原来 279 个 ok 全部保留）。
- gallery 段未改：31/31。
- 真机日志（2026-10-24 17:59，装上 md5 `19901b16…` 的 APK）：
  `Symbols: camera: 312 resolved, 0 missing (search, 724 ms)`、`Symbols: gallery: 31 resolved, 0 missing (cache, 5 ms)`。
- **2026-11-20 起上表是历史基线**：并行窗口陆续加了 XPAN/GR/按模式记忆等符号，以 `tools/spec_lafa.py` 与
  `tools/replay_lafa.py` 的输出为准（当前 camera **315** 键、0 missing；真机日志 `Symbols: camera: 315 resolved, 0 missing`）。

## 1. 唯一入口：叠加补丁，不要跑 `sym.py`

`OmniCam-Muse/tools/symbols/` 里的 `sym_camera.py` / `sym_camera3.py` / `sym_gallery.py` **比随包资产旧**：
按它们重建只有 246 个 camera 符号，而资产里有 309 个。差的 65 个正是滤镜条那一族
（`FilterMenu*`、`FilterStrip*`、`FilterStripHost*`、`StylePager.sync`、以及 `FilterPresenter` 的
`palette/paletteList/styleTarget/storeStyle/styleCurrent/styleFilter/clampStyle/syncPalette/menus/pager` 等）。

> **禁止**运行 `python3 OmniCam-Muse/tools/symbols/sym.py`：它会用旧源码覆盖资产，一次删掉 65 个符号。
> 旧源码只在 7.006.119 有意义；lafa 侧的改动一律走 `tools/spec_lafa.py`。

所以本分支的资产是**生成物**：

```
OmniCam-Muse/app/src/main/assets/symbols.json   （只读基线，不要改）
        + tools/spec_lafa.py 的 PATCH          （20 条叠加定义）
        = lafa-port/app/src/main/assets/symbols.json
```

```bash
python3 tools/spec_lafa.py            # 只校验，不写盘（约 35 s，要加载 235 MB 索引）
python3 tools/spec_lafa.py --write    # 生成资产
python3 tools/spec_lafa.py --check    # 校验磁盘资产 == 生成结果（防手改）
python3 tools/spec_lafa.py --diff     # 打印 20 条条目
python3 tools/replay_lafa.py          # 回放随包资产：camera ok=297 multi=15 miss=0
python3 tools/replay_lafa.py --muse   # 回放 Muse 原版：camera ok=279 miss=16（基线）
```

`spec_lafa.py` 的四项校验：键数（camera 312 / gallery 31）、miss 归零、无回归、以及 `EXPECT`
里 21 个符号的**落点**逐一比对（防「唯一但错」——Muse 自己的 `FilterMenuHolder` 就是这么错的）。

## 2. 三个锚点

lafa 的 `FilterPresenter`（`gg.p`）在 7.006.120 里多了一套「style 页」机制（调色板滤镜 / 大师预设页），
页码指示器的 Handler `com.oplus.camera.feature.filter.view.h` 的 `handleMessage`（消息 3）把整套序列写在一处：

```
lafa handleMessage(what=3)                          LegacyFilterPanel.selectPage()
  if (!gg.p.E2()) return;                            if (!styleMode()) return;
  pages = gg.p.n2();                                 total = styleCount();
  if (!gg.p.w1(page, pages)) return;                 clampStyle(page, total)
  req = gg.p.s2(); req.beginPresetSwitch();           previewRequest / beginPresetSwitch
  gg.p.g3(gg.p.T0);                                  storeStyle(styleTarget)
  gg.p.p1(gg.p.W1());                                applyFilter(styleFilter())
  gg.p.r1();                                         syncPalette()
  req.markPresetSwitchReady();  ig.h.m(pages,…)       markPresetSwitchReady / StylePager.sync
```

这一处同时钉住了 `styleMode / clampStyle / storeStyle / styleTarget / styleFilter / applyFilter / syncPalette`。
另外两处锚点是「唯一性」给的：

- `FilterMenuHolder`（lafa `ig.k`）：全 dex 唯一返回 `FilterMenu`（`d0`）的类；`menu()`=`ig.k.c`、`title(String)`=`ig.k.j`。
- `FilterPresenter.menus` / `menus` 的类型：`gg.p` 里唯一 `Lig/k;` 字段是 `c`。

## 3. 20 条叠加条目

「旧 → 新」只列关键差异；完整定义见 `tools/spec_lafa.py --diff`。

### 3.1 滤镜条一族

| 符号 | 旧指纹 → 新指纹 | lafa 落点 | 依据 |
|---|---|---|---|
| `StylePageIndicator` **(新)** | — → `class strings=["handleMessage, unknown message: "]` | `…filter.view.h` | 全 dex 唯一含该串的类 |
| `StylePageIndicator.handleMessage` **(新)** | — → `in=@StylePageIndicator, name=handleMessage, (Message)V` | `view.h.handleMessage` | Handler 重写名不混淆 |
| `FilterMenuHolder` | `strings=["FilterEffectUIManager"]` → `ownerOf=@FilterMenuHolder.menu` | `ig.k` | 旧串在 `gg.p` 也出现（2 命中）；改为「唯一返回 FilterMenu 的类」 |
| `FilterMenuHolder.menu` | `in=@FilterMenuHolder` → 去掉 `in`（全局唯一） | `ig.k.c` | 唯一 `()Ld0;` |
| `FilterMenuHolder.title` | 不变 | `ig.k.j` | `ig.k` 内唯一 `(String)V` |
| `FilterPresenter.menus` | `name="P"` → `type="@FilterMenuHolder"` | `gg.p.c` | 旧 `name` 撞到 `gg.p.P`（静态 `AtomicBoolean`） |
| `FilterPresenter.syncPalette` | `invokes=[palette,title]` → `invokes=[title]` | `gg.p.r1` | `FilterPresenter` 内唯一调 `ig.k.j` |
| `FilterPresenter.palette` | `name="X3"` → `calledBy=@syncPalette` | `gg.p.N2` | `r1` 只调一个 `()Z`；`N2` 判 `key_support_palette` |
| `FilterPresenter.styleMode` | `name="O3"` → `calledBy=@handleMessage` | `gg.p.E2` | 消息 3 分支唯一布尔闸门 |
| `FilterPresenter.clampStyle` | 去掉 `fields=[@styleTarget]`（会成环） | `gg.p.w1` | `gg.p` 唯一 `(II)Z` |
| `FilterPresenter.styleTarget` | `name="t1"` → `writtenBy=@clampStyle` | `gg.p.T0` | `w1` 唯一写的 int；handler 随后读它当实参 |
| `FilterPresenter.storeStyle` | `name="p4"` → `calledBy=@handleMessage, invokes=DataManager.g(DataKey,Object)` | `gg.p.g3` | 与 `styleCurrent` 读写同一个 DataKey；`applyFilter` 不落盘 |
| `FilterPresenter.styleCurrent` | 加 `notInvokes=FilterGroup.getTypeList` | `gg.p.X1` | 只留两约束会撞 `groupIndex`（`U1`） |
| `FilterPresenter.styleFilter` | 不变 | `gg.p.W1` | 原指纹本来就能命中，只是依赖缺失 |
| `FilterPresenter.paletteList` | `name="M0"` → `readBy=@reloadStrip, notWrittenBy=@quickVideoGuard` | `gg.p.z` | `gg.p.F1` 按 `z` 在 `fg.e.k`（style 列表 + `R1` 索引）/ `fg.e.q`（视频/分组）之间分支 |
| `FilterPresenter.quickVideoGuard` **(新)** | — → `in=@FilterPresenter, name=onQuickVideoStateChanged` | `gg.p.onQuickVideoStateChanged` | **仅作排除锚**：写 `A`（视频/分组索引位）不写 `z` |

### 3.2 其余

| 符号 | 旧指纹 → 新指纹 | lafa 落点 | 依据 |
|---|---|---|---|
| `FeaturePresenter.modeName` | `readBy=@softLightIndex` → `name="mModeName"` | `mvp.x.mModeName` | lafa 的 softLightIndex 改成调 `getCameraMode()`，不再直读字段；`mvp.x` 未混淆，`mModeName/mPreModeName/getCameraMode/getCurrentModeName` 都保留源码名 |
| `CaptureParams.refreshEffectEntry` | `name="Q3"` → `invokes=@GrSupport.supported + ThreadManager.m` | `kf.n.H2` | Muse 注释「GrSupport.supported() 时立刻返回」；`kf.n` 内唯一同时调这两者的 `()V` |
| `SoftLight.typesForMode` | 全局 `static (I,String)→List` → 全局 `(I,•,String)→List`（去 `static`，中间参数留 null） | `fg.e.r` + `fg.e.t` | 两者按 `portrait/professional/night/retroCamera/common` 组装 soft light / lighting 列表，即 Muse 注释里的「type 列表 / name id 列表」 |
| `Zoom.fadeLabels` | `name="b"` → `invokes=Paint.setAlpha` | `ZoomSeekBar.f4` | 由 label 动画监听器 `ZoomSeekBar$f.onAnimationStart/End` 调用，逐个给 label paint 设 alpha/color/textSize；基类 `wa.q.f4` 是 `return-void` |
| `ZoomBase.fadeLabels` | 不变（`overrideOf` 自动跟随） | `wa.q.f4` | 同上 |

### 3.3 按模式记忆的闪光灯复位守卫（第 109 轮）

| 符号 | 指纹 | lafa 落点 | 依据 |
|---|---|---|---|
| `Flash.resetDefaults` **(新)** | 全局 `()V`，`strings=["resetFlashAndTorchDefaultToData"]` | `jd.d.H` | 全 dex 唯一含该日志串的方法；方法里还会打 `..., preserve flash/torch, skip`，读 `pref_preserve_flash_torch_key` 决定是否跳过，然后通过 `DataManager` 把 `jd.a.q`（`pref_camera_flashmode_key`）写回默认值 |

- 用途：`ModeStateSplit` 在每个模式记住闪光灯；原厂在**开相机 / 重建 capture session** 时会把闪光灯重置成默认，
  守卫在它返回后把该模式的值再写回一次（仅切模式后 15s 内、且该开关打开）。
- 真机验证：`Symbols: camera: 315 resolved, 0 missing`；`resetFlashAndTorchDefaultToData` 在 20:14:30 的相机启动日志里
  实际触发过，但本轮的模式切换（照片↔人像/理光GR/哈苏超清）没有触发它。

## 4. 反汇编依据（可复核）

索引和反汇编文本都在 `symbols_work/`：`idx_lafa_cam.pkl`（235 MB）与 `cam_txt/classes*.txt`（dexdump -d，1.1 GB）。

**`gg.p.F1`（= `reloadStrip`）按 `z` 选列表**：

```
00ea: iget-boolean v2, Lgg/p;.z                    → if-ne 0 → 0108
0102: invoke-virtual {fg/e;.k:(ILandroid/content/Context;Lhh/a;Ljava/lang/String;Z)…   ← style 列表
011f: invoke-virtual {fg/e;.q:(…)…                                                     ← 滤镜列表
0149: iget-boolean v4, Lgg/p;.z → 有则 R1() 当前索引，否则 A ? Y1() : U1()
```

**`view.h.handleMessage` 的消息 3 序列**：`E2 → n2 → w1 → s2 → g3(T0) → W1 → p1 → r1 → markPresetSwitchReady → ig.h.m`（见 §2）。

**`wa.q.f4` 是空方法**：

```
[113388] wa.q.f4:()V
0000: return-void
```

取出任意方法体的片段：

```bash
cd ~/DSHWorkspace/OmniCam/symbols_work/cam_txt
for f in classes*.txt; do grep -q "Class descriptor  : 'Lgg/p;'" "$f" && echo "$f"; done
# 然后按 "    #" 分块、按 "name : '方法名'" 取块，只保留带 "|" 的指令行
```

结构探查（不起索引、只查已建的 pickle）：

```python
import os, sys; ROOT='~/OmniCam'
os.environ['SYMBOLS_WORK']=ROOT+'/symbols_work'
sys.path.insert(0, ROOT+'/OmniCam-Muse/tools/symbols')
import dx, spec_eval
C = dx.load('lafa_cam')                       # 31,570 类
C[dx.D('gg.p')]['methods'][:1]                # 成员：name/type/access/strings/calls/fields/ints
# 临时试一条指纹：
spec = {'X': {'kind':'method','in':'@FilterPresenter','params':[],'ret':'int',
              'invokes':['@FilterPresenter.currentIndex']}}
print(spec_eval.Replay('lafa_cam', spec).run())
```

## 5. 相机再升级时怎么重找

1. 重新 `index_dump` 出新索引（`cam_dex/` + `cam_txt/`），设 `SYMBOLS_WORK`。
2. `python3 tools/spec_lafa.py` → 看哪一条不再命中（`EXPECT` 会指出落点漂了）。
3. 用 `dx.load()` 先按「签名 + strings/invokes/fields」列候选，再读 `cam_txt` 反汇编确认语义；
   锚点优先级：**调用链（calledBy/invokes）> 字段读写 > 唯一签名 > 名字**。
4. 改 `tools/spec_lafa.py` 的 `PATCH` 与 `EXPECT`，跑 `--write`，再跑 `replay_lafa.py`。
5. 真机日志确认 `0 missing` 后更新本文件与 HANDOFF。

**注意成环**：`clampStyle` 与 `styleTarget` 这类互相引用的字段/方法，只能单向约束
（本文件的做法：`styleTarget` 用 `writtenBy` 依赖 `clampStyle`，`clampStyle` 不列 `fields`）。

## 6. 真机与离线不一致时的放松阶梯

离线用的是 `spec_eval.Replay`（与 `SymbolSearch.java` 同语义），但真机是 DexKit 实现。若真机日志里
某个符号仍 missing，按下面顺序逐级放松，每改一级重跑 `--check` 并记录：

1. 去掉 `notInvokes` / `notWrittenBy`（最不影响语义，只影响唯一性）；
2. 去掉 `calledBy`（改为纯 `invokes`）；
3. 去掉 `invokes` / `fields`，只留 `in + params + ret + strings`；
4. 仍不行 → 说明该成员在 7.006.120 形态不同，回 §5 重找。

运行时支持的键与离线一致：class（`name/superOf/interfaceOf/typeOf/returnOf/ownerOf/paramOf/strings/super/ifaces/fieldTypes/staticFieldTypes/clinitStrings`）、
method（`in/name/params/ret/strings/numbers/invokes/fields/calledBy/notInvokes/static/abstract/overrideOf/implOf`）、
field（`in/name/type/readBy/writtenBy/notWrittenBy/static`）、`multi`、`params` 中的 `null`（=任意类型）。

## 7. 已知不确定项

| 项 | 现状 | 何时确认 |
|---|---|---|
| `FilterPresenter.palette` = `N2`（调色板**受支持**）还是 `O2`（调色板**已激活**） | 取 `N2`：结构上 `syncPalette` 只调它；`O2` 是 `N2 && menu.k1` | §8.2 打开滤镜条时实测；若在未激活调色板的模式里也进条，改 `O2`（只改一行） |
| `paletteList` 的排除锚 `onQuickVideoStateChanged` | 纯排除用（它写 `A` 不写 `z`），不对应任何 hook | 若该成员被改名，改用 `readBy=[@reloadStrip, @select]` 变体 |
| `FeaturePresenter.modeName` 用字段名 `mModeName` | 该类未混淆，字段名随源码稳定 | 升级后若类被混淆，改 `readBy` 指向 `getCameraMode`（需先给它一条指纹） |
| `SoftLight.typesForMode` 的 `multi` 命中是 `fg.e.r` / `fg.e.t` | 两者分别是 type 列表与 name-id 列表 | §8.3 做柔光时验证取列表的用法 |

## 8. 影响面与回滚

- 资产只被 `lafa-port` 使用；`lafa_look` 模块只发布给 RMX5200，故补丁按 lafa 定向。
  Muse 原文完整保存在 `OmniCam-Muse/app/src/main/assets/symbols.json`，将来要做双设备时按设备选 asset 即可。
- 符号缓存键含 `sha1(spec)`，换资产自动失效，不需要手工清 `cache/jiege_symbols_camera.json`。
- 回滚：把 `OmniCam-Muse/app/src/main/assets/symbols.json` 原样拷回 lafa-port 的 assets（与补丁前逐字节相同，md5 `4459d355af239067f561b4b906afb370`）。
