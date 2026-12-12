"""Encode the 256 × 128 RGB frames used by the V27 display."""

import io
import math
import struct

from PIL import Image, ImageDraw

EYE_W = EYE_H = 128
FRAME_W, FRAME_H = EYE_W * 2, EYE_H


def encode_baseline_jpeg(img: Image.Image, quality: int = 75) -> bytes:
    if img.size != (FRAME_W, FRAME_H):
        raise ValueError(f"Expected a 256 × 128 frame, got {img.size}")
    buf = io.BytesIO()
    img.convert("RGB").save(buf, format="JPEG", quality=quality, progressive=False,
                            optimize=False, subsampling=2)
    return buf.getvalue()


def pack_savi(frames: list[bytes], fps: int) -> bytes:
    """A 48-byte header, an absolute offset table and complete JPEG frames."""
    if not frames or not 1 <= fps <= 60:
        raise ValueError("Expected at least one frame and a frame rate from 1 to 60")
    offsets = []
    start = 48 + 4 * len(frames)
    for frame in frames:
        if len(frame) >= 65000:
            raise ValueError("JPEG frame too large. Reduce image quality.")
        offsets.append(start)
        start += len(frame)
    header = struct.pack("<4s11I", b"SAVI", 0, 1, fps, len(frames), FRAME_W, FRAME_H,
                         0, 48, 4 * len(frames), 0, 0)
    return header + struct.pack(f"<{len(frames)}I", *offsets) + b"".join(frames)


def save_savi(name, frames, fps=15, quality=75):
    return name + ".savi", pack_savi([encode_baseline_jpeg(f, quality) for f in frames], fps)


def draw_star(draw: ImageDraw.ImageDraw, cx: float, cy: float, r_out: float, r_in: float, rot: float, fill, outline=None):
    pts = []
    for k in range(10):
        ang = rot + k * math.pi / 5.0 - math.pi / 2.0
        r = r_out if k % 2 == 0 else r_in
        pts.append((cx + r * math.cos(ang), cy + r * math.sin(ang)))
    draw.polygon(pts, fill=fill, outline=outline)
