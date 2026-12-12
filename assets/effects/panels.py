"""Double-screen sequences for timers, status panels and weather."""

import math

from PIL import Image, ImageDraw, ImageFont

from savi import FRAME_H, FRAME_W, encode_baseline_jpeg, pack_savi


FPS = 20
SS = 2  # 2x supersampling: render at 512x256 -> LANCZOS downsample to 256x128
W2, H2 = FRAME_W * SS, FRAME_H * SS
EW, EH = 128 * SS, 128 * SS  # 256x256 per eye


def new_canvas(bg=(5, 8, 16)) -> tuple[Image.Image, ImageDraw.ImageDraw]:
    img = Image.new("RGB", (W2, H2), bg)
    return img, ImageDraw.Draw(img, "RGBA")


def finish_frame(img: Image.Image, quality: int = 78) -> bytes:
    small = img.resize((FRAME_W, FRAME_H), Image.Resampling.LANCZOS)
    return encode_baseline_jpeg(small, quality=quality)


def draw_centered_text(d: ImageDraw.ImageDraw, cx: int, cy: int, text: str, font, fill, shadow=(0, 0, 0, 210)):
    bbox = d.textbbox((0, 0), text, font=font)
    tw, th = bbox[2] - bbox[0], bbox[3] - bbox[1]
    x = cx - tw // 2 - bbox[0]
    y = cy - th // 2 - bbox[1]
    if shadow:
        d.text((x + 2, y + 2), text, font=font, fill=shadow)
    d.text((x, y), text, font=font, fill=fill)


def draw_glossy_cat_eye(
    d: ImageDraw.ImageDraw,
    ox: int,
    iris_rgb=(45, 225, 115),
    pupil_dx: float = 0.0,
    pupil_dy: float = 0.0,
    blink: float = 0.0,
    pupil_w_ratio: float = 0.28,
    happy_curve: bool = False,
    watery: bool = False,
    visor: bool = False,
    sunglasses: bool = False,
    frame_phase: float = 0.0,
):
    """在 [ox, ox+256) x [0, 256) 内绘制高质感立体猫眼。"""
    cx, cy = ox + 128, 128
    # 深色背景晕染
    for r, a in [(122, 45), (108, 80), (96, 120)]:
        d.ellipse(
            [cx - r, cy - r, cx + r, cy + r],
            fill=(iris_rgb[0] // 8, iris_rgb[1] // 8, iris_rgb[2] // 8, a),
        )

    if happy_curve:
        # 开心弯弯月牙笑眼 + 腮红 + 闪星
        d.ellipse([cx - 88, cy + 30, cx - 32, cy + 68], fill=(255, 95, 145, 90))
        d.ellipse([cx + 32, cy + 30, cx + 88, cy + 68], fill=(255, 95, 145, 90))
        d.arc([cx - 82, cy - 42, cx + 82, cy + 92], 195, 345, fill=iris_rgb + (255,), width=22)
        d.arc([cx - 78, cy - 38, cx + 78, cy + 88], 200, 340, fill=(255, 255, 255, 180), width=6)
        # 漂浮小爱心/星星
        bob = int(math.sin(frame_phase * 2 * math.pi) * 10)
        for sx, sy, col in [(cx - 72, cy - 68 + bob, (255, 120, 180)), (cx + 72, cy - 58 - bob, (255, 230, 90))]:
            d.ellipse([sx - 10, sy - 10, sx + 10, sy + 10], fill=col)
            d.ellipse([sx - 4, sy - 4, sx + 4, sy + 4], fill=(255, 255, 255))
        return

    # 眼白/巩膜微光环
    d.ellipse([cx - 96, cy - 96, cx + 96, cy + 96], fill=(18, 26, 36, 255), outline=(iris_rgb[0] // 2, iris_rgb[1] // 2, iris_rgb[2] // 2, 200), width=4)

    # 虹膜同心渐变
    icx = int(cx + pupil_dx * 26)
    icy = int(cy + pupil_dy * 22)
    r_iris = 82
    for step in range(8, 0, -1):
        rr = int(r_iris * step / 8)
        f = 0.35 + 0.65 * (1.0 - step / 8.0)
        col = (
            min(255, int(iris_rgb[0] * f)),
            min(255, int(iris_rgb[1] * f)),
            min(255, int(iris_rgb[2] * f)),
            255,
        )
        d.ellipse([icx - rr, icy - rr, icx + rr, icy + rr], fill=col)

    # 放射状虹膜纹理
    for k in range(24):
        ang = k * (2 * math.pi / 24)
        x1 = icx + int(math.cos(ang) * 24)
        y1 = icy + int(math.sin(ang) * 24)
        x2 = icx + int(math.cos(ang) * (r_iris - 4))
        y2 = icy + int(math.sin(ang) * (r_iris - 4))
        d.line([x1, y1, x2, y2], fill=(255, 255, 255, 36), width=2)

    # 猫眼竖瞳孔
    pw = max(12, int(r_iris * pupil_w_ratio))
    ph = int(r_iris * 0.72)
    d.ellipse([icx - pw, icy - ph, icx + pw, icy + ph], fill=(6, 8, 12, 255))

    # 双高光反光点（瞬间变活物！）
    d.ellipse([icx - 36, icy - 44, icx - 10, icy - 18], fill=(255, 255, 255, 235))
    d.ellipse([icx + 18, icy + 18, icx + 32, icy + 32], fill=(255, 255, 255, 165))

    if watery:
        # 委屈水汪汪泪光 + 晃动泪珠
        shimmer = int(math.sin(frame_phase * 2 * math.pi) * 6)
        d.arc([cx - 82, cy - 20, cx + 82, cy + 84], 15, 165, fill=(140, 225, 255, 190), width=10)
        d.ellipse([cx - 48, cy + 44 + shimmer, cx - 22, cy + 72 + shimmer], fill=(150, 230, 255, 230))
        d.ellipse([cx - 42, cy + 50 + shimmer, cx - 34, cy + 58 + shimmer], fill=(255, 255, 255, 240))
        # 八字委屈眉
        d.line([cx - 84, cy - 52, cx - 10, cy - 88], fill=(10, 14, 22, 255), width=26)

    if visor:
        # 专注赛博护目扫描线
        scan_y = int(42 + ((frame_phase * 172) % 172))
        d.rectangle([ox + 26, scan_y, ox + 230, scan_y + 4], fill=(90, 245, 255, 120))
        d.arc([cx - 104, cy - 104, cx + 104, cy + 104], 200, 340, fill=(90, 245, 255, 170), width=4)
        d.arc([cx - 104, cy - 104, cx + 104, cy + 104], 20, 160, fill=(90, 245, 255, 170), width=4)

    if sunglasses:
        # 酷炫反光墨镜（晴天专属）
        d.rounded_rectangle([ox + 20, 62, ox + 236, 186], radius=34, fill=(12, 16, 26, 215), outline=(255, 200, 60, 255), width=7)
        glint = int(-40 + frame_phase * 260)
        d.polygon(
            [(ox + glint, 68), (ox + glint + 34, 68), (ox + glint - 20, 180), (ox + glint - 54, 180)],
            fill=(255, 255, 255, 95),
        )
        d.rectangle([ox + 230, 94, ox + 256, 112], fill=(255, 200, 60, 255))

    # 眨眼上眼睑遮罩
    if blink > 0.01:
        lid_h = int(216 * blink)
        d.rectangle([ox, 0, ox + 256, 20 + lid_h], fill=(5, 8, 16, 255))
        d.line([ox + 20, 20 + lid_h, ox + 236, 20 + lid_h], fill=(iris_rgb[0], iris_rgb[1], iris_rgb[2], 180), width=4)


# ==============================================================================
# 1. DUAL_PORTAL: 蓝/橙跨屏传送门 + 发光小鱼干穿越鼻梁
# ==============================================================================
def gen_dual_portal() -> list[bytes]:
    n = 60
    frames = []
    for i in range(n):
        t = i / n
        img, d = new_canvas((6, 9, 20))

        # 星空微粒
        for k in range(18):
            px = (k * 73 + i * 2) % W2
            py = (k * 41 + 19) % H2
            d.ellipse([px - 2, py - 2, px + 2, py + 2], fill=(130, 170, 230, 90))

        # 左眼右侧：旋转蓝色传送门 (靠近鼻梁 x=204)
        # 右眼左侧：旋转橙色传送门 (靠近鼻梁 x=308)
        for cx, c_out, c_in, dir_sign in [
            (206, (30, 150, 255), (140, 245, 255), 1),
            (306, (255, 115, 20), (255, 230, 120), -1),
        ]:
            cy = 128
            for rr, a in [(98, 40), (84, 80), (70, 140)]:
                d.ellipse([cx - rr * 0.45, cy - rr, cx + rr * 0.45, cy + rr], fill=c_out + (a,))
            d.ellipse([cx - 34, cy - 82, cx + 34, cy + 82], fill=(6, 10, 22, 245), outline=c_out + (255,), width=10)
            d.ellipse([cx - 26, cy - 72, cx + 26, cy + 72], outline=c_in + (230,), width=5)
            # 旋转传送门能量弧
            ang = int((t * 360 * 2 * dir_sign) % 360)
            d.arc([cx - 42, cy - 90, cx + 42, cy + 90], ang, ang + 110, fill=c_in + (255,), width=6)
            d.arc([cx - 42, cy - 90, cx + 42, cy + 90], ang + 180, ang + 290, fill=c_out + (255,), width=6)

        # 小鱼干位置：从左眼左边缘飞入蓝色传送门(x=206)，立刻从右眼橙色传送门(x=306)冲出飞向右边缘！
        # 把周期分成连续穿行轨迹：x_virt in [20 .. 492]，跳过门缝 [214 .. 298] 制造瞬间虫洞穿越！
        p = t
        if p < 0.45:
            fx = 26 + (p / 0.45) * 186  # 左眼飞进蓝门
            fy = 128 + math.sin(p * 4 * math.pi) * 26
        elif p < 0.90:
            fx = 304 + ((p - 0.45) / 0.45) * 184  # 从橙门冲出飞向右眼外侧
            fy = 128 + math.sin(p * 4 * math.pi) * 26
        else:
            # 折返微光能量脉冲
            fx = 488 - ((p - 0.90) / 0.10) * 184
            fy = 128 - math.sin((p - 0.90) * 10 * math.pi) * 44

        # 发光尾迹
        for tr in range(1, 7):
            tx = fx - tr * 14 if p < 0.90 else fx + tr * 12
            if 10 < tx < 220 or 292 < tx < 502:
                rr = max(3, 14 - tr * 2)
                col = (90, 235, 255, 190 - tr * 26) if tx < 256 else (255, 200, 70, 190 - tr * 26)
                d.ellipse([tx - rr, fy - rr, tx + rr, fy + rr], fill=col)

        # 绘制超可爱发光黄金小鱼干（仅在门外可见部分，产生进门被切半、出门长出来的真传送门效果！）
        fx_i, fy_i = int(fx), int(fy)
        body_col = (255, 215, 65, 255)
        fin_col = (255, 140, 40, 255)
        # 鱼身
        d.ellipse([fx_i - 28, fy_i - 16, fx_i + 28, fy_i + 16], fill=body_col, outline=(255, 250, 210, 255), width=3)
        # 鱼尾
        d.polygon([(fx_i - 24, fy_i), (fx_i - 46, fy_i - 18), (fx_i - 46, fy_i + 18)], fill=fin_col)
        # 鱼眼
        d.ellipse([fx_i + 10, fy_i - 6, fx_i + 18, fy_i + 2], fill=(15, 20, 35, 255))
        # 遮罩门后黑洞区，让小鱼干完美“钻进蓝门、吐出橙门”
        d.rectangle([214, 0, 298, H2], fill=(6, 9, 20, 255))
        # 重绘两道门前边缘高光
        d.arc([206 - 34, 128 - 82, 206 + 34, 128 + 82], 270, 90, fill=(140, 245, 255, 255), width=7)
        d.arc([306 - 34, 128 - 82, 306 + 34, 128 + 82], 90, 270, fill=(255, 220, 100, 255), width=7)

        frames.append(finish_frame(img))
    return frames


# ==============================================================================
# 2. DUAL_CHASE: 跨屏追红激光点（双猫眼瞳孔同步实时追踪！）
# ==============================================================================
def gen_dual_chase() -> list[bytes]:
    n = 80
    frames = []
    trail = []
    for i in range(n):
        t = i / n
        img, d = new_canvas((4, 8, 14))

        # 激光红点 8 字形横跨左右双眼 (x: 32..480, y: 42..214)
        lx = 256 + math.sin(t * 2 * math.pi) * 224
        ly = 128 + math.sin(t * 4 * math.pi) * 76
        trail.append((lx, ly))
        if len(trail) > 9:
            trail.pop(0)

        # 计算左右两眼相对目标的凝视向量 (归一化到 -1..1)
        blink = 0.0
        if 36 <= i <= 40:
            blink = math.sin((i - 36) / 4.0 * math.pi)

        for ox in (0, 256):
            ecx = ox + 128
            dx = max(-1.0, min(1.0, (lx - ecx) / 180.0))
            dy = max(-1.0, min(1.0, (ly - 128.0) / 110.0))
            # 离红点越近，瞳孔兴奋放大！
            dist = math.hypot(lx - ecx, ly - 128.0)
            pw = 0.28 + max(0.0, (1.0 - dist / 240.0)) * 0.22
            draw_glossy_cat_eye(d, ox, iris_rgb=(45, 230, 125), pupil_dx=dx, pupil_dy=dy, blink=blink, pupil_w_ratio=pw, frame_phase=t)

        # 绘制红色激光点 + 尾迹
        for k, (tx, ty) in enumerate(trail):
            frac = (k + 1) / len(trail)
            rr = int(4 + 14 * frac)
            d.ellipse([tx - rr, ty - rr, tx + rr, ty + rr], fill=(255, 35, 55, int(190 * frac)))
        d.ellipse([lx - 22, ly - 22, lx + 22, ly + 22], fill=(255, 30, 60, 95))
        d.ellipse([lx - 11, ly - 11, lx + 11, ly + 11], fill=(255, 80, 90, 255))
        d.ellipse([lx - 5, ly - 5, lx + 5, ly + 5], fill=(255, 255, 255, 255))

        frames.append(finish_frame(img))
    return frames


# ==============================================================================
# 3. DUAL_PONG: 跨屏霓虹像素乒乓球对打
# ==============================================================================
def gen_dual_pong(fonts) -> list[bytes]:
    F_BIG, F_MED, F_SM, F_XS = fonts
    n = 60
    frames = []
    trail = []
    for i in range(n):
        t = i / n
        img, d = new_canvas((6, 8, 22))

        # 赛博球场边框（左青右粉）
        d.rectangle([8, 8, 252, 248], outline=(35, 210, 255, 160), width=4)
        d.rectangle([260, 8, 504, 248], outline=(255, 65, 195, 160), width=4)
        # 中线虚线贴近鼻梁
        for y in range(20, 240, 26):
            d.rectangle([244, y, 250, y + 12], fill=(35, 210, 255, 90))
            d.rectangle([262, y, 268, y + 12], fill=(255, 65, 195, 90))

        # 三角波横穿左右两屏 (x: 42 <-> 470)，上下弹壁
        tri = 2 * t if t < 0.5 else 2 * (1.0 - t)
        bx = 44 + tri * 424
        by = 128 + math.sin(t * 4 * math.pi + 0.4) * 86
        trail.append((bx, by))
        if len(trail) > 8:
            trail.pop(0)

        # 左右自动追踪球拍
        lp_y = int(128 + math.sin(max(0.0, (0.5 - tri)) * 2.5) * 65 if t >= 0.5 else by * 0.75 + 32)
        rp_y = int(by * 0.8 + 26 if t < 0.5 else 128 + math.cos(t * 2 * math.pi) * 52)
        if tri < 0.12:
            lp_y = int(by)
        if tri > 0.88:
            rp_y = int(by)
        lp_y = max(48, min(208, lp_y))
        rp_y = max(48, min(208, rp_y))

        # 左侧青色球拍 + 右侧洋红球拍
        d.rounded_rectangle([22, lp_y - 38, 38, lp_y + 38], radius=8, fill=(50, 245, 255, 255), outline=(255, 255, 255, 220), width=2)
        d.rounded_rectangle([474, rp_y - 38, 490, rp_y + 38], radius=8, fill=(255, 70, 200, 255), outline=(255, 255, 255, 220), width=2)

        # 撞击火花
        if tri < 0.08 or tri > 0.92:
            sx = 44 if tri < 0.08 else 468
            scol = (120, 255, 255) if tri < 0.08 else (255, 160, 235)
            for k in range(6):
                ang = k * (math.pi / 3) + i
                d.line([sx, by, sx + math.cos(ang) * 28, by + math.sin(ang) * 28], fill=scol + (240,), width=4)

        # 球尾迹 & 霓虹球
        for k, (tx, ty) in enumerate(trail):
            frac = (k + 1) / len(trail)
            rr = int(5 + 10 * frac)
            d.ellipse([tx - rr, ty - rr, tx + rr, ty + rr], fill=(255, 240, 90, int(180 * frac)))
        d.ellipse([bx - 15, by - 15, bx + 15, by + 15], fill=(255, 250, 140, 255), outline=(255, 255, 255, 255), width=3)

        # 顶部复古比分
        draw_centered_text(d, 134, 34, "P1", F_SM, (80, 235, 255))
        draw_centered_text(d, 378, 34, "TOM", F_SM, (255, 110, 215))

        frames.append(finish_frame(img))
    return frames


# ==============================================================================
# 4. HUD_POMO_5..1: 左眼专注猫眼 + 右眼 5 档环形番茄倒计时 HUD
# ==============================================================================
def gen_hud_pomo(fonts, stage: int) -> list[bytes]:
    F_BIG, F_MED, F_SM, F_XS = fonts
    # stage: 5=100%, 4=75%, 3=50%, 2=25%, 1=冲刺!
    cfg = {
        5: (1.00, "100%", "开始专注", (45, 235, 175), (45, 230, 170)),
        4: (0.75, "75%",  "保持节奏", (60, 220, 255), (50, 210, 255)),
        3: (0.50, "50%",  "专注过半", (110, 190, 255), (85, 195, 255)),
        2: (0.25, "25%",  "即将完成", (255, 190, 55), (255, 180, 50)),
        1: (0.10, "冲刺", "最后1分!", (255, 75, 85),  (255, 85, 95)),
    }
    pct, big_txt, sub_txt, ring_col, eye_col = cfg[stage]
    n = 40
    frames = []
    for i in range(n):
        t = i / n
        img, d = new_canvas((6, 10, 18))

        blink = math.sin((i - 18) / 4.0 * math.pi) if 18 <= i <= 22 else 0.0
        draw_glossy_cat_eye(
            d, 0, iris_rgb=eye_col,
            pupil_dx=math.sin(t * 2 * math.pi) * 0.12,
            pupil_dy=0.05,
            blink=blink,
            visor=True,
            frame_phase=t,
        )

        # 右眼：HUD 环形番茄进度条
        rcx, rcy = 384, 128
        # 底环 + 刻度
        d.ellipse([rcx - 98, rcy - 98, rcx + 98, rcy + 98], fill=(12, 18, 32, 255), outline=(35, 50, 78, 255), width=4)
        d.arc([rcx - 84, rcy - 84, rcx + 84, rcy + 84], 0, 360, fill=(32, 46, 68, 255), width=18)

        # 进度弧 (从顶部 -90° 顺时针)
        sweep = int(360 * pct)
        pulse = 0.82 + 0.18 * math.sin(t * 2 * math.pi)
        pcol = (min(255, int(ring_col[0] * pulse)), min(255, int(ring_col[1] * pulse)), min(255, int(ring_col[2] * pulse)), 255)
        d.arc([rcx - 84, rcy - 84, rcx + 84, rcy + 84], -90, -90 + sweep, fill=pcol, width=18)

        # 绕圈旋转高亮游标点
        ang = math.radians(-90 + t * 360)
        dx = rcx + int(math.cos(ang) * 96)
        dy = rcy + int(math.sin(ang) * 96)
        d.ellipse([dx - 7, dy - 7, dx + 7, dy + 7], fill=(255, 255, 255, 235))

        # 中心番茄小图标 + 百分比 + 中文状态
        d.ellipse([rcx - 14, rcy - 62, rcx + 14, rcy - 38], fill=(255, 70, 70, 255))
        d.line([rcx, rcy - 66, rcx + 6, rcy - 58], fill=(70, 235, 110, 255), width=4)
        draw_centered_text(d, rcx, rcy - 4, big_txt, F_BIG, (255, 255, 255))
        draw_centered_text(d, rcx, rcy + 42, sub_txt, F_SM, ring_col)

        frames.append(finish_frame(img))
    return frames


# ==============================================================================
# 5. HUD_PET_*: 左眼宠物心情猫眼 + 右眼电子宠物养成属性条 HUD
# ==============================================================================
def gen_hud_pet(fonts, mood_key: str) -> list[bytes]:
    F_BIG, F_MED, F_SM, F_XS = fonts
    # mood_key: HAPPY / NORM / HUNGRY
    cfg = {
        "HAPPY":  ("元气满满", (255, 190, 60),  (0.95, 0.96, 0.90), True,  False, (65, 235, 140)),
        "NORM":   ("状态良好", (80, 225, 255),  (0.70, 0.75, 0.65), False, False, (55, 225, 130)),
        "HUNGRY": ("我饿扁啦", (255, 85, 95),   (0.18, 0.35, 0.60), False, True,  (70, 195, 255)),
    }
    title, tcol, bars, happy, watery, eye_col = cfg[mood_key]
    labels = [("饱", bars[0], (255, 185, 45)), ("心", bars[1], (255, 95, 165)), ("爱", bars[2], (70, 225, 255))]
    n = 40
    frames = []
    for i in range(n):
        t = i / n
        img, d = new_canvas((6, 10, 20))

        blink = math.sin((i - 16) / 4.0 * math.pi) if (not happy and 16 <= i <= 20) else 0.0
        draw_glossy_cat_eye(
            d, 0, iris_rgb=eye_col,
            pupil_dx=math.sin(t * 2 * math.pi) * 0.22,
            pupil_dy=0.18 if watery else 0.0,
            blink=blink,
            happy_curve=happy,
            watery=watery,
            frame_phase=t,
        )

        # 右眼：宠物养成仪表盘卡片
        d.rounded_rectangle([268, 14, 498, 242], radius=24, fill=(14, 20, 36, 255), outline=tcol + (210,), width=4)
        draw_centered_text(d, 383, 46, title, F_MED, tcol)

        # 三条霓虹属性条
        for idx, (lab, val, col) in enumerate(labels):
            y0 = 86 + idx * 48
            draw_centered_text(d, 294, y0 + 13, lab, F_SM, (230, 240, 255))
            bx0, bx1 = 318, 480
            d.rounded_rectangle([bx0, y0, bx1, y0 + 26], radius=10, fill=(28, 38, 60, 255))
            fill_w = max(16, int((bx1 - bx0) * val))
            # 饿了时饱食条闪烁告警红
            if mood_key == "HUNGRY" and idx == 0:
                blink_red = (255, 55, 70) if (i // 5) % 2 == 0 else (150, 30, 40)
                d.rounded_rectangle([bx0, y0, bx0 + fill_w, y0 + 26], radius=10, fill=blink_red)
            else:
                d.rounded_rectangle([bx0, y0, bx0 + fill_w, y0 + 26], radius=10, fill=col)
                # 流动高光条
                gx = bx0 + int(((t * 1.4 + idx * 0.25) % 1.0) * max(1, fill_w - 18))
                d.rounded_rectangle([gx, y0 + 4, min(bx0 + fill_w - 2, gx + 18), y0 + 11], radius=4, fill=(255, 255, 255, 130))

        # 底部提示（饿了跳动小鱼干求喂食 / 开心跳动爱心）
        bob = int(math.sin(t * 2 * math.pi) * 4)
        if mood_key == "HUNGRY":
            draw_centered_text(d, 383, 224 + bob // 2, "快喂零食!", F_XS, (255, 215, 90))
        elif mood_key == "HAPPY":
            draw_centered_text(d, 383, 224 + bob // 2, "超爱铲屎官", F_XS, (255, 145, 200))
        else:
            draw_centered_text(d, 383, 224, "陪我玩嘛~", F_XS, (140, 220, 255))

        frames.append(finish_frame(img))
    return frames


# ==============================================================================
# 6. HUD_WX_*: 左眼主题猫眼 + 右眼 5 种动态天气 HUD
# ==============================================================================
def gen_hud_weather(fonts, wx: str) -> list[bytes]:
    F_BIG, F_MED, F_SM, F_XS = fonts
    n = 40
    frames = []
    for i in range(n):
        t = i / n
        img, d = new_canvas((6, 10, 22))
        blink = math.sin((i - 20) / 4.0 * math.pi) if 20 <= i <= 24 else 0.0

        rcx, rcy = 384, 108

        if wx == "SUN":
            draw_glossy_cat_eye(d, 0, iris_rgb=(255, 195, 45), sunglasses=True, frame_phase=t)
            # 旋转发光大太阳
            for k in range(12):
                ang = k * (math.pi / 6) + t * math.pi / 3
                x1 = rcx + int(math.cos(ang) * 52)
                y1 = rcy + int(math.sin(ang) * 52)
                x2 = rcx + int(math.cos(ang) * 78)
                y2 = rcy + int(math.sin(ang) * 78)
                d.line([x1, y1, x2, y2], fill=(255, 210, 50, 240), width=8)
            d.ellipse([rcx - 46, rcy - 46, rcx + 46, rcy + 46], fill=(255, 200, 35, 255), outline=(255, 245, 170, 255), width=5)
            draw_centered_text(d, 384, 216, "晴空万里", F_MED, (255, 220, 85))

        elif wx == "CLOUD":
            draw_glossy_cat_eye(d, 0, iris_rgb=(95, 210, 255), pupil_dx=math.sin(t * 2 * math.pi) * 0.25, blink=blink, frame_phase=t)
            drift = int(math.sin(t * 2 * math.pi) * 14)
            # 太阳半露 + 漂浮双层云
            d.ellipse([rcx + 12, rcy - 54, rcx + 68, rcy + 2], fill=(255, 200, 60, 210))
            cx = rcx + drift
            d.ellipse([cx - 66, rcy - 18, cx - 8, rcy + 36], fill=(185, 215, 245, 255))
            d.ellipse([cx - 32, rcy - 42, cx + 38, rcy + 32], fill=(215, 232, 255, 255))
            d.ellipse([cx + 12, rcy - 16, cx + 70, rcy + 36], fill=(195, 220, 248, 255))
            d.rounded_rectangle([cx - 56, rcy + 4, cx + 60, rcy + 38], radius=16, fill=(205, 226, 252, 255))
            draw_centered_text(d, 384, 216, "多云惬意", F_MED, (165, 220, 255))

        elif wx == "RAIN":
            draw_glossy_cat_eye(d, 0, iris_rgb=(60, 175, 255), pupil_dy=-0.12, blink=blink, frame_phase=t)
            # 乌云 + 蓝雨滴
            d.ellipse([rcx - 62, 46, rcx - 4, 102], fill=(100, 130, 175, 255))
            d.ellipse([rcx - 30, 28, rcx + 38, 96], fill=(120, 150, 195, 255))
            d.ellipse([rcx + 12, 48, rcx + 68, 102], fill=(105, 135, 180, 255))
            for k in range(6):
                rx = rcx - 52 + k * 20
                ry = 110 + ((i * 8 + k * 23) % 72)
                d.line([rx, ry, rx - 8, ry + 18], fill=(75, 215, 255, 245), width=5)
            draw_centered_text(d, 384, 216, "记得带伞", F_MED, (85, 215, 255))

        elif wx == "STORM":
            flash = (i % 14) in (0, 1, 3)
            draw_glossy_cat_eye(d, 0, iris_rgb=(255, 225, 70) if flash else (150, 120, 255), pupil_w_ratio=0.18 if flash else 0.34, frame_phase=t)
            if flash:
                d.rectangle([256, 0, 512, 256], fill=(255, 245, 180, 35))
            d.ellipse([rcx - 64, 40, rcx + 64, 104], fill=(75, 85, 120, 255))
            bolt_col = (255, 245, 95, 255) if flash else (255, 195, 50, 200)
            d.polygon([(rcx + 6, 92), (rcx - 22, 138), (rcx + 2, 138), (rcx - 16, 184), (rcx + 28, 126), (rcx + 4, 126)], fill=bolt_col)
            draw_centered_text(d, 384, 216, "雷阵雨!", F_MED, (255, 225, 85))

        else:  # SNOW
            draw_glossy_cat_eye(d, 0, iris_rgb=(120, 230, 255), pupil_dy=-0.1, blink=blink, frame_phase=t)
            # 飘落雪花
            for k in range(10):
                sx = 276 + (k * 23 + int(math.sin(t * 2 * math.pi + k) * 14)) % 216
                sy = 22 + ((i * 5 + k * 27) % 162)
                rr = 6 if k % 2 == 0 else 4
                d.ellipse([sx - rr, sy - rr, sx + rr, sy + rr], fill=(235, 248, 255, 235))
            # 中心大雪花晶
            for k in range(6):
                ang = k * (math.pi / 3) + t * math.pi / 3
                d.line([rcx, rcy, rcx + math.cos(ang) * 46, rcy + math.sin(ang) * 46], fill=(190, 240, 255, 240), width=5)
            d.ellipse([rcx - 12, rcy - 12, rcx + 12, rcy + 12], fill=(255, 255, 255, 255))
            draw_centered_text(d, 384, 216, "下雪啦~", F_MED, (210, 245, 255))

        frames.append(finish_frame(img))
    return frames


# ==============================================================================
# 7. HUD_MUYU: 左眼敲木鱼 + 右眼「功德 +1 / 烦恼 -1」霓虹弹幕
# ==============================================================================
def gen_hud_muyu(fonts) -> list[bytes]:
    F_BIG, F_MED, F_SM, F_XS = fonts
    n = 24  # 1.2s snappy tap animation
    frames = []
    for i in range(n):
        t = i / n
        img, d = new_canvas((10, 8, 16))

        # 撞击时刻在 i == 4 (0.2s)
        hit = 0.0
        if 3 <= i <= 10:
            hit = math.sin((i - 3) / 7.0 * math.pi)

        # 左眼：金光佛系赛博木鱼 + 击打波纹
        lcx, lcy = 128, 146
        if i >= 4:
            rip = (i - 4) * 9
            alpha = max(0, 220 - (i - 4) * 12)
            d.ellipse([lcx - 56 - rip, lcy - 44 - rip, lcx + 56 + rip, lcy + 44 + rip], outline=(255, 215, 75, alpha), width=5)

        # 木鱼主体 (受击微压扁回弹)
        sqx = int(hit * 10)
        sqy = int(hit * 8)
        d.ellipse([lcx - 74 - sqx, lcy - 52 + sqy, lcx + 74 + sqx, lcy + 54 + sqy], fill=(210, 140, 42, 255), outline=(255, 225, 110, 255), width=6)
        d.ellipse([lcx - 56 - sqx, lcy - 36 + sqy, lcx + 42 + sqx, lcy + 20 + sqy], fill=(245, 185, 68, 160))
        # 木鱼嘴缝
        d.line([lcx - 10, lcy + 14 + sqy, lcx + 68 + sqx, lcy + 14 + sqy], fill=(55, 28, 10, 255), width=9)
        d.ellipse([lcx - 22, lcy + 4 + sqy, lcx - 2, lcy + 24 + sqy], fill=(55, 28, 10, 255))

        # 木槌挥下敲击动画
        if i < 4:
            ang_deg = -48 + i * 14
        elif i < 10:
            ang_deg = 8 - (i - 4) * 9
        else:
            ang_deg = -46
        ang = math.radians(ang_deg)
        pivot_x, pivot_y = 224, 52
        hx = pivot_x - int(math.cos(ang) * 98)
        hy = pivot_y - int(math.sin(ang) * 98) + 40
        d.line([pivot_x, pivot_y, hx, hy], fill=(235, 185, 105, 255), width=10)
        d.ellipse([hx - 18, hy - 18, hx + 18, hy + 18], fill=(255, 230, 140, 255), outline=(180, 110, 30, 255), width=4)

        # 右眼：功德 +1 / 烦恼 -1 飘升金光弹幕
        rcx = 384
        float_y = int(146 - max(0.0, (i - 3) / 20.0) * 86)
        alpha_txt = 255 if i >= 3 else 100
        # 光环背景
        d.ellipse([rcx - 92, 36, rcx + 92, 220], fill=(35, 24, 12, 160), outline=(255, 200, 65, 130), width=3)
        if i >= 3:
            draw_centered_text(d, rcx, float_y, "功德 +1", F_BIG, (255, 225, 75, alpha_txt))
            draw_centered_text(d, rcx, min(215, float_y + 52), "烦恼 -1", F_SM, (110, 240, 255, alpha_txt))
        else:
            draw_centered_text(d, rcx, 128, "静心...", F_MED, (255, 210, 120))

        # 闪烁金粉粒子
        for k in range(8):
            px = 286 + (k * 31 + i * 5) % 196
            py = 220 - ((i * 9 + k * 27) % 188)
            d.ellipse([px - 4, py - 4, px + 4, py + 4], fill=(255, 235, 120, 180))

        frames.append(finish_frame(img))
    return frames


def render(font_path):
    fonts = tuple(ImageFont.truetype(font_path, size) for size in (42, 32, 24, 20))
    specs = [
        ("DUAL_PORTAL", gen_dual_portal),
        ("DUAL_CHASE",  gen_dual_chase),
        ("DUAL_PONG",   lambda: gen_dual_pong(fonts)),
        ("HUD_POMO_5",  lambda: gen_hud_pomo(fonts, 5)),
        ("HUD_POMO_4",  lambda: gen_hud_pomo(fonts, 4)),
        ("HUD_POMO_3",  lambda: gen_hud_pomo(fonts, 3)),
        ("HUD_POMO_2",  lambda: gen_hud_pomo(fonts, 2)),
        ("HUD_POMO_1",  lambda: gen_hud_pomo(fonts, 1)),
        ("HUD_PET_HAPPY",  lambda: gen_hud_pet(fonts, "HAPPY")),
        ("HUD_PET_NORM",   lambda: gen_hud_pet(fonts, "NORM")),
        ("HUD_PET_HUNGRY", lambda: gen_hud_pet(fonts, "HUNGRY")),
        ("HUD_WX_SUN",   lambda: gen_hud_weather(fonts, "SUN")),
        ("HUD_WX_CLOUD", lambda: gen_hud_weather(fonts, "CLOUD")),
        ("HUD_WX_RAIN",  lambda: gen_hud_weather(fonts, "RAIN")),
        ("HUD_WX_STORM", lambda: gen_hud_weather(fonts, "STORM")),
        ("HUD_WX_SNOW",  lambda: gen_hud_weather(fonts, "SNOW")),
        ("HUD_MUYU",     lambda: gen_hud_muyu(fonts)),
    ]
    for name, fn in specs:
        yield name + ".savi", pack_savi(fn(), fps=FPS)
