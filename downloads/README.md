# V27 免编程夹安装 · 固件下载与操作入口

[项目首页](../README.md) · [维护版源码](../maintenance/README.md) · [完整协议说明](../docs/ch341a-bypass.md)

这里提供可下载的维护固件、TomOne 完整版、唤醒资源、松翰升级与恢复包，以及可安装的 Android 社区版。**已确认板型和底包匹配的设备无需自行编译。** 可以[下载完整仓库 ZIP](https://github.com/ruhengChen/TomOne-V27/archive/refs/heads/main.zip) 并解压，保留目录结构，然后按下文操作。

适用硬件为本项目兼容的 V27：ESP32-WROVER-E、8 MiB Flash、4 MiB PSRAM、松翰 SN73200M1N。目标机需与[原厂参考底包](../sonix/base/README.md)匹配，松翰仍能运行原厂更新程序。安装工具读取现机分区，保留旧机布局；首次刷入维护版仍需原有 OTA 或 ESP32 串口入口。

## 下载文件

| 文件 | 用途 |
| --- | --- |
| [tomone_maintenance.bin](tomone_maintenance.bin) | 不含小智的维护应用 `tomone-maint-2`，先安装到 ESP32 |
| [xiaozhi.bin](xiaozhi.bin) | 带小智的 TomOne 完整版，最后通过维护版应用 OTA 安装 |
| [generated_assets.bin](generated_assets.bin) | ESP32 唤醒资源，由维护版写入实际资源分区 |
| [tomx-v31.spi.bin](tomx-v31.spi.bin) | TOMX v3.1 的 SPI 传输包，供安装工具使用 |
| [sonix-factory-restore.spi.bin](sonix-factory-restore.spi.bin) | 松翰原厂第二镜像的 SPI 恢复包 |
| [tomx-v31.sfw](tomx-v31.sfw) / [原厂恢复 .sfw](sonix-factory-restore.sfw) | 对应的磁盘升级文件，与 SPI 文件格式不同 |
| [tomx-v31-local.bin](tomx-v31-local.bin) | 基于公开底包生成的 TOMX 整片参考镜像，用于检查或重新封包 |
| [tomx-ext.bin](tomx-ext.bin) | 单独的自研扩展片段，用于检查，不是完整固件 |
| [TomOne-1.2.6-oss.apk](TomOne-1.2.6-oss.apk) | 已签名、可安装的社区调试版，包名 `com.tomone.companion.oss`，可与量产版共存 |

所有文件的大小、版本和 SHA-256 见[发布清单](manifest.json)与[校验清单](SHA256SUMS)。安装工具在操作前核对所用文件；不要混用其他构建的文件。参考 TOMX 包由 Clang 构建，使用其他工具链自行编译可能产生不同摘要。

## 1　首次装入维护版

准备 Python 3.9 或更高版本，在解压后的仓库根目录打开终端。下面的 `DEVICE_IP` 需要替换成自己设备在路由器中的实际 IP，示例不是默认设备地址。

**已有兼容的局域网应用 OTA 时：**

```sh
python3 scripts/install_tomone.py bootstrap --host DEVICE_IP
```

此命令通过原固件的 `/do_update` 上传维护应用，等待维护版启动，不写分区表。若原接口需要配对码，将当前 16 位配对码保存在本机文件中，并添加 `--auth-file 本机文件路径`；原接口端口不为 8080 时添加 `--port 实际端口`。其他升级协议须使用原固件的相应入口。

**空白、标准 8 MiB ESP32 新板时：** 按[串口接线与下载模式说明](../docs/production.md)建立 ESP32 串口入口。这里另提供[维护启动程序](maintenance-bootloader.bin)、[标准分区表](maintenance-partition-table.bin)、[初始 OTA 数据](maintenance-ota-data.bin)和[首次刷写清单](maintenance-first-flash.txt)。在 `downloads/` 目录执行：

```sh
python3 -m esptool --chip esp32 --port SERIAL_PORT \
  --before no-reset --after no-reset write-flash @maintenance-first-flash.txt
```

把 `SERIAL_PORT` 换成实际串口名。该清单仅供已确认空白、布局标准的新板，会写启动程序和分区表。已有系统但没有 OTA 的设备，须先核对自己的布局，再按对应串口方案装入维护应用，不能套用新板清单。

## 2　维护版联网

维护版优先复用保存的 Wi-Fi。没有配置，或启动约 60 秒仍未联网时，提供 `TomOne-Maint-XXXX` 配网热点。连接热点后打开 `http://192.168.4.1`，选择家里的 2.4 GHz Wi-Fi 并保存，按配网页提示退出，维护版重启后联网。

然后把电脑或手机切回同一家庭网络，在路由器中查看设备 IP。从仓库根目录执行：

```sh
python3 scripts/install_tomone.py status --host DEVICE_IP
```

应看到 `tomone-maint-2`、分区列表和增长的 `spi_count`。维护阶段无需小智账号或激活。需要重新配网时，可运行 `python3 scripts/install_tomone.py wifi --host DEVICE_IP` 再连接热点。

## 3　通过维护版安装完整版

先核对实物和底包匹配、供电正常，再执行：

```sh
python3 scripts/install_tomone.py install --host DEVICE_IP
```

安装工具按实际分区检查应用与资源容量，保存完整 ESP32 备份，完成松翰升级包试传和正式提交，确认 TOMX v3.1，再写唤醒资源及正式应用。已报告 TOMX v3.1 时跳过松翰刷写。正式应用重启后，工具等待状态回复；之后按[配网、激活与手机配对](../docs/production.md)完成小智绑定和实物功能检查。

备份和操作记录保存在本机 `.tomone-install/`，可通过 `--backup-dir 本机目录` 更换位置。该备份取自维护版运行时，包含维护应用和当时仍在其他槽中的内容，不等同于首次 OTA 前的整机备份。状态记录可能包含设备配置，请留在本机。

遇到超时先检查设备是否已经重启，不要连续重复写入。状态接口只提供版本和功能状态，不提供运行应用 SHA-256；同名版本不能独立证明是哪一次构建。

## 恢复与重新构建

维护版仍可访问时，`return` 尝试启动另一个 ESP32 应用；`restore-sonix` 经原厂 SPI 更新入口提交松翰原厂第二镜像恢复包。恢复松翰后，完整版的 TOMX 音频功能会不可用，需配合恢复 ESP32 或重新安装 TOMX。两颗主控已失去运行入口时，软件工具不能代替硬件恢复。

[松翰封包工具](../sonix/package_sfw.py)可以从参考合并镜像重新生成 `.sfw` 和 `.spi.bin`。维护版默认仅接收本目录两份 SPI 包的固定摘要；重新编译 TOMX 后，需同步维护版的包摘要并重新构建，不能只替换下载文件。

## 验证与许可

TOMX、资源和正式应用复用了已在一台兼容 V27 安装的参考文件。维护版 v2 和社区 APK 已构建，APK 签名及包名已核对；新增热点配网、新板首次刷入和本次 APK 未在实物上复测。详情见[验证记录](../docs/validation.md)。

原厂松翰内容与模型等第三方内容保留各自许可，参见[第三方说明](../THIRD_PARTY_NOTICES.md)、[ESP-SR 许可](licenses/ESPRESSIF-ESP-SR-LICENSE.txt)、[ESP-IDF 许可](licenses/ESP-IDF-LICENSE.txt)及 [libyuv 许可](licenses/libyuv-LICENSE.txt)。Android 社区 APK 使用调试签名，其他电脑的调试构建可能无法直接覆盖安装；签名私钥不随文件提供。
