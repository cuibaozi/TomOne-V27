# V27 固件构建

面向 ESP32-WROVER-E、8 MB Flash、4 MB PSRAM。项目目录只保留 V27 板级实现及通用依赖。固件的应用名为 `xiaozhi`，设备状态接口报告 `TomOne v1.8.13.26-OTA`，用于与现有客户端对接。该字符串也被现有量产版使用，不能单凭它区分两个构建。请核对构建来源和 SHA-256。

**本目录提供带小智的 TomOne 完整版。** 首次安装推荐[先装不含小智的维护版，再安装完整版](../docs/ch341a-bypass.md)：维护阶段完成联网、TOMX 安装和唤醒资源写入，最后通过应用 OTA 安装 `xiaozhi.bin`。局域网 OTA 不依赖小智云端激活。[维护版和安装工具](../maintenance/README.md)、[完整版与资源下载](../downloads/README.md)已提供，兼容设备无需自行编译。

参考下载应用含 [BootGuard](main/boards/talking-tom-v27/boot_guard.cc) 启动失败回退，对应源码已包含。它在多次启动未通过健康检查时尝试其他 ESP32 应用槽，依赖该槽仍有可运行的应用，不保护松翰固件。参考文件由 ESP-IDF 6.1.0 构建；下方保留已核对的 6.1.1 源码构建环境。

## 编译应用

安装 ESP-IDF v6.1.1 和 ESP32 工具链，按[乐鑫入门指南](https://docs.espressif.com/projects/esp-idf/en/stable/esp32/get-started/)激活开发环境。首次解析组件需要网络。从仓库根目录进入仅含 ASCII 字符且无空格的全新源码路径，使用本仓库的 [sdkconfig.defaults](sdkconfig.defaults) 和 [组件锁文件](dependencies.lock)。已有的 `sdkconfig` 会优先于默认配置。

```sh
cd firmware
idf.py --version
idf.py build
cat build/flash_args
```

应用为 `build/xiaozhi.bin`。`generated_assets.bin` 是独立的资源分区数据，不能当作应用 OTA 文件。这里的编译流程不会连接或写入设备。

## 先确认兼容性

- [V27 板级代码](main/boards/talking-tom-v27/)使用板内 SPI3，依赖已运行兼容的 TOMX v3.1。显示、收音、播放和动作需要松翰侧配合。
- [分区表](partitions/v2/8m.csv)中，两个应用槽大小各为 `0x2F0000`，资源区始于 `0x600000`。编译成功不能证明手里的机器使用相同布局。
- 只有已核实布局且运行兼容版本的设备才使用[安卓伴侣的应用升级功能](../docs/production.md)。应用 OTA 不负责初始化新硬件、不安装松翰扩展，也不会补写缺失的唤醒词资源。

## 代码入口

| 位置 | 用途 |
| --- | --- |
| [主状态机](main/application.cc) | 网络、激活、对话和音频生命周期 |
| [板级服务](main/boards/talking-tom-v27/talking_tom_v27_board.cc) | 设备状态、局域网控制、投屏与本地配对 |
| [双芯通信](main/boards/talking-tom-v27/tom_spi_bridge.cc) | 麦克风接收、屏幕、播放和机械动作 |
| [待机与天气](main/boards/talking-tom-v27/tom_idle_face.cc) | 双屏状态、天气与配对画面 |
| [素材生成器](../assets/README.md) | 重新生成天气和舞台数据 |
| [服务与隐私](../docs/privacy.md) | 外部连接与配置边界 |

仓库保留小智与配网组件的上游许可证。依赖版本和再分发边界见[第三方说明](../THIRD_PARTY_NOTICES.md)。
