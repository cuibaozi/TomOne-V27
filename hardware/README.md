# V27 板内信号对照

适用于项目中的 `talking-tom-v27` 一体板。两颗主控在同一块板上，SPI 信号走板内线路。**对已有 V27 整机做软件检查时，无需另接这五根线。**

## 先确认版本

| 核对项 | 本项目采用的配置 | 可核对的位置 |
| --- | --- | --- |
| 目标 | ESP32，板型 `talking-tom-v27` | [板型配置](../firmware/main/boards/talking-tom-v27/config.json) |
| 模组和存储 | ESP32-WROVER-E，8 MB Flash，4 MB PSRAM | [板级定义](../firmware/main/boards/talking-tom-v27/config.h) 与实物模组标识 |
| 音频 | 双向 16 kHz、16 位单声道 PCM | [板级音频接口](../firmware/main/boards/talking-tom-v27/tom_spi_audio_codec.cc) |
| 参考版本组合 | ESP32 应用 `TomOne v1.8.13.26-OTA`，松翰扩展 `TOMX v3.1` | [松翰扩展](../sonix/README.md) |

仅凭外壳相同或 Flash 容量相同，无法确定板型、内部连线和已有分区布局。没有板卡资料或版本不明时，先保留原机状态。松翰自研扩展需要单独编译；仓库提供一份[原厂参考底包](../sonix/base/README.md)，目标机采用同一原厂版本时可使用，其他版本仍需匹配底包。

## SPI3 信号

![V27 板内 SPI3 信号方向图，左侧松翰主机，右侧 ESP32 从机](v27-signals.svg)

松翰提供时钟。ESP32 使用 SPI3 从机接口，工作于 Mode 0。下表的输入与输出均从 **ESP32** 看。GPIO 号对应固件配置，不能当成模组管脚序号、排针脚号或焊盘坐标。

| 信号 | ESP32 GPIO | 方向 | 作用 |
| --- | ---: | --- | --- |
| MOSI | 23 | 输入 | 接收松翰发来的数据 |
| MISO | 19 | 输出 | 向松翰返回数据 |
| SCLK | 18 | 输入 | 接收主机时钟 |
| CS | 5 | 输入 | 主机片选，低有效 |
| HANDSHAKE | 4 | 输出 | ESP32 就绪时拉低，事务结束后回到高电平 |

另有 `BOOT_BUTTON_GPIO` 定义在 GPIO0。它独立于 SPI3。

核对代码时先看 [config.h](../firmware/main/boards/talking-tom-v27/config.h) 的 `TOM_SPI_*`，再看 [tom_spi_bridge.cc](../firmware/main/boards/talking-tom-v27/tom_spi_bridge.cc) 的 `TomSpiBridge::Initialize`、`on_spi_post_setup` 和 `on_spi_post_trans`。图和表依据这些定义绘制，未做实物通断或电平测量。连接器朝向、焊点位置、供电和串口接线均需单独核对对应板卡资料。

## 实机核对

按[手工制作教程](../docs/production.md)区分裸板检查与整机验收。先核对机身的两个版本号和双芯连接，再等设备空闲后检查语音采样、画面、耳朵、嘴巴和唤醒。指令应答不能代替现场确认。
