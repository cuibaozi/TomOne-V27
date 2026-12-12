# 双屏与互动素材

量产清单共 116 件。下表按制作方式列出各组。先试 [六哥灯牌](est666/README.md) 或一组 [呼吸灯](effects/README.md)，确认机身能播放后再添加其他内容。手工上传见[制作教程第 7 节](../docs/production.md)。

| 件数 | 内容 | 如何取得 |
| ---: | --- | --- |
| 103 | 91 段动画、2 条动作、10 段音效 | 按[互动素材生成说明](effects/README.md)在本机生成。文字组需要中文字体，音效组需要 FFmpeg。 |
| 2 | 六哥专属彩蛋 | 作者原创的 [EST666 灯牌和动作原件](est666/README.md)，可直接下载。 |
| 4 | 火龙、翡翠蛇眼、写实榛眼、写实蓝眼 | 用[自备眼球贴图](effects/README.md)离线渲染，保留原机识别的文件名。 |
| 5 | 双屏 MV 的两段动画、两段动作和一条音轨 | 按[视频制作说明](video/README.md)使用自己的视频和音轨。 |
| 2 | 低电量提醒和旧版语音播报 | 按[语音制作说明](voice.md)使用自备录音或合成语音。 |

六哥彩蛋由项目作者制作。其余生成效果的代码与所用的输入文件分开管理。仓库不收录外部眼球贴图、私人视频或语音成品。以下固件内置效果单独编译，无需再手工导入。

## 固件内置的天气与舞台

两套效果由像素与几何函数生成。颜色、粒子、视角都在脚本中定义，不读取外部角色素材。固件内已带生成好的 C++ 头文件，仅构建应用无需安装 NumPy 或 Pillow。

![舞台预览](../docs/images/sing_starlight_silky.gif)

| 晴天 | 晴夜 | 多云 | 雨 | 雷暴 | 雪 |
| --- | --- | --- | --- | --- | --- |
| ![晴](../docs/images/sun.gif) | ![夜](../docs/images/night.gif) | ![云](../docs/images/cloud.gif) | ![雨](../docs/images/rain.gif) | ![雷](../docs/images/storm.gif) | ![雪](../docs/images/snow.gif) |

在仓库根目录运行。已用 Python 3.14、NumPy 2.4.3 和 Pillow 12.2.0 验证。

```sh
python3 -m venv .venv
. .venv/bin/activate
python -m pip install -r assets/requirements.txt
python assets/build_sing_jpegs.py
python assets/build_talk_and_weather_fx.py
```

默认只在 `assets/previews/` 下生成 GIF。加 `--export` 后会替换 [V27 目录](../firmware/main/boards/talking-tom-v27/) 中对应的头文件。导出后重新编译，并保留变更前后的差异以便核对。不同图像编码库可能生成不同的字节序列。

| 脚本 | 设备侧格式 | 输出 |
| --- | --- | --- |
| `build_sing_jpegs.py` | 24 帧，256 × 128 Baseline JPEG，每帧不超过 6350 字节 | `tom_sing_jpegs.h` |
| `build_talk_and_weather_fx.py` | 6 组天气，每组 6 帧，104 × 78，RGB565 调色板和 8 位索引 | `tom_weather_sprites.h` |

仓库里的 GIF 是算法预览。硬件亮度、屏幕色差和实际帧率需要在设备上确认。
