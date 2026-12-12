# TOMX v3.1 松翰自研扩展

[制作教程](../docs/production.md) · [V27 信号图](../hardware/README.md) · [ESP32 端](../firmware/README.md)

如果状态页已经报告 `TOMX v3.1` 且 `sonix_link=1`，日常更新 ESP32 应用时请保留松翰端。下述步骤供需要从源码构建的开发者使用。

| 文件 | 用途 |
| --- | --- |
| [tom_ext_v3.c](tom_ext_v3.c) | 双芯命令、实时音频、双屏和动作控制 |
| [tom_ext.ld](tom_ext.ld) | 为这一版 V27 的扩展指定链接位置与容量 |
| [build.py](build.py) | 用本机 Arm 工具链编译并校验扩展，支持从本人的兼容备份生成本地镜像。无联网、编程器或批处理功能。 |

## 只编译自研代码

从仓库根目录执行。使用 Python 3.9 及以上版本和 Arm GNU Toolchain（已验证 14.2.Rel1），将工具链的 `bin` 目录加入 PATH。编译过程不依赖原厂文件。

```sh
arm-none-eabi-gcc --version
arm-none-eabi-readelf --version
arm-none-eabi-objcopy --version
python3 -B sonix/build.py
```

输出 `out/tomx-ext.bin`。这是一个链接到固定位置的扩展片段，**不能把它单独当成整片固件写入**。本次参考构建得到 4,317 字节，工具链变化可能影响结果。要保留多次构建，请用 `--out` 指定新的文件名。

## 在自己的备份上构建

仅适用于已确认型号与底包版本且有权改装的硬件。使用[教程第 3 节](../docs/production.md)中两次一致的原始读取结果，保留独立备份。原厂程序、厂商 SDK 和整片镜像均不在仓库中。示例在终端交互读取本机路径。

```sh
printf '原始备份路径 '
read -r ORIGINAL
python3 -B sonix/build.py --base "${ORIGINAL:?未填写原始备份路径}"
```

- 输入必须为 2,097,152 字节。构建只接受与已验证版本一致的原始 Slot 2，检查该区的 SHA-256、区域校验值和扩展空间。如果提示不匹配，停止使用这套布局。已改装的镜像和不同版本的原厂文件可能无法通过检查。
- 输出 `out/tomx-v3.1-local.bin` 仅供本机使用。它包含原始备份中的厂商内容，勿上传至仓库、Issue 或文件分享服务。程序以只读方式打开输入并拒绝覆盖已有输出。
- Slot 2 位于文件区间 `[0x80000, 0xC0000)`。构建时核对该区以外的内容保持不变。文件核对不能验证实物芯片、供电或接线。实际写入需另行使用适配该板的编程器和对应说明，保留可恢复的备份并做回读核对。
- ESP32 的 OTA 页面只处理 ESP32 应用。不要在该页面选择本目录产生的任何文件。
