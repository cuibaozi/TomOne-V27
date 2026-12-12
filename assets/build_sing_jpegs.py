"""Generate the V27 light show from vectorized pixel functions. No external art."""
import argparse
import io
import math
import pixels as fx
from pathlib import Path
from typing import List, Tuple

import numpy as np
from PIL import Image

BOARD = Path(__file__).resolve().parents[1] / 'firmware/main/boards/talking-tom-v27'

OUT_HDR = BOARD / "tom_sing_jpegs.h"
PREVIEW_DIR = Path(__file__).resolve().parent / "previews"

NUM_FRAMES = 24  # 24 frames @ 16.7fps (60ms/frame) = 1.44s silky seamless concert loop
MAX_SINGLE_PKT_BYTES = 6350


def draw_star4_sub(sub: np.ndarray, xx: np.ndarray, yy: np.ndarray, cx: float, cy: float,
                   r: float, col: Tuple[float, float, float], alpha: float, rot: float = 0.0):
    if alpha <= 0.01 or r <= 0.5:
        return
    dx0 = xx - cx
    dy0 = yy - cy
    if abs(rot) > 1e-4:
        c, s = math.cos(rot), math.sin(rot)
        dx = np.abs(dx0 * c - dy0 * s)
        dy = np.abs(dx0 * s + dy0 * c)
    else:
        dx = np.abs(dx0)
        dy = np.abs(dy0)
    h_ray = np.exp(-((dy / 1.05) ** 2)) * np.exp(-((dx / max(r, 1.0)) ** 2))
    v_ray = np.exp(-((dx / 1.05) ** 2)) * np.exp(-((dy / max(r, 1.0)) ** 2))
    core = np.exp(-((dx * dx + dy * dy) / ((r * 0.28) ** 2))) * 1.15
    w = np.clip(h_ray + v_ray + core, 0.0, 1.6) * alpha
    sub[:, :, 0] += w * col[0]
    sub[:, :, 1] += w * col[1]
    sub[:, :, 2] += w * col[2]


def render_silky_starlight_frame(idx: int) -> Image.Image:
    """Strictly periodic seamless 24-frame concert stage frame (t in [0, 1))."""
    t = idx / float(NUM_FRAMES)
    th = 2.0 * math.pi * t  # Exact 1 full turn across 24 frames!
    # Smooth 2-beat concert pulse (strictly periodic in [0.25 .. 1.0])
    beat = 0.28 + 0.72 * (0.5 + 0.5 * math.sin(2.0 * th - math.pi * 0.5)) ** 1.35

    buf = np.zeros((fx.H, fx.W, 3), dtype=np.float32)

    c_cyan    = (42.0, 226.0, 255.0)
    c_violet  = (150.0, 74.0, 255.0)
    c_magenta = (255.0, 62.0, 188.0)
    c_gold    = (255.0, 214.0, 78.0)
    c_white   = (255.0, 248.0, 234.0)

    for eye_i, (cx, cy) in enumerate(fx.EYE_CENTERS):
        x0 = 0 if cx < 128 else 128
        x1 = x0 + 128
        sub = buf[:, x0:x1, :]
        xx = fx.XX[:, x0:x1]
        yy = fx.YY[:, x0:x1]
        dx = xx - cx
        dy = yy - cy
        dist = np.sqrt(dx * dx + dy * dy)
        ang = np.arctan2(dy, dx)
        dir_sgn = 1.0 if eye_i == 0 else -1.0

        # 1) Velvet concert backdrop + 3 smoothly rotating stage spotlight beams (EXACT 2*pi periodicity!)
        bg_bloom = np.exp(-((dist / (48.0 + 10.0 * beat)) ** 2)) * (0.24 + 0.24 * beat)
        bg_col = fx.lerp_rgb((46.0, 28.0, 118.0), (146.0, 40.0, 138.0), beat)
        sub[:, :, 0] += bg_bloom * bg_col[0]
        sub[:, :, 1] += bg_bloom * bg_col[1]
        sub[:, :, 2] += bg_bloom * bg_col[2]

        beam_specs = [
            (th * dir_sgn + 0.3,                 c_cyan,    0.34 + 0.30 * beat),
            (th * dir_sgn + 2.4,                 c_magenta, 0.34 + 0.34 * beat),
            (-th * dir_sgn + 4.5,                c_gold,    0.26 + 0.42 * beat),
        ]
        rad_env = np.clip((dist - 16.0) / 15.0, 0.0, 1.0) * np.exp(-((np.maximum(0.0, dist - 44.0) / 20.0) ** 2))
        for b_ang, b_col, b_str in beam_specs:
            cone = np.maximum(0.0, np.cos(ang - b_ang)) ** 7.5
            bw = cone * rad_env * b_str
            sub[:, :, 0] += bw * b_col[0]
            sub[:, :, 1] += bw * b_col[1]
            sub[:, :, 2] += bw * b_col[2]

        # 2) Silky prismatic outer halo ring (gently breathes 46 -> 54px, smoothly rotating rainbow sweep!)
        r_halo = 46.5 + 7.5 * beat
        d_h = np.abs(dist - r_halo)
        w_h = (
            np.clip(1.0 - d_h / (1.8 + 0.8 * beat), 0.0, 1.0)
            + np.exp(-((d_h / (4.2 + 2.8 * beat)) ** 2)) * (0.52 + 0.35 * beat)
        )
        phase_col = 0.5 + 0.5 * np.sin(2.0 * ang * dir_sgn - th)
        phase_gold = 0.5 + 0.5 * np.cos(3.0 * ang * dir_sgn + th)
        hr = (c_cyan[0] * (1.0 - phase_col) + c_magenta[0] * phase_col) * (1.0 - 0.42 * beat) + c_gold[0] * (0.42 * beat * (0.5 + 0.5 * phase_gold))
        hg = (c_cyan[1] * (1.0 - phase_col) + c_magenta[1] * phase_col) * (1.0 - 0.42 * beat) + c_gold[1] * (0.42 * beat * (0.5 + 0.5 * phase_gold))
        hb = (c_cyan[2] * (1.0 - phase_col) + c_magenta[2] * phase_col) * (1.0 - 0.42 * beat) + c_gold[2] * (0.42 * beat * (0.5 + 0.5 * phase_gold))
        sub[:, :, 0] += w_h * hr * (0.78 + 0.32 * beat)
        sub[:, :, 1] += w_h * hg * (0.78 + 0.32 * beat)
        sub[:, :, 2] += w_h * hb * (0.78 + 0.32 * beat)

        # 3) Radiant Prismatic Starlight Iris (smoothly shimmering radial fibers)
        iris_r = 34.0 + 3.8 * beat
        iris_mask = np.clip((iris_r + 1.2 - dist) / 2.4, 0.0, 1.0)
        norm_r = np.clip(dist / max(iris_r, 1.0), 0.0, 1.0)

        fibers = 0.80 + 0.20 * (
            0.6 * np.sin(18.0 * ang + th * dir_sgn + norm_r * 2.5)
            + 0.4 * np.cos(12.0 * ang - th * dir_sgn)
        )
        yn = np.clip((dy / max(iris_r, 1.0) + 1.0) * 0.5, 0.0, 1.0)
        top_c = fx.lerp_rgb((64.0, 38.0, 168.0), (146.0, 48.0, 218.0), beat)
        mid_c = fx.lerp_rgb((66.0, 168.0, 255.0), (255.0, 82.0, 192.0), 0.35 + 0.45 * beat)
        bot_c = fx.lerp_rgb((135.0, 224.0, 255.0), (255.0, 214.0, 86.0), 0.42 + 0.58 * beat)

        ir_r = np.where(yn < 0.55, top_c[0] + (mid_c[0] - top_c[0]) * (yn / 0.55), mid_c[0] + (bot_c[0] - mid_c[0]) * ((yn - 0.55) / 0.45))
        ir_g = np.where(yn < 0.55, top_c[1] + (mid_c[1] - top_c[1]) * (yn / 0.55), mid_c[1] + (bot_c[1] - mid_c[1]) * ((yn - 0.55) / 0.45))
        ir_b = np.where(yn < 0.55, top_c[2] + (mid_c[2] - top_c[2]) * (yn / 0.55), mid_c[2] + (bot_c[2] - mid_c[2]) * ((yn - 0.55) / 0.45))

        limbal_rim = np.exp(-(((norm_r - 0.92) / 0.07) ** 2)) * (0.85 + 0.35 * beat)
        lower_crescent = np.exp(-(((norm_r - 0.64) / 0.18) ** 2)) * np.clip((yn - 0.45) / 0.55, 0.0, 1.0) * (0.75 + 0.45 * beat)

        ir_r = ir_r * fibers + limbal_rim * (205.0 + 50.0 * beat) + lower_crescent * 255.0
        ir_g = ir_g * fibers + limbal_rim * (224.0 + 26.0 * beat) + lower_crescent * (216.0 + 32.0 * beat)
        ir_b = ir_b * fibers + limbal_rim * 255.0 + lower_crescent * (145.0 - 30.0 * beat)

        sub[:, :, 0] = sub[:, :, 0] * (1.0 - iris_mask) + ir_r * iris_mask
        sub[:, :, 1] = sub[:, :, 1] * (1.0 - iris_mask) + ir_g * iris_mask
        sub[:, :, 2] = sub[:, :, 2] * (1.0 - iris_mask) + ir_b * iris_mask

        # 4) Velvet starry pupil + smoothly breathing & gently twinkling golden 8-ray concert star!
        pr = 15.0 + 3.5 * beat
        p_cut = np.clip((dist - (pr - 1.5)) / 3.0, 0.0, 1.0)
        sub[:, :, 0] *= (0.12 + 0.88 * p_cut)
        sub[:, :, 1] *= (0.08 + 0.92 * p_cut)
        sub[:, :, 2] *= (0.22 + 0.78 * p_cut)

        star_r = 12.5 + 11.5 * beat
        star_col = fx.lerp_rgb((225.0, 242.0, 255.0), c_gold, 0.45 + 0.55 * beat)
        draw_star4_sub(sub, xx, yy, cx, cy, star_r, star_col, 0.78 + 0.42 * beat, rot=0.0)
        draw_star4_sub(sub, xx, yy, cx, cy, star_r * 0.66, c_white, 0.25 + 0.65 * beat, rot=math.pi / 4.0)

        # Twin glossy catchlights
        s1 = np.exp(-(((dx + iris_r * 0.36) ** 2 + (dy + iris_r * 0.36) ** 2) / (4.8 ** 2))) * 255.0
        s2 = np.exp(-(((dx - iris_r * 0.28) ** 2 + (dy - iris_r * 0.30) ** 2) / (2.4 ** 2))) * (185.0 + 45.0 * beat)
        sub[:, :, 0] += s1 + s2
        sub[:, :, 1] += s1 * 0.97 + s2 * 0.92
        sub[:, :, 2] += s1 + s2 * 0.88

        # 5) 6 orbiting stardust sparkles gliding 1 full smooth turn across 24 frames (zero jump!)
        star_ring = [
            (0.0,             50.0, 8.0, c_gold),
            (math.pi / 3.0,   52.0, 6.8, c_cyan),
            (2*math.pi / 3.0, 49.0, 7.6, c_magenta),
            (math.pi,         53.0, 7.2, c_white),
            (4*math.pi / 3.0, 50.0, 7.8, c_gold),
            (5*math.pi / 3.0, 52.0, 6.8, c_cyan),
        ]
        for k, (base_a, rad_b, sr, scol) in enumerate(star_ring):
            a = base_a + (th / 3.0) * dir_sgn  # 6-fold / 3-fold periodic symmetry!
            # Use integer harmonic (th) so start==end for every individual color star!
            a = base_a + th * dir_sgn
            r_pos = rad_b + 3.5 * beat + 1.8 * math.sin(2.0 * th + k * 1.1)
            sx = cx + math.cos(a) * r_pos
            sy = cy + math.sin(a) * r_pos
            tw = 0.45 + 0.55 * (0.5 + 0.5 * math.sin(2.0 * th + k * 1.3))
            draw_star4_sub(sub, xx, yy, sx, sy, sr * (0.75 + 0.40 * beat), scol, tw * (0.70 + 0.45 * beat))

        # Crisp circular lens fade outside R=62
        lens_m = np.clip((63.0 - dist) / 2.5, 0.0, 1.0)
        sub[:, :, 0] *= lens_m
        sub[:, :, 1] *= lens_m
        sub[:, :, 2] *= lens_m

    return fx.buf_to_image(buf)


def encode_single_packet_jpeg(img: Image.Image) -> Tuple[bytes, Image.Image]:
    for q in (78, 74, 70, 66, 62, 58, 54, 50, 46):
        bio = io.BytesIO()
        img.save(bio, format="JPEG", quality=q, subsampling="4:2:0", progressive=False, optimize=False)
        jb = bio.getvalue()
        if img.size != (256, 128) or b"\xff\xc0" not in jb or Image.open(io.BytesIO(jb)).info.get("progressive"):
            raise ValueError("Expected a 256×128 baseline JPEG")
        if len(jb) <= MAX_SINGLE_PKT_BYTES:
            return jb, Image.open(io.BytesIO(jb)).convert("RGB")
    raise RuntimeError(f"Could not fit JPEG <= {MAX_SINGLE_PKT_BYTES}B (got {len(jb)}B)")


def export_header(jpegs: List[bytes]):
    total = sum(len(jb) for jb in jpegs)
    lines = [
        "#pragma once",
        "// Auto-generated by build_sing_jpegs.py - 24-frame Silky 16.7fps Radiant Starlight Stage Singing Eye",
        "// Stored 100% in Flash .rodata (0B DRAM, 0B PSRAM). Every frame <= 6.35KB -> 1 single 4ms SPI packet, 0 SD-NAND I/O!",
        "#include <cstddef>",
        "#include <cstdint>",
        "",
        f"static constexpr int kSingJpegCount = {NUM_FRAMES};",
        "",
    ]
    for i, jb in enumerate(jpegs):
        lines.append(f"static const uint8_t kSingJpeg_{i}[{len(jb)}] = {{")
        for off in range(0, len(jb), 20):
            chunk = ", ".join(f"0x{b:02X}" for b in jb[off:off + 20])
            lines.append(f"    {chunk},")
        lines.append("};")
        lines.append("")

    lines.append("static const uint8_t* const kSingJpegData[kSingJpegCount] = {")
    lines.append("    " + ", ".join(f"kSingJpeg_{i}" for i in range(NUM_FRAMES)))
    lines.append("};")
    lines.append("static const uint16_t kSingJpegLen[kSingJpegCount] = {")
    lines.append("    " + ", ".join(str(len(jb)) for jb in jpegs))
    lines.append("};")
    lines.append("")

    OUT_HDR.write_text("\n".join(lines), encoding="ascii")
    print(f"Wrote {OUT_HDR} ({total:,}B = {total/1024:.1f} KB Flash .rodata, 0B DRAM/PSRAM)")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--export", action="store_true", help="Replace the generated firmware header")
    args = ap.parse_args()

    PREVIEW_DIR.mkdir(parents=True, exist_ok=True)
    jpegs: List[bytes] = []
    decoded: List[Image.Image] = []
    sizes: List[int] = []

    print(f"Rendering {NUM_FRAMES}-frame Silky 16.7fps Starlight Stage...")
    for i in range(NUM_FRAMES):
        raw = render_silky_starlight_frame(i)
        jb, dec = encode_single_packet_jpeg(raw)
        jpegs.append(jb)
        decoded.append(dec)
        sizes.append(len(jb))
        print(f"  Frame {i:2d}/{NUM_FRAMES-1}: {len(jb):,}B -> VALID 1-SPI-pkt Baseline YUV420")

    gif_frames = [im.resize((512, 256), Image.Resampling.NEAREST) for im in decoded]
    gif_path = PREVIEW_DIR / "SING_STARLIGHT_SILKY.gif"
    gif_frames[0].save(
        gif_path, save_all=True, append_images=gif_frames[1:],
        duration=60, loop=0, optimize=False,
    )
    print(f"Saved silky 16.7fps preview -> {gif_path} (total={sum(sizes)/1024:.1f} KB)")

    if args.export:
        export_header(jpegs)


if __name__ == "__main__":
    main()
