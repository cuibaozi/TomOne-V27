# V27 松翰原厂参考底包

[项目首页](../../README.md) · [TOMX 构建](../README.md) · [维护版安装方案](../../docs/ch341a-bypass.md)

这里提供本项目实际使用的 **XT25F16B 原厂 2 MiB 底包**，从项目维护者保存的原始备份复制，文件内容保持不变。目标设备已确认采用同一底包版本时，可直接使用它作为 `sonix/build.py` 的输入。

[下载原始底包](sonix_xt25f16b_backup.bin) · [直接下载](https://raw.githubusercontent.com/ruhengChen/TomOne-V27/main/sonix/base/sonix_xt25f16b_backup.bin) · [SHA-256 校验清单](SHA256SUMS)

| 项目 | 参考值 |
| --- | --- |
| 主板与主控 | 本项目兼容的 V27，松翰 SN73200M1N |
| Flash | XT25F16B，16 Mbit / 2 MiB |
| 文件大小 | 2,097,152 字节 |
| 整片 SHA-256 | `f5c4bb2715be3811977e0dc63cbfe7cf1522cb34bbbd367e0e0193468bb5afd7` |
| 构建器核对区域 | `[0x80000, 0xC0000)` |
| 该区域 SHA-256 | `bc59fa000ebb5218902f9fa729b307778ed2b1cb5b2b61d4c62a84a179aa6a15` |
| 原厂应用镜像起点 | `0x10000`、`0x80000` |

## 校验并用于构建

在仓库根目录执行以下命令，先核对下载文件，再按 [TOMX 工具链要求](../README.md)构建。

```sh
python3 -c 'import hashlib, pathlib; p = pathlib.Path("sonix/base/sonix_xt25f16b_backup.bin"); data = p.read_bytes(); print(len(data), hashlib.sha256(data).hexdigest()); assert len(data) == 2097152 and hashlib.sha256(data).hexdigest() == "f5c4bb2715be3811977e0dc63cbfe7cf1522cb34bbbd367e0e0193468bb5afd7"'
python3 -B sonix/build.py --base sonix/base/sonix_xt25f16b_backup.bin
```

输出为 `out/tomx-v3.1-local.bin`，构建器只读底包，不覆盖输入。校验下载文件只能确认文件完整，不能证明另一台设备的主板和原厂版本兼容；目标机仍需按[主板说明](../../hardware/README.md)核对。

## 文件用途

该文件是原厂整片镜像，尚未安装 TOMX。它用于离线构建及核对原厂内容；软件安装仍需将构建结果封装为松翰更新协议要求的文件。**不要把它直接上传到 ESP32 应用 OTA 页面，也不要仅改扩展名就当作 `.sfw` 安装。**

仓库提供这一份固定参考底包，并已公开[维护版、SPI 封包和安装工具及参考安装文件](../../downloads/README.md)。匹配设备可使用下载文件完成软件安装；个人设备的现机备份用于各自恢复，不由这份参考文件替代。

## 来源与许可范围

本文件含原厂程序和数据，不属于本项目原创代码的 MIT 授权范围，原有权利归相应权利人。提供参考文件不改变第三方内容的许可。参见[第三方说明](../../THIRD_PARTY_NOTICES.md)。
