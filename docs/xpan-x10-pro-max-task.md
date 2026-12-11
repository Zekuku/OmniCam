# 新窗口任务书：在 GT8 Pro 上开启 Find X10 Pro Max 同款 XPAN

2026-11-18 · 参考机：OPPO Find X10 Pro Max；目标机：realme GT8 Pro（RMX5200 / lafa）。

> 接手 OmniCam 的 XPAN 调研。先只读：用 REA 对照两版相机 APK，查清 GT8 Pro 是缺入口、缺配置，还是缺实际拍照链。交付证据和最小实验方案后先向 Zeku 确认可见效果与测试范围；未确认前不编译、不安装、不改手机。

## 已确认什么

| 证据 | 能说明什么 | 不能说明什么 |
|---|---|---|
| [OPPO Find X10 Pro Max 官网 · XPAN Mode](https://www.oppo.com/no/smartphones/series-find-x/find-x10-pro-max/) | 官方明确列出哈苏 XPAN，并展示专用相机界面。 | 实际焦段、拍摄比例、色彩和不同固件的行为仍需样片或代码确认。 |
| [X10 参考 APK](../artifacts/x10pro/camera_7.013.51.apk) | REA 解析出 `com.oplus.camera` 7.013.51，存在 XPAN 控件及 UI 状态类。 | 包名和版本不能证明该 APK 与 ROM 的构建一一对应，也不证明运行行为。 |
| [GT8 Pro 参考 APK](../artifacts/OplusCamera_7.006.120.apk) | REA 对两包的顶层类名搜索都找到 `XPanExposureWheel`、`XpanPhysicalFilterView`、`EventMessageXpanUIState`。 | 界面类存在不等于模式工厂、滤镜资源或底层拍照流程完整。 |
| [参考 camera_unit_config](../artifacts/x10pro/rom/config/camera_unit_config#L376) | `com.oplus.xpan.main.picturesize = 7872x2912`，约 2.703:1，接近但不等于严格 65:24；另有 [模式识别](../artifacts/x10pro/rom/config/camera_unit_config#L136) 和 [xpan_case](../artifacts/x10pro/rom/config/camera_unit_config#L201)。 | 配置声明不是样片；GT8 Pro 不应照抄分辨率、镜头或十六进制模式值。 |
| [参考 APS 开关表](../artifacts/x10pro/rom/config/oplus_camera_algo_switch_config.plain.json#L283) | 分列 `xpan` 与 `xpan_parallel`；后者列有 BasicTone、HDR transform、Hybrid RAW 等节点，前者也有自己的滤镜及处理配置。 | 不证明某次按快门走哪条；不能把两条路径混抄。 |
| [GT8 Pro 文本索引](../symbols_work/cam_txt/classes.txt#L1017564) | 见到候选能力键 `com.oplus.feature.xpan.mode.support`，也有 [xpan_parallel 字符串](../symbols_work/cam_txt/classes.txt#L622334)。 | 索引命中不是方法体或本机运行结果。旧交接的“模式不存在”只保留为此前判断，不据此认定 APK 没有实现。 |

**取证可复用：** [REA 证据包](../artifacts/x10pro/xpan-rea-evidence.json)，新窗口可导入。

- X10 APK SHA-256：`90e2672d8230ad29d1c6fb2304bfceb9d99660e647fd299bb25d48521fc4fb2e`；manifest 父记录 `ev_d8be5585c2744d2a2613fbf2aa1ab6f6bc414edc6429d8e3987d01d4583570c7`；类搜索 `ev_211416161873abb6b2e5d51b5deb2f965a308d0221038fa54784a661055455fe`。
- GT8 Pro APK SHA-256：`1158f9ab63d4e063c153a7337d5d285880c3f49bd56b677256fee4be423dac59`；类搜索 `ev_e7a13bc09762ace9fc8d7eadb2d7a9e64a2bc5e32fa4ff5ff9653c68ea03027b`。
- X10 素材来源沿用[历史取证记录](HANDOFF.md#L7257)：记录中过手的 OTA 为 `PMX110_17.0.1.202.zip`，提取过 `my_product` 和 `odm`。**正式对比先核对**地区、build fingerprint、相机版本、APK 与配置来源；名为 `lafa_*` 的文件在同一素材目录下是另一侧对照，不要按目录名算作 X10 文件。GT8 Pro 参考包也要和试验机上的当前版本一致，不能假定仍是这版。

## GT8 Pro 侧的优先探针

- [历史原厂审计](../artifacts/GT8Pro-camera-audit.md#L49) 记录 APK 有 `xpan_mode`，但[当时模式库](../artifacts/GT8Pro-camera-audit.md#L60)不列 `xpan`。[lafa 配置样本的主摄清单](../artifacts/gr-grey/cfg/camera_unit_config#L30) 不列 XPAN，[同一配置的 XPAN 镜头参数](../artifacts/gr-grey/cfg/camera_unit_config#L1531)却存在，[历史 APS 开关表](../artifacts/x10pro/rom/config/lafa_algo_switch_config.plain.json#L525)也有 `xpan`。这是“配置分层”的线索，不是目前手机的实际状态；优先查模式清单如何消费、模式库如何生成、当前构建如何选 APS 路径。
- [XpanViewfinderClean](../lafa-port/app/src/main/java/local/jiege/hook/xpan/XpanViewfinderClean.java#L29)、[XpanLivePhoto](../lafa-port/app/src/main/java/local/jiege/hook/xpan/XpanLivePhoto.java#L43)、[XpanWatermarkIsolation](../lafa-port/app/src/main/java/local/jiege/hook/watermark/XpanWatermarkIsolation.java#L23) 是对已有模式的增强，不是解锁。它们的[安装点](../lafa-port/app/src/main/java/local/jiege/hook/ModuleEntry.java#L427)位于 [lafa 分支返回](../lafa-port/app/src/main/java/local/jiege/hook/ModuleEntry.java#L396)之后；先不搬，等基本出片跑通再评估。
- [Muse 的 XPAN 配置](../OmniCam-Muse/module/payload/camera_unit_config#L40)是 **Find X9 Ultra（PMA110）** 参考，不是 Find X10 Pro Max（PMX110）的证据。可参考 [POP 模式的配置和模式库先例](HANDOFF.md#L8465)理解项目结构，但不复制 POP 挂载，也不把清模式库当首个实验。

## 执行顺序

1. **先回答“入口是不是藏起来了”。** 加载 REA 技能。两包分别从 `XPanExposureWheel` 或 `EventMessageXpanUIState` 追直接引用，再回到模式目录、能力判断、模式工厂和实际创建对象。用 `inspect_android_class` → `inspect_android_method` 核对类、签名和方法体，必要时用 `trace_android_references`。并行查同 build 的布局、文案、快门/胶片资源及路由。别用 X10 的混淆类名硬套 lafa，按方法签名、调用行为、字面量和引用对应。
2. **把入口追到实际出片。** 做双栏表：入口/模式标识 → 支持条件和当前默认值 → 预览画框与裁切 → 镜头选择和出片尺寸 → 请求的 capture case / APS 模式 → 滤镜与保存。每个节点给文件/方法/证据 ID，标记“实证 / 推断 / 未知”。同时核对 `xpan`、`xpan_parallel` 各自选择条件，以及 GT8 Pro 缺的是哪一段。先看目标配置、现有 ROM 摘取和纯文本解码结果；需要补固件时才从可信同地区完整 OTA 的 `payload.bin` 定向取有缺口的分区文件，沿用 [payload 工具](../tools/rom/payload_tool.py)。若仅有增量包且依赖旧镜像，改找匹配完整包。只有调用证据指向 JNI 或原生库再开 REA 分析相应库，导出证据后关闭会话。
3. **按缺口选最小方案。** A：两端均有模式实例和可用成片链，只缺入口/能力判断，做 XPAN 专用、默认关闭、可回滚的最窄门控；先只测主摄。B：能进但缺特定配置/资源，仅补已定位的那一项，保留目标机合法尺寸、传感器配置和算法，一次一项；如果只证实 lafa 可用轻量链，明确说它与 X10 高阶链的差别。C：捕获链确实缺失或依赖不兼容原生能力，停止强开；征得 Zeku 同意后，用 lafa 自己的拍照链做匹配的宽幅取景及真实像素裁切，标作“XPAN 风格”，不说原厂同款。色彩、胶片/黑白、焦段、动画、水印、HDR、实况均先记录参考机是否真实支持，再决定是否纳入，不能凭名字拍板。
4. **交付离线决策后再问上机。** 先提交双栏证据、A/B/C 推荐和首个实验的预期值/停止条件，再和 Zeku 对齐：是否必须原生独立模式、首版是否接受“主摄＋宽幅”、哪些胶片交互必须同款。需要参考基线时，请提供 X10 进入 XPAN 的截图/短录屏和未转存原图（最好同场景横竖各一张），无需在缺样片时阻断静态排查。

## 第一轮上机验收（仅确认后）

- 并行窗口用独立工作树，先检查 [手机租约](../tools/phone.sh) 和现装版本；保留可重装的当前模块 APK，明确关闭开关后的恢复路径。不得刷参考机 ROM、覆盖目标机原厂相机、整包替换 vendor/odm 原生库、全局强开能力或清相机数据；不碰 POP 冻结配置和其它已验收功能。
- 明亮固定场景加边缘参照物：进 XPAN → 看预览构图 → 横竖各连续拍摄（主摄至少 3 张，横竖均覆盖）→ 用相册打开原图 → 切回照片拍一张。按参考样片或已经证实的配置规范核对有效像素比例、构图裁切、旋转和实拍档位。首版可将 65:24 作为目标，允许传感器尺寸对齐误差；不能只画黑边或只更新 EXIF。无黑/白片、卡死、闪退或失败快门，正常着色和黑白切换（若已纳入）要预览和成片同源验证。
- 最小回归：照片、GR、大师、POP 能正常进退并拍照；重开相机后开关有效；关闭后没有 XPAN 或残留裁切，不改变原模式排序/设置。出现相机服务重启、连续黑/白片、其它模式回归时立刻停并回滚。验后关探针、清 marker、还租约，记录已测覆盖和设备状态。

**当前状态：只做了本地与公开资料取证；还没修改功能、编译、装机或验证 XPAN。**
