"""Six amethyst iris gestures using only locally generated textures."""

import math
from dataclasses import dataclass

import numpy as np
from PIL import Image

from iris import GRID, SS, build_procedural_cat_iris, lerp, sample_polar_strip, smoothstep
from savi import EYE_H, EYE_W, FRAME_H, FRAME_W, save_savi


@dataclass
class IrisPalette:
    key: str
    cn_name: str
    iris_inner: tuple[float, float, float]
    iris_mid: tuple[float, float, float]
    iris_outer: tuple[float, float, float]
    iris_limbal: tuple[float, float, float]
    iris_fiber: tuple[float, float, float]
    caustic: tuple[float, float, float]
    sclera_tint: tuple[float, float, float]
    sclera_edge: tuple[float, float, float]
    liner_tint: tuple[float, float, float]
    heart_color: tuple[float, float, float]
    wink_blush: tuple[float, float, float]
    seed: int = 29


PALETTES: dict[str, IrisPalette] = {
    "amethyst": IrisPalette(
        key="amethyst",
        cn_name="A. 玫瑰紫 · 无白边满屏宝石版 (v5)",
        iris_inner=(1.00, 0.56, 0.88),
        iris_mid=(0.68, 0.13, 0.82),
        iris_outer=(0.28, 0.03, 0.48),
        iris_limbal=(0.04, 0.005, 0.09),
        iris_fiber=(1.00, 0.78, 0.96),
        caustic=(1.00, 0.42, 0.90),
        sclera_tint=(0.015, 0.006, 0.028),
        sclera_edge=(0.0, 0.0, 0.0),
        liner_tint=(0.98, 0.54, 0.92),
        heart_color=(1.00, 0.34, 0.72),
        wink_blush=(0.42, 0.10, 0.38),
        seed=29,
    ),
    "honey": IrisPalette(
        key="honey",
        cn_name="B. 蜜金琥珀猫 · 无眼皮全圆大眼版",
        iris_inner=(1.00, 0.86, 0.40),
        iris_mid=(0.88, 0.46, 0.07),
        iris_outer=(0.38, 0.14, 0.02),
        iris_limbal=(0.10, 0.03, 0.01),
        iris_fiber=(1.00, 0.92, 0.58),
        caustic=(1.00, 0.76, 0.24),
        sclera_tint=(1.00, 0.99, 0.97),
        sclera_edge=(0.86, 0.82, 0.78),
        liner_tint=(0.018, 0.010, 0.008),
        heart_color=(1.00, 0.38, 0.52),
        wink_blush=(1.00, 0.78, 0.74),
        seed=43,
    ),
    "emerald": IrisPalette(
        key="emerald",
        cn_name="C. 翡翠魅影 · 无眼皮全圆大眼版",
        iris_inner=(0.66, 1.00, 0.48),
        iris_mid=(0.08, 0.74, 0.40),
        iris_outer=(0.02, 0.28, 0.18),
        iris_limbal=(0.008, 0.08, 0.05),
        iris_fiber=(0.80, 1.00, 0.72),
        caustic=(0.38, 1.00, 0.66),
        sclera_tint=(0.99, 1.00, 0.99),
        sclera_edge=(0.80, 0.85, 0.84),
        liner_tint=(0.014, 0.012, 0.022),
        heart_color=(1.00, 0.36, 0.68),
        wink_blush=(1.00, 0.74, 0.84),
        seed=61,
    ),
}


def dist_to_quad_bezier(
    px: np.ndarray,
    py: np.ndarray,
    p0: tuple[float, float],
    p1: tuple[float, float],
    p2: tuple[float, float],
    w0: float,
    w2: float,
    steps: int = 12,
    taper_pow: float = 0.85,
) -> np.ndarray:
    pad = max(w0, w2) + 0.04
    min_x = min(p0[0], p1[0], p2[0]) - pad
    max_x = max(p0[0], p1[0], p2[0]) + pad
    min_y = min(p0[1], p1[1], p2[1]) - pad
    max_y = max(p0[1], p1[1], p2[1]) + pad
    mask_bb = (px >= min_x) & (px <= max_x) & (py >= min_y) & (py <= max_y)
    out = np.zeros_like(px, dtype=np.float32)
    if not np.any(mask_bb):
        return out

    bx = px[mask_bb]
    by = py[mask_bb]
    cov = np.zeros_like(bx, dtype=np.float32)

    ts = np.linspace(0.0, 1.0, steps + 1, dtype=np.float32)
    pts_x = (1 - ts) ** 2 * p0[0] + 2 * (1 - ts) * ts * p1[0] + ts ** 2 * p2[0]
    pts_y = (1 - ts) ** 2 * p0[1] + 2 * (1 - ts) * ts * p1[1] + ts ** 2 * p2[1]
    ws = w0 + (w2 - w0) * (ts ** taper_pow)

    for k in range(steps):
        ax, ay = float(pts_x[k]), float(pts_y[k])
        cx, cy = float(pts_x[k + 1]), float(pts_y[k + 1])
        vx, vy = cx - ax, cy - ay
        l2 = vx * vx + vy * vy + 1e-8
        t = np.clip(((bx - ax) * vx + (by - ay) * vy) / l2, 0.0, 1.0)
        dx = bx - (ax + t * vx)
        dy = by - (ay + t * vy)
        d = np.sqrt(dx * dx + dy * dy)
        r = float(ws[k]) + (float(ws[k + 1]) - float(ws[k])) * t
        seg_cov = 1.0 - smoothstep(r - 0.011, r + 0.011, d)
        cov = np.maximum(cov, seg_cov)

    out[mask_bb] = cov
    return out


def render_round_eye(
    pal: IrisPalette,
    iris_tex: np.ndarray,
    yaw: float,
    pitch: float,
    pupil_open: float,
    blink: float,
    is_right_eye: bool,
    *,
    smile_wink: float = 0.0,
    squint: float = 0.0,
    heart_strength: float = 0.0,
    sparkle_phase: float = 0.0,
) -> np.ndarray:
    """
    渲染无眼皮全圆大眼版猫眼 (256x256 超采样):
    - 睁眼时整张圆屏都是清澈明亮的莹白眼球 + 超大宝石虹膜 + 贴合上外沿的猫眼线翘睫毛（0 假眼皮！）
    - 仅在眨眼/抛媚眼瞬间，顺滑切换为洁净柔美的黑睫弯月弧（底色保持柔和珍珠白/极浅柔晕，完全不突兀！）
    """
    nx, ny, nz = GRID.nx, GRID.ny, GRID.nz
    ex = -GRID.x if is_right_eye else GRID.x  # ex=-1 外眼角(太阳穴), ex=+1 内眼角(鼻梁)
    ey = GRID.y
    b = float(np.clip(blink, 0.0, 1.0))

    # 1. 3D 球面眼球旋转 + 角膜折射视差
    cy, sy = math.cos(-yaw), math.sin(-yaw)
    cp, sp = math.cos(pitch), math.sin(pitch)
    rx = nx * cy + nz * sy
    ry = ny
    rz = -nx * sy + nz * cy
    lx = rx
    ly = ry * cp - rz * sp
    lz = ry * sp + rz * cp

    px = lx - 0.055 * nx
    py = ly - 0.055 * ny
    pz = np.sqrt(np.maximum(1e-6, 1.0 - np.clip(px * px + py * py, 0.0, 0.999)))

    phi = np.arccos(np.clip(pz, -1.0, 1.0))
    theta = np.arctan2(py, px)
    u = (theta / (2.0 * math.pi)) % 1.0

    # 2. v5 彻底去除白色巩膜：极深丝绒紫黑眼底，与灰黑实体眼眶融为一体，零白边！
    c_sc0 = np.array(pal.sclera_tint, dtype=np.float32)
    c_sc1 = np.array(pal.sclera_edge, dtype=np.float32)
    rim_t = smoothstep(0.55, 1.02, GRID.r)
    sclera_col = lerp(c_sc0, c_sc1, rim_t[..., None])

    # 3. 满屏璀璨 3D 宝石虹膜（张角 1.15：饱满覆盖整块圆屏，边缘柔化融进深暗紫黑角膜缘，0 白边！）
    iris_angle_rad = 1.15
    r_iris = phi / iris_angle_rad
    open_t = float(np.clip(pupil_open, 0.0, 1.0))
    # 柔润修长猫系杏仁瞳孔（满屏虹膜下黄金比例）
    h_half = lerp(0.38, 0.49, open_t) * iris_angle_rad
    w_half = lerp(0.19, 0.34, open_t) * iris_angle_rad
    exp_p = lerp(1.70, 2.00, open_t ** 0.8)
    ax = np.abs(px) / (w_half + 1e-5)
    ay = np.abs(py) / (h_half + 1e-5)
    p_metric = (ax ** exp_p + ay ** exp_p) ** (1.0 / exp_p)
    pupil_mask = 1.0 - smoothstep(0.90, 1.06, p_metric)

    r_p_equiv = phi / np.maximum(p_metric, 1e-4)
    v_iris = np.clip((phi - r_p_equiv) / np.maximum(iris_angle_rad - r_p_equiv, 0.05), 0.0, 1.0)
    iris_col = sample_polar_strip(iris_tex, u, v_iris) * 1.18

    # 下半圈清澈宝石次表面焦散光（水波流转感！）
    caustic_dir = np.clip((px * 0.25 - py * 0.96) / (iris_angle_rad + 1e-5), 0.0, 1.0)
    caustic_ring = smoothstep(0.08, 0.46, v_iris) * (1.0 - smoothstep(0.76, 0.98, v_iris))
    caustic = (caustic_dir ** 1.35) * caustic_ring * 0.62
    c_col = np.array(pal.caustic, dtype=np.float32)
    iris_col = iris_col * (0.80 + 0.28 * GRID.sphere_ao[..., None]) + c_col * caustic[..., None]

    # 顶部极轻微立体暗部 + 最外缘深邃黑紫圆润收口（杜绝 LCD 泛白或泛绿边）
    upper_cast = 0.84 + 0.16 * smoothstep(-0.15, 0.45, 0.62 - ey)
    edge_vignette = 1.0 - smoothstep(0.84, 1.01, GRID.r) * 0.88
    iris_col = iris_col * (upper_cast * edge_vignette)[..., None]

    # 深邃黑曜石瞳孔
    p_col = np.array([0.012, 0.005, 0.022], dtype=np.float32) + c_col * 0.035 * (1.0 - smoothstep(0.0, 0.48, r_iris))[..., None]
    iris_with_pupil = lerp(iris_col, p_col, pupil_mask[..., None])

    # 心动眼：漆黑瞳孔中央晶莹粉金微桃心高光
    if heart_strength > 0.01:
        hs = float(np.clip(heart_strength, 0.0, 1.0))
        hx = (px / (iris_angle_rad * 0.18)) * 1.08
        hy = (py / (iris_angle_rad * 0.18)) * 1.08 - 0.06
        h_eq = (hx * hx + hy * hy - 0.72) ** 3 - (hx * hx) * (hy ** 3) * 1.2
        h_core = 1.0 - smoothstep(-0.08, 0.06, h_eq)
        h_halo = (1.0 - smoothstep(0.02, 0.55, h_eq)) * 0.48
        hc = np.array(pal.heart_color, dtype=np.float32)
        iris_with_pupil = iris_with_pupil + hc * (h_halo * hs)[..., None] * 0.78
        iris_with_pupil = lerp(iris_with_pupil, np.clip(hc * 1.2 + 0.28, 0.0, 1.0), (h_core * hs)[..., None] * 0.94)

    iris_mask = 1.0 - smoothstep(0.86, 1.02, r_iris)
    eyeball = lerp(sclera_col, iris_with_pupil, iris_mask[..., None])

    # 4. 璀璨水润角膜高光 (Catchlights — 略收拢在宝石虹膜内侧，绝不溢出成白边)
    gx = GRID.x - yaw * 0.08
    gy = GRID.y - pitch * 0.08
    spec = np.zeros((SS, SS), dtype=np.float32)
    twinkle = 0.86 + 0.14 * math.sin(sparkle_phase)

    wx, wy = (gx + 0.28) / 0.17, (gy - 0.26) / 0.135
    d_win = np.sqrt((wx + 0.18 * wy * wy) ** 2 + wy * wy)
    spec += (1.0 - smoothstep(0.50, 1.0, d_win)) * 0.96
    d_s2 = np.hypot((gx - 0.26) / 0.075, (gy + 0.24) / 0.075)
    spec += (1.0 - smoothstep(0.36, 1.0, d_s2)) * 0.84 * twinkle
    d_s3 = np.hypot((gx + 0.34) / 0.055, (gy + 0.05) / 0.055)
    spec += (1.0 - smoothstep(0.42, 1.0, d_s3)) * 0.60
    sx, sy_c = gx + 0.28, gy - 0.26
    star = np.exp(-np.abs(sy_c) * 34.0 - np.abs(sx) * 6.5) + np.exp(-np.abs(sx) * 34.0 - np.abs(sy_c) * 6.5)
    spec += np.clip(star, 0.0, 1.0) * (0.34 * twinkle + 0.50 * heart_strength)

    spec = np.clip(spec, 0.0, 1.0)[..., None]
    eyeball = 1.0 - (1.0 - eyeball) * (1.0 - spec * np.array([1.0, 0.97, 1.0], dtype=np.float32))

    # 5. 无白边自然眨眼 & 暗夜柔光玫瑰紫月牙抛媚眼！
    u_x = np.clip(ex / 0.94, -1.0, 1.0)
    span = np.maximum(0.0, 1.0 - u_x * u_x)

    y_rim_top = np.sqrt(np.maximum(0.02, 0.98 - ex * ex)) * 0.97
    y_close_blink = -0.10 - 0.06 * ex - 0.12 * (span ** 0.85)
    y_close_wink  =  0.04 - 0.10 * ex + 0.24 * (span ** 0.72)
    y_close = lerp(y_close_blink, y_close_wink, float(np.clip(smile_wink, 0.0, 1.0)))
    lash_y = lerp(y_rim_top, y_close, b)

    # 闭眼底色：深邃暗黑丝绒 + 极淡暗玫瑰微光（彻底告别眨眼闪白！）
    clean_bg = np.zeros_like(eyeball)
    clean_bg[..., 0] = 0.014
    clean_bg[..., 1] = 0.006
    clean_bg[..., 2] = 0.026
    blush = np.exp(-(((ex + 0.05) / 0.52) ** 2 + ((ey + 0.16) / 0.36) ** 2))
    c_blush = np.array(pal.wink_blush, dtype=np.float32)
    clean_bg = lerp(clean_bg, c_blush, blush[..., None] * (0.14 + 0.36 * smile_wink + 0.16 * heart_strength))

    if b > 0.005:
        open_top = smoothstep(-0.022, 0.022, lash_y - ey)
        open_bot = smoothstep(-0.022, 0.022, ey - lerp(-1.12, y_close, b))
        col = lerp(clean_bg, eyeball, (open_top * open_bot)[..., None])
    else:
        col = eyeball

    # 6. 仅在眨眼 / 抛媚眼时浮现的柔亮玫瑰紫月牙睫毛弧（睁眼时完全纯净满屏宝石，0 多余杂边！）
    if b > 0.12:
        vis_b = float(smoothstep(0.12, 0.45, b))
        liner_mask = np.zeros((SS, SS), dtype=np.float32)
        t_ex = np.clip((0.72 - ex) / 1.58, 0.0, 1.0)
        in_arc = smoothstep(-0.88, -0.74, ex) * (1.0 - smoothstep(0.68, 0.82, ex))
        liner_thick = lerp(0.024, 0.068, t_ex ** 1.15)
        d_close = np.abs(ey - lash_y)
        arc_closed = (1.0 - smoothstep(liner_thick * 0.45, liner_thick, d_close)) * in_arc
        liner_mask = np.maximum(liner_mask, arc_closed)

        def eval_lash_y_scalar(ex_val: float) -> float:
            ux = max(-1.0, min(1.0, ex_val / 0.94))
            sp_v = max(0.0, 1.0 - ux * ux)
            yrt = math.sqrt(max(0.02, 0.98 - ex_val * ex_val)) * 0.97
            ycb = -0.10 - 0.06 * ex_val - 0.12 * (sp_v ** 0.85)
            ycw =  0.04 - 0.10 * ex_val + 0.24 * (sp_v ** 0.72)
            return lerp(yrt, lerp(ycb, ycw, float(np.clip(smile_wink, 0.0, 1.0))), b)

        closed_lashes = [
            (-0.72, -0.14,  0.10, -0.22,  0.22, 0.032),
            (-0.58, -0.12,  0.13, -0.18,  0.25, 0.028),
            (-0.42, -0.09,  0.12, -0.14,  0.23, 0.024),
        ]
        closed_dir = lerp(-0.40, 0.85, float(np.clip(smile_wink, 0.0, 1.0)))
        for ax_c, cdx_c, cdy_c, tdx_c, tdy_c, rw_c in closed_lashes:
            ay_l = eval_lash_y_scalar(ax_c)
            p0 = (ax_c, ay_l)
            p1 = (ax_c + cdx_c, ay_l + cdy_c * closed_dir)
            p2 = (ax_c + tdx_c, ay_l + tdy_c * closed_dir)
            liner_mask = np.maximum(liner_mask, dist_to_quad_bezier(ex, ey, p0, p1, p2, rw_c, 0.005, steps=10, taper_pow=0.90))

        liner_rgb = np.array(pal.liner_tint, dtype=np.float32)
        col = lerp(col, liner_rgb, np.clip(liner_mask * vis_b, 0.0, 1.0)[..., None])

    return np.clip(col, 0.0, 1.0)


def to_pil_pair(left_f: np.ndarray, right_f: np.ndarray) -> Image.Image:
    li = Image.fromarray(np.clip(left_f * 255.0 + 0.5, 0, 255).astype(np.uint8), "RGB")
    ri = Image.fromarray(np.clip(right_f * 255.0 + 0.5, 0, 255).astype(np.uint8), "RGB")
    li = li.resize((EYE_W, EYE_H), Image.Resampling.LANCZOS)
    ri = ri.resize((EYE_W, EYE_H), Image.Resampling.LANCZOS)
    canvas = Image.new("RGB", (FRAME_W, FRAME_H), (0, 0, 0))
    canvas.paste(li, (0, 0))
    canvas.paste(ri, (EYE_W, 0))
    return canvas


def build_palette_iris(pal: IrisPalette) -> np.ndarray:
    return build_procedural_cat_iris(
        pal.iris_inner,
        pal.iris_mid,
        pal.iris_outer,
        pal.iris_limbal,
        pal.iris_fiber,
        seed=pal.seed,
    )


def render_pair(
    pal: IrisPalette,
    iris_tex: np.ndarray,
    *,
    yaw: float = 0.0,
    pitch: float = -0.02,
    pup: float = 0.36,
    blink_l: float = 0.0,
    blink_r: float = 0.0,
    squint_l: float = 0.0,
    squint_r: float = 0.0,
    wink_l: float = 0.0,
    wink_r: float = 0.0,
    heart: float = 0.0,
    sparkle: float = 0.0,
) -> Image.Image:
    l = render_round_eye(
        pal, iris_tex, yaw + 0.035, pitch, pup, blink_l, False,
        smile_wink=wink_l, squint=squint_l, heart_strength=heart, sparkle_phase=sparkle,
    )
    r = render_round_eye(
        pal, iris_tex, yaw - 0.035, pitch, pup, blink_r, True,
        smile_wink=wink_r, squint=squint_r, heart_strength=heart, sparkle_phase=sparkle,
    )
    return to_pil_pair(l, r)


def ease_in_out(x: float) -> float:
    x = max(0.0, min(1.0, x))
    return x * x * (3.0 - 2.0 * x)


def bell(t: float, t0: float, t1: float, hold: float = 0.0) -> float:
    if t <= t0 or t >= t1:
        return 0.0
    dur = t1 - t0
    u = (t - t0) / dur
    h = max(0.0, min(0.8, hold))
    up_end = (1.0 - h) * 0.5
    dn_start = 1.0 - up_end
    if u < up_end:
        return ease_in_out(u / up_end)
    if u > dn_start:
        return ease_in_out((1.0 - u) / up_end)
    return 1.0


def build_action_frames(pal: IrisPalette, iris_tex: np.ndarray, fps: int = 15):
    actions: list[tuple[str, str, list[Image.Image]]] = []

    # 1. SEXY_BLINK (18 帧 = 1.2s) — 清澈大眼长睫轻眨
    n = 18
    fs = []
    for i in range(n):
        u = i / (n - 1)
        if u < 0.12 or u > 0.88:
            blk = 0.0
        elif u < 0.36:
            blk = ease_in_out((u - 0.12) / 0.24)
        elif u < 0.46:
            blk = 1.0
        else:
            blk = 1.0 - ease_in_out((u - 0.46) / 0.42) ** 0.85
        pup = 0.36 + 0.10 * bell(u, 0.35, 0.95)
        fs.append(render_pair(pal, iris_tex, pup=pup, blink_l=blk, blink_r=blk, sparkle=u * math.tau))
    actions.append(("SEXY_BLINK", "大眼长睫轻眨 (默认眨眼)", fs))

    # 2. SEXY_WINK (24 帧 = 1.6s) — 俏皮月牙抛媚眼
    n = 24
    fs = []
    for i in range(n):
        u = i / (n - 1)
        wk = bell(u, 0.12, 0.88, hold=0.28)
        yaw = -0.14 * bell(u, 0.10, 0.90, hold=0.22)
        pup = 0.36 + 0.16 * wk
        fs.append(render_pair(
            pal, iris_tex,
            yaw=yaw, pitch=-0.02 + 0.04 * wk, pup=pup,
            blink_l=0.0, blink_r=wk,
            squint_l=0.25 * wk, squint_r=0.0,
            wink_l=0.35 * wk, wink_r=wk,
            sparkle=u * math.tau * 2.0,
        ))
    actions.append(("SEXY_WINK", "俏皮月牙抛媚眼 (Wink)", fs))

    # 3. SEXY_GLANCE_L (27 帧 = 1.8s) — 含情左斜睨
    n = 27
    fs = []
    for i in range(n):
        u = i / (n - 1)
        g = bell(u, 0.08, 0.92, hold=0.38)
        fs.append(render_pair(
            pal, iris_tex,
            yaw=-0.34 * g, pitch=-0.02 - 0.03 * g, pup=0.36 + 0.12 * g,
            squint_l=0.28 * g, squint_r=0.20 * g,
            sparkle=u * math.tau,
        ))
    actions.append(("SEXY_GLANCE_L", "含情左斜睨 (左看)", fs))

    # 4. SEXY_GLANCE_R (27 帧 = 1.8s) — 含情右斜睨
    n = 27
    fs = []
    for i in range(n):
        u = i / (n - 1)
        g = bell(u, 0.08, 0.92, hold=0.38)
        fs.append(render_pair(
            pal, iris_tex,
            yaw=0.34 * g, pitch=-0.02 - 0.03 * g, pup=0.36 + 0.12 * g,
            squint_l=0.20 * g, squint_r=0.28 * g,
            sparkle=u * math.tau,
        ))
    actions.append(("SEXY_GLANCE_R", "含情右斜睨 (右看)", fs))

    # 5. SEXY_FLIRT (33 帧 = 2.2s) — 垂眸回眸勾魂直视（全圆水润眼眸 + 瞳孔放大 + 闪烁星芒）
    n = 33
    fs = []
    for i in range(n):
        u = i / (n - 1)
        dip = bell(u, 0.05, 0.48, hold=0.12)
        gaze = bell(u, 0.42, 0.94, hold=0.36)
        yaw = -0.26 * dip + 0.04 * gaze
        pitch = -0.02 - 0.28 * dip + 0.18 * gaze
        pup = 0.36 - 0.06 * dip + 0.30 * gaze
        fs.append(render_pair(
            pal, iris_tex,
            yaw=yaw, pitch=pitch, pup=pup,
            blink_l=0.0, blink_r=0.0,
            sparkle=u * math.tau * 3.0,
        ))
    actions.append(("SEXY_FLIRT", "垂眸回眸勾魂直视", fs))

    # 6. SEXY_LOVE (30 帧 = 2.0s) — 心动微桃心大电眼
    n = 30
    fs = []
    for i in range(n):
        u = i / (n - 1)
        lv = bell(u, 0.08, 0.92, hold=0.42)
        pulse = 0.92 + 0.10 * math.sin(u * math.tau * 3.0)
        fs.append(render_pair(
            pal, iris_tex,
            yaw=0.0, pitch=-0.02 + 0.04 * lv,
            pup=0.36 + 0.30 * lv,
            wink_l=0.55 * lv, wink_r=0.55 * lv,
            heart=min(1.0, lv * pulse),
            sparkle=u * math.tau * 3.0,
        ))
    actions.append(("SEXY_LOVE", "心动微桃心大电眼 (开心/爱意)", fs))

    return actions


def render():
    pal = PALETTES["amethyst"]
    for name, _, frames in build_action_frames(pal, build_palette_iris(pal), fps=15):
        yield save_savi(name, frames, fps=15, quality=84)
