"""Render optional V27 eye skins from polar BMP textures supplied by the user."""

import argparse
import hashlib
from pathlib import Path
import tempfile

import numpy as np
from PIL import Image

from iris import (TRACK_CURIOUS_CAT, build_cat_sclera, eval_blink,
                  eval_saccade_track, render_eyeball_frame, to_pil_pair)
from savi import save_savi

# These paths are relative to the supplied texture directory. No files are downloaded.
TEXTURES = {
    "DRAGON_FIRE": ("demon/iris.bmp", "demon/sclera.bmp"),
    "SNAKE_JADE": ("snake_green/iris.bmp", None),
    "HUMAN_HAZEL": ("hazel/iris.bmp", "hazel/sclera.bmp"),
    "HUMAN_BLUE": ("big_blue/iris_blue.bmp", "big_blue/sclera_white.bmp"),
}

TRACK_PREDATOR = [
    (0.00,  0.00,  0.00, 0.22),
    (0.95,  0.00,  0.00, 0.14),
    (1.50,  0.38, -0.06, 0.26),
    (2.50,  0.36, -0.04, 0.18),
    (3.00, -0.38,  0.08, 0.28),
    (4.10, -0.35,  0.06, 0.16),
    (4.60,  0.00,  0.00, 0.42),
    (5.45,  0.00,  0.00, 0.22),
    (6.00,  0.00,  0.00, 0.22),
]

# Blink times in seconds; the second entry configures shading and pupil shape.
STYLES = {
    "DRAGON_FIRE": ([2.75], dict(
        iris_angle_rad=0.94, slit_pupil=True, pupil_min_ratio=0.11, pupil_max_ratio=0.48,
        caustic_color=(1.0, 0.55, 0.08), caustic_strength=0.38,
        catchlight_style="sharp", iris_gain=1.12, sclera_gain=0.9,
    )),
    "SNAKE_JADE": ([3.10], dict(
        iris_angle_rad=0.96, slit_pupil=True, pupil_min_ratio=0.10, pupil_max_ratio=0.46,
        caustic_color=(0.75, 1.0, 0.25), caustic_strength=0.36,
        catchlight_style="sharp", iris_gain=1.12,
    )),
    "HUMAN_HAZEL": ([1.70, 4.40], dict(
        iris_angle_rad=0.64, pupil_min_ratio=0.28, pupil_max_ratio=0.52,
        caustic_color=(0.82, 0.72, 0.42), caustic_strength=0.32,
        lid_rest_top=0.84, lid_rest_bot=-0.86, iris_gain=1.12, sclera_gain=1.02,
    )),
    "HUMAN_BLUE": ([2.05, 4.95], dict(
        iris_angle_rad=0.72, pupil_min_ratio=0.30, pupil_max_ratio=0.54,
        caustic_color=(0.45, 0.86, 1.0), caustic_strength=0.38,
        lid_rest_top=0.86, lid_rest_bot=-0.88, iris_gain=1.10, sclera_gain=1.02,
    )),
}


def load_texture(path):
    with Image.open(path, formats=["BMP"]) as image:
        if image.width * image.height > 4096 * 4096:
            raise ValueError(f"贴图像素总数超过限制：{path}")
        return np.asarray(image.convert("RGB"), dtype=np.float32) / 255.0


def render(name, textures):
    iris_path, sclera_path = TEXTURES[name]
    iris = load_texture(textures / iris_path)
    if sclera_path is None:
        sclera = build_cat_sclera((0.18, 0.28, 0.12), (0.04, 0.08, 0.03))
    else:
        sclera = load_texture(textures / sclera_path)
    blinks, style = STYLES[name]
    if style.get("slit_pupil"):
        track, vergence = TRACK_PREDATOR, 0.03
    else:
        track, vergence = TRACK_CURIOUS_CAT, 0.04

    fps = 20
    duration = 6
    frames = []
    for frame in range(fps * duration):
        t = frame / fps
        yaw, pitch, pupil = eval_saccade_track(t, track)
        blink = eval_blink(t, blinks)
        spin = t / duration if name == "DRAGON_FIRE" else 0.0
        left = render_eyeball_frame(iris, sclera, yaw + vergence, pitch, pupil, blink,
                                    False, iris_spin=spin, **style)
        right = render_eyeball_frame(iris, sclera, yaw - vergence, pitch, pupil, blink,
                                     True, iris_spin=-spin, **style)
        frames.append(to_pil_pair(left, right))
    return save_savi(name, frames, fps, quality=82)


def generate(textures, output, names):
    if output.exists() or output.is_symlink():
        raise ValueError("输出目录已存在，请换用新目录。")
    missing = [path for name in names for path in TEXTURES[name]
               if path and not (textures / path).is_file()]
    if missing:
        raise ValueError("缺少自备贴图：" + "、".join(missing))

    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as work:
        staging = Path(work)
        for name in names:
            filename, data = render(name, textures)
            if len(data) > 1536 * 1024:
                raise ValueError(f"{filename} 超过机身文件大小上限，请简化纹理后重试。")
            (staging / filename).write_bytes(data)
            print(f"{hashlib.sha256(data).hexdigest()}  {filename}", flush=True)
        output.mkdir()
        for file in staging.iterdir():
            with (output / file.name).open("xb") as target:
                target.write(file.read_bytes())


def main():
    parser = argparse.ArgumentParser(description="用自备 BMP 极坐标贴图离线渲染 V27 眼睛。")
    parser.add_argument("--textures", type=Path, required=True, help="包含眼睛贴图子目录的路径")
    parser.add_argument("--out", type=Path, required=True, help="新的输出目录")
    parser.add_argument("--eye", choices=TEXTURES, action="append", help="可重复，默认生成四组")
    args = parser.parse_args()
    try:
        generate(args.textures, args.out, tuple(dict.fromkeys(args.eye or TEXTURES)))
    except (OSError, ValueError, Image.DecompressionBombError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
