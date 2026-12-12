# TomOne V27

**一台会听、会说、会眨眼的双屏语音伙伴。** ESP32 负责联网、唤醒和对话，松翰主控负责两块屏幕、收音、声音和机械动作。用安卓伴侣可以切换表情、调节音量，或把相册里的照片和视频投到两只眼睛上。

[绕过 CH341A](docs/ch341a-bypass.md) · [手工制作教程](docs/production.md) · [主板对照](hardware/README.md) · [手机端](android/README.md) · [验证记录](docs/validation.md) · [微信打赏](docs/support.md) · [English](README_EN.md)

## 无需 CH341A：通过板载 ESP32 安装 TOMX，已实机验证

> **CH341A 一夹上 Flash 就掉线，也可以通过已有的软件升级通道完成 TomOne。** 在一台兼容 V27 上，已经使用 **ESP32 应用 OTA → 板内 SPI → 松翰原厂更新器** 安装 `TOMX v3.1`，随后安装 TomOne 应用和唤醒资源。全程使用原麦、原喇叭和板载 ESP32，没有拆下 Flash、增加麦克风或焊接飞线。
>
> **适用前提：ESP32 仍能 OTA、松翰仍能 SPI 通信，并且已有匹配的原厂 2 MiB 备份。** 先把临时维护应用 OTA 到 ESP32 的备用槽，读取真实分区并备份，再用 SPI `0x5340 / 0x5341 / 0x5342` 安装松翰第二镜像。确认 `TOMX v3.1` 后，按现机资源区和应用槽安装配套文件。
>
> **查看 [完整流程、升级包格式与恢复边界](docs/ch341a-bypass.md)。** 仓库中的 `sonix/build.py` 生成的是本机镜像；执行这条路线还需要支持松翰固件升级协议的维护应用和封包工具，当前仓库未附这两项工具。2 MiB 整片镜像不能直接当 `.sfw` 上传，ESP32 应用 OTA 也不会自动安装松翰扩展。

<p align="center"><img src="docs/images/sing_starlight_silky.gif" width="512" alt="舞台模式的双屏星光灯效"></p>
<p align="center"><sub>舞台模式 · 固件素材生成器渲染预览</sub></p>

## 从你的设备开始

| 手里的设备 | 接下来做什么 |
| --- | --- |
| 已经能对话的 TomOne | [装安卓伴侣](android/README.md)，说“显示配对码”，在应用内扫描左眼。无需重刷机身。 |
| 已改装的 V27，只更新 ESP32 | 核对原机器的分区和容量，按[教程第 6 节](docs/production.md)使用应用 OTA。保留原配网、松翰和素材。 |
| CH341A 夹上后掉线，但 ESP32 OTA 和松翰 SPI 正常 | 已有匹配备份时，采用[板内 SPI 安装路线](docs/ch341a-bypass.md)，先安装 TOMX，再安装 ESP32 应用和所需资源。 |
| 兼容的 V27 新板 | 按[教程](docs/production.md)逐项核对两颗芯片，再做首次写入、配网和双屏测试。 |
| 只有电脑，想先看效果 | 从[原创素材](assets/README.md)开始。生成动画、编译安卓和 ESP32 均无需连接实机。 |

**动手前请核对板型。** 本项目适配 V27 一体板。制作松翰端需要自己设备上匹配且有权使用的原厂备份。没有对应底包时，可以单独编译扩展，不能把扩展文件当成完整固件刷入。已有其他分区布局的机器请保留原布局。

## 量产版源码

| 模块 | 本次公开内容 |
| --- | --- |
| [ESP32 · v1.8.13.26-OTA](firmware/README.md) | V27 板级适配、小智对话、语音唤醒、双芯通信、天气、待机表盘、投屏和应用 OTA |
| [松翰 · TOMX v3.1](sonix/README.md) | 自研 C 扩展、链接脚本、基于本机备份的离线构建说明 |
| [Android · 1.2.6](android/README.md) | 量产应用标识、图标及功能源码。调试构建可与正式版共存，使用独立配对数据。 |
| [双屏与互动素材](assets/README.md) | 天气与舞台效果、[103 件生成素材](assets/effects/README.md)、[六哥原创灯牌和动作](assets/est666/README.md)、[用自己的视频制作 MV](assets/video/README.md) |

这里公开量产功能对应的源码及单台手工教程。没有随仓库提供量产工作台、工厂刷写和批量灌装工具、台账、签名文件、原厂镜像、厂商 SDK 或整套出厂素材。下载源码后需要自行构建。不同时间构建的应用即使版本相同，文件摘要也可能不同。

## 双屏天气预览

| 晴天 | 晴夜 | 多云 | 雨 | 雷暴 | 雪 |
| --- | --- | --- | --- | --- | --- |
| ![晴](docs/images/sun.gif) | ![晴夜](docs/images/night.gif) | ![多云](docs/images/cloud.gif) | ![雨](docs/images/rain.gif) | ![雷暴](docs/images/storm.gif) | ![雪](docs/images/snow.gif) |

## 使用与参与

请在可信局域网内操作。语音和天气依赖外部服务，详情见[网络与个人信息](docs/privacy.md)。反馈时请附板型、版本和复现步骤，并移除机身标识、配对码和个人信息。[参与开发](CONTRIBUTING.md) · [版本说明](CHANGELOG.md)

本项目是独立改造项目，与原设备厂商及相关角色权利人无隶属关系。感谢 [小智 ESP32](https://github.com/78/xiaozhi-esp32) 和其他上游项目。原创代码采用 [MIT 许可](LICENSE)，其余组件及图片请查看[第三方说明](THIRD_PARTY_NOTICES.md)。

## 支持作者

如果这份教程帮你把第一台猫做了起来，欢迎分享体验、提交改进，或[用微信请作者喝杯咖啡](docs/support.md)。打赏完全自愿，源码和教程免费开放。
