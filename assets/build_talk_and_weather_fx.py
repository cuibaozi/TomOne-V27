"""Generate indexed 104×78 weather sprites using geometry, lighting and RGB565 palettes."""
import argparse
import math
from typing import Dict
from pathlib import Path
from typing import List, Tuple

import numpy as np
from PIL import Image

BOARD = Path(__file__).resolve().parents[1] / 'firmware/main/boards/talking-tom-v27'

OUT_HDR = BOARD / "tom_weather_sprites.h"
PREVIEW_DIR = Path(__file__).resolve().parent / "previews"

WX_W = 104
WX_H = 78
WX_FRAMES = 6
WX_BG = (6.0, 10.0, 22.0)  # Matches TomIdleFace watchface obsidian-navy background!

WX_ORDER = ["SUN", "NIGHT", "CLOUD", "RAIN", "STORM", "SNOW"]

SS = 2
SW, SH = WX_W * SS, WX_H * SS
SYY, SXX = np.mgrid[0:SH, 0:SW].astype(np.float32)


def new_wx_canvas() -> np.ndarray:
    buf = np.zeros((SH, SW, 3), dtype=np.float32)
    buf[:, :, 0] = WX_BG[0]
    buf[:, :, 1] = WX_BG[1]
    buf[:, :, 2] = WX_BG[2]
    return buf


def add_disc(buf: np.ndarray, cx: float, cy: float, r: float, col: Tuple[float, float, float], aa: float = 2.0, alpha: float = 1.0):
    d = np.sqrt((SXX - cx) ** 2 + (SYY - cy) ** 2)
    m = np.clip((r + aa * 0.5 - d) / aa, 0.0, 1.0) * alpha
    for c in range(3):
        buf[:, :, c] = buf[:, :, c] * (1.0 - m) + col[c] * m


def add_glow(buf: np.ndarray, cx: float, cy: float, sigma: float, col: Tuple[float, float, float], strength: float = 1.0):
    d2 = (SXX - cx) ** 2 + (SYY - cy) ** 2
    g = np.exp(-d2 / (2.0 * sigma * sigma)) * strength
    for c in range(3):
        buf[:, :, c] += g * col[c]


def draw_volumetric_cloud(
    buf: np.ndarray,
    cx: float,
    cy: float,
    scale: float,
    top_col: Tuple[float, float, float],
    bot_col: Tuple[float, float, float],
    rim_col: Tuple[float, float, float],
    under_glow: Tuple[float, float, float] = None,
    under_strength: float = 0.0,
):
    """Render a soft, 3D-shaded sculpted OLED cloud using smooth union SDF."""
    puffs = [
        (-34.0,  10.0, 22.0),
        (-12.0,  -8.0, 30.0),
        ( 16.0,  -4.0, 26.0),
        ( 35.0,  11.0, 21.0),
        (  0.0,  13.0, 24.0),
    ]
    # Smooth min (polynomial smin) across puff circles + flat bottom capsule
    k = 10.0 * scale
    sdf = np.full((SH, SW), 999.0, dtype=np.float32)
    for px, py, pr in puffs:
        d = np.sqrt((SXX - (cx + px * scale)) ** 2 + (SYY - (cy + py * scale)) ** 2) - pr * scale
        h = np.clip(0.5 + 0.5 * (sdf - d) / k, 0.0, 1.0)
        sdf = sdf * (1.0 - h) + d * h - k * h * (1.0 - h)

    # Flatten bottom nicely
    bot_y = cy + 29.0 * scale
    d_bot = SYY - bot_y
    h = np.clip(0.5 + 0.5 * (d_bot - sdf) / (6.0 * scale), 0.0, 1.0)
    sdf = np.maximum(sdf, d_bot - 4.0 * scale)

    # Soft ambient halo outside cloud
    outer_glow = np.exp(-((np.maximum(0.0, sdf) / (10.0 * scale)) ** 2)) * 0.25
    for c in range(3):
        buf[:, :, c] += outer_glow * rim_col[c]

    mask = np.clip((1.5 - sdf) / 3.0, 0.0, 1.0)
    # Vertical shading + top-left specular highlight
    yn = np.clip((SYY - (cy - 34.0 * scale)) / (64.0 * scale), 0.0, 1.0)
    rim = np.exp(-(((sdf + 3.0) / 4.5) ** 2)) * np.clip(1.0 - yn * 1.15, 0.0, 1.0) * 0.85
    # Inner dome volumetric lighting
    dome = np.clip(-sdf / (26.0 * scale), 0.0, 1.0)

    cr = top_col[0] * (1.0 - yn) + bot_col[0] * yn + rim * rim_col[0] + dome * 18.0
    cg = top_col[1] * (1.0 - yn) + bot_col[1] * yn + rim * rim_col[1] + dome * 22.0
    cb = top_col[2] * (1.0 - yn) + bot_col[2] * yn + rim * rim_col[2] + dome * 28.0

    if under_glow is not None and under_strength > 0.01:
        ug = np.clip((yn - 0.45) / 0.55, 0.0, 1.0) * under_strength
        cr += ug * under_glow[0]
        cg += ug * under_glow[1]
        cb += ug * under_glow[2]

    buf[:, :, 0] = buf[:, :, 0] * (1.0 - mask) + cr * mask
    buf[:, :, 1] = buf[:, :, 1] * (1.0 - mask) + cg * mask
    buf[:, :, 2] = buf[:, :, 2] * (1.0 - mask) + cb * mask


def draw_segment(
    buf: np.ndarray,
    x0: float, y0: float, x1: float, y1: float,
    width: float, glow_w: float,
    col: Tuple[float, float, float],
    alpha: float = 1.0,
):
    vx, vy = x1 - x0, y1 - y0
    l2 = max(1e-5, vx * vx + vy * vy)
    t = np.clip(((SXX - x0) * vx + (SYY - y0) * vy) / l2, 0.0, 1.0)
    px = x0 + t * vx
    py = y0 + t * vy
    d = np.sqrt((SXX - px) ** 2 + (SYY - py) ** 2)
    core = np.clip((width - d) / 1.8, 0.0, 1.0)
    halo = np.exp(-((d / max(glow_w, 1.0)) ** 2)) * 0.55
    w = (core + halo) * alpha
    for c in range(3):
        buf[:, :, c] += w * col[c]


def draw_star4(buf: np.ndarray, cx: float, cy: float, r: float, col: Tuple[float, float, float], alpha: float):
    if alpha <= 0.02:
        return
    dx = np.abs(SXX - cx)
    dy = np.abs(SYY - cy)
    # 4-point diamond star sparkle
    h_ray = np.exp(-((dy / (1.3)) ** 2)) * np.exp(-((dx / max(r, 1.0)) ** 2))
    v_ray = np.exp(-((dx / (1.3)) ** 2)) * np.exp(-((dy / max(r, 1.0)) ** 2))
    core = np.exp(-((dx * dx + dy * dy) / ((r * 0.28) ** 2)))
    w = np.clip(h_ray + v_ray + core * 1.2, 0.0, 1.5) * alpha
    for c in range(3):
        buf[:, :, c] += w * col[c]


def apply_lens_vignette(buf: np.ndarray):
    """Keep outer corners smoothly blended into WX_BG so no rectangle edge ever shows inside the circular eye."""
    cx, cy = SW * 0.5, SH * 0.5 + 16.0
    dx = (SXX - cx) / (SW * 0.54)
    dy = (SYY - cy) / (SH * 0.62)
    r = np.sqrt(dx * dx + dy * dy)
    m = np.clip((1.06 - r) / 0.16, 0.0, 1.0)
    for c in range(3):
        buf[:, :, c] = WX_BG[c] + (buf[:, :, c] - WX_BG[c]) * m


def render_wx_sun(f: int) -> Image.Image:
    t = f / float(WX_FRAMES)
    th = 2.0 * math.pi * t
    buf = new_wx_canvas()
    cx, cy = SW * 0.5, SH * 0.52

    # Volumetric golden atmospheric bloom
    pulse = 1.0 + 0.08 * math.sin(th)
    add_glow(buf, cx, cy, 48.0 * pulse, (255.0, 145.0, 28.0), 0.34)
    add_glow(buf, cx, cy, 28.0 * pulse, (255.0, 200.0, 68.0), 0.55)

    # 12 rotating golden-amber sunbeams (60 deg symmetry -> seamless in 6 frames!)
    dx = SXX - cx
    dy = SYY - cy
    dist = np.sqrt(dx * dx + dy * dy)
    ang = np.arctan2(dy, dx)

    rot = th / 6.0  # 1/6 turn = 60 deg (exact 6-fold symmetry!)
    ray_pat = np.maximum(0.0, np.cos(6.0 * (ang - rot))) ** 5
    ray_pat2 = np.maximum(0.0, np.cos(6.0 * (ang - rot + math.pi / 6.0))) ** 7 * 0.65
    radial_env = np.clip((dist - 24.0) / 10.0, 0.0, 1.0) * np.exp(-((np.maximum(0.0, dist - 34.0) / 24.0) ** 2))
    rays = (ray_pat + ray_pat2) * radial_env
    buf[:, :, 0] += rays * 255.0
    buf[:, :, 1] += rays * 190.0
    buf[:, :, 2] += rays * 55.0

    # Outer luminous solar ring
    d_ring = np.abs(dist - (36.0 + 2.5 * math.sin(th)))
    ring_w = np.exp(-((d_ring / 2.2) ** 2)) * 0.35
    buf[:, :, 0] += ring_w * 255.0
    buf[:, :, 1] += ring_w * 220.0
    buf[:, :, 2] += ring_w * 110.0

    # 3D shaded solar orb (bright warm white-gold center -> rich amber rim)
    r_sun = 28.0 + 1.0 * math.sin(th)
    sun_m = np.clip((r_sun + 1.5 - dist) / 3.0, 0.0, 1.0)
    # Off-center highlight for 3D spherical feel
    hl = np.exp(-(((SXX - (cx - 8.0)) ** 2 + (SYY - (cy - 9.0)) ** 2) / (18.0 ** 2)))
    sr = 255.0
    sg = 158.0 + 92.0 * hl
    sb = 34.0 + 150.0 * hl
    buf[:, :, 0] = buf[:, :, 0] * (1.0 - sun_m) + sr * sun_m
    buf[:, :, 1] = buf[:, :, 1] * (1.0 - sun_m) + sg * sun_m
    buf[:, :, 2] = buf[:, :, 2] * (1.0 - sun_m) + sb * sun_m

    # Floating warm sun sparkles
    for k in range(4):
        a = th + k * math.pi * 0.5 + 0.4
        sx = cx + math.cos(a) * (46.0 + 4.0 * math.sin(th + k))
        sy = cy + math.sin(a) * (42.0 + 4.0 * math.cos(th + k))
        tw = 0.45 + 0.55 * (0.5 + 0.5 * math.sin(th + k * 1.7))
        draw_star4(buf, sx, sy, 6.5, (255.0, 235.0, 150.0), tw)

    apply_lens_vignette(buf)
    return Image.fromarray(np.clip(buf, 0, 255).astype(np.uint8)).resize((WX_W, WX_H), Image.Resampling.LANCZOS)


def render_wx_night(f: int) -> Image.Image:
    t = f / float(WX_FRAMES)
    th = 2.0 * math.pi * t
    buf = new_wx_canvas()
    cx, cy = SW * 0.48, SH * 0.54

    # Deep indigo-cyan celestial nebula glow
    add_glow(buf, cx + 6.0, cy, 52.0, (46.0, 92.0, 215.0), 0.36)
    add_glow(buf, cx - 6.0, cy, 32.0, (130.0, 200.0, 255.0), 0.32)

    # Sculpted luminous crescent moon (gentle breathing tilt)
    bob_y = 2.8 * math.sin(th)
    mcx, mcy = cx - 4.0, cy + bob_y
    r_moon = 36.0
    d1 = np.sqrt((SXX - mcx) ** 2 + (SYY - mcy) ** 2)
    # Cutout circle shifted up-right
    d2 = np.sqrt((SXX - (mcx + 18.0)) ** 2 + (SYY - (mcy - 10.0)) ** 2)
    m_outer = np.clip((r_moon + 1.5 - d1) / 3.0, 0.0, 1.0)
    m_cut = np.clip((d2 - (r_moon * 0.86) + 1.5) / 3.0, 0.0, 1.0)
    crescent = m_outer * m_cut

    # Subtle silver-gold volumetric moon shading + micro craters
    shade = np.clip(1.0 - ((SXX - (mcx - 16.0)) ** 2 + (SYY - (mcy - 6.0)) ** 2) / (56.0 ** 2), 0.25, 1.0)
    crater = (
        np.exp(-(((SXX - (mcx - 16.0)) ** 2 + (SYY - (mcy + 10.0)) ** 2) / 36.0)) * 0.14
        + np.exp(-(((SXX - (mcx - 22.0)) ** 2 + (SYY - (mcy - 8.0)) ** 2) / 20.0)) * 0.12
    )
    mr = (225.0 + 30.0 * shade) * (1.0 - crater)
    mg = (232.0 + 23.0 * shade) * (1.0 - crater)
    mb = (175.0 + 75.0 * shade) * (1.0 - crater * 0.6)

    # Crisp rim glow along crescent
    add_glow(buf, mcx - 10.0, mcy + 4.0, 22.0, (255.0, 232.0, 160.0), 0.22 + 0.06 * math.sin(th))
    buf[:, :, 0] = buf[:, :, 0] * (1.0 - crescent) + mr * crescent
    buf[:, :, 1] = buf[:, :, 1] * (1.0 - crescent) + mg * crescent
    buf[:, :, 2] = buf[:, :, 2] * (1.0 - crescent) + mb * crescent

    # Twinkling 4-point diamond stars
    stars = [
        (cx + 38.0, cy - 32.0, 11.0, 0.0, (255.0, 240.0, 175.0)),
        (cx + 48.0, cy +  4.0,  8.0, 2.1, (140.0, 230.0, 255.0)),
        (cx + 16.0, cy - 42.0,  7.0, 4.2, (210.0, 238.0, 255.0)),
        (cx + 34.0, cy + 32.0,  9.0, 1.1, (255.0, 225.0, 140.0)),
        (cx - 48.0, cy - 30.0,  6.5, 3.2, (160.0, 220.0, 255.0)),
        (cx - 44.0, cy + 36.0,  6.0, 5.0, (220.0, 240.0, 255.0)),
    ]
    for sx, sy, sr, ph, sc in stars:
        tw = 0.35 + 0.65 * (0.5 + 0.5 * math.sin(th + ph))
        draw_star4(buf, sx, sy, sr * (0.8 + 0.3 * tw), sc, tw)

    apply_lens_vignette(buf)
    return Image.fromarray(np.clip(buf, 0, 255).astype(np.uint8)).resize((WX_W, WX_H), Image.Resampling.LANCZOS)


def render_wx_cloud(f: int) -> Image.Image:
    t = f / float(WX_FRAMES)
    th = 2.0 * math.pi * t
    buf = new_wx_canvas()

    # Soft peeking sun glow behind cloud (warm luxury contrast!)
    sun_x = SW * 0.64 + 3.0 * math.cos(th)
    sun_y = SH * 0.34 + 2.0 * math.sin(th)
    add_glow(buf, sun_x, sun_y, 34.0, (255.0, 178.0, 58.0), 0.45)
    add_disc(buf, sun_x, sun_y, 19.0, (255.0, 206.0, 88.0), aa=3.0, alpha=0.95)
    add_disc(buf, sun_x - 4.0, sun_y - 4.0, 10.0, (255.0, 242.0, 185.0), aa=5.0, alpha=0.65)

    # Back drifting dark-cyan cloud layer
    draw_volumetric_cloud(
        buf, SW * 0.58 - 6.0 * math.sin(th), SH * 0.48, 0.82,
        top_col=(115.0, 165.0, 215.0),
        bot_col=(42.0, 74.0, 120.0),
        rim_col=(160.0, 225.0, 255.0),
    )

    # Hero foreground sculpted silver-cyan cloud gently gliding
    draw_volumetric_cloud(
        buf, SW * 0.46 + 7.0 * math.sin(th), SH * 0.58 + 2.0 * math.cos(th), 1.15,
        top_col=(232.0, 245.0, 255.0),
        bot_col=(88.0, 134.0, 184.0),
        rim_col=(150.0, 232.0, 255.0),
    )

    apply_lens_vignette(buf)
    return Image.fromarray(np.clip(buf, 0, 255).astype(np.uint8)).resize((WX_W, WX_H), Image.Resampling.LANCZOS)


def render_wx_rain(f: int) -> Image.Image:
    t = f / float(WX_FRAMES)
    th = 2.0 * math.pi * t
    buf = new_wx_canvas()

    # Cool electric-sapphire ambient rain mist
    add_glow(buf, SW * 0.5, SH * 0.55, 58.0, (22.0, 120.0, 215.0), 0.35)

    # Seamless falling glowing diagonal raindrop streaks (behind/below cloud)
    drops = [
        (56.0,  0.00, 18.0),
        (80.0,  0.33, 21.0),
        (104.0, 0.66, 19.0),
        (128.0, 0.16, 22.0),
        (152.0, 0.50, 18.0),
        (68.0,  0.50, 16.0),
        (92.0,  0.83, 17.0),
        (116.0, 0.33, 18.0),
        (140.0, 0.83, 16.0),
    ]
    y_top, y_bot = 74.0, 146.0
    span = y_bot - y_top
    for bx, ph, length in drops:
        u = (t + ph) % 1.0
        y1 = y_top + u * span
        y0 = y1 - length
        x1 = bx - u * 16.0
        x0 = x1 + length * 0.28
        fade = math.sin(u * math.pi)
        draw_segment(buf, x0, y0, x1, y1, width=2.4, glow_w=5.5, col=(72.0, 225.0, 255.0), alpha=0.95 * fade)

    # Subtle glowing puddle ripple ellipses at bottom
    for rx, ph in [(72.0, 0.1), (108.0, 0.5), (142.0, 0.8)]:
        u = (t + ph) % 1.0
        rad_x = 4.0 + u * 13.0
        rad_y = 1.6 + u * 3.8
        d = np.abs(np.sqrt(((SXX - rx) / rad_x) ** 2 + ((SYY - 142.0) / rad_y) ** 2) - 1.0)
        w = np.exp(-((d / 0.25) ** 2)) * (1.0 - u) * 0.55
        buf[:, :, 0] += w * 80.0
        buf[:, :, 1] += w * 230.0
        buf[:, :, 2] += w * 255.0

    # Moody sculpted rain cloud
    draw_volumetric_cloud(
        buf, SW * 0.5 + 3.0 * math.sin(th), SH * 0.38, 1.12,
        top_col=(150.0, 192.0, 232.0),
        bot_col=(44.0, 74.0, 118.0),
        rim_col=(90.0, 210.0, 255.0),
        under_glow=(45.0, 185.0, 255.0),
        under_strength=0.30,
    )

    apply_lens_vignette(buf)
    return Image.fromarray(np.clip(buf, 0, 255).astype(np.uint8)).resize((WX_W, WX_H), Image.Resampling.LANCZOS)


def render_wx_storm(f: int) -> Image.Image:
    t = f / float(WX_FRAMES)
    th = 2.0 * math.pi * t
    buf = new_wx_canvas()

    # Lightning flash peaks sharply on frame 2 & 3 (dramatic OLED strike!)
    flash = {0: 0.08, 1: 0.22, 2: 1.00, 3: 0.72, 4: 0.15, 5: 0.05}[f]

    # Deep violet-indigo storm ambiance + golden lightning bloom
    add_glow(buf, SW * 0.5, SH * 0.50, 62.0, (78.0, 56.0, 175.0), 0.35 + 0.25 * flash)
    if flash > 0.2:
        add_glow(buf, SW * 0.50, SH * 0.64, 46.0, (255.0, 200.0, 64.0), 0.45 * flash)

    # Slanted storm rain streaks
    for bx, ph in [(54.0, 0.0), (76.0, 0.5), (132.0, 0.25), (154.0, 0.75)]:
        u = (t + ph) % 1.0
        y1 = 80.0 + u * 66.0
        y0 = y1 - 18.0
        x1 = bx - u * 18.0
        x0 = x1 + 6.0
        draw_segment(buf, x0, y0, x1, y1, width=2.0, glow_w=4.5, col=(125.0, 205.0, 255.0), alpha=0.65 * math.sin(u * math.pi))

    # Electric golden-white forked lightning bolt (razor-sharp zigzag + warm bloom)
    bolt_pts = [(106.0, 68.0), (88.0, 100.0), (110.0, 102.0), (92.0, 142.0)]
    if flash > 0.12:
        for (x0, y0), (x1, y1) in zip(bolt_pts[:-1], bolt_pts[1:]):
            draw_segment(buf, x0, y0, x1, y1, width=2.8 * (0.75 + 0.25 * flash), glow_w=7.0, col=(255.0, 188.0, 32.0), alpha=flash * 0.9)
            draw_segment(buf, x0, y0, x1, y1, width=1.6, glow_w=2.4, col=(255.0, 252.0, 232.0), alpha=flash)
        # Crisp secondary fork
        draw_segment(buf, 104.0, 114.0, 120.0, 130.0, width=1.6, glow_w=4.5, col=(255.0, 205.0, 62.0), alpha=flash * 0.85)

    # Dramatic dark storm cloud lit from underneath by the bolt!
    draw_volumetric_cloud(
        buf, SW * 0.5 + 2.0 * math.sin(th), SH * 0.36, 1.15,
        top_col=(118.0 + 35.0 * flash, 128.0 + 30.0 * flash, 178.0 + 25.0 * flash),
        bot_col=(36.0, 40.0, 78.0),
        rim_col=(165.0, 185.0, 255.0),
        under_glow=(255.0, 205.0, 78.0),
        under_strength=0.95 * flash,
    )

    apply_lens_vignette(buf)
    return Image.fromarray(np.clip(buf, 0, 255).astype(np.uint8)).resize((WX_W, WX_H), Image.Resampling.LANCZOS)


def draw_snowflake(buf: np.ndarray, cx: float, cy: float, r: float, rot: float, alpha: float):
    if alpha <= 0.02:
        return
    dx = SXX - cx
    dy = SYY - cy
    dist = np.sqrt(dx * dx + dy * dy)
    ang = np.arctan2(dy, dx) - rot
    # 6 crystalline arms
    arm = np.clip(1.0 - np.abs(np.sin(3.0 * ang)) / 0.24, 0.0, 1.0)
    radial = np.clip((r - dist) / 2.2, 0.0, 1.0)
    core = np.exp(-((dist / (r * 0.35)) ** 2))
    w = np.clip(arm * radial + core * 0.9, 0.0, 1.2) * alpha
    buf[:, :, 0] += w * 215.0
    buf[:, :, 1] += w * 244.0
    buf[:, :, 2] += w * 255.0


def render_wx_snow(f: int) -> Image.Image:
    t = f / float(WX_FRAMES)
    th = 2.0 * math.pi * t
    buf = new_wx_canvas()

    # Arctic glacial ice-blue aura
    add_glow(buf, SW * 0.5, SH * 0.54, 58.0, (70.0, 185.0, 255.0), 0.32)

    # Gently swirling falling crystal snowflakes + soft bokeh dots
    flakes = [
        (56.0,  0.00, 13.5,  1.0),
        (96.0,  0.33, 15.0, -1.0),
        (138.0, 0.66, 13.5,  1.0),
        (76.0,  0.66, 10.5, -1.0),
        (118.0, 0.16, 11.5,  1.0),
        (152.0, 0.50, 10.5, -1.0),
    ]
    for bx, ph, r, sgn in flakes:
        u = (t + ph) % 1.0
        y = 74.0 + u * 72.0
        x = bx + math.sin(2.0 * math.pi * u + ph * 6.0) * 7.0 * sgn
        fade = 0.25 + 0.75 * math.sin(u * math.pi)
        draw_snowflake(buf, x, y, r, rot=u * math.pi / 3.0 * sgn, alpha=1.15 * fade)

    # Frosty ice-white sculpted snow cloud
    draw_volumetric_cloud(
        buf, SW * 0.5 + 3.0 * math.sin(th), SH * 0.36, 1.12,
        top_col=(235.0, 248.0, 255.0),
        bot_col=(118.0, 174.0, 222.0),
        rim_col=(180.0, 242.0, 255.0),
        under_glow=(125.0, 225.0, 255.0),
        under_strength=0.25,
    )

    apply_lens_vignette(buf)
    return Image.fromarray(np.clip(buf, 0, 255).astype(np.uint8)).resize((WX_W, WX_H), Image.Resampling.LANCZOS)


WX_RENDERERS = {
    "SUN": render_wx_sun,
    "NIGHT": render_wx_night,
    "CLOUD": render_wx_cloud,
    "RAIN": render_wx_rain,
    "STORM": render_wx_storm,
    "SNOW": render_wx_snow,
}


def rgb888_to_rgb565(r: int, g: int, b: int) -> int:
    return ((r & 0xF8) << 8) | ((g & 0xFC) << 3) | (b >> 3)


def rgb565_to_rgb888(c: int) -> Tuple[int, int, int]:
    r = ((c >> 11) & 0x1F) * 255 // 31
    g = ((c >> 5) & 0x3F) * 255 // 63
    b = (c & 0x1F) * 255 // 31
    return (r, g, b)


def quantize_weather_set(frames: List[Image.Image]) -> Tuple[List[int], List[bytes], List[Image.Image]]:
    """
    Quantize all 6 frames of one weather condition into a single shared 256-color RGB565 palette.
    Returns (palette_rgb565[256], indexed_frames[6], exact_lcd_preview_frames[6]).
    """
    strip = Image.new("RGB", (WX_W * len(frames), WX_H))
    for i, im in enumerate(frames):
        strip.paste(im, (i * WX_W, 0))

    q_strip = strip.quantize(colors=256, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.FLOYDSTEINBERG)
    raw_pal = q_strip.getpalette()[: 256 * 3]
    pal565: List[int] = []
    pal888_from_565: List[Tuple[int, int, int]] = []
    for k in range(256):
        r, g, b = raw_pal[k * 3], raw_pal[k * 3 + 1], raw_pal[k * 3 + 2]
        c565 = rgb888_to_rgb565(r, g, b)
        pal565.append(c565)
        pal888_from_565.append(rgb565_to_rgb888(c565))

    pal_lut = np.array(pal888_from_565, dtype=np.uint8)
    idx_frames: List[bytes] = []
    lcd_frames: List[Image.Image] = []
    arr = np.array(q_strip, dtype=np.uint8)
    for i in range(len(frames)):
        sub = arr[:, i * WX_W : (i + 1) * WX_W]
        idx_frames.append(sub.tobytes())
        rgb_img = Image.fromarray(pal_lut[sub])
        lcd_frames.append(rgb_img)

    return pal565, idx_frames, lcd_frames

def export_weather_header(quantized: Dict[str, Tuple[List[int], List[bytes], List[Image.Image]]]):
    lines = [
        "#pragma once",
        "// Auto-generated by build_talk_and_weather_fx.py",
        "// 6 movie-grade OLED weather animations x 6 seamless frames (104x78, 8-bit 256-color RGB565 LUT)",
        "// Stored 100% in Flash .rodata (0B DRAM, 0B PSRAM). Blit cost <0.3ms per frame!",
        "#include <cstdint>",
        "",
        f"static constexpr int kWxCount  = {len(WX_ORDER)};",
        f"static constexpr int kWxFrames = {WX_FRAMES};",
        f"static constexpr int kWxWidth  = {WX_W};",
        f"static constexpr int kWxHeight = {WX_H};",
        "",
        "enum TomWxType : uint8_t {",
        "    kWxSun   = 0,",
        "    kWxNight = 1,",
        "    kWxCloud = 2,",
        "    kWxRain  = 3,",
        "    kWxStorm = 4,",
        "    kWxSnow  = 5,",
        "};",
        "",
    ]
    total_bytes = 0
    for key in WX_ORDER:
        pal565, idx_frames, _ = quantized[key]
        lines.append(f"static const uint16_t kWxPal_{key}[256] = {{")
        for off in range(0, 256, 16):
            lines.append("    " + ", ".join(f"0x{c:04X}" for c in pal565[off : off + 16]) + ",")
        lines.append("};")
        total_bytes += 512

        for fi, raw in enumerate(idx_frames):
            lines.append(f"static const uint8_t kWxPix_{key}_{fi}[{len(raw)}] = {{")
            for off in range(0, len(raw), 24):
                lines.append("    " + ", ".join(f"0x{b:02X}" for b in raw[off : off + 24]) + ",")
            lines.append("};")
            total_bytes += len(raw)
        lines.append("")

    lines.append("static const uint16_t* const kWxPalettes[kWxCount] = {")
    lines.append("    " + ", ".join(f"kWxPal_{k}" for k in WX_ORDER))
    lines.append("};")
    lines.append("static const uint8_t* const kWxPixels[kWxCount][kWxFrames] = {")
    for k in WX_ORDER:
        lines.append("    { " + ", ".join(f"kWxPix_{k}_{fi}" for fi in range(WX_FRAMES)) + " },")
    lines.append("};")
    lines.append("")

    OUT_HDR.write_text("\n".join(lines), encoding="ascii")
    print(f"Wrote {OUT_HDR} ({total_bytes:,}B = {total_bytes/1024:.1f} KB Flash .rodata, 0B DRAM/PSRAM)")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--export", action="store_true", help="Replace the generated firmware header")
    args = parser.parse_args()
    PREVIEW_DIR.mkdir(parents=True, exist_ok=True)
    quantized = {}
    for key in WX_ORDER:
        frames = [WX_RENDERERS[key](i) for i in range(WX_FRAMES)]
        quantized[key] = quantize_weather_set(frames)
        preview = quantized[key][2]
        preview[0].save(PREVIEW_DIR / (key + ".gif"), save_all=True,
                        append_images=preview[1:], duration=180, loop=0)
    if args.export:
        export_weather_header(quantized)


if __name__ == "__main__":
    main()
