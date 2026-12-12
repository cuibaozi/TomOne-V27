# 参与 TomOne V27

1. 在独立分支中修改一个模块。保持现有 V27 引脚定义和协议语义，新增硬件另建明确的兼容配置。
2. 给涉及的行为补充可重复的本地测试。优先使用合成状态或自制素材。新增第三方内容需注明来源、版本和许可。
3. 提交前查看 `git diff --cached --stat` 和实际差异。允许的二进制为[固定原厂参考底包](sonix/base/README.md)及[明确列出的安装下载文件](downloads/manifest.json)，新增或替换时同步大小、摘要、用途和许可说明。不要提交本地设置、设备标识、机身二维码、密钥、串口输出、个人设备备份、实拍素材、其他厂商镜像和其他编译产物。
4. 执行[离线验证](docs/validation.md)。若改动设备端或安卓端，说明对应构建环境和实机验证范围。不要把离线通过写成整机验收通过。
5. 在 PR 中列出原有表现、改动后的表现和复现步骤。涉及板级行为时说明目标型号及哪些兼容环境尚未覆盖。

仓库的 `V27 source checks` 工作流支持手动运行和面向 main 的拉取请求。包含 仓库内容检查、ESP32 编译和 Android 两种构建。配置见[工作流](.github/workflows/checks.yml)，编译环境参考 [Espressif CI Action](https://github.com/espressif/esp-idf-ci-action) 和 [Gradle Setup](https://github.com/gradle/actions/blob/main/docs/setup-gradle.md)。工作流不会写入设备或创建公开发行版。
