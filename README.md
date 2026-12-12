# TomOne V27 · 免编程夹安装

> **免编程夹 · 无需 CH341A。** 利用板载 ESP32 和板内 SPI，先装维护版，再安装 TOMX、唤醒资源和完整版。[下载文件与安装步骤](downloads/README.md)。
>
> 适用于底包匹配、松翰正常运行的兼容 V27。维护版首次装入使用已有 OTA 入口，或 ESP32 串口。

## ⭐ 免费分享，欢迎点亮 Star

> **如果 TomOne 帮到了你，欢迎点亮右上角的 [Star](https://github.com/ruhengChen/TomOne-V27)！** 源码、固件和教程免费分享，背后是持续的开发、调试和整理。你的一颗 Star，是对这份投入的鼓励，也能让更多人发现这个项目。谢谢你支持这份免费分享。

**一台会听、会说、会眨眼的双屏语音伙伴。** ESP32 负责联网、唤醒和对话，松翰主控负责两块屏幕、收音、声音和机械动作。用安卓伴侣可以切换表情、调节音量，或把相册里的照片和视频投到两只眼睛上。

[固件与 APK 下载](downloads/README.md) · [维护版安装方案](docs/ch341a-bypass.md) · [手工制作教程](docs/production.md) · [主板对照](hardware/README.md) · [手机端](android/README.md) · [验证记录](docs/validation.md) · [微信打赏](docs/support.md) · [English](README_EN.md)

## 免编程夹安装方案：先装维护版，再安装完整版

> **先给 ESP32 装不含小智的维护版，再通过维护版安装松翰 TOMX、唤醒资源和 TomOne 完整版。** 维护阶段只负责联网和安装，局域网 OTA 不需要先激活小智账号。松翰升级走板内 SPI 和原厂更新器，继续使用原麦、原喇叭和板载 ESP32。
>
> **安装顺序：装入维护版 → 联网并备份 → 安装 TOMX v3.1 → 写入唤醒资源 → OTA 安装完整版 → 小智激活与对话。** 首次装入维护版时，已有兼容 OTA 的设备使用原升级入口；空白 ESP32 或没有 OTA 的设备，需要先通过串口装入一次。设备须为兼容 V27，松翰 SPI 正常，并与所用底包版本匹配；安装按真实分区进行。
>
> **松翰原厂底包已提供：** [参考底包与校验说明](sonix/base/README.md) · [直接下载 2 MiB 底包](https://raw.githubusercontent.com/ruhengChen/TomOne-V27/main/sonix/base/sonix_xt25f16b_backup.bin)。已确认采用同一原厂版本的设备可直接使用这份文件构建 TOMX；它是原厂镜像，需要按协议封包后安装。
>
> **安装所需源码和参考文件已公开：** [维护版源码](maintenance/README.md)、[SPI 封包工具](sonix/package_sfw.py)、[安装工具](scripts/install_tomone.py)，以及[维护固件、完整版、唤醒资源、TOMX 升级与恢复包、社区 APK](downloads/README.md)。兼容设备可以使用下载文件，无需自行编译。维护版 `tomone-maint-2` 增加首次热点配网；新增配网、新板首次刷入及本次 APK 尚未实机复测，已有 OTA 路线已在一台 V27 上完成安装。

### 使用下载文件开始安装

[下载完整仓库 ZIP](https://github.com/ruhengChen/TomOne-V27/archive/refs/heads/main.zip) 并解压，先核对[主板和底包](downloads/README.md)，在仓库根目录打开终端。把下面的 `DEVICE_IP` 替换成自己的设备地址：

```sh
python3 scripts/install_tomone.py bootstrap --host DEVICE_IP
python3 scripts/install_tomone.py status --host DEVICE_IP
python3 scripts/install_tomone.py install --host DEVICE_IP
```

`bootstrap` 适用于已有兼容应用 OTA 的设备；无 OTA 时按[首次串口说明](downloads/README.md)装入维护版。维护版无网络配置时提供 `TomOne-Maint-XXXX` 热点，在 `http://192.168.4.1` 完成配网后，把电脑切回家庭网络再运行 `status` 和 `install`。安装工具先保存本机 ESP32 备份，再安装两端配套文件；[详细操作、鉴权和恢复说明](downloads/README.md)。

<p align="center"><img src="docs/images/sing_starlight_silky.gif" width="512" alt="舞台模式的双屏星光灯效"></p>
<p align="center"><sub>舞台模式 · 固件素材生成器渲染预览</sub></p>

## 从你的设备开始

| 手里的设备 | 接下来做什么 |
| --- | --- |
| 已经能对话的 TomOne | [下载社区 APK](downloads/TomOne-1.2.6-oss.apk)，按[配对说明](android/README.md)说“显示配对码”并在应用内扫码。无需重刷机身。 |
| 已改装的 V27，只更新 ESP32 | 核对原机器的分区和容量，按[教程第 6 节](docs/production.md)使用应用 OTA。保留原配网、松翰和素材。 |
| ESP32 OTA、松翰 SPI 正常，已确认底包匹配 | 使用[参考底包](sonix/base/README.md)，按[维护版安装方案](docs/ch341a-bypass.md)先装维护版，再安装 TOMX、唤醒资源和完整版。 |
| 兼容 V27，ESP32 空白或没有 OTA | 按[下载目录的首次刷入说明](downloads/README.md)，通过串口装入维护版，再联网安装完整版。 |
| 只有电脑，想先看效果 | 从[原创素材](assets/README.md)开始。生成动画、编译安卓和 ESP32 均无需连接实机。 |

**动手前请核对板型。** 本项目适配 V27 一体板，提供一份[原厂参考底包](sonix/base/README.md)。仅在目标机采用同一原厂版本时使用；其他版本仍需匹配的底包。可以单独编译扩展，但不能把扩展文件当成完整固件刷入。已有其他分区布局的机器请保留原布局。

## 量产版源码

| 模块 | 本次公开内容 |
| --- | --- |
| [维护版 · tomone-maint-2](maintenance/README.md) | 不含小智的独立维护应用、首次热点配网、分区查询、备份与两端安装；提供固件和配套脚本 |
| [ESP32 · v1.8.13.26-OTA](firmware/README.md) | V27 板级适配、小智对话、语音唤醒、双芯通信、天气、待机表盘、投屏和应用 OTA |
| [松翰 · TOMX v3.1](sonix/README.md) | 自研 C 扩展、链接脚本、[原厂参考底包](sonix/base/README.md)及离线构建说明 |
| [Android · 1.2.6](android/README.md) | 量产应用标识、图标及功能源码。调试构建可与正式版共存，使用独立配对数据。 |
| [双屏与互动素材](assets/README.md) | 天气与舞台效果、[103 件生成素材](assets/effects/README.md)、[六哥原创灯牌和动作](assets/est666/README.md)、[用自己的视频制作 MV](assets/video/README.md) |

这里公开量产功能对应的源码、单台安装工具、手工教程、原厂参考底包和下载成品。量产工作台、批量灌装工具、台账、签名私钥、厂商 SDK、个人备份和自备素材仍保留在本地。自行构建的应用即使版本相同，文件摘要也可能不同；安装时按[下载清单](downloads/manifest.json)核对配套文件。

## 双屏天气预览

| 晴天 | 晴夜 | 多云 | 雨 | 雷暴 | 雪 |
| --- | --- | --- | --- | --- | --- |
| ![晴](docs/images/sun.gif) | ![晴夜](docs/images/night.gif) | ![多云](docs/images/cloud.gif) | ![雨](docs/images/rain.gif) | ![雷暴](docs/images/storm.gif) | ![雪](docs/images/snow.gif) |

## 使用与参与

请在可信局域网内操作。语音和天气依赖外部服务，详情见[网络与个人信息](docs/privacy.md)。反馈时请附板型、版本和复现步骤，并移除机身标识、配对码和个人信息。[参与开发](CONTRIBUTING.md) · [版本说明](CHANGELOG.md)

本项目是独立改造项目，与原设备厂商及相关角色权利人无隶属关系。感谢 [小智 ESP32](https://github.com/78/xiaozhi-esp32) 和其他上游项目。原创代码采用 [MIT 许可](LICENSE)，其余组件及图片请查看[第三方说明](THIRD_PARTY_NOTICES.md)。

## 支持作者

如果这份教程帮你把第一台猫做了起来，欢迎分享体验、提交改进，或[用微信请作者喝杯咖啡](docs/support.md)。打赏完全自愿，源码和教程免费开放。
