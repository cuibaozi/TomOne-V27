# 在电脑上生成量产版双屏素材与音效

这里提供 103 份互动素材的生成源码和[参考摘要](reference.sha256)，含 91 段双屏动画、2 条动作轨迹和 10 段合成音效。可以只生成喜欢的一组，再用[安卓客户端](../../android/README.md)逐项导入。脚本全程离线，不会连接设备或写入固件。

## 先试无需字体和音频工具的灯效

从仓库根目录开始，按[素材依赖说明](../README.md)安装 NumPy 和 Pillow。使用已激活的 Python 环境，执行以下命令。

```sh
python -B assets/effects/generate.py --out out/lights --group lights
```

输出目录中会有 9 个文件。先试 `FX_BREATH.savi`，这是一段青绿色的双眼呼吸灯。每次请选择新目录，避免覆盖已有作品。

## 按需要选组

| 组名 | 数量 | 内容 | 额外依赖 |
| --- | ---: | --- | --- |
| [lights](lights.py) | 9 | 呼吸、心跳、派对、睡眠、夜灯、旋转三勾玉和三种霓虹图案 | 无 |
| [conversation](conversation.py) | 6 | 开关机画面与同名动作轨迹、思考和讲话画面 | 无 |
| [games](games.py) | 50 | 双骰结果和滚动动画、猜拳、硬币、状态字卡及五套眼神 | 中文字体 |
| [panels](panels.py) | 17 | 跨屏互动、番茄钟、宠物状态、天气及木鱼 | 中文字体 |
| [tones](tones.py) | 10 | 开关机、确认、按键、木鱼、闹铃及电子音乐 | 带 libmp3lame 编码器的 FFmpeg |
| [gestures](gestures.py) | 6 | 紫色虹膜的眨眼、左右看、单眼眨动等动作 | 无 |
| [iris](iris.py) | 5 | 翡翠绿、琥珀金、蓝金异瞳、水润萌眼和金属光圈 | 无 |

重复使用 `--group` 可以选取多组。省略该参数则生成全部 103 个文件。文字组会尝试本机的系统中文字体。若找不到，可在命令后加 `--font` 和本机有权使用的中文字体文件路径，支持 TTF、TTC 和 OTF。仓库不附带字体。

```sh
python -B assets/effects/generate.py --out out/eyes --group gestures --group iris
python -B assets/effects/generate.py --out out/effects
```

生成后会自动比较每个文件的 SHA-256。参考环境为 macOS、Python 3.14、NumPy 2.4.3、Pillow 12.2.0、STHeiti Medium 和 FFmpeg 8.1.2。其他字体、图像库或音频编码器可能导致输出不同。加 `--strict` 可在出现差异时保留结果并返回退出码 1。请先核对差异，再决定是否导入。

## 从手机手动导入

1. 在[兼容的 V27 设备](../../hardware/README.md)上完成配对，让机身回到空闲。保留现有同名文件的备份，上传可能替换它们。
2. 把生成的文件复制到手机，保留原文件名和扩展名。在安卓客户端的设置页找到「无线素材上传 & 手机端 OTA」，点「上传素材」，每次选一个文件并等待完成。
3. 先测试一个灯效，再导入其他素材。开关机的 `.mot` 与对应 `.savi` 同名配套，动作测试时请留出活动空间。只需测试画面时可选 `lights` 组。

这里的 `.savi` 使用 256 × 128 的 Baseline JPEG 双屏帧，`.mot` 是文本动作轨迹，`.mp3` 为 44.1 kHz 单声道。它们均不用于 ESP32 应用 OTA，也不能补齐松翰固件或唤醒资源分区。

## 自备贴图再做四款眼睛

水润萌眼（`PIXAR_CAT`）和旋转三勾玉（`SHARINGAN`）已经包含在上方的 103 件中，均按数学公式和几何图形绘制。保留这两个文件名是为了兼容机身命令。

以下四款需要外部 BMP 极坐标贴图。参考文件来自 [Adafruit M4_Eyes 固定版本](https://github.com/adafruit/Adafruit_Learning_System_Guides/tree/0a88559d70666618b061346cfd69b7498d74031c/M4_Eyes/eyes)，各款式在[官方图案说明](https://learn.adafruit.com/adafruit-monster-eyes/ready-made-graphics)中有预览。准备有权使用的贴图并按下表存放。点击目录名可查找参考文件，脚本不会下载贴图。

| 输出名 | 贴图子目录 | 需要的文件 |
| --- | --- | --- |
| `DRAGON_FIRE` | [demon](https://github.com/adafruit/Adafruit_Learning_System_Guides/tree/0a88559d70666618b061346cfd69b7498d74031c/M4_Eyes/eyes/demon) | `iris.bmp`、`sclera.bmp` |
| `SNAKE_JADE` | [snake_green](https://github.com/adafruit/Adafruit_Learning_System_Guides/tree/0a88559d70666618b061346cfd69b7498d74031c/M4_Eyes/eyes/snake_green) | `iris.bmp`，眼白由程序绘制 |
| `HUMAN_HAZEL` | [hazel](https://github.com/adafruit/Adafruit_Learning_System_Guides/tree/0a88559d70666618b061346cfd69b7498d74031c/M4_Eyes/eyes/hazel) | `iris.bmp`、`sclera.bmp` |
| `HUMAN_BLUE` | [big_blue](https://github.com/adafruit/Adafruit_Learning_System_Guides/tree/0a88559d70666618b061346cfd69b7498d74031c/M4_Eyes/eyes/big_blue) | `iris_blue.bmp`、`sclera_white.bmp` |

示例假定 `out/textures/` 下有表中四个子目录。只做某一款可以在命令后加 `--eye DRAGON_FIRE`，多次使用 `--eye` 可以选取多款。

```sh
python -B assets/effects/external_eyes.py --textures out/textures --out out/external-eyes
```

用七张量产参考贴图在参考环境中复测，四个结果的 SHA-256 逐件匹配，共 480 帧。选择自己的贴图会产生不同的效果。另见[完整素材一览](../README.md)。
