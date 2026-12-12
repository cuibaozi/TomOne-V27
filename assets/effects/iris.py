"""Procedural iris fibers, spherical projection and mechanical aperture animation."""

import math

import numpy as np
from PIL import Image

from savi import EYE_H, EYE_W, FRAME_H, FRAME_W, save_savi


# 2x2 超采样单眼分辨率
SS = 256


# ============================================================================
# 基础数学与噪声工具 (向量化 NumPy，速度快且无锯齿)
# ============================================================================

def smoothstep(edge0, edge1, x):
    t = np.clip((x - edge0) / (edge1 - edge0 + 1e-8), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def lerp(a, b, t):
    return a + (b - a) * t


def sample_polar_strip(tex: np.ndarray, u: np.ndarray, v: np.ndarray) -> np.ndarray:
    """
    双线性采样极坐标贴图 (H, W, 3):
      u ∈ [0, 1) 沿圆周无缝循环
      v ∈ [0, 1] 径向 (v=0 对应图像底边 H-1 = 内圈, v=1 对应图像顶边 0 = 外圈)
    """
    H, W, _ = tex.shape
    fx = (u % 1.0) * W
    fy = (1.0 - np.clip(v, 0.0, 1.0)) * (H - 1.0)

    x0 = np.floor(fx).astype(np.int32) % W
    x1 = (x0 + 1) % W
    y0 = np.clip(np.floor(fy).astype(np.int32), 0, H - 1)
    y1 = np.clip(y0 + 1, 0, H - 1)

    wx = (fx - np.floor(fx))[..., None]
    wy = (fy - np.floor(fy))[..., None]

    c00 = tex[y0, x0]
    c10 = tex[y0, x1]
    c01 = tex[y1, x0]
    c11 = tex[y1, x1]

    c0 = c00 * (1.0 - wx) + c10 * wx
    c1 = c01 * (1.0 - wx) + c11 * wx
    return c0 * (1.0 - wy) + c1 * wy


def make_polar_noise_table(w: int = 512, h: int = 128, seed: int = 42) -> np.ndarray:
    """生成周期性无接缝极坐标多频 fBm 纹理 (H, W) ∈ [0, 1]，用于逼真虹膜放射纤维与隐窝。"""
    rng = np.random.default_rng(seed)
    acc = np.zeros((h, w), dtype=np.float32)
    amp = 0.55
    for freq_u, freq_v in [(12, 3), (28, 6), (64, 12), (128, 22), (220, 36)]:
        grid = rng.random((freq_v + 1, freq_u), dtype=np.float32)
        # 周期采样
        u = np.linspace(0, freq_u, w, endpoint=False)
        v = np.linspace(0, freq_v, h)
        uu, vv = np.meshgrid(u, v)
        x0 = np.floor(uu).astype(np.int32) % freq_u
        x1 = (x0 + 1) % freq_u
        y0 = np.clip(np.floor(vv).astype(np.int32), 0, freq_v)
        y1 = np.clip(y0 + 1, 0, freq_v)
        wx = uu - np.floor(uu)
        wy = vv - np.floor(vv)
        wx = wx * wx * (3.0 - 2.0 * wx)
        wy = wy * wy * (3.0 - 2.0 * wy)
        val = (
            grid[y0, x0] * (1 - wx) * (1 - wy)
            + grid[y0, x1] * wx * (1 - wy)
            + grid[y1, x0] * (1 - wx) * wy
            + grid[y1, x1] * wx * wy
        )
        acc += val * amp
        amp *= 0.52
    acc = (acc - acc.min()) / (acc.max() - acc.min() + 1e-6)
    return acc


def build_procedural_cat_iris(
    inner_rgb: tuple[float, float, float],
    mid_rgb: tuple[float, float, float],
    outer_rgb: tuple[float, float, float],
    limbal_rgb: tuple[float, float, float],
    fiber_tint: tuple[float, float, float],
    seed: int = 7,
    w: int = 640,
    h: int = 160,
) -> np.ndarray:
    """
    生成超写实猫科虹膜极坐标纹理 (H, W, 3)，采用如下坐标：
    y=H-1 (v=0) = 瞳孔内缘，y=0 (v=1) = 虹膜外缘角膜缘环。
    """
    fbm_fine = make_polar_noise_table(w, h, seed=seed)
    fbm_coarse = make_polar_noise_table(w, h, seed=seed + 101)
    # 沿径向拉伸纤维条纹（真实猫虹膜有丝绸般的放射状细纹和斑驳色素点）
    rng = np.random.default_rng(seed + 999)
    # 生成高对比度放射丝线
    ang = np.linspace(0, 2 * math.pi, w, endpoint=False)
    rad = np.linspace(1.0, 0.0, h)  # 顶行 v=1(外缘) → 底行 v=0(内缘)
    AA, RR = np.meshgrid(ang, rad)

    # 纤维扭动偏移（让放射丝微微波浪弯曲，不像尺子画的直线）
    warp = (fbm_coarse - 0.5) * 0.22
    fibers = np.zeros((h, w), dtype=np.float32)
    for k in range(18):
        f = rng.integers(18, 95)
        ph = rng.uniform(0, 2 * math.pi)
        wgt = rng.uniform(0.3, 1.0) / (1.0 + f * 0.025)
        fibers += np.sin(f * (AA + warp) + ph) * wgt
    fibers = (fibers - fibers.min()) / (fibers.max() - fibers.min() + 1e-6)

    # 胶原隐窝环 (collarette) 位于 RR ≈ 0.24~0.38
    collarette = np.exp(-((RR - 0.28 + (fbm_coarse - 0.5) * 0.09) / 0.085) ** 2)

    # 基础径向三段色彩过渡
    c_in = np.array(inner_rgb, dtype=np.float32)
    c_mid = np.array(mid_rgb, dtype=np.float32)
    c_out = np.array(outer_rgb, dtype=np.float32)
    c_lim = np.array(limbal_rgb, dtype=np.float32)
    c_fib = np.array(fiber_tint, dtype=np.float32)

    t1 = smoothstep(0.02, 0.34, RR)[..., None]
    t2 = smoothstep(0.32, 0.84, RR)[..., None]
    t3 = smoothstep(0.80, 0.98, RR)[..., None]

    col = lerp(c_in, c_mid, t1)
    col = lerp(col, c_out, t2)

    # 叠加放射状纤维高光与深色沟壑
    ridge = (fibers ** 1.35 * 0.65 + fbm_fine * 0.35)[..., None]
    col = col * (0.68 + 0.62 * ridge) + c_fib * (ridge ** 2.4) * 0.28 * (1.0 - t3)

    # 叠加中圈亮纤维环 (collarette) 与微细色素斑点
    col = col + c_in * (collarette[..., None] * 0.24 * (0.5 + 0.5 * fbm_fine[..., None]))
    freckles = smoothstep(0.76, 0.92, fbm_coarse)[..., None] * smoothstep(0.15, 0.7, RR)[..., None]
    col = lerp(col, c_lim * 0.65, freckles * 0.32)

    # 外缘深色角膜缘环 (limbal ring) + 瞳孔最内缘微微暗沉立体边
    col = lerp(col, c_lim, t3 * 0.92)
    inner_ao = smoothstep(0.0, 0.08, RR)[..., None]
    col = col * (0.55 + 0.45 * inner_ao)

    return np.clip(col, 0.0, 1.0)


def build_cat_sclera(tint=(0.94, 0.93, 0.89), back_tint=(0.24, 0.14, 0.12), w=400, h=80) -> np.ndarray:
    """柔和自然的猫眼巩膜极坐标贴图（微暖白，边缘略带微血丝和眼窝深暗）。"""
    rad = np.linspace(1.0, 0.0, h)  # 顶=远离虹膜，底=紧贴虹膜
    fbm = make_polar_noise_table(w, h, seed=314)
    vein = smoothstep(0.68, 0.88, fbm) * smoothstep(0.18, 0.75, rad[:, None])
    t_back = smoothstep(0.12, 0.95, rad)[:, None, None]
    c0 = np.array(tint, dtype=np.float32)
    c1 = np.array(back_tint, dtype=np.float32)
    col = lerp(c0, c1, t_back)
    col = lerp(col, np.array([0.72, 0.26, 0.22], dtype=np.float32), vein[..., None] * 0.22)
    # 紧贴虹膜边柔和过渡暗线
    edge = smoothstep(0.0, 0.09, rad)[:, None, None]
    col = col * (0.78 + 0.22 * edge)
    return np.clip(col, 0.0, 1.0)


# ============================================================================
# 3D 球面写实眼球渲染器核心
# ============================================================================

class SphericalEyeGrid:
    """预计算 256x256 屏幕像素对应的 3D 球面法线与坐标，避免每帧重复计算。"""

    def __init__(self, size: int = SS, eye_radius: float = 1.08):
        self.size = size
        lin = np.linspace(-1.0, 1.0, size, dtype=np.float32)
        xx, yy = np.meshgrid(lin, -lin)  # y 向上为正
        self.x = xx
        self.y = yy
        self.r2 = xx * xx + yy * yy
        self.r = np.sqrt(self.r2)

        nx = xx / eye_radius
        ny = yy / eye_radius
        nz2 = np.maximum(0.0, 1.0 - nx * nx - ny * ny)
        nz = np.sqrt(nz2)
        self.nx = nx
        self.ny = ny
        self.nz = nz
        self.in_sphere = (nx * nx + ny * ny) < 0.998

        # 球面柔和环境光遮蔽 (让眼球明显呈球体立体感)
        self.sphere_ao = 0.34 + 0.66 * (nz ** 0.58)
        # 球面柔光漫反射 (左上光源)
        lx, ly, lz = -0.42, 0.52, 0.74
        ndotl = np.clip(nx * lx + ny * ly + nz * lz, 0.0, 1.0)
        self.diffuse = 0.56 + 0.48 * ndotl
        # 边缘菲涅尔湿润反光
        self.fresnel = ((1.0 - nz) ** 3.2) * 0.22


GRID = SphericalEyeGrid(SS, eye_radius=1.08)


def render_eyeball_frame(
    iris_tex: np.ndarray,
    sclera_tex: np.ndarray,
    yaw: float,
    pitch: float,
    pupil_open: float,
    blink: float,
    is_right_eye: bool,
    *,
    iris_angle_rad: float = 0.86,     # 虹膜占球面的张角 (弧度)，猫眼大(~0.96)，人眼适中(~0.60)
    slit_pupil: bool = False,         # True=猫/龙竖瞳，False=圆瞳
    pupil_min_ratio: float = 0.18,    # 最小瞳孔半径占比 (相对虹膜)
    pupil_max_ratio: float = 0.76,    # 最大瞳孔半径占比
    iris_spin: float = 0.0,           # 虹膜自旋偏移 (0..1)
    caustic_color: tuple[float, float, float] = (0.35, 0.95, 0.55),
    caustic_strength: float = 0.42,
    catchlight_style: str = "window", # "window" | "sharp" | "dewy"
    lid_color: tuple[float, float, float] = (0.02, 0.02, 0.025),
    lid_rest_top: float = 0.86,       # 睁眼时上眼睑位置 (1.0=完全看不到眼睑)
    lid_rest_bot: float = -0.92,      # 睁眼时下眼睑位置
    pupil_color: tuple[float, float, float] = (0.015, 0.015, 0.02),
    iris_gain: float = 1.08,
    sclera_gain: float = 0.96,
) -> np.ndarray:
    """渲染单只眼睛 (SS x SS x 3 float32 ∈ [0,1])。"""
    nx, ny, nz = GRID.nx, GRID.ny, GRID.nz

    # 1. 将屏幕 3D 法线反旋转到眼球局部坐标系
    cy, sy = math.cos(-yaw), math.sin(-yaw)
    cp, sp = math.cos(pitch), math.sin(pitch)

    # 先绕 Y 轴 (-yaw)
    rx = nx * cy + nz * sy
    ry = ny
    rz = -nx * sy + nz * cy
    # 再绕 X 轴 (+pitch)
    lx = rx
    ly = ry * cp - rz * sp
    lz = ry * sp + rz * cp

    # 角膜微折射视差（虹膜略凹陷于角膜后方，转动时更有玻璃深度）
    px = lx - 0.055 * nx
    py = ly - 0.055 * ny
    pz = np.sqrt(np.maximum(1e-6, 1.0 - np.clip(px * px + py * py, 0.0, 0.999)))

    phi = np.arccos(np.clip(pz, -1.0, 1.0))  # 0 at front pole
    theta = np.arctan2(py, px)
    u = (theta / (2.0 * math.pi) + iris_spin) % 1.0

    # 2. 采样巩膜 (外圈)
    v_sclera = np.clip((phi - iris_angle_rad * 0.95) / (1.55 - iris_angle_rad * 0.95), 0.0, 1.0)
    sclera_col = sample_polar_strip(sclera_tex, u, v_sclera) * sclera_gain
    sclera_col = sclera_col * (GRID.diffuse[..., None] * GRID.sphere_ao[..., None])

    # 3. 采样虹膜 + 瞳孔遮罩
    # 计算虹膜内坐标 (r_iris ∈ [0, 1])
    r_iris = phi / iris_angle_rad

    if slit_pupil:
        # 真实杏仁状猫科/龙类竖瞳：随 pupil_open 从窄竖缝平滑变为圆润大瞳孔
        open_t = float(np.clip(pupil_open, 0.0, 1.0))
        h_half = lerp(0.58, 0.70, open_t) * iris_angle_rad
        w_half = lerp(pupil_min_ratio, pupil_max_ratio, open_t) * iris_angle_rad
        # 尖端指数：窄时 1.45（锐利杏仁尖角），宽时 1.98（圆润猫瞳）
        exp_p = lerp(1.45, 1.98, open_t ** 0.78)
        ax = np.abs(px) / (w_half + 1e-5)
        ay = np.abs(py) / (h_half + 1e-5)
        p_metric = (ax ** exp_p + ay ** exp_p) ** (1.0 / exp_p)
        # 瞳孔内为 1，外部为 0（丝滑抗锯齿边缘）
        pupil_mask = 1.0 - smoothstep(0.92, 1.06, p_metric)
        # 径向虹膜 UV 从竖瞳边界 (p_metric=1) 平滑过渡到外环 (r_iris=1)
        # 用瞳孔边实际等效半径计算，纤维自然跟随瞳孔伸缩！
        r_p_equiv = phi / np.maximum(p_metric, 1e-4)
        v_iris = np.clip((phi - r_p_equiv) / np.maximum(iris_angle_rad - r_p_equiv, 0.05), 0.0, 1.0)
    else:
        p_rad = lerp(pupil_min_ratio, pupil_max_ratio, float(np.clip(pupil_open, 0.0, 1.0)))
        pupil_mask = 1.0 - smoothstep(p_rad - 0.025, p_rad + 0.025, r_iris)
        v_iris = np.clip((r_iris - p_rad) / max(1.0 - p_rad, 0.05), 0.0, 1.0)

    iris_col = sample_polar_strip(iris_tex, u, v_iris) * iris_gain

    # 4. 虹膜次表面散射焦散光 (光源在左上，光线穿透角膜在虹膜右下方形成玻璃珠亮弧！)
    # 用局部坐标 (px, py) 使焦散随虹膜走，但受世界光方向调制
    caustic_dir = np.clip((px * 0.55 - py * 0.83) / (iris_angle_rad + 1e-5), 0.0, 1.0)
    caustic_ring = smoothstep(0.08, 0.45, v_iris) * (1.0 - smoothstep(0.68, 0.96, v_iris))
    caustic = (caustic_dir ** 1.5) * caustic_ring * caustic_strength
    c_col = np.array(caustic_color, dtype=np.float32)
    iris_col = iris_col * (0.76 + 0.34 * GRID.sphere_ao[..., None]) + c_col * caustic[..., None]

    # 瞳孔深邃微反光
    p_col = np.array(pupil_color, dtype=np.float32) + c_col * 0.04 * (1.0 - smoothstep(0.0, 0.6, r_iris))[..., None]
    iris_with_pupil = lerp(iris_col, p_col, pupil_mask[..., None])

    # 5. 柔和融合虹膜与巩膜（带真实角膜缘半透明过渡）
    iris_mask = 1.0 - smoothstep(0.955, 1.025, r_iris)
    col = lerp(sclera_col, iris_with_pupil, iris_mask[..., None])

    # 6. 眼睑形状 + 上眼睑投射到眼球上的柔和阴影 (极大提升 3D 逼真度！)
    # 左右眼水平镜像（内眼角靠鼻梁，外眼角略微上扬）
    ex = -GRID.x if is_right_eye else GRID.x
    ey = GRID.y

    # 自然弧形上眼睑与下眼睑
    # 眨眼时上眼睑下压 ~82%，下眼睑上托 ~18%，在 y ≈ -0.18 处自然合拢
    b = float(np.clip(blink, 0.0, 1.0))
    meet_y = -0.16
    top_center = lerp(lid_rest_top, meet_y, b)
    bot_center = lerp(lid_rest_bot, meet_y, b)

    # 眼睑弧线（内眼角略低，外眼角略挑，呈现灵动猫眼杏仁轮廓）
    arch_top = top_center - 0.24 * (ex ** 2) - 0.05 * ex
    arch_bot = bot_center + 0.16 * (ex ** 2) + 0.03 * ex

    # 上眼睑下方在眼球上的柔和投影阴影
    dist_below_top = arch_top - ey
    lid_shadow = 0.42 + 0.58 * smoothstep(0.0, 0.36, dist_below_top)
    # 下眼睑边缘也有极浅阴影
    dist_above_bot = ey - arch_bot
    bot_shadow = 0.78 + 0.22 * smoothstep(0.0, 0.16, dist_above_bot)
    col = col * (lid_shadow * bot_shadow)[..., None]

    # 7. 角膜湿润高光 (Catchlight) — 锁定在世界光空间，让眼睛瞬间水灵有活气！
    # 微微随眼球角膜凸起偏移一点点
    gx = GRID.x - yaw * 0.08
    gy = GRID.y - pitch * 0.08
    spec = np.zeros((SS, SS), dtype=np.float32)

    if catchlight_style == "dewy":
        # 柔和大窗光 + 右下圆润副高光 + 极细下缘泪光弧
        wx, wy = (gx + 0.27) / 0.21, (gy - 0.27) / 0.17
        # 弧形柔和窗格
        d_win = np.sqrt((wx + 0.18 * wy * wy) ** 2 + wy * wy)
        spec += (1.0 - smoothstep(0.68, 1.05, d_win)) * 0.96
        # 左下小亮点
        d_s2 = np.hypot((gx + 0.34) / 0.085, (gy - 0.02) / 0.085)
        spec += (1.0 - smoothstep(0.55, 1.0, d_s2)) * 0.75
        # 右下水润反光点
        d_s3 = np.hypot((gx - 0.28) / 0.10, (gy + 0.26) / 0.08)
        spec += (1.0 - smoothstep(0.45, 1.0, d_s3)) * 0.62
        # 下眼睑缘水汪汪泪光带
        tear = np.exp(-((ey - (arch_bot + 0.07)) / 0.045) ** 2) * (1.0 - smoothstep(0.35, 0.85, np.abs(ex)))
        spec += tear * 0.26
    elif catchlight_style == "sharp":
        # 爬虫/机械冷峻锐利窗光
        d1 = np.hypot((gx + 0.26) / 0.14, (gy - 0.30) / 0.09)
        spec += (1.0 - smoothstep(0.55, 0.95, d1)) * 0.92
        d2 = np.hypot((gx - 0.24) / 0.06, (gy + 0.24) / 0.06)
        spec += (1.0 - smoothstep(0.45, 0.95, d2)) * 0.55
    else:
        # 真实摄影棚自然窗光 (略微弯曲的柔光箱 + 微小反光点)
        wx, wy = (gx + 0.26) / 0.16, (gy - 0.28) / 0.13
        d_win = np.sqrt((wx + 0.22 * wy * wy) ** 2 + wy * wy)
        # 轻微柔和边缘，像真实角膜倒映窗户
        spec += (1.0 - smoothstep(0.62, 1.05, d_win)) * 0.88
        # 副高光
        d_s2 = np.hypot((gx - 0.25) / 0.07, (gy + 0.23) / 0.07)
        spec += (1.0 - smoothstep(0.45, 1.0, d_s2)) * 0.42
        # 微弱环境天光漫反射
        sky = np.clip((gy + 0.1) * 0.5, 0.0, 1.0) * GRID.fresnel * 0.35
        spec += sky

    # 角膜高光叠加 (使用屏幕混合避免过曝发死白)
    spec = np.clip(spec, 0.0, 1.0)[..., None]
    col = 1.0 - (1.0 - col) * (1.0 - spec * np.array([0.98, 0.99, 1.0], dtype=np.float32))

    # 8. 眼睑遮罩（柔软抗锯齿 + 极微暗边睫毛线）
    open_top = smoothstep(-0.025, 0.025, arch_top - ey)
    open_bot = smoothstep(-0.025, 0.025, ey - arch_bot)
    lid_open = open_top * open_bot
    # 眼睑边缘微弱暗影轮廓
    lid_rgb = np.array(lid_color, dtype=np.float32)
    col = lerp(lid_rgb, col, lid_open[..., None])

    return np.clip(col, 0.0, 1.0)


# ============================================================================
# 赛博机械 8 叶金属光圈义眼 (独立 PBR 渲染器)
# ============================================================================

def render_cyber_aperture_eye(
    yaw: float,
    pitch: float,
    aperture_open: float,
    scan_phase: float,
    blink: float,
    is_right_eye: bool,
    accent: tuple[float, float, float] = (1.0, 0.14, 0.12),   # 终结者猩红
    hud_color: tuple[float, float, float] = (0.08, 0.90, 1.0), # 冰青 HUD
) -> np.ndarray:
    """
    硬核赛博机械光圈义眼：
    - 3D 拉丝钛合金眼球外壳 + 外环发光能量槽
    - 8 片真实几何交错金属光圈叶片随 aperture_open 平滑旋开/收拢
    - 深邃猩红多镜片光学镜头 + 旋转微距 HUD 刻度 + 机械快门眨眼
    """
    nx, ny, nz = GRID.nx, GRID.ny, GRID.nz
    cy, sy = math.cos(-yaw * 0.85), math.sin(-yaw * 0.85)
    cp, sp = math.cos(pitch * 0.85), math.sin(pitch * 0.85)
    rx = nx * cy + nz * sy
    ry = ny
    rz = -nx * sy + nz * cy
    lx = rx
    ly = ry * cp - rz * sp
    lz = ry * sp + rz * cp

    # 投影到机械镜头平面
    u = lx / (np.maximum(lz, 0.25) ** 0.35)
    v = ly / (np.maximum(lz, 0.25) ** 0.35)
    r = np.hypot(u, v)
    ang = np.arctan2(v, u)

    c_acc = np.array(accent, dtype=np.float32)
    c_hud = np.array(hud_color, dtype=np.float32)

    # 1. 拉丝钛合金机械巩膜外壳
    brush = 0.5 + 0.5 * np.sin(r * 115.0 + np.sin(ang * 6.0) * 0.6)
    ring_groove = smoothstep(0.015, 0.0, np.abs(r - 0.86)) + smoothstep(0.012, 0.0, np.abs(r - 0.72))
    metal_base = np.array([0.16, 0.19, 0.23], dtype=np.float32) * (0.78 + 0.28 * brush[..., None])
    # 金属各向异性高光
    aniso = (np.abs(np.cos(ang * 2.0 + 0.7)) ** 2.5) * 0.26
    shell = (metal_base + aniso[..., None] * np.array([0.55, 0.65, 0.78], dtype=np.float32)) * GRID.diffuse[..., None] * GRID.sphere_ao[..., None]
    shell = shell * (1.0 - 0.55 * ring_groove[..., None])

    # 外围冰青 HUD 刻度环 (缓慢旋转)
    spin = scan_phase * (1.0 if not is_right_eye else -1.0)
    tick_ang = (ang + spin) % (2 * math.pi)
    ticks = smoothstep(0.55, 0.92, np.cos(tick_ang * 24.0)) * smoothstep(0.032, 0.008, np.abs(r - 0.79))
    arc_seg = smoothstep(0.15, 0.5, np.sin(tick_ang * 3.0)) * smoothstep(0.018, 0.004, np.abs(r - 0.86))
    shell = shell + c_hud * ((ticks * 0.72 + arc_seg * 0.55)[..., None])

    # 2. 中心深邃光学镜头 (位于光圈叶片后方)
    lens_r = r / 0.62
    # 镜头玻璃同心镀膜光晕
    core_glow = np.exp(-(lens_r / 0.26) ** 2) * 1.45
    mid_ring = np.exp(-((lens_r - 0.36) / 0.075) ** 2) * 0.95
    scan_ring = np.exp(-((lens_r - (0.15 + 0.45 * (0.5 + 0.5 * math.sin(scan_phase * 2.0)))) / 0.04) ** 2) * 0.65
    # 极精细十字准星
    cross = (
        (smoothstep(0.016, 0.003, np.abs(u)) + smoothstep(0.016, 0.003, np.abs(v)))
        * smoothstep(0.12, 0.22, lens_r)
        * (1.0 - smoothstep(0.52, 0.65, lens_r))
    )
    lens_col = (
        np.array([0.04, 0.01, 0.015], dtype=np.float32)
        + c_acc * (core_glow + mid_ring * 0.85 + scan_ring * 0.6)[..., None]
        + np.array([1.0, 0.88, 0.65], dtype=np.float32) * (np.exp(-(lens_r / 0.11) ** 2) * 0.85)[..., None]
        + c_hud * (cross * 0.38)[..., None]
    )

    # 3. 8 片真实单反光圈交错金属叶片！(按扇区独立绘制每片叶片的边缘与受光，不互相穿透画成星芒)
    n_blades = 8
    r_ap = lerp(0.15, 0.46, float(np.clip(aperture_open, 0.0, 1.0)))
    blade_rot = lerp(0.52, 0.0, float(np.clip(aperture_open, 0.0, 1.0)))

    # 用正八边形有向距离定义中心光圈孔
    max_d = np.full((SS, SS), -1e9, dtype=np.float32)
    blade_idx = np.zeros((SS, SS), dtype=np.int32)
    blade_seam = np.zeros((SS, SS), dtype=np.float32)
    blade_shade = np.zeros((SS, SS), dtype=np.float32)

    for k in range(n_blades):
        a = k * (2.0 * math.pi / n_blades) + blade_rot
        ca, sa = math.cos(a), math.sin(a)
        # 切线法向 (ca, sa)，切线方向 (-sa, ca)
        dist = u * ca + v * sa - r_ap
        tang = -u * sa + v * ca
        # 每片叶片覆盖半平面 dist > 0 且沿切线顺时针延伸 (tang >= -0.02)，自然形成循环叠压！
        closer = (dist > max_d)
        max_d = np.maximum(max_d, dist)

        # 叠压缝只出现在叶片前缘 (dist≈0 且 tang >= -0.04)
        # 这样每条叶片边只画到相邻叶片的顶点处就戛然而止，绝不会画成穿透五角星！
        seam_k = np.exp(-((dist - 0.004) / 0.011) ** 2) * smoothstep(-0.08, 0.04, tang) * smoothstep(0.66, 0.50, tang)
        blade_seam = np.maximum(blade_seam, seam_k)

        # 用叠压顺序分配每片金属叶片的独立角度受光
        sector_ang = (ang - blade_rot) % (2.0 * math.pi)
        # 叶片扇区随半径微微螺旋偏转，呈现真实单反涡轮光圈纹路
        spiral_sector = ((sector_ang + np.maximum(0.0, r - r_ap) * 1.15) / (2.0 * math.pi / n_blades)).astype(np.int32) % n_blades
        blade_idx = np.where(closer, k, blade_idx)

    # 最终光圈开孔遮罩
    inside_aperture = 1.0 - smoothstep(-0.012, 0.012, max_d)
    # 沿内孔八边形边缘加一圈冷金属亮倒角
    ap_rim = np.exp(-((max_d - 0.008) / 0.013) ** 2)

    # 叶片仅存在于 r ∈ [r_ap, 0.68] 环形腔内
    in_cavity = 1.0 - smoothstep(0.65, 0.69, r)
    blade_mask = in_cavity * (1.0 - inside_aperture)

    # 每片叶片独立金属拉丝方向与明暗层次（相邻叶片明暗交错，金属立体感拉满）
    leaf_ang = spiral_sector.astype(np.float32) * (2.0 * math.pi / n_blades) + blade_rot
    blade_shade = 0.50 + 0.45 * (np.cos(leaf_ang) * (-0.55) + np.sin(leaf_ang) * 0.80)
    # 扇区之间的物理拼接黑缝
    frac_sec = ((ang - blade_rot + np.maximum(0.0, r - r_ap) * 1.15) / (2.0 * math.pi / n_blades)) % 1.0
    inter_seam = smoothstep(0.06, 0.0, frac_sec) + smoothstep(0.94, 1.0, frac_sec)

    brush_b = 0.86 + 0.14 * np.sin((u * np.cos(leaf_ang) + v * np.sin(leaf_ang)) * 75.0)
    blade_col = (
        np.array([0.14, 0.17, 0.22], dtype=np.float32)
        * (0.55 + 0.78 * blade_shade[..., None])
        * brush_b[..., None]
        * (1.0 - 0.55 * inter_seam[..., None])
        + np.array([0.55, 0.68, 0.82], dtype=np.float32) * (ap_rim * 0.55 + blade_seam * 0.25)[..., None]
        + c_acc * (ap_rim * 0.28)[..., None]
    )

    # 组合：外钛壳 + 内腔镜头 + 8 片金属叶片
    col = lerp(shell, lens_col, in_cavity[..., None])
    col = lerp(col, blade_col, blade_mask[..., None])

    # 4. 镜头蓝宝石防反光镀膜玻璃高光
    gx = GRID.x - yaw * 0.08
    gy = GRID.y - pitch * 0.08
    d1 = np.hypot((gx + 0.25) / 0.18, (gy - 0.27) / 0.11)
    d2 = np.hypot((gx - 0.24) / 0.07, (gy + 0.24) / 0.07)
    glass = (1.0 - smoothstep(0.58, 1.0, d1)) * 0.78 + (1.0 - smoothstep(0.45, 1.0, d2)) * 0.35
    col = 1.0 - (1.0 - col) * (1.0 - glass[..., None] * np.array([0.85, 0.95, 1.0], dtype=np.float32))

    # 5. 机械金属双闸门眨眼
    b = float(np.clip(blink, 0.0, 1.0))
    top_y = lerp(0.95, 0.0, b)
    bot_y = lerp(-0.95, 0.0, b)
    ey = GRID.y
    open_m = smoothstep(-0.02, 0.02, top_y - ey) * smoothstep(-0.02, 0.02, ey - bot_y)
    # 闸门金属亮边
    seam = (np.exp(-((ey - top_y) / 0.025) ** 2) + np.exp(-((ey - bot_y) / 0.025) ** 2)) * (0.2 + 0.8 * b)
    shutter_col = np.array([0.05, 0.06, 0.08], dtype=np.float32)
    col = lerp(shutter_col, col, open_m[..., None]) + c_hud * (seam * 0.35)[..., None]

    return np.clip(col, 0.0, 1.0)


# ============================================================================
# 生物级眼球动作编排器 (无缝 6 秒循环 @ 20fps = 120 帧)
# ============================================================================

def eval_blink(t: float, centers: list[float]) -> float:
    """快闭 (0.09s) → 停顿 (0.04s) → 柔睁 (0.17s) 的真实眨眼曲线。"""
    v = 0.0
    for c in centers:
        dt = t - c
        if -0.10 <= dt < 0.0:
            x = (dt + 0.10) / 0.10
            b = x * x * (3.0 - 2.0 * x)
        elif 0.0 <= dt < 0.04:
            b = 1.0
        elif 0.04 <= dt <= 0.22:
            x = 1.0 - (dt - 0.04) / 0.18
            b = x * x * (3.0 - 2.0 * x)
        else:
            b = 0.0
        v = max(v, b)
    return v


def eval_saccade_track(t: float, keyframes: list[tuple[float, float, float, float]]) -> tuple[float, float, float]:
    """
    生物级眼球扫视轨道：
    keyframes = [(time_s, yaw_rad, pitch_rad, pupil_open), ...]
    注视点之间用快速 0.16s 扫视切过去，其余时间保持注视并叠加极轻微活物微颤！
    """
    n = len(keyframes)
    # 找到当前区间
    idx = 0
    for i in range(n - 1):
        if keyframes[i][0] <= t <= keyframes[i + 1][0]:
            idx = i
            break
    t0, y0, p0, u0 = keyframes[idx]
    t1, y1, p1, u1 = keyframes[idx + 1]
    dt = t - t0
    dur = max(1e-4, t1 - t0)
    # 眼球扫视在前 0.18s 快速到位，瞳孔平滑呼吸过渡
    s_t = min(1.0, dt / min(0.18, dur))
    s_ease = 1.0 - (1.0 - s_t) ** 3  # cubic-out 快速精准落点
    p_ease = smoothstep(0.0, 1.0, dt / dur)

    yaw = y0 + (y1 - y0) * s_ease
    pitch = p0 + (p1 - p0) * s_ease
    pupil = u0 + (u1 - u0) * p_ease

    # 极细微生理微颤 (micro-saccade / breathing drift)，周期严格对齐 6.0s 保证无缝循环
    w = 2.0 * math.pi * (t / 6.0)
    yaw += 0.012 * math.sin(w * 2.0) + 0.006 * math.cos(w * 5.0)
    pitch += 0.010 * math.cos(w * 3.0) + 0.005 * math.sin(w * 4.0)
    pupil = float(np.clip(pupil + 0.03 * math.sin(w * 2.0), 0.0, 1.0))
    return yaw, pitch, pupil


# 三种不同性格的 6 秒无缝眼球 choreography
TRACK_CURIOUS_CAT = [
    (0.00,  0.00,  0.02, 0.52),  # 正视观众（好奇）
    (0.85,  0.00,  0.02, 0.62),  # 瞳孔微微放大对焦
    (1.25, -0.34,  0.14, 0.42),  # 敏捷瞥向左上
    (2.15, -0.32,  0.12, 0.36),  # 凝视左上，竖瞳略收细
    (2.60,  0.34,  0.06, 0.46),  # 快速扫到右侧
    (3.55,  0.32,  0.04, 0.40),  # 停留观察
    (4.05,  0.00,  0.00, 0.72),  # 回正看你！瞳孔惊喜放大
    (4.95, -0.18, -0.14, 0.55),  # 微微低头向左看
    (5.55,  0.00,  0.02, 0.52),  # 回到起点无缝衔接
    (6.00,  0.00,  0.02, 0.52),
]


TRACK_DEWY = [
    (0.00,  0.00,  0.06, 0.78),  # 水汪汪正视卖萌
    (1.10,  0.00,  0.08, 0.88),  # 瞳孔放大到极致（楚楚可怜）
    (1.75, -0.22,  0.15, 0.82),  # 乖巧歪眼看左上
    (2.65,  0.22,  0.14, 0.84),  # 乖巧看右上
    (3.55,  0.00,  0.08, 0.92),  # 再次正视闪闪发光
    (4.70,  0.00, -0.04, 0.80),  # 轻轻害羞低眸
    (5.45,  0.00,  0.06, 0.78),  # 回正
    (6.00,  0.00,  0.06, 0.78),
]

TRACK_CYBER_SCAN = [
    (0.00,  0.00,  0.00, 0.58),  # 居中待机
    (0.85,  0.00,  0.00, 0.18),  # 光圈猛缩对焦！
    (1.45,  0.00,  0.00, 0.85),  # 光圈全开进光
    (2.05, -0.35,  0.10, 0.45),  # 左扫锁定
    (2.90, -0.35,  0.10, 0.22),  # 缩光圈测距
    (3.45,  0.35, -0.08, 0.65),  # 右扫
    (4.30,  0.35, -0.08, 0.25),  # 缩光圈锁定
    (4.95,  0.00,  0.00, 0.78),  # 回正解锁
    (5.60,  0.00,  0.00, 0.58),
    (6.00,  0.00,  0.00, 0.58),
]


def to_pil_pair(left_f: np.ndarray, right_f: np.ndarray) -> Image.Image:
    l_u8 = np.clip(left_f * 255.0 + 0.5, 0, 255).astype(np.uint8)
    r_u8 = np.clip(right_f * 255.0 + 0.5, 0, 255).astype(np.uint8)
    l_im = Image.fromarray(l_u8).resize((EYE_W, EYE_H), Image.Resampling.LANCZOS)
    r_im = Image.fromarray(r_u8).resize((EYE_W, EYE_H), Image.Resampling.LANCZOS)
    canvas = Image.new("RGB", (FRAME_W, FRAME_H), (0, 0, 0))
    canvas.paste(l_im, (0, 0))
    canvas.paste(r_im, (EYE_W, 0))
    return canvas


def render():
    fps = 20
    duration_s = 6.0
    # 预构程序化猫眼高精贴图
    cat_green_iris = build_procedural_cat_iris(
        inner_rgb=(0.95, 0.78, 0.22),   # 内圈温暖金琥珀
        mid_rgb=(0.24, 0.86, 0.42),     # 主体宝石翡翠绿
        outer_rgb=(0.06, 0.46, 0.30),   # 外圈深森林绿
        limbal_rgb=(0.02, 0.11, 0.08),  # 角膜缘深墨绿
        fiber_tint=(0.78, 1.00, 0.58),
        seed=17,
    )
    cat_amber_iris = build_procedural_cat_iris(
        inner_rgb=(1.00, 0.90, 0.40),   # 亮蜜金
        mid_rgb=(0.96, 0.56, 0.08),     # 浓郁琥珀橙金
        outer_rgb=(0.58, 0.20, 0.03),   # 焦糖铜棕
        limbal_rgb=(0.14, 0.04, 0.01),  # 深棕缘环
        fiber_tint=(1.00, 0.86, 0.42),
        seed=29,
    )
    cat_blue_iris = build_procedural_cat_iris(
        inner_rgb=(0.82, 0.96, 1.00),   # 冰晶浅银蓝
        mid_rgb=(0.18, 0.68, 0.98),     # 布偶猫宝石蓝
        outer_rgb=(0.05, 0.28, 0.68),   # 深海钴蓝
        limbal_rgb=(0.02, 0.07, 0.22),  # 午夜蓝缘环
        fiber_tint=(0.72, 0.94, 1.00),
        seed=53,
    )
    dewy_iris = build_procedural_cat_iris(
        inner_rgb=(0.48, 0.98, 0.68),   # 清澈薄荷绿
        mid_rgb=(0.12, 0.78, 0.48),     # 鲜润绿宝石
        outer_rgb=(0.04, 0.40, 0.38),   # 青翠边缘
        limbal_rgb=(0.02, 0.14, 0.16),
        fiber_tint=(0.85, 1.00, 0.88),
        seed=88,
    )
    cat_sclera = build_cat_sclera()
    white_sclera = build_cat_sclera(tint=(0.98, 0.98, 0.97), back_tint=(0.68, 0.72, 0.76))

    # 1. REAL_CAT_GREEN — 写实翡翠绿真猫眼
    def f_cat_green(i, t):
        yaw, pitch, pup = eval_saccade_track(t, TRACK_CURIOUS_CAT)
        blk = eval_blink(t, [1.85, 4.65])
        # 双眼轻微内聚对焦 (+0.04 / -0.04)
        l = render_eyeball_frame(
            cat_green_iris, cat_sclera, yaw + 0.04, pitch, pup, blk, False,
            iris_angle_rad=0.98, slit_pupil=True, pupil_min_ratio=0.11, pupil_max_ratio=0.44,
            caustic_color=(0.45, 1.0, 0.55), caustic_strength=0.48, catchlight_style="window",
        )
        r = render_eyeball_frame(
            cat_green_iris, cat_sclera, yaw - 0.04, pitch, pup, blk, True,
            iris_angle_rad=0.98, slit_pupil=True, pupil_min_ratio=0.11, pupil_max_ratio=0.44,
            caustic_color=(0.45, 1.0, 0.55), caustic_strength=0.48, catchlight_style="window",
        )
        return to_pil_pair(l, r)

    # 2. REAL_CAT_AMBER — 写实琥珀金真猫眼
    def f_cat_amber(i, t):
        yaw, pitch, pup = eval_saccade_track(t, TRACK_CURIOUS_CAT)
        blk = eval_blink(t, [2.10, 5.00])
        l = render_eyeball_frame(
            cat_amber_iris, cat_sclera, yaw + 0.04, pitch, pup, blk, False,
            iris_angle_rad=0.98, slit_pupil=True, pupil_min_ratio=0.11, pupil_max_ratio=0.44,
            caustic_color=(1.0, 0.78, 0.22), caustic_strength=0.50, catchlight_style="window",
        )
        r = render_eyeball_frame(
            cat_amber_iris, cat_sclera, yaw - 0.04, pitch, pup, blk, True,
            iris_angle_rad=0.98, slit_pupil=True, pupil_min_ratio=0.11, pupil_max_ratio=0.44,
            caustic_color=(1.0, 0.78, 0.22), caustic_strength=0.50, catchlight_style="window",
        )
        return to_pil_pair(l, r)

    # 3. REAL_CAT_ODD — 写实蓝金异瞳真猫眼（左冰蓝 + 右琥珀金）
    def f_cat_odd(i, t):
        yaw, pitch, pup = eval_saccade_track(t, TRACK_CURIOUS_CAT)
        blk = eval_blink(t, [1.95, 4.80])
        l = render_eyeball_frame(
            cat_blue_iris, cat_sclera, yaw + 0.04, pitch, pup, blk, False,
            iris_angle_rad=0.98, slit_pupil=True, pupil_min_ratio=0.11, pupil_max_ratio=0.44,
            caustic_color=(0.45, 0.88, 1.0), caustic_strength=0.48, catchlight_style="window",
        )
        r = render_eyeball_frame(
            cat_amber_iris, cat_sclera, yaw - 0.04, pitch, pup, blk, True,
            iris_angle_rad=0.98, slit_pupil=True, pupil_min_ratio=0.11, pupil_max_ratio=0.44,
            caustic_color=(1.0, 0.78, 0.22), caustic_strength=0.50, catchlight_style="window",
        )
        return to_pil_pair(l, r)

    # 水润萌眼。PIXAR_CAT 是机身已有的素材文件名，虹膜和眼白均由本地算法生成。
    def f_dewy(i, t):
        yaw, pitch, pup = eval_saccade_track(t, TRACK_DEWY)
        blk = eval_blink(t, [2.25, 4.85])
        opts = dict(
            iris_angle_rad=0.92, pupil_min_ratio=0.38, pupil_max_ratio=0.58,
            caustic_color=(0.45, 1.0, 0.78), caustic_strength=0.60, catchlight_style="dewy",
            lid_rest_top=0.92, lid_rest_bot=-0.94, iris_gain=1.18,
        )
        left = render_eyeball_frame(dewy_iris, white_sclera, yaw + 0.05, pitch, pup, blk, False, **opts)
        right = render_eyeball_frame(dewy_iris, white_sclera, yaw - 0.05, pitch, pup, blk, True, **opts)
        return to_pil_pair(left, right)

    # 5. CYBER_IRIS — 硬核赛博 8 叶金属机械光圈义眼
    def f_cyber_iris(i, t):
        yaw, pitch, ap = eval_saccade_track(t, TRACK_CYBER_SCAN)
        blk = eval_blink(t, [3.25])
        scan_ph = 2.0 * math.pi * (t / duration_s)
        l = render_cyber_aperture_eye(yaw + 0.03, pitch, ap, scan_ph, blk, False)
        r = render_cyber_aperture_eye(yaw - 0.03, pitch, ap, scan_ph, blk, True)
        return to_pil_pair(l, r)

    for name, fn in (("REAL_CAT_GREEN", f_cat_green), ("REAL_CAT_AMBER", f_cat_amber),
                     ("REAL_CAT_ODD", f_cat_odd), ("CYBER_IRIS", f_cyber_iris),
                     ("PIXAR_CAT", f_dewy)):
        frames = [fn(i, i / fps) for i in range(int(fps * duration_s))]
        yield save_savi(name, frames, fps, quality=82)
