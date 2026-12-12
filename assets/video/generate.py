"""用本机授权的 MP4 为 V27 的固定长度 MV 节目生成五个文件。"""

import argparse
from pathlib import Path
import re
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory

import numpy as np
from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "effects"))
from savi import encode_baseline_jpeg, pack_savi


FPS = 15
HALF_FRAMES = 140
HALF_TICKS = 93  # 每个动作单位为 100 毫秒
MAX_SAVI_BYTES = 1_450_000
WARM_EQ = ("aresample=44100,equalizer=f=3800:t=q:w=1.4:g=-4.0,"
           "highshelf=f=6000:g=-4.5,bass=g=2.5:f=220,dynaudnorm=f=150:g=11,alimiter=limit=0.92")


def ffmpeg(source, *args):
    return subprocess.run(
        ["ffmpeg", "-nostdin", "-loglevel", "error", "-n", "-protocol_whitelist", "file",
         "-i", str(source), *args], check=True, stdout=subprocess.PIPE,
    ).stdout


def energy(mp3, band):
    pcm = ffmpeg(mp3, "-af", band, "-f", "s16le", "-ar", "16000", "-ac", "1", "pipe:1")
    samples = np.frombuffer(pcm, dtype="<i2").astype(np.float32) / 32768.0
    count = len(samples) // 1600
    if count < 2 * HALF_TICKS:
        raise ValueError("音轨太短，请提供至少 18.6 秒的有声视频。")
    blocks = samples[:count * 1600].reshape(count, 1600)
    rms = np.sqrt(np.mean(blocks * blocks, axis=1) + 1e-10)
    return np.clip(rms / max(float(np.percentile(rms, 95)) + 1e-6, 1e-4), 0, 1.2)


def motion(vocal, bass, second):
    """按人声分配嘴型，按低频节奏摆耳，尾部保留收嘴和复位动作。"""
    start = HALF_TICKS if second else 0
    lines = ["Time,0", "M_E,3", "M_M,1,2"]
    words = 7
    mouth, ear = 1, 3
    last_mouth, last_ear, toggle = -10, 0, 0
    for t in range(2, HALF_TICKS - 3):
        if words >= 210:
            break
        i = start + t
        v, b = float(vocal[i]), float(bass[i])
        target = 1 if v < 0.24 else 6 if v < 0.50 else 10
        if target >= 6 and mouth == target and t - last_mouth >= 3:
            target = 2 if target == 10 else 1
        move_mouth = target != mouth and t - last_mouth >= 2
        beat = (b > 0.52 and b - float(bass[i - 1]) > 0.08) or (t - last_ear >= 7 and v > 0.25)
        move_ear = beat and t - last_ear >= 5
        if not (move_mouth or move_ear):
            continue
        lines.append(f"Time,{t}")
        words += 2
        if move_mouth:
            lines.append(f"M_M,{target},1")
            words += 3
            mouth, last_mouth = target, t
        if move_ear:
            pos = (1, 3, 2, 3)[toggle % 4]
            toggle += 1
            if pos == ear:
                pos = 1 if ear == 3 else 3
            lines.append(f"M_E,{pos}")
            words += 2
            ear, last_ear = pos, t
    lines.extend([f"Time,{HALF_TICKS - 2}", "M_M,1,2"])
    if second:
        lines.append("M_E,2")
    lines.append("End")
    if sum(len(s.split(",")) for s in lines) > 245:
        raise ValueError("动作指令过长。")
    return ("\r\n".join(lines) + "\r\n").encode("ascii")


def video_chunk(paths):
    images = []
    for path in paths:
        with Image.open(path) as image:
            images.append(image.convert("RGB"))
    for quality in (78, 75, 72, 68, 64, 60, 56, 50, 44, 38):
        frames = [encode_baseline_jpeg(image, quality) for image in images]
        if max(map(len, frames)) >= 65000:
            continue
        data = pack_savi(frames, FPS)
        if len(data) <= MAX_SAVI_BYTES:
            return data
    raise ValueError("视频段超过 1,450,000 字节，请选择细节较少的片段。")


def generate(source, out, crop=None, keep_tags=False):
    if not source.is_file() or source.suffix.lower() != ".mp4":
        raise ValueError("请提供本机 MP4 文件。")
    if out.exists() or out.is_symlink():
        raise ValueError("输出目录已存在，请换用新目录。")
    if crop and not re.fullmatch(r"[1-9][0-9]*:[1-9][0-9]*:[0-9]+:[0-9]+", crop):
        raise ValueError("裁剪格式为 宽:高:左:上，均为像素整数。")
    crop = crop or "'min(iw,ih*2)':'min(ih,iw/2)'"
    out.parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=out.parent) as work:
        staging = Path(work) / "video"
        staging.mkdir()
        mp3 = staging / "my_mv1.mp3"
        tags = [] if keep_tags else ["-map_metadata", "-1"]
        ffmpeg(source, "-map", "0:a:0", "-vn", "-t", "18.7", *tags, "-af", WARM_EQ,
               "-c:a", "libmp3lame", "-b:a", "64k", "-ar", "44100", "-ac", "1", str(mp3))
        if mp3.stat().st_size > 1_572_864:
            raise ValueError("音轨超过机身单文件上限，请去掉附加标签。")
        vocal = energy(mp3, "highpass=f=300,lowpass=f=3200")
        bass = energy(mp3, "highpass=f=55,lowpass=f=240")
        ffmpeg(source, "-map", "0:V:0", "-frames:v", str(2 * HALF_FRAMES),
               "-vf", f"fps={FPS},crop={crop},scale=256:128:flags=lanczos",
               str(Path(work) / "f_%04d.png"))
        frames = sorted(Path(work).glob("f_*.png"))
        if len(frames) < 2 * HALF_FRAMES - 1:
            raise ValueError("画面太短，请提供至少 18.6 秒的有声视频。")
        if len(frames) == 2 * HALF_FRAMES - 1:
            frames.append(frames[-1])
        for i, name in enumerate(("MY_MV1_A", "MY_MV1_B")):
            data = video_chunk(frames[i * HALF_FRAMES:(i + 1) * HALF_FRAMES])
            (staging / f"{name}.savi").write_bytes(data)
            (staging / f"{name}-01.mot").write_bytes(motion(vocal, bass, second=i == 1))
        staging.rename(out)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("--out", type=Path, required=True, help="新的输出目录")
    parser.add_argument("--crop", help="可选的裁剪框，格式为 宽:高:左:上")
    parser.add_argument("--keep-tags", action="store_true", help="保留音轨元数据，可能含个人信息")
    args = parser.parse_args()
    if not shutil.which("ffmpeg"):
        parser.error("请安装带 libmp3lame 的 FFmpeg。")
    try:
        generate(args.source.resolve(), args.out, args.crop, args.keep_tags)
    except subprocess.CalledProcessError:
        parser.error("转码失败，请检查视音轨、裁剪范围和 FFmpeg 编码器。")
    except (OSError, ValueError) as exc:
        parser.error(str(exc))
    print(f"两段动画、两份动作和一条音轨已保存到 {args.out}")


if __name__ == "__main__":
    main()
