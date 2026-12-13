<div align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="EraTW Pocket" width="120">

# EraTW Pocket

**简体中文** | [English](README_EN.md) | [日本語](README_JA.md)

[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-263146?style=flat-square)](LICENSE)
[![CI](https://github.com/Poboking/eratw-pocket/actions/workflows/ci.yml/badge.svg)](https://github.com/Poboking/eratw-pocket/actions/workflows/ci.yml)
![Platform](https://img.shields.io/badge/platform-Android_5.0%2B_API_21-3DDC84?style=flat-square)
![PRs Welcome](https://img.shields.io/badge/PRs-welcome-brightgreen?style=flat-square)
![players](https://img.shields.io/endpoint?url=https%3A%2F%2Feratw-android.asia%2Fplayers)
![active today](https://img.shields.io/endpoint?url=https%3A%2F%2Feratw-android.asia%2Fplayers%3Fmetric%3Dactive)
![downloads](https://img.shields.io/github/downloads/Poboking/eratw-pocket/total)

**EraTW 的安卓原生移植版 —— 无需模拟器，装机即玩。**
<small>仅供学习交流，请于下载后 24 小时内删除，禁止用于商业用途，一切后果由用户自行承担</samll>

</div>

## 下载

当前稳定版：**v0.2.490**（Android 5.0+）。

[**下载最新稳定版 APK**](https://github.com/Poboking/eratw-pocket/releases/latest) · [发布说明](https://github.com/Poboking/eratw-pocket/releases/tag/v0.2.490)

国内下载较慢时，可使用镜像（同一文件，SHA-256 一致）：
<https://eratw-android.asia/updates/eraTW4.981-261116-EAGLOV3-0.2.490+34-90e9cb2-full-8ff75141.apk>

覆盖安装即可升级，请勿卸载（卸载会清除存档与已解包资源）。

## 特性

- **原生运行**：不依赖模拟器，直接以可执行字节码运行 EraTW。
- **完整呈现**：立绘、背景、BGM 与音效、口上事件与存档均已接入。
- **扩展支持**：口上包、Mod 与创意工坊资源包。
- **内建维护**：应用内更新检查、崩溃上报与本地错误队列。
- **多语言界面**：简体中文 / English / 日本語。

## 系统要求

- Android 5.0（API 21）及以上。
- 首次启动需解包游戏素材，请预留约 2 GB 空间。

## 项目组成

本仓是 Android 壳层（Compose 界面、素材解包、存档、音频与设置）；游戏语义由
[Kotera](https://github.com/Poboking/Kotera) 引擎提供。本仓不包含游戏本体，
运行需要自备合法获得的 EraTW 数据。

## 本地构建（贡献者）

引擎以 Git 子模块挂在 `Kotera/`，克隆时必须一并检出：

```bash
git clone --recurse-submodules https://github.com/Poboking/eratw-pocket.git
# 已有克隆：
git submodule update --init --recursive
```

随后在仓库根执行 `./gradlew :app:assembleDebug -PeratwSkipAssets`（需要 JDK 17 与 Android SDK）。
GitHub 的 “Download ZIP” 不包含子模块内容，直接构建会报找不到引擎源码——请使用上面的克隆方式。

## 语料与版权

本仓不分发 EraTW 游戏本体（脚本、图片、音频、存档、配置），请自备合法获得的
游戏数据。出包时它们经变量进入产物，不进仓库。

## 状态与反馈

项目处于稳定维护阶段：以缺陷修复与兼容性改进为主，破坏性变更将抬升次版本号。
issue 与 PR 均欢迎。反馈游戏行为问题时，请附上原版（Emuera / PC 版）的对照表现，
便于判断问题出在壳层还是引擎。

## 致谢

- **Kotera 的贡献者**——游戏语义的权威定义都在那边，本仓只是它的一个前端。
- **MinorShift** 与 **妊）|дﾟ)の中の人**——Emuera 的作者，游戏行为的兼容性以其表现为参考。
- **まだ名前は無い人**，以及所有为 eraTW 撰写口上、事件、数据与文档的创作者。
- era 社区的各位脚本作者、内容作者和工具维护者。

上述致谢不改变任何第三方材料的著作权与许可条件。

## 许可

[GPL-3.0](LICENSE)。引擎仓 Kotera 以 MIT 发布（两者兼容，组合合法）；
Emuera 归因见其 [NOTICE.md](https://github.com/Poboking/Kotera/NOTICE.md)。
游戏本体的版权归其原作者所有，本仓与引擎仓均不包含、不代替。
