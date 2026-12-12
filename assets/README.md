# 双屏与互动素材

要生成独立上传到机身的动画、音效和动作，请先看[互动素材生成说明](effects/README.md)，再按[教程第 7 节](../docs/production.md)逐件上传。

量产清单共 116 件，本次提供其中 101 件的生成方法，包含 89 件动画、2 件动作和 10 件音效。其余 15 件涉及外部贴图、角色主题、视频、人声或来源待核的内容，未收录。缺少对应素材时，部分预设可能不显示或没有声音。可在手机端上传自制的兼容文件。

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
