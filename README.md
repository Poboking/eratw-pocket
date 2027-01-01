<div align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="EraTW Pocket" width="120">

# EraTW Pocket

**简体中文** | [English](README_EN.md) | [日本語](README_JA.md)

[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-263146?style=flat-square)](LICENSE)
[![CI](https://img.shields.io/github/actions/workflow/status/Poboking/eratw-pocket/ci.yml?branch=main&style=flat-square&label=CI)](https://github.com/Poboking/eratw-pocket/actions/workflows/ci.yml)
[![Platform](https://img.shields.io/badge/platform-Android_7.0%2B_API_24-3DDC84?style=flat-square)](docs/faq.md)
[![PRs Welcome](https://img.shields.io/badge/PRs-welcome-brightgreen?style=flat-square)](https://github.com/Poboking/eratw-pocket/pulls)
[![players](https://img.shields.io/endpoint?url=https%3A%2F%2Feratw-android.asia%2Fplayers&style=flat-square)](#统计说明与隐私)
[![active today](https://img.shields.io/endpoint?url=https%3A%2F%2Feratw-android.asia%2Fplayers%3Fmetric%3Dactive&style=flat-square)](#统计说明与隐私)
[![downloads](https://img.shields.io/github/downloads/Poboking/eratw-pocket/total?style=flat-square)](https://github.com/Poboking/eratw-pocket/releases)

**EraTW 安卓移植版。**

<sub>让 EraTW 在 Android 上原生运行，无需模拟器，打开手机就能继续你的冒险。</sub>


</div>

EraTW Pocket 是一个面向 Android 平台的 EraTW 原生移植项目。我们希望让这个经典的文字游戏摆脱对传统 PC 环境和模拟器的依赖，让更多玩家能够在手机上体验 EraTW。

项目基于自主开发的 [Kotera](https://github.com/Poboking/Kotera) 引擎构建，致力于还原原版游戏体验，同时为移动设备提供更完善的使用体验。

## 下载与安装

当前稳定版：**v0.2.490**

- [**下载最新稳定版 APK（GitHub Releases）**](https://github.com/Poboking/eratw-pocket/releases/latest) · [发布说明](https://github.com/Poboking/eratw-pocket/releases/tag/v0.2.490) · [全部版本](https://github.com/Poboking/eratw-pocket/releases)
- 国内访问 GitHub 较慢时，可使用[镜像直链](https://eratw-android.asia/updates/eraTW4.981-261116-EAGLOV3-0.2.490+34-90e9cb2-full-8ff75141.apk)

**安装须知：**

- 需要 Android 7.0（API 24）或更高版本，支持 `arm64-v8a` 与 `armeabi-v7a`。
- 首次启动会解包内置游戏资源，请预留约 **2 GB** 可用存储空间。
- 已安装旧版本时，直接安装新版 APK 覆盖即可升级。**请勿先卸载旧版本**，否则会导致本地存档和已解包资源丢失。
- 存档互通、素材与口上包导入、崩溃反馈等常见问题见 [FAQ 与排障](docs/faq.md)。

## 游戏截图

![游戏画面](docs/images/screenshot-main.jpg)

## 项目特色

- **原生 Android 运行**：无需安装模拟器，直接在 Android 设备上运行 EraTW。
- **还原原版体验**：支持游戏脚本、角色立绘、背景、BGM、音效、口上事件与存档等核心内容。
- **支持内容扩展**：支持第三方口上包、Mod 和创意工坊资源包，让游戏拥有更多可能性。
- **便捷的游戏管理**：提供资源导入、应用内更新检查等功能，降低游戏的安装和维护成本。
- **完善的运行体验**：内置崩溃报告与错误记录机制，帮助定位和解决运行问题。
- **多语言界面**：支持简体中文、English 和日本語。

## 项目组成

EraTW Pocket 由两个相互协作的开源项目组成：

| 项目 | 职责 |
|---|---|
| [EraTW Pocket](https://github.com/Poboking/eratw-pocket) | Android 应用、界面交互、资源管理及移动平台适配 |
| [Kotera](https://github.com/Poboking/Kotera) | ERA 游戏引擎，负责游戏脚本的执行与核心运行逻辑 |

我们将游戏引擎与 Android 应用分开维护，希望让引擎能够独立发展，也为未来支持更多平台和应用场景留下空间。

## 开发与构建

欢迎开发者参与项目改进。项目使用 Kotlin 开发，基于 Android 原生技术构建。

本地构建需要：

- JDK 17
- Android SDK

克隆项目时需要同时获取 Kotera 子模块：

```bash
git clone --recurse-submodules https://github.com/Poboking/eratw-pocket.git
```

如果已经克隆了仓库，可以执行：

```bash
git submodule update --init --recursive
```

构建 Debug 版本（`-PeratwSkipAssets` 表示不随包附带游戏资源，仅供开发与测试）：

```bash
./gradlew :app:assembleDebug -PeratwSkipAssets
```

也可以使用统一出包工具（自动预检 Rust 原生库与 erbc 新鲜度、构建并体检 APK、可选归档/发布/安装）：

```bash
python3 devtools/pack_pocket.py --skip-assets
python3 devtools/pack_pocket.py --emulator --allow-incomplete --build-erbc
```

重建随包 Rusera 原生库（需要同级 Rusera 源码与 Android NDK）：

```bash
python3 devtools/build_rust_kernel.py --check
python3 devtools/build_rust_kernel.py --crates kernel --abis arm64-v8a,armeabi-v7a,x86_64
```

详细参数与工作流见 [CONTRIBUTING.md](CONTRIBUTING.md)。

GitHub 的 “Download ZIP” 不包含子模块内容，直接构建会报找不到引擎源码，请使用上面的克隆方式。

欢迎通过 [Issue](https://github.com/Poboking/eratw-pocket/issues) 反馈问题，也欢迎提交 [Pull Request](https://github.com/Poboking/eratw-pocket/pulls) 参与改进。如果反馈游戏行为与原版不一致的问题，建议同时提供 PC 版（Emuera）的对照表现，以便更快定位问题。开发约定、构建测试与协助规范见 [CONTRIBUTING.md](CONTRIBUTING.md)；安全问题按 [SECURITY.md](SECURITY.md) 私下报告。

## 项目状态

项目目前处于稳定维护阶段，持续进行缺陷修复、兼容性改进和体验优化。

我们会继续完善 Android 端的运行体验，并逐步增强游戏的扩展能力。

## 统计说明与隐私

顶部徽章展示的使用数据来自应用运行统计与分发渠道记录，仅用于了解项目使用情况和改善产品体验，具体口径如下：

- **累计玩家（`players`）**：统计的是累计上报过活跃记录的**去重安装实例数**，不代表独立自然人人数。同一玩家使用多台设备，或在卸载重装、清除应用数据后，会被计为新的安装实例（徽章名称沿用历史标签 `players`）。
- **今日活跃（`active today`）**：统计的是当前 **UTC 自然日**（北京时间 08:00 至次日 08:00）内成功上报过心跳的去重安装实例数，不是实时在线人数。应用在进入游戏装载与回到前台时尝试上报（两次成功上报间隔至少 20 小时）；关闭统计、当天未打开游戏或上报失败的实例不计入。
- **下载量（`downloads`）**：GitHub Releases 上各版本 APK 附件的累计下载次数，重复下载会重复计数，不含镜像站下载，也不等同于实际安装量或独立用户数。

关于「匿名」：客户端在首次上报时会用系统安全随机数生成一枚持久化的安装 ID（32 字节随机值的十六进制串），与 Android ID、设备序列号、账号、位置或存档无关。上报请求体仅包含固定类型字段（`player-presence`）和这枚随机 ID，服务端应用代码不写入 IP、UA、客户端时间或应用版本号。由于该 ID 在同一安装生命周期内持续复用，严格来说属于**去标识化的安装实例统计**，而非完全无标识的匿名统计。

- **标识符与数据保留**：安装 ID 保存在应用本地偏好中，应用内「恢复默认设置」会保留它以维持去重口径；服务端在 R2 账本与 D1 计数视图中以该 ID 作为去重键，其中 R2 按日记录的活跃账本对象（`active/<UTC 日>/<id>`）按存储桶生命周期规则在 **21 天后过期清理**。公开徽章与公开查询接口只返回汇总数字，不暴露任何单个 ID。
- **关闭方式**：统计默认开启，可在 **设置 → 关于 → 匿名玩家数统计** 随时关闭。关闭后不再发送统计请求，也不再触发新 ID 生成，不影响任何游戏功能（此前已计入累计集合的历史去重键不回溯删除）。未配置上报端点的自编译包不会发送任何统计请求。

## 版权声明

本仓库的源代码不包含 EraTW 游戏本体（脚本、图片、音频、配置）及其第三方资源。

游戏本体及第三方资源的著作权归其原作者所有。本项目不主张拥有这些内容的版权，也不改变原有的授权与使用条件。

## 社区衍生项目

EraTW Pocket 采用开放的开发模式。我们很高兴看到社区开发者基于本项目进行二次开发，探索更多游戏体验的可能性。

- **[eraTW-z](https://github.com/justfollow55/eraTW-z)** ——由社区开发者 justfollow55（ziffun）制作的非官方改版。

感谢社区开发者对 EraTW 生态的探索与贡献！

## 致谢

EraTW Pocket 的诞生离不开 Era 社区多年积累的成果。

- **Kotera 的贡献者**：为本项目提供游戏引擎及运行时支持。
- **MinorShift** 与 **妊）|дﾟ)の中の人**：Emuera 的作者，为游戏行为兼容性提供参考。
- **まだ名前は無い人**：eraThe World（eraTW）的修改与制作者。
- **Era 社区的创作者们**：感谢所有为游戏编写口上、事件、脚本、数据和文档的作者。
- **所有玩家与贡献者**：感谢每一位使用、反馈、测试和参与改进本项目的人。

## 许可证

- 本仓库代码采用 [GNU General Public License v3.0](LICENSE)（GPL-3.0）许可。
- 引擎仓库 [Kotera](https://github.com/Poboking/Kotera) 采用 [MIT 许可证](https://github.com/Poboking/Kotera/blob/main/LICENSE)（与 GPL-3.0 兼容）。
- 第三方游戏数据、素材及 Mod 内容仍遵循各自作者声明的版权与许可条款。
