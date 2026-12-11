# 第三方来源与许可

本仓库整体以 **GPL-3.0** 发布（见 [LICENSE](LICENSE)）。下列部分来自第三方，保留各自的许可与署名。

各文件的完整许可原文在 [`lafa-port/LICENSES/`](lafa-port/LICENSES/)，逐项说明在 [`lafa-port/NOTICE.md`](lafa-port/NOTICE.md)。

## OmniCam Muse（上游项目）

本仓库是 **OmniCam Muse**（OPPO Find X9 Ultra / PMA110 的相机增强模块）的移植分支，
沿用其结构与大量实现。上游同样以 GPL-3.0 发布。

## PhotonCamera（bjzhou 分支）

- 来源：<https://github.com/bjzhou/PhotonCamera>
- 许可：Apache License 2.0
- 涉及：`app/src/main/cpp/master_canon.*`（Canon 照片风格引擎）、`app/src/main/cpp/master_dt.*`（AgX / darktable sigmoid / filmic 影调引擎），以及 `tools/mastercolor/` 下的对应烘焙脚本。

## Spektrafilm

- 来源：<https://github.com/andreavolpato/spektrafilm>（作者 Andrea Volpato）
- 代码许可：GPL-3.0（经 PhotonCamera 的 `cpp/spektrafilm` 实现调用）
- 胶片配置文件与导出的 LUT：CC BY-SA 4.0
- 涉及：`tools/mastercolor/spektrafilm_driver.cpp`、`tools/mastercolor/looks.py` 的胶片部分。

## Lumix 照片风格

大师色彩里的 Lumix 表整理自 Panasonic Lumix S9 的照片风格数据，仅用于个人研究。

## 原厂数据：**不在本仓库内**

开发过程中参考、分析过 OPPO / realme 原厂相机 APK 与 ROM 里的配置、LMT 色表、HAL 决策节点和计算内核
（例如 Find X8 Ultra 的大师 LMT、PMA110 的 ProProc OpenCL 内核）。

这些素材**没有**被收录进本仓库，仓库里只有据此写成的代码、脚本和说明文字。
需要这些数据的部分，请从你自己的设备提取，见 [README · 素材自备](README.md#素材自备重要)。

## 商标

realme、OPPO、哈苏、徕卡、理光、Lumix、Canon 等名称与标识归各自权利人所有，
在本项目中仅用于说明兼容性与功能来源，不表示任何形式的授权、合作或认可。
