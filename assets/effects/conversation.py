"""Startup, shutdown, thinking, speech and two synchronized ear movement tracks."""

import math
from typing import List, Tuple

import numpy as np
from PIL import Image

from savi import save_savi


W, H = 256, 128
EYE_CENTERS = [(64.0, 64.0), (192.0, 64.0)]

# Precompute coordinate grids for fast, crisp vectorized AA rendering
YY, XX = np.mgrid[0:H, 0:W].astype(np.float32)


def smoothstep(edge0: float, edge1: float, x: float) -> float:
    if edge1 == edge0:
        return 1.0 if x >= edge1 else 0.0
    t = max(0.0, min(1.0, (x - edge0) / (edge1 - edge0)))
    return t * t * (3.0 - 2.0 * t)


def ease_out_cubic(t: float) -> float:
    t = max(0.0, min(1.0, t))
    return 1.0 - (1.0 - t) ** 3


def ease_in_out_cubic(t: float) -> float:
    t = max(0.0, min(1.0, t))
    return 4 * t * t * t if t < 0.5 else 1 - ((-2 * t + 2) ** 3) / 2


def lerp_rgb(c1: Tuple[float, float, float], c2: Tuple[float, float, float], t: float) -> Tuple[float, float, float]:
    t = max(0.0, min(1.0, t))
    return (
        c1[0] + (c2[0] - c1[0]) * t,
        c1[1] + (c2[1] - c1[1]) * t,
        c1[2] + (c2[2] - c1[2]) * t,
    )


def add_glow_ring(
    buf: np.ndarray,
    cx: float,
    cy: float,
    r: float,
    thickness: float,
    glow: float,
    color: Tuple[float, float, float],
    angle_mask: np.ndarray = None,
    alpha: float = 1.0,
):
    if alpha <= 0.001 or r <= 0.5:
        return
    dx = XX - cx
    dy = YY - cy
    dist = np.sqrt(dx * dx + dy * dy)
    d = np.abs(dist - r)
    core = np.clip(1.0 - np.maximum(0.0, d - thickness * 0.5) / 1.2, 0.0, 1.0)
    halo = np.exp(-((d / max(glow, 0.5)) ** 2)) * 0.55
    w = (core + halo) * alpha
    if angle_mask is not None:
        w = w * angle_mask
    # Restrict to own eye half (left 0..127 or right 128..255)
    x0 = 0 if cx < 128 else 128
    x1 = x0 + 128
    sub = w[:, x0:x1, None]
    buf[:, x0:x1, 0] += sub[:, :, 0] * color[0]
    buf[:, x0:x1, 1] += sub[:, :, 0] * color[1]
    buf[:, x0:x1, 2] += sub[:, :, 0] * color[2]


def draw_cyber_iris(
    buf: np.ndarray,
    cx: float,
    cy: float,
    gaze_x: float,
    gaze_y: float,
    iris_r: float,
    pupil_rx: float,
    pupil_ry: float,
    ring_rot: float,
    inner_rot: float,
    cyan_mix: float,  # 1.0 = cyber ice-cyan, 0.0 = warm amber-gold
    intensity: float,
    scan_flare: float = 0.0,
    ticks_alpha: float = 1.0,
):
    """Render one luxury cyber-optical eye into float32 RGB buffer [0..255+]."""
    if intensity <= 0.002 or iris_r <= 1.0:
        return
    x0 = 0 if cx < 128 else 128
    x1 = x0 + 128
    xx = XX[:, x0:x1]
    yy = YY[:, x0:x1]

    icx = cx + gaze_x
    icy = cy + gaze_y
    dx = xx - icx
    dy = yy - icy
    dist = np.sqrt(dx * dx + dy * dy)
    ang = np.arctan2(dy, dx)

    # Color palette: Obsidian + Electric Ice-Cyan + Luxury Amber-Gold
    c_cyan = (38.0, 228.0, 255.0)
    c_deep_cyan = (10.0, 92.0, 145.0)
    c_gold = (255.0, 186.0, 56.0)
    c_deep_gold = (165.0, 74.0, 14.0)

    c_outer = lerp_rgb(c_deep_gold, c_deep_cyan, cyan_mix)
    c_mid = lerp_rgb(c_gold, c_cyan, cyan_mix)
    c_core_ring = lerp_rgb((255.0, 224.0, 130.0), (140.0, 245.0, 255.0), cyan_mix)

    # 1) Subtle obsidian-blue ambient radial backdrop inside bezel (R <= 58)
    dx0 = xx - cx
    dy0 = yy - cy
    d0 = np.sqrt(dx0 * dx0 + dy0 * dy0)
    bg_glow = np.exp(-((d0 / 48.0) ** 2)) * 0.16 * intensity
    buf[:, x0:x1, 0] += bg_glow * c_outer[0]
    buf[:, x0:x1, 1] += bg_glow * c_outer[1]
    buf[:, x0:x1, 2] += bg_glow * c_outer[2]

    # 2) Outer precision HUD bezel ring (R=56) with 12 micro-ticks + 4 cardinal arcs
    d_bezel = np.abs(d0 - 55.0)
    a0 = np.arctan2(dy0, dx0)
    arc_gap = ((np.sin(4.0 * (a0 + ring_rot * 0.5)) > -0.35).astype(np.float32))
    bezel_w = (np.clip(1.0 - d_bezel / 1.4, 0.0, 1.0) * 0.65 + np.exp(-((d_bezel / 3.8) ** 2)) * 0.25) * arc_gap * ticks_alpha * intensity
    buf[:, x0:x1, 0] += bezel_w * c_mid[0] * 0.7
    buf[:, x0:x1, 1] += bezel_w * c_mid[1] * 0.7
    buf[:, x0:x1, 2] += bezel_w * c_mid[2] * 0.7

    # 12 radial tick marks between R=49..53
    tick_ang = np.abs(np.sin(6.0 * (a0 - ring_rot)))
    tick_m = np.clip(1.0 - tick_ang / 0.12, 0.0, 1.0) * ((d0 >= 49.0) & (d0 <= 53.5)).astype(np.float32) * 0.75 * ticks_alpha * intensity
    buf[:, x0:x1, 0] += tick_m * c_core_ring[0]
    buf[:, x0:x1, 1] += tick_m * c_core_ring[1]
    buf[:, x0:x1, 2] += tick_m * c_core_ring[2]

    # 3) Main Cyber-Optical Iris disc (radial fiber texture + volumetric gradient)
    iris_mask = np.clip((iris_r + 1.0 - dist) / 2.0, 0.0, 1.0)
    norm_r = np.clip(dist / max(iris_r, 1.0), 0.0, 1.0)

    # Radial fiber striation (subtle high-tech turbine / iris fibers)
    fibers = 0.78 + 0.22 * (
        0.55 * np.sin(24.0 * ang + inner_rot * 2.0 + norm_r * 3.5)
        + 0.45 * np.cos(12.0 * ang - inner_rot * 1.5)
    )
    # Limbal dark ring on outer edge + glowing inner gold/cyan collar
    limbal = np.clip(1.0 - np.maximum(0.0, norm_r - 0.78) / 0.24, 0.22, 1.0)
    inner_glow = np.exp(-(((norm_r - 0.54) / 0.24) ** 2))
    rim_bright = np.exp(-(((norm_r - 0.94) / 0.06) ** 2)) * 0.9

    # Blend deep outer iris -> mid iris -> warm gold inner ring (gives luxury dual-tone!)
    gold_collar = np.exp(-(((norm_r - 0.42) / 0.16) ** 2)) * 0.75
    col_r = (c_outer[0] * (1.0 - inner_glow) + c_mid[0] * inner_glow) * fibers * limbal + c_gold[0] * gold_collar + c_core_ring[0] * rim_bright
    col_g = (c_outer[1] * (1.0 - inner_glow) + c_mid[1] * inner_glow) * fibers * limbal + c_gold[1] * gold_collar + c_core_ring[1] * rim_bright
    col_b = (c_outer[2] * (1.0 - inner_glow) + c_mid[2] * inner_glow) * fibers * limbal + c_gold[2] * gold_collar + c_core_ring[2] * rim_bright

    # Optional diagonal lens flare sweep (used in Boot ignition!)
    if scan_flare > 0.01:
        # Sweeping highlight line across iris
        sweep_pos = (scan_flare * 2.4 - 1.2) * iris_r
        d_line = np.abs((dx * 0.75 + dy * 0.66) - sweep_pos)
        flare = np.exp(-((d_line / 6.5) ** 2)) * 1.15 * np.sin(min(1.0, scan_flare) * math.pi)
        col_r += flare * 255.0
        col_g += flare * 248.0
        col_b += flare * 230.0

    buf[:, x0:x1, 0] += col_r * iris_mask * intensity
    buf[:, x0:x1, 1] += col_g * iris_mask * intensity
    buf[:, x0:x1, 2] += col_b * iris_mask * intensity

    # 4) Inner rotating HUD segmented aperture ring (at 0.72 * iris_r)
    r_seg = iris_r * 0.72
    d_seg = np.abs(dist - r_seg)
    seg_m = (np.sin(3.0 * (ang + inner_rot)) > 0.15).astype(np.float32)
    seg_w = np.clip(1.0 - d_seg / 1.2, 0.0, 1.0) * seg_m * 0.85 * intensity
    buf[:, x0:x1, 0] += seg_w * c_core_ring[0]
    buf[:, x0:x1, 1] += seg_w * c_core_ring[1]
    buf[:, x0:x1, 2] += seg_w * c_core_ring[2]

    # 5) Deep obsidian vertical cyber-cat slit pupil with glowing micro-rim
    prx = max(2.2, pupil_rx)
    pry = max(2.2, pupil_ry)
    pe = np.sqrt((dx / prx) ** 2 + (dy / pry) ** 2)
    pupil_cut = np.clip((pe - 0.92) / 0.14, 0.0, 1.0)  # 0 inside pupil, 1 outside
    buf[:, x0:x1, 0] *= pupil_cut
    buf[:, x0:x1, 1] *= pupil_cut
    buf[:, x0:x1, 2] *= pupil_cut

    # Thin gold/cyan edge around pupil
    p_rim = np.exp(-(((pe - 1.04) / 0.11) ** 2)) * 0.75 * intensity
    buf[:, x0:x1, 0] += p_rim * c_gold[0]
    buf[:, x0:x1, 1] += p_rim * c_gold[1]
    buf[:, x0:x1, 2] += p_rim * c_gold[2]

    # 6) Crisp twin optical specular catchlights (top-left primary + bottom-right micro bounce)
    s1 = np.exp(-(((dx + iris_r * 0.30) ** 2 + (dy + iris_r * 0.32) ** 2) / (4.4 ** 2))) * 240.0 * intensity
    s2 = np.exp(-(((dx - iris_r * 0.24) ** 2 + (dy - iris_r * 0.28) ** 2) / (2.1 ** 2))) * 155.0 * intensity
    spec = s1 + s2
    buf[:, x0:x1, 0] += spec
    buf[:, x0:x1, 1] += spec * 0.98
    buf[:, x0:x1, 2] += spec * 0.95


def apply_eyelids(buf: np.ndarray, lid_close: float, seam_glow: float = 0.0, seam_color=(255.0, 180.0, 60.0)):
    """Apply sleek curved top/bottom cyber eyelids across both eyes (0=open, 1=closed)."""
    if lid_close <= 0.002:
        return
    lid_close = min(1.0, max(0.0, lid_close))
    for cx, cy in EYE_CENTERS:
        x0 = 0 if cx < 128 else 128
        x1 = x0 + 128
        xx = XX[:, x0:x1]
        yy = YY[:, x0:x1]
        dx = (xx - cx) / 64.0
        curve = (dx * dx) * 10.0 * (1.0 - lid_close * 0.7)
        half_gap = (1.0 - lid_close) * 62.0
        top_y = cy - half_gap + curve
        bot_y = cy + half_gap - curve

        # Soft anti-aliased eyelid mask (1 = visible eye, 0 = covered by eyelid)
        open_mask = np.clip((yy - top_y) / 2.2, 0.0, 1.0) * np.clip((bot_y - yy) / 2.2, 0.0, 1.0)
        buf[:, x0:x1, 0] *= open_mask
        buf[:, x0:x1, 1] *= open_mask
        buf[:, x0:x1, 2] *= open_mask

        # Subtle metallic lid rim highlight + closing horizon ember seam
        if seam_glow > 0.01:
            d_top = np.abs(yy - top_y)
            d_bot = np.abs(yy - bot_y)
            d_edge = np.minimum(d_top, d_bot)
            horiz_env = np.clip(1.0 - (np.abs(xx - cx) / 52.0) ** 2, 0.0, 1.0)
            glow = np.exp(-((d_edge / 2.2) ** 2)) * horiz_env * seam_glow
            buf[:, x0:x1, 0] += glow * seam_color[0]
            buf[:, x0:x1, 1] += glow * seam_color[1]
            buf[:, x0:x1, 2] += glow * seam_color[2]


def buf_to_image(buf: np.ndarray) -> Image.Image:
    # Subtle vignette outside circular lens (R>62) so bezels look crisp
    arr = np.clip(buf, 0.0, 255.0).astype(np.uint8)
    return Image.fromarray(arr, mode="RGB")


def render_boot_frames() -> List[Image.Image]:
    """BOOT_FX: 36 frames @ 20fps = 1.80s — Cyber-Aperture Optical Ignition."""
    nf = 36
    frames: List[Image.Image] = []
    for i in range(nf):
        t = i / (nf - 1)  # 0.0 .. 1.0
        buf = np.zeros((H, W, 3), dtype=np.float32)

        if t < 0.22:
            # Phase 1: Hairline electric-cyan laser slit expands horizontally
            p = ease_out_cubic(t / 0.22)
            half_w = 54.0 * p
            for cx, cy in EYE_CENTERS:
                x0 = 0 if cx < 128 else 128
                x1 = x0 + 128
                xx = XX[:, x0:x1]
                yy = YY[:, x0:x1]
                dy = np.abs(yy - cy)
                dx = np.abs(xx - cx)
                hx = np.clip(1.0 - np.maximum(0.0, dx - half_w) / 4.0, 0.0, 1.0)
                line = (np.exp(-((dy / 1.6) ** 2)) * 255.0 + np.exp(-((dy / 6.0) ** 2)) * 110.0) * hx
                buf[:, x0:x1, 0] += line * 0.25
                buf[:, x0:x1, 1] += line * 0.92
                buf[:, x0:x1, 2] += line * 1.00
                # Center ignition spark
                spark = np.exp(-(((xx - cx) ** 2 + (yy - cy) ** 2) / (10.0 ** 2))) * (1.0 - p * 0.4) * 230.0
                buf[:, x0:x1, 0] += spark * 1.0
                buf[:, x0:x1, 1] += spark * 0.90
                buf[:, x0:x1, 2] += spark * 0.65
        else:
            # Phase 2 & 3: Eyelids part smoothly, mechanical iris dilates & locks in with lens flare
            p_open = ease_out_cubic(min(1.0, (t - 0.18) / 0.45))
            p_iris = ease_out_cubic(min(1.0, (t - 0.20) / 0.50))
            p_lock = smoothstep(0.65, 1.0, t)

            iris_r = 16.0 + 28.0 * p_iris
            # Pupil dilates wide on ignition then focuses crisply into cyber-cat slit
            pupil_rx = 18.0 * (1.0 - 0.45 * p_lock) * p_iris
            pupil_ry = 30.0 * p_iris
            ring_rot = (1.0 - p_open) * 1.9
            inner_rot = -(1.0 - p_iris) * 2.6 + p_lock * 0.15
            # Shift from pure electric cyan at ignition to signature cyan-gold dual tone
            cyan_mix = 0.95 - 0.30 * p_lock
            flare = smoothstep(0.42, 0.86, t) if (0.42 <= t <= 0.88) else 0.0

            for cx, cy in EYE_CENTERS:
                draw_cyber_iris(
                    buf, cx, cy, 0.0, 0.0,
                    iris_r=iris_r,
                    pupil_rx=pupil_rx,
                    pupil_ry=pupil_ry,
                    ring_rot=ring_rot,
                    inner_rot=inner_rot,
                    cyan_mix=cyan_mix,
                    intensity=0.35 + 0.65 * p_iris,
                    scan_flare=flare,
                    ticks_alpha=smoothstep(0.25, 0.60, t),
                )

            lid = max(0.0, 1.0 - p_open)
            seam = (1.0 - p_open) * 0.95
            apply_eyelids(buf, lid, seam_glow=seam, seam_color=(80.0, 235.0, 255.0))

        frames.append(buf_to_image(buf))
    return frames


def render_bye_frames() -> List[Image.Image]:
    """BYE_FX: 28 frames @ 20fps = 1.40s (<=1.5s!) — Warm Amber Eclipse Power-Down."""
    nf = 28
    frames: List[Image.Image] = []
    for i in range(nf):
        t = i / (nf - 1)
        buf = np.zeros((H, W, 3), dtype=np.float32)

        # Shift from active cyan-gold -> warm sleepy sunset amber -> soft ember off
        p_warm = smoothstep(0.0, 0.45, t)
        p_close = ease_in_out_cubic(smoothstep(0.15, 0.78, t))
        p_fade = 1.0 - smoothstep(0.76, 1.0, t)

        iris_r = 44.0 * (1.0 - 0.18 * p_close)
        pupil_rx = 10.0 + 7.0 * p_warm
        pupil_ry = 30.0 * (1.0 - 0.25 * p_close)
        cyan_mix = 0.65 * (1.0 - p_warm)  # fades to pure warm amber-gold
        intensity = (1.0 - 0.45 * p_close) * p_fade

        for cx, cy in EYE_CENTERS:
            draw_cyber_iris(
                buf, cx, cy, 0.0, 3.0 * p_close,
                iris_r=iris_r,
                pupil_rx=pupil_rx,
                pupil_ry=pupil_ry,
                ring_rot=-t * 0.9,
                inner_rot=t * 1.1,
                cyan_mix=cyan_mix,
                intensity=intensity,
                ticks_alpha=max(0.0, 1.0 - t * 1.8),
            )

        # Smooth sleek eyelids closing with warm amber horizon line that fades to pure black
        seam = math.sin(min(1.0, max(0.0, (t - 0.18) / 0.78)) * math.pi) * 0.95 * p_fade
        apply_eyelids(buf, p_close, seam_glow=seam, seam_color=(255.0, 162.0, 52.0))

        # Final ember dot before OLED pure black
        if t > 0.72 and t < 0.98:
            ep = math.sin(((t - 0.72) / 0.26) * math.pi)
            for cx, cy in EYE_CENTERS:
                x0 = 0 if cx < 128 else 128
                x1 = x0 + 128
                xx = XX[:, x0:x1]
                yy = YY[:, x0:x1]
                dot = np.exp(-(((xx - cx) ** 2) / (18.0 ** 2) + ((yy - cy) ** 2) / (2.0 ** 2))) * ep * 200.0
                buf[:, x0:x1, 0] += dot * 1.0
                buf[:, x0:x1, 1] += dot * 0.58
                buf[:, x0:x1, 2] += dot * 0.18

        frames.append(buf_to_image(buf))
    return frames


def render_think_frames() -> List[Image.Image]:
    """THINK_FX: 40 frames @ 20fps = 2.00s SEAMLESS LOOP — Neural Quantum Orbital Ring."""
    nf = 40
    frames: List[Image.Image] = []
    for i in range(nf):
        phase = (2.0 * math.pi * i) / nf  # strictly periodic 0 .. 2pi!
        buf = np.zeros((H, W, 3), dtype=np.float32)

        # Gentle analytical horizontal glance + subtle breathing
        gaze_x = 8.0 * math.sin(phase)
        gaze_y = -4.5 - 2.0 * math.cos(phase * 2.0)
        pulse = 0.88 + 0.12 * math.sin(phase * 2.0)

        for eye_idx, (cx, cy) in enumerate(EYE_CENTERS):
            x0 = 0 if cx < 128 else 128
            x1 = x0 + 128
            xx = XX[:, x0:x1]
            yy = YY[:, x0:x1]
            dx = xx - cx
            dy = yy - cy
            dist = np.sqrt(dx * dx + dy * dy)
            ang = np.arctan2(dy, dx)

            # Deep midnight radial field
            bg = np.exp(-((dist / 54.0) ** 2)) * 22.0
            buf[:, x0:x1, 0] += bg * 0.15
            buf[:, x0:x1, 1] += bg * 0.45
            buf[:, x0:x1, 2] += bg * 0.85

            # Outer comet orbital arc (electric cyan, clockwise)
            dir_s = 1.0 if eye_idx == 0 else -1.0  # mirrored binocular elegance!
            a_out = (ang - dir_s * phase) % (2.0 * math.pi)
            # Two opposite glowing comet arcs with smooth tail decay
            tail1 = np.exp(-a_out * 1.45) * (a_out < 2.5).astype(np.float32)
            a_out2 = (a_out + math.pi) % (2.0 * math.pi)
            tail2 = np.exp(-a_out2 * 1.45) * (a_out2 < 2.5).astype(np.float32)
            comet_out = np.maximum(tail1, tail2)
            d_r1 = np.abs(dist - 52.0)
            w_out = (np.clip(1.0 - d_r1 / 1.8, 0.0, 1.0) * 1.0 + np.exp(-((d_r1 / 5.0) ** 2)) * 0.45) * (0.12 + 0.95 * comet_out)
            buf[:, x0:x1, 0] += w_out * 45.0
            buf[:, x0:x1, 1] += w_out * 225.0
            buf[:, x0:x1, 2] += w_out * 255.0

            # Counter-rotating inner luxury gold dashed neural ring (R=42, 2x speed -> periodic!)
            a_in = (ang + dir_s * phase) % (2.0 * math.pi)
            dash = (np.sin(6.0 * a_in) > 0.05).astype(np.float32)
            d_r2 = np.abs(dist - 41.0)
            w_in = (np.clip(1.0 - d_r2 / 1.4, 0.0, 1.0) * 0.85 + np.exp(-((d_r2 / 3.8) ** 2)) * 0.32) * dash * pulse
            buf[:, x0:x1, 0] += w_in * 255.0
            buf[:, x0:x1, 1] += w_in * 188.0
            buf[:, x0:x1, 2] += w_in * 55.0

            # Glowing orbiting neural bead at comet head (R=52)
            for off_a in (0.0, math.pi):
                bx = cx + 52.0 * math.cos(dir_s * phase + off_a)
                by = cy + 52.0 * math.sin(dir_s * phase + off_a)
                bead = np.exp(-(((xx - bx) ** 2 + (yy - by) ** 2) / (3.4 ** 2))) * 245.0
                buf[:, x0:x1, 0] += bead * 0.85
                buf[:, x0:x1, 1] += bead * 0.98
                buf[:, x0:x1, 2] += bead * 1.00

            # Focused inner cyber iris shifting softly in analytical glance
            draw_cyber_iris(
                buf, cx, cy, gaze_x, gaze_y,
                iris_r=28.0,
                pupil_rx=7.5,
                pupil_ry=19.0,
                ring_rot=0.0,
                inner_rot=dir_s * phase,
                cyan_mix=0.78,
                intensity=0.92 * pulse,
                ticks_alpha=0.0,  # outer orbital rings replace outer bezel
            )

        frames.append(buf_to_image(buf))
    return frames


def blink_pulse(t: float, center: float, half_w: float) -> float:
    d = abs(t - center)
    if d >= half_w:
        return 0.0
    u = 1.0 - d / half_w
    # Smooth fast close & open curve
    return u * u * (3.0 - 2.0 * u)


def render_talk_frames() -> List[Image.Image]:
    """TALK_FX: 72 frames @ 20fps = 3.60s — Lively Cyber-Optical Conversational Eyes (no .mot)."""
    nf = 72
    frames: List[Image.Image] = []
    for i in range(nf):
        t = i / float(nf)  # [0, 1) strictly periodic!
        th = 2.0 * math.pi * t
        buf = np.zeros((H, W, 3), dtype=np.float32)

        # Organic conversational gaze path (strictly periodic Fourier harmonics -> invisible loop!)
        gaze_x = 5.5 * math.sin(th) + 3.2 * math.sin(2.0 * th - 0.5)
        gaze_y = -2.2 * math.sin(th + 0.4) - 1.2 * math.cos(2.0 * th)

        # Subtle living pupil & iris cadence (like speaking intonation!)
        cadence = 0.5 + 0.5 * math.sin(3.0 * th + 0.3) * math.cos(th)
        iris_r = 35.5 + 2.2 * cadence
        pupil_rx = 10.0 + 2.6 * cadence
        pupil_ry = 26.0 + 2.2 * cadence

        # Warm golden-cyan conversational palette (warmer & friendlier than icy Listen/Think)
        cyan_mix = 0.56 + 0.14 * math.sin(th)

        # Two natural asymmetric blinks in the 3.6s cycle
        b1 = blink_pulse(t, 0.34, 0.055)
        b2 = blink_pulse(t, 0.80, 0.050)
        lid = max(b1, b2)

        # Subtle conversational warmth: outer ring gently breathes
        ring_rot = th * 1.0
        inner_rot = -th * 2.0

        for cx, cy in EYE_CENTERS:
            x0 = 0 if cx < 128 else 128
            x1 = x0 + 128
            xx = XX[:, x0:x1]
            yy = YY[:, x0:x1]
            d0 = np.sqrt((xx - cx) ** 2 + (yy - cy) ** 2)

            # Warm golden-cyan vocal halo around bezel
            halo = np.exp(-((d0 / 50.0) ** 2)) * (14.0 + 10.0 * cadence)
            buf[:, x0:x1, 0] += halo * 0.65
            buf[:, x0:x1, 1] += halo * 0.78
            buf[:, x0:x1, 2] += halo * 0.85

            # Outer subtle breathing arc accent
            a0 = np.arctan2(yy - cy, xx - cx)
            d_ring = np.abs(d0 - 52.0)
            arc = ((np.cos(2.0 * (a0 - th)) > 0.35).astype(np.float32))
            w_ring = (np.clip(1.0 - d_ring / 1.3, 0.0, 1.0) * 0.55 + np.exp(-((d_ring / 3.5) ** 2)) * 0.25) * arc
            buf[:, x0:x1, 0] += w_ring * 255.0 * (0.65 + 0.35 * cadence)
            buf[:, x0:x1, 1] += w_ring * 198.0 * (0.65 + 0.35 * cadence)
            buf[:, x0:x1, 2] += w_ring * 88.0

            draw_cyber_iris(
                buf, cx, cy, gaze_x, gaze_y,
                iris_r=iris_r,
                pupil_rx=pupil_rx,
                pupil_ry=pupil_ry,
                ring_rot=ring_rot,
                inner_rot=inner_rot,
                cyan_mix=cyan_mix,
                intensity=0.95 + 0.05 * cadence,
                scan_flare=0.0,
                ticks_alpha=0.65,
            )

        if lid > 0.01:
            apply_eyelids(buf, lid, seam_glow=lid * 0.75, seam_color=(255.0, 196.0, 82.0))

        frames.append(buf_to_image(buf))
    return frames


def render():
    yield save_savi("BOOT_FX", render_boot_frames(), fps=20, quality=84)
    yield save_savi("BYE_FX", render_bye_frames(), fps=20, quality=84)
    yield save_savi("THINK_FX", render_think_frames(), fps=20, quality=84)
    yield save_savi("TALK_FX", render_talk_frames(), fps=20, quality=80)
    yield "BOOT_FX.mot", b"Time,0\nM_E,1\nTime,4\nM_E,3\nTime,16\nM_E,2\nEnd\n"
    yield "BYE_FX.mot", b"Time,0\nM_E,2\nTime,4\nM_E,1\nTime,12\nM_M,1,2\nEnd\n"
