"""Light rings and vector eye animations."""

import math

import numpy as np
from PIL import Image, ImageDraw

from savi import FRAME_H, FRAME_W, draw_star, encode_baseline_jpeg, pack_savi, save_savi


def encode_jpeg_baseline(rgb_u8: np.ndarray, quality: int = 80) -> bytes:
    return encode_baseline_jpeg(Image.fromarray(rgb_u8), quality)


W, H = FRAME_W, FRAME_H
EYE = 128
FPS = 20

# Precompute normalized coordinates for one 128x128 eye: [-1, 1]
yy, xx = np.mgrid[0:EYE, 0:EYE].astype(np.float32)
nx = (xx - 63.5) / 63.5
ny = (yy - 63.5) / 63.5
rr = np.sqrt(nx * nx + ny * ny)
ang = np.arctan2(ny, nx)


def pair_eyes(left_rgb: np.ndarray, right_rgb: np.ndarray | None = None) -> np.ndarray:
    if right_rgb is None:
        right_rgb = left_rgb
    out = np.zeros((H, W, 3), dtype=np.uint8)
    out[:, :EYE, :] = np.clip(left_rgb, 0, 255).astype(np.uint8)
    out[:, EYE:, :] = np.clip(right_rgb, 0, 255).astype(np.uint8)
    return out


def build_fx_breath():
    """Smooth 3.2s (64 frames) cyan-teal bioluminescent breathing halo."""
    n = 64
    frames = []
    for i in range(n):
        phase = 2.0 * math.pi * i / n
        # Smooth breathing curve: 0.06 (very dim) -> 1.0 (luminous glow)
        b = 0.06 + 0.94 * (0.5 - 0.5 * math.cos(phase)) ** 1.35
        radius = 0.44 + 0.16 * b
        ring = np.exp(-((rr - radius) / (0.11 + 0.05 * b)) ** 2)
        core = np.exp(-((rr) / (0.28 + 0.14 * b)) ** 2) * 0.45
        outer = np.exp(-((rr - radius) / 0.34) ** 2) * 0.32

        # Gentle rotating shimmer wave on ring
        shimmer = 0.85 + 0.15 * np.cos(2.0 * ang - phase)
        inten = (ring * shimmer + core + outer) * b

        eye = np.zeros((EYE, EYE, 3), dtype=np.float32)
        eye[..., 0] = inten * 40.0 + (ring * b * b) * 95.0    # Soft white-cyan highlight
        eye[..., 1] = inten * 225.0                            # Rich teal/cyan
        eye[..., 2] = inten * 255.0                            # Luminous blue
        # Clean circular vignette
        eye *= np.clip((1.0 - rr) * 5.0, 0.0, 1.0)[..., None]
        frames.append(encode_jpeg_baseline(pair_eyes(eye), quality=78))
    return "FX_BREATH.savi", pack_savi(frames, FPS)


def heart_sdf(x: np.ndarray, y: np.ndarray, scale: float) -> np.ndarray:
    # Flip y so heart points downward on screen; implicit heart curve (x^2 + y^2 - 1)^3 - x^2 y^3
    sx = x / scale
    sy = -(y - 0.06) / scale
    a = sx * sx + sy * sy - 1.0
    return a * a * a - sx * sx * (sy * sy * sy)


def build_fx_heart():
    """Realistic 1.4s (28 frames) lub-dub double-pulse crimson heartbeat."""
    n = 28
    frames = []
    for i in range(n):
        t = i / n  # 0..1
        # Double pulse: Lub at t=0.14, Dub at t=0.34, calm dim glow rest of cycle
        lub = math.exp(-((t - 0.14) / 0.065) ** 2) * 1.0
        dub = math.exp(-((t - 0.34) / 0.075) ** 2) * 0.78
        pulse = max(lub, dub)
        b = 0.12 + 0.88 * pulse
        scale = 0.42 + 0.14 * pulse

        f = heart_sdf(nx, ny, scale)
        inside = np.clip(-f * 6.0, 0.0, 1.0)
        edge = np.exp(-((f / 0.22) ** 2))
        halo = np.exp(-((rr) / (0.62 + 0.22 * pulse)) ** 2) * 0.35 * b

        # Specular glossy dot on upper-left lobe
        spec = np.exp(-(((nx + 0.18 * scale) ** 2 + (ny + 0.14 * scale) ** 2) / (0.045 * scale))) * 0.55

        eye = np.zeros((EYE, EYE, 3), dtype=np.float32)
        eye[..., 0] = (inside * 255.0 + edge * 255.0 + halo * 220.0 + spec * 255.0) * b
        eye[..., 1] = (inside * 25.0 + edge * 65.0 + spec * 180.0) * b
        eye[..., 2] = (inside * 65.0 + edge * 120.0 + halo * 80.0 + spec * 200.0) * b
        frames.append(encode_jpeg_baseline(pair_eyes(eye), quality=78))
    return "FX_HEART.savi", pack_savi(frames, FPS)


def hsv_to_rgb_vec(h: np.ndarray, s: float, v: np.ndarray) -> np.ndarray:
    h6 = (h % 1.0) * 6.0
    i = np.floor(h6).astype(np.int32)
    f = h6 - i
    p = v * (1.0 - s)
    q = v * (1.0 - s * f)
    t = v * (1.0 - s * (1.0 - f))
    out = np.zeros(h.shape + (3,), dtype=np.float32)
    m0 = i == 0; out[m0, 0] = v[m0]; out[m0, 1] = t[m0]; out[m0, 2] = p[m0]
    m1 = i == 1; out[m1, 0] = q[m1]; out[m1, 1] = v[m1]; out[m1, 2] = p[m1]
    m2 = i == 2; out[m2, 0] = p[m2]; out[m2, 1] = v[m2]; out[m2, 2] = t[m2]
    m3 = i == 3; out[m3, 0] = p[m3]; out[m3, 1] = q[m3]; out[m3, 2] = v[m3]
    m4 = i == 4; out[m4, 0] = t[m4]; out[m4, 1] = p[m4]; out[m4, 2] = v[m4]
    m5 = i == 5; out[m5, 0] = v[m5]; out[m5, 1] = p[m5]; out[m5, 2] = q[m5]
    return out


def build_fx_party():
    """Energetic 1.6s (32 frames) neon disco beat rings + alternating strobe."""
    n = 32
    frames = []
    for i in range(n):
        t = i / n
        # 4 beats per loop
        beat_phase = (t * 4.0) % 1.0
        beat = (1.0 - beat_phase) ** 2.0
        strobe = 0.28 + 0.72 * beat

        # Expanding concentric neon rings
        ring_wave = 0.5 + 0.5 * np.sin(rr * 18.0 - t * 8.0 * math.pi)
        ring_mask = np.clip((1.0 - rr) * 3.0, 0.0, 1.0)
        hue_l = (ang / (2.0 * math.pi) + t * 2.0 + rr * 0.4) % 1.0
        hue_r = (-ang / (2.0 * math.pi) + t * 2.0 + rr * 0.4 + 0.5) % 1.0

        val = (0.18 + 0.82 * ring_wave) * strobe * ring_mask
        eye_l = hsv_to_rgb_vec(hue_l, 0.95, val) * 255.0
        eye_r = hsv_to_rgb_vec(hue_r, 0.95, val) * 255.0
        frames.append(encode_jpeg_baseline(pair_eyes(eye_l, eye_r), quality=78))
    return "FX_PARTY.savi", pack_savi(frames, FPS)


def build_fx_sleep():
    """Ultra-dim 4.0s (80 frames) warm amber sleepy closed-eyelid arc + gentle breathing starlight."""
    n = 80
    # Fixed tiny star positions
    rng = np.random.default_rng(42)
    stars = [(rng.uniform(-0.82, 0.82), rng.uniform(-0.82, 0.25), rng.uniform(0, 6.28)) for _ in range(10)]
    frames = []
    for i in range(n):
        phase = 2.0 * math.pi * i / n
        # Very soft slow sleep breath (max brightness capped ~35% so genuinely dark & soothing!)
        b = 0.14 + 0.24 * (0.5 - 0.5 * math.cos(phase))

        # Closed peaceful smiling-sleep eyelid arc: y = 0.18 + 0.25 * x^2 for |x| < 0.62
        arc_y = 0.16 - 0.24 * (nx * nx)
        arc_dist = np.abs(ny - arc_y)
        arc_mask = np.exp(-((arc_dist / 0.065) ** 2)) * np.clip((0.68 - np.abs(nx)) * 6.0, 0.0, 1.0)
        soft_glow = np.exp(-((arc_dist / 0.22) ** 2)) * np.clip((0.75 - np.abs(nx)) * 3.0, 0.0, 1.0) * 0.35

        eye = np.zeros((EYE, EYE, 3), dtype=np.float32)
        # Warm candlelight amber-gold (low blue light for sleep!)
        eye[..., 0] = (arc_mask + soft_glow) * 255.0 * b
        eye[..., 1] = (arc_mask + soft_glow) * 145.0 * b
        eye[..., 2] = (arc_mask + soft_glow) * 45.0 * b

        # Gentle twinkling dim stars above eyelid
        for sx, sy, sp in stars:
            tw = 0.12 + 0.22 * (0.5 + 0.5 * math.sin(phase + sp))
            sd = np.exp(-(((nx - sx) ** 2 + (ny - sy) ** 2) / 0.0022))
            eye[..., 0] += sd * 180.0 * tw
            eye[..., 1] += sd * 165.0 * tw
            eye[..., 2] += sd * 110.0 * tw

        frames.append(encode_jpeg_baseline(pair_eyes(eye), quality=78))
    return "FX_SLEEP.savi", pack_savi(frames, FPS)


def build_fx_night():
    """Ultra-dim 4.0s (80 frames) dark-mode soft emerald cat eyes (~25% max luminance) with gentle blink."""
    n = 80
    frames = []
    for i in range(n):
        t = i / n
        # Gentle slow blink around t=0.80..0.90
        lid = 1.0
        if 0.78 <= t <= 0.90:
            u = (t - 0.78) / 0.12
            lid = abs(math.cos(u * math.pi))
        # Subtle gaze drift
        gx = 0.07 * math.sin(2.0 * math.pi * t)
        gy = 0.04 * math.cos(2.0 * math.pi * t)
        dx = nx - gx
        dy = ny - gy
        dr = np.sqrt(dx * dx + dy * dy)

        # Soft dim iris + vertical cat slit pupil (max RGB ~75/255 = visibly much dimmer!)
        iris = np.clip((0.68 - dr) * 12.0, 0.0, 1.0) * (0.55 + 0.45 * np.exp(-((dr - 0.48) / 0.18) ** 2))
        slit = np.clip((np.abs(dx) / 0.14) ** 2 + (dy / 0.46) ** 2, 0.0, 1.0)
        pupil_mask = np.clip((slit - 0.85) * 6.0, 0.0, 1.0)
        spec = np.exp(-(((dx + 0.18) ** 2 + (dy + 0.20) ** 2) / 0.009)) * 0.65

        # Eyelid crop
        open_h = 0.06 + 0.72 * lid
        lid_mask = np.clip((open_h - np.abs(ny)) * 10.0, 0.0, 1.0)

        dim = 0.30  # 30% luminance -> immediately visibly dim!
        eye = np.zeros((EYE, EYE, 3), dtype=np.float32)
        eye[..., 0] = (iris * pupil_mask * 35.0 + spec * 180.0) * dim * lid_mask
        eye[..., 1] = (iris * pupil_mask * 215.0 + spec * 210.0) * dim * lid_mask
        eye[..., 2] = (iris * pupil_mask * 120.0 + spec * 190.0) * dim * lid_mask
        frames.append(encode_jpeg_baseline(pair_eyes(eye), quality=78))
    return "FX_NIGHT.savi", pack_savi(frames, FPS)


def draw_heart(draw: ImageDraw.ImageDraw, cx: float, cy: float, scale: float, fill, outline=None, width=2):
    pts = []
    for deg in range(0, 360, 6):
        t = math.radians(deg)
        x = 16 * (math.sin(t) ** 3)
        y = -(13 * math.cos(t) - 5 * math.cos(2 * t) - 2 * math.cos(3 * t) - math.cos(4 * t))
        pts.append((cx + x * scale, cy + y * scale))
    draw.polygon(pts, fill=fill, outline=outline)
    if outline and width > 1:
        draw.line(pts + [pts[0]], fill=outline, width=width)


def make_demo_frames(demo: str) -> tuple[list[Image.Image], int]:
    frames: list[Image.Image] = []

    if demo == "cyber_love":
        # 跳动的赛博霓虹爱心眼（24 帧 @ 15fps = 1.6s）
        fps = 15
        for i in range(24):
            phase = i / 24.0 * 2.0 * math.pi
            pulse = 1.0 + 0.18 * math.sin(phase * 2)
            bg_r = int(18 + 12 * (0.5 + 0.5 * math.sin(phase)))
            bg_b = int(38 + 25 * (0.5 + 0.5 * math.cos(phase)))
            img = Image.new("RGB", (FRAME_W, FRAME_H), (bg_r, 4, bg_b))
            d = ImageDraw.Draw(img)
            for eye_idx, cx in enumerate((64, 192)):
                # 外发光环
                for ring in range(3):
                    rr = int((46 + ring * 6) * (0.94 + 0.08 * math.sin(phase * 2)))
                    col = (255 - ring * 55, 30 + ring * 15, 160 + ring * 30)
                    d.ellipse((cx - rr, 64 - rr, cx + rr, 64 + rr), outline=col, width=2)
                # 跳动霓虹大爱心
                sc = 2.35 * pulse
                draw_heart(d, cx, 66, sc * 1.15, fill=(170, 15, 110))
                draw_heart(d, cx, 66, sc, fill=(255, 45, 145), outline=(255, 185, 230), width=2)
                # 二次元高光点
                d.ellipse((cx - 18, 46, cx - 6, 58), fill=(255, 255, 255))
                d.ellipse((cx + 8, 52, cx + 15, 59), fill=(255, 220, 245))
            frames.append(img)
        return frames, fps

    if demo == "neon_cat":
        # 赛博机械青蓝猫瞳（展示左右眼独立控制：左眼扫描+右眼眨眼，30 帧 @ 15fps = 2.0s）
        fps = 15
        for i in range(30):
            t = i / 30.0
            dx = int(18 * math.sin(t * 2 * math.pi))
            img = Image.new("RGB", (FRAME_W, FRAME_H), (2, 12, 22))
            d = ImageDraw.Draw(img)
            for eye_idx, cx in enumerate((64, 192)):
                # 科幻 HUD 刻度圆环
                d.ellipse((cx - 56, 8, cx + 56, 120), outline=(0, 170, 210), width=3)
                d.ellipse((cx - 48, 16, cx + 48, 112), outline=(0, 90, 130), width=2)
                # 发光青绿虹膜
                ix = cx + dx
                d.ellipse((ix - 34, 30, ix + 34, 98), fill=(0, 235, 210), outline=(180, 255, 255), width=3)
                d.ellipse((ix - 26, 38, ix + 26, 90), fill=(0, 150, 170))
                # 锐利猫眼竖瞳
                pw = 8 + int(4 * abs(math.cos(t * 2 * math.pi)))
                d.ellipse((ix - pw, 36, ix + pw, 92), fill=(5, 8, 15))
                # 眼神高光
                d.ellipse((ix - 15, 42, ix - 4, 53), fill=(255, 255, 255))
                d.ellipse((ix + 7, 74, ix + 13, 80), fill=(210, 255, 255))
                # 右眼在第 16~23 帧单独做一次帅气单眼眨眼（证明双屏完全独立！）
                if eye_idx == 1 and 16 <= i <= 23:
                    k = 1.0 - abs(i - 19.5) / 4.0
                    lid = int(64 * max(0.0, min(1.0, k)))
                    d.rectangle((128, 0, 256, lid), fill=(2, 12, 22))
                    d.rectangle((128, 128 - lid, 256, 128), fill=(2, 12, 22))
                    d.line((136, lid, 248, lid), fill=(0, 255, 240), width=3)
            frames.append(img)
        return frames, fps

    if demo == "hello_tom":
        # 炫彩星星眼 + 左右独立字样（30 帧 @ 15fps = 2.0s）
        fps = 15
        for i in range(30):
            hue = (i / 30.0) * 2 * math.pi
            r = int(127 + 127 * math.sin(hue))
            g = int(127 + 127 * math.sin(hue + 2.094))
            b = int(127 + 127 * math.sin(hue + 4.188))
            img = Image.new("RGB", (FRAME_W, FRAME_H), (8, 8, 20))
            d = ImageDraw.Draw(img)
            # 彩虹外框
            d.rounded_rectangle((4, 4, 123, 123), radius=24, outline=(r, g, b), width=5)
            d.rounded_rectangle((132, 4, 251, 123), radius=24, outline=(b, r, g), width=5)
            if i < 15:
                # 旋转闪烁金色大星星眼
                rot = i * 0.25
                sc = 1.0 + 0.12 * math.sin(i * 0.8)
                draw_star(d, 64, 64, 46 * sc, 20 * sc, rot, fill=(255, 215, 0), outline=(255, 255, 180))
                draw_star(d, 192, 64, 46 * sc, 20 * sc, -rot, fill=(255, 215, 0), outline=(255, 255, 180))
                d.ellipse((52, 52, 64, 64), fill=(255, 255, 255))
                d.ellipse((180, 52, 192, 64), fill=(255, 255, 255))
            else:
                # 左眼画 "HI!" 右眼画笑脸太阳（用矢量画粗体，不依赖系统字体）
                # H
                d.rectangle((22, 34, 34, 94), fill=(0, 240, 255))
                d.rectangle((56, 34, 68, 94), fill=(0, 240, 255))
                d.rectangle((22, 58, 68, 70), fill=(0, 240, 255))
                # I
                d.rectangle((84, 34, 96, 94), fill=(255, 90, 220))
                # 右眼：彩色霓虹爱心+星星
                draw_heart(d, 192, 66, 2.3, fill=(255, 60, 130), outline=(255, 220, 240), width=2)
            frames.append(img)
        return frames, fps

    raise ValueError(f"未知 demo: {demo}")


def rotating_iris() -> tuple[str, bytes]:
    """双眼的三勾玉图形沿相反方向旋转。"""
    frames = []
    n = 24
    for i in range(n):
        ang0 = i / n * 2.0 * math.pi
        pulse = 0.5 + 0.5 * math.sin(ang0 * 2)
        img = Image.new("RGB", (FRAME_W, FRAME_H), (12, 0, 2))
        d = ImageDraw.Draw(img)
        for eye_i, cx in enumerate((64, 192)):
            cy = 64
            rot = ang0 if eye_i == 0 else -ang0
            # 外圈暗红光晕
            for r, col in [(58, (70, 0, 5)), (53, (145, 5, 10)), (48, (215, 14, 18)), (40, (235, 28, 22))]:
                d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=col)
            # 黑色眼眶与勾玉轨道环
            d.ellipse((cx - 50, cy - 50, cx + 50, cy + 50), outline=(15, 0, 0), width=4)
            d.ellipse((cx - 28, cy - 28, cx + 28, cy + 28), outline=(10, 0, 0), width=3)
            # 3 颗经典勾玉（圆头 + 弯尾）
            for k in range(3):
                a = rot + k * (2.0 * math.pi / 3.0)
                tx = cx + 28 * math.cos(a)
                ty = cy + 28 * math.sin(a)
                d.ellipse((tx - 7, ty - 7, tx + 7, ty + 7), fill=(8, 0, 0))
                # 勾玉尾巴沿切线弯曲
                ta1 = a + 0.32
                ta2 = a + 0.58
                pts = [
                    (tx + 5 * math.cos(a + 1.5), ty + 5 * math.sin(a + 1.5)),
                    (cx + 31 * math.cos(ta1), cy + 31 * math.sin(ta1)),
                    (cx + 26 * math.cos(ta2), cy + 26 * math.sin(ta2)),
                    (tx - 4 * math.cos(a + 1.5), ty - 4 * math.sin(a + 1.5)),
                ]
                d.polygon(pts, fill=(8, 0, 0))
            # 中心黑瞳孔 + 高光
            pr = int(11 + 2 * pulse)
            d.ellipse((cx - pr, cy - pr, cx + pr, cy + pr), fill=(5, 0, 0))
            d.ellipse((cx - 18, cy - 22, cx - 8, cy - 12), fill=(255, 190, 190))
        frames.append(img)
    return save_savi("SHARINGAN", frames, fps=15, quality=76)


def render():
    yield rotating_iris()
    for fn in (build_fx_breath, build_fx_heart, build_fx_party, build_fx_sleep, build_fx_night):
        yield fn()
    for name in ("cyber_love", "neon_cat", "hello_tom"):
        frames, fps = make_demo_frames(name)
        yield save_savi(name.upper(), frames, fps)
