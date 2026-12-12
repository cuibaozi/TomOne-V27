# TomOne 维护版 · tomone-maint-2

[项目首页](../README.md) · [下载与安装](../downloads/README.md) · [松翰封包](../sonix/package_sfw.py)

这是独立的 ESP32 维护应用，不包含小智云端对话或唤醒模型。它提供 Wi-Fi、现机分区查询、ESP32 备份、松翰原厂 SPI 更新、资源写入和 ESP32 应用 OTA。v2 复用仓库内的配网组件，增加首次热点配网；更新协议与参考包沿用已完成实机安装的 v1 路线。

## 使用

优先下载[维护固件](../downloads/tomone_maintenance.bin)，按[下载目录说明](../downloads/README.md)首次装入，再由[安装工具](../scripts/install_tomone.py)安装完整版。维护版连接已有 Wi-Fi，无配置或启动后约 60 秒未联网时提供 `TomOne-Maint-XXXX` 热点，配网页为 `http://192.168.4.1`。

首次装入仍需要原应用的兼容 OTA 或 ESP32 串口下载入口。维护版不会读取松翰整片 Flash；TOMX 安装依赖兼容且能执行更新的原厂松翰程序，以及匹配的参考底包。

## 从源码构建

使用 ESP-IDF 6.1.x、ESP32 工具链，在仓库的 `maintenance/` 目录执行 `idf.py build`。本次下载文件使用 ESP-IDF 6.1.0 构建；依赖锁文件已提供。

```sh
cd maintenance
idf.py build
```

应用输出为 `build/tomone_maintenance.bin`。分区表是标准 8 MiB 新板的构建参考，应用 OTA 不安装该表。旧机升级应保留实际分区；首次串口写入空白板才使用配套启动程序、分区表和 OTA 数据。

## HTTP 接口

安装服务在端口 8080，热点配网页在端口 80。接口供可信局域网中的安装工具使用。

| 接口 | 用途 |
| --- | --- |
| `GET /status` | 维护版本、真实分区、SPI 事务计数和配网状态 |
| `GET /backup.bin` | 完整 ESP32 Flash 备份，保存到本机 |
| `POST /sonix/stage` | 校验并暂存公开 SPI 包，不刷写 Flash |
| `POST /sonix/transfer` | 完整试传，故意错误收尾校验使原厂拒绝更新 |
| `POST /sonix/apply` | 重新完整传输并提交正确校验，预期松翰重启 |
| `POST /assets` | 按实际 `assets` 或 `spiffs` 资源分区写入并回读 |
| `POST /do_update` | 把完整版写入实际备用应用槽并重启 |
| `POST /return` | 尝试启动其他 ESP32 应用槽 |
| `POST /wifi/setup` | 进入热点配网 |
| `POST /spi` | 受限的原厂与 TOMX 命令查询 |
| `POST /pair` | 保存调用者提供的 16 位本地配对码，不内置机身配对信息 |

松翰阶段默认校验两份公开参考包的固定 SHA-256。自建 TOMX 包需要同步 [maintenance.cc](main/maintenance.cc) 中的包摘要并重新构建。`/assets` 和 `/do_update` 要求 `X-Image-SHA256`，安装工具自动填写。

## 恢复范围

维护版提供返回其他 ESP32 应用的入口，联网后长时间没有安装请求时也会尝试返回。热点配网期间保留配网入口。另一应用槽能否恢复取决于其内容和实际联网能力；该机制不保护松翰运行。松翰恢复包必须经仍能执行的更新入口发送。

维护版 v2 构建通过；新增配网入口尚未做实机复测。实际参考文件和验证范围见[验证记录](../docs/validation.md)。
