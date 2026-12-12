# TOMX v3.1 松翰自研扩展

[制作教程](../docs/production.md) · [绕过 CH341A](../docs/ch341a-bypass.md) · [V27 信号图](../hardware/README.md) · [ESP32 端](../firmware/README.md)

**原厂参考底包已提供。** [下载与校验说明](base/README.md) · [2 MiB 原始文件](base/sonix_xt25f16b_backup.bin)。目标设备已确认采用同一原厂版本时，可直接用它构建 TOMX，无需另找构建输入。

如果状态页已经报告 `TOMX v3.1` 且 `sonix_link=1`，日常更新 ESP32 应用时请保留松翰端。下述步骤供需要从源码构建的开发者使用。

**首次安装推荐先装不含小智的 ESP32 维护版，再由维护版安装 TOMX 与 TomOne 完整版。** TOMX 通过原厂 `0x5340 / 0x5341 / 0x5342` 板内 SPI 更新协议安装，绕过 CH341A；随后写入唤醒资源并通过 ESP32 应用 OTA 安装完整版。已有 OTA、松翰通信和匹配备份的 V27 已完成这条路线的实机安装。[维护版、安装工具和已封装参考包](../downloads/README.md)已公开。首次刷入条件、封包格式与恢复边界见[维护版安装方案](../docs/ch341a-bypass.md)。

| 文件 | 用途 |
| --- | --- |
| [tom_ext_v3.c](tom_ext_v3.c) | 双芯命令、实时音频、双屏和动作控制 |
| [tom_ext.ld](tom_ext.ld) | 为这一版 V27 的扩展指定链接位置与容量 |
| [build.py](build.py) | 用本机 Arm 工具链编译并校验扩展，支持从本人的兼容备份生成本地镜像。无联网、编程器或批处理功能。 |
| [package_sfw.py](package_sfw.py) | 离线检查镜像区域、CRC、保留内容及尾部空间，生成 `.sfw`、SPI 传输包和恢复包 |

## 只编译自研代码

从仓库根目录执行。使用 Python 3.9 及以上版本和 Arm GNU Toolchain（已验证 14.2.Rel1），将工具链的 `bin` 目录加入 PATH。编译过程不依赖原厂文件。

```sh
arm-none-eabi-gcc --version
arm-none-eabi-readelf --version
arm-none-eabi-objcopy --version
python3 -B sonix/build.py
```

输出 `out/tomx-ext.bin`。这是一个链接到固定位置的扩展片段，**不能把它单独当成整片固件写入**。此前 GNU 工具链构建得到 4,317 字节，公开下载的 Clang 参考片段为 4,841 字节；工具链变化可能影响结果。要保留多次构建，请用 `--out` 指定新的文件名。

## 使用参考底包或自己的匹配备份构建

仅适用于已确认型号与底包版本且有权改装的硬件。对于与[参考底包](base/README.md)匹配的设备，在仓库根目录执行：

```sh
python3 -B sonix/build.py --base sonix/base/sonix_xt25f16b_backup.bin
```

使用自己的备份时，按[教程第 3 节](../docs/production.md)核对原始读取结果并保留独立备份。参考 TOMX 合并镜像与升级成品见[下载目录](../downloads/README.md)，厂商 SDK 和个人备份不随仓库提供。以下示例交互读取本机路径。

```sh
printf '原始备份路径 '
read -r ORIGINAL
python3 -B sonix/build.py --base "${ORIGINAL:?未填写原始备份路径}"
```

- 输入必须为 2,097,152 字节。构建只接受与已验证版本一致的原始 Slot 2，检查该区的 SHA-256、区域校验值和扩展空间。如果提示不匹配，停止使用这套布局。已改装的镜像和不同版本的原厂文件可能无法通过检查。
- 输出 `out/tomx-v3.1-local.bin` 包含输入底包的厂商内容。参考合并镜像已单独发布；使用个人备份产生的文件保存在本机，勿混入公共下载。程序以只读方式打开输入并拒绝覆盖已有输出。
- 本构建器的修改窗口为 `[0x80000, 0xC0000)`，核对该窗口以外的内容保持不变。它不是整份第二镜像的边界，也不是 `.sfw` 更新长度。采用[软件安装路线](../docs/ch341a-bypass.md)时，须另外保留第二镜像后续原始内容并为校验尾部预留空间；采用编程器时按对应板型说明写入并回读。两条路线均保留独立原始备份。
- ESP32 的 OTA 页面只处理 ESP32 应用。不要在该页面选择本目录产生的任何文件。

## 离线封包

以下命令从公开参考镜像重新生成两份升级包，输出目录必须是新目录：

```sh
python3 -B sonix/package_sfw.py --output out/sfw
```

使用自己编译的合并镜像时添加 `--candidate out/tomx-v3.1-local.bin`。维护版默认只接收公开参考包的固定摘要，重新编译后需同步维护版包摘要；不能把不同构建的 SPI 文件直接混入参考安装流程。
