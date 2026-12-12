# 为机身制作自己的两段语音

可以用自己的录音或有权使用的语音合成结果。原工程通过语音合成生成音频，再把音频处理成单声道 MP3。仓库不附对话内容、个人录音或合成语音成品。

| 文件名 | 用途 | 示例内容 |
| --- | --- | --- |
| `sfx_lowbat.mp3` | 低电量语音素材 | 电量快不够啦，记得给我充电哦！ |
| `aitalk.mp3` | 旧版电脑语音桥的临时播报文件 | 你好，今天想聊点什么？ |

使用小智实时对话无需提前上传 `aitalk.mp3`。这两件是量产素材清单中的文件名，实际播放取决于机身版本和对应的触发逻辑。

## 转为机身格式

准备两个简短的本地音频文件，分别命名为 `low.wav` 和 `talk.wav`。以下命令使用带 libmp3lame 的 FFmpeg，保留输入，遇到同名输出时停止。可以单独选用一条命令。

```sh
ffmpeg -n -i low.wav -map 0:a:0 -map_metadata -1 -vn \
  -af 'aresample=44100,equalizer=f=3800:t=q:w=1.4:g=-4.5,highshelf=f=5800:g=-5.5,bass=g=2.5:f=220,alimiter=limit=0.90,volume=1.30' \
  -ar 44100 -ac 1 -c:a libmp3lame -b:a 64k sfx_lowbat.mp3

ffmpeg -n -i talk.wav -map 0:a:0 -map_metadata -1 -vn \
  -af 'aresample=44100,equalizer=f=3800:t=q:w=1.4:g=-4,highshelf=f=6000:g=-5,bass=g=2.5:f=200,volume=1.25' \
  -ar 44100 -ac 1 -c:a libmp3lame -b:a 48k aitalk.mp3
```

先试听并按需要调整音量。确认文件小于 1.5 MiB 后，按[教程第 7 节](../docs/production.md)手工上传。自己录制的语音及不同引擎生成的音频会有不同的文件摘要。
