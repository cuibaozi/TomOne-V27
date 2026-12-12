"""Draw status banners, double dice, rock-paper-scissors and coin animations."""

import math
import random

from PIL import Image, ImageDraw, ImageFont

from savi import FRAME_H, FRAME_W, draw_star, save_savi


def gen_matrix(font_path) -> tuple[str, bytes]:
    """黑客帝国荧光绿代码雨"""
    rng = random.Random(42)
    cols = 20
    col_x = [int(i * (FRAME_W / cols)) + 3 for i in range(cols)]
    speeds = [rng.choice([1, 2, 2, 3]) for _ in range(cols)]
    starts = [rng.randint(0, 15) for _ in range(cols)]
    chars = "01アイウエオカキクケコ6789"
    font = ImageFont.truetype(font_path, 12)
    frames = []
    n = 24
    for i in range(n):
        img = Image.new("RGB", (FRAME_W, FRAME_H), (0, 8, 2))
        d = ImageDraw.Draw(img)
        # 细微暗绿网格
        for y in range(0, FRAME_H, 16):
            d.line((0, y, FRAME_W, y), fill=(0, 22, 6), width=1)
        for c in range(cols):
            head = (starts[c] + i * speeds[c]) % 16
            for tail in range(9):
                row = (head - tail) % 16
                y = row * 8
                ch = chars[(c * 7 + row * 3 + i) % len(chars)]
                if tail == 0:
                    col = (210, 255, 220)
                elif tail == 1:
                    col = (40, 255, 90)
                else:
                    g = max(25, 220 - tail * 25)
                    col = (0, g, int(g * 0.28))
                d.text((col_x[c], y), ch, fill=col, font=font)
        # 左右眼赛博外框提示
        for ox in (0, 128):
            d.rectangle((ox + 2, 2, ox + 125, 125), outline=(0, 140, 50), width=2)
        frames.append(img)
    return save_savi("MATRIX", frames, fps=15, quality=74)


def gen_galaxy() -> tuple[str, bytes]:
    """深空星云银河：旋转双臂星系 + 闪烁繁星 + 流星"""
    rng = random.Random(99)
    stars = [(rng.randint(4, 124), rng.randint(4, 124), rng.uniform(0, 6.28), rng.choice([1, 1, 2])) for _ in range(42)]
    frames = []
    n = 24
    for i in range(n):
        phase = i / n * 2.0 * math.pi
        img = Image.new("RGB", (FRAME_W, FRAME_H), (4, 3, 18))
        d = ImageDraw.Draw(img)
        for eye_i, cx in enumerate((64, 192)):
            cy = 64
            # 星云光团
            for r, col in [(50, (24, 10, 55)), (38, (48, 18, 96)), (26, (30, 60, 130)), (15, (100, 180, 255)), (8, (245, 250, 255))]:
                d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=col)
            # 旋涡星臂
            for arm in range(3):
                base_a = phase + arm * (2.0 * math.pi / 3.0) + (0.4 if eye_i else 0.0)
                for step in range(18):
                    t = step / 17.0
                    rad = 8 + t * 48
                    a = base_a + t * 2.4
                    sx = cx + rad * math.cos(a)
                    sy = cy + rad * math.sin(a) * 0.82
                    sz = max(1, int(4 - t * 2.5))
                    c_r = int(110 + 130 * (1 - t))
                    c_g = int(160 * (1 - t * 0.5) + 40)
                    c_b = 255
                    d.ellipse((sx - sz, sy - sz, sx + sz, sy + sz), fill=(c_r, c_g, c_b))
            # 闪烁繁星
            for sx, sy, sp, sz in stars:
                br = int(110 + 145 * (0.5 + 0.5 * math.sin(phase * 2 + sp)))
                x = sx + (128 if eye_i else 0)
                d.ellipse((x - sz, sy - sz, x + sz, sy + sz), fill=(br, br, 255))
            # 流星划过
            if 4 <= i <= 11:
                mt = (i - 4) / 7.0
                mx = (128 if eye_i else 0) + int(15 + mt * 95)
                my = int(18 + mt * 45)
                d.line((mx - 18, my - 9, mx, my), fill=(220, 245, 255), width=2)
                d.ellipse((mx - 2, my - 2, mx + 2, my + 2), fill=(255, 255, 255))
        frames.append(img)
    return save_savi("GALAXY", frames, fps=15, quality=76)


def gen_gold_coin(font_path) -> tuple[str, bytes]:
    """暴富金币眼：3D 旋转闪烁金币 + ¥ 符号 + 金星喷发"""
    font = ImageFont.truetype(font_path, 56)
    frames = []
    n = 24
    for i in range(n):
        phase = i / n * 2.0 * math.pi
        squash = max(0.18, abs(math.cos(phase)))
        img = Image.new("RGB", (FRAME_W, FRAME_H), (22, 8, 2))
        d = ImageDraw.Draw(img)
        for eye_i, cx in enumerate((64, 192)):
            cy = 64
            # 金色背景辐射光
            for k in range(8):
                a = phase * 0.5 + k * math.pi / 4.0
                d.line((cx, cy, cx + 62 * math.cos(a), cy + 62 * math.sin(a)), fill=(95, 58, 8), width=3)
            rx = int(44 * squash)
            ry = 44
            # 金币厚边
            d.ellipse((cx - rx - 4, cy - ry, cx + rx + 4, cy + ry), fill=(195, 130, 12))
            # 金币亮面
            d.ellipse((cx - rx, cy - ry, cx + rx, cy + ry), fill=(255, 212, 42), outline=(255, 248, 160), width=3)
            if rx > 12:
                d.ellipse((cx - int(rx * 0.78), cy - 34, cx + int(rx * 0.78), cy + 34), outline=(218, 148, 15), width=2)
            # 中心符号 ¥ / $
            if squash > 0.35:
                sym = "¥" if (i // 12 + eye_i) % 2 == 0 else "$"
                bb = d.textbbox((0, 0), sym, font=font)
                tw, th = bb[2] - bb[0], bb[3] - bb[1]
                d.text((cx - tw // 2, cy - th // 2 - 4), sym, fill=(175, 85, 0), font=font)
                d.text((cx - tw // 2 - 1, cy - th // 2 - 5), sym, fill=(255, 252, 200), font=font)
            # 四周闪烁小星星
            for k in range(5):
                sa = phase + k * 1.256
                sr = 49 + 6 * math.sin(phase * 2 + k)
                draw_star(d, cx + sr * math.cos(sa), cy + sr * math.sin(sa), 7, 3, phase * 2, (255, 245, 130))
        frames.append(img)
    return save_savi("GOLD_COIN", frames, fps=15, quality=76)


def gen_fire_eye() -> tuple[str, bytes]:
    """烈焰燃烧眼：跃动炽热火焰瞳孔 + 火星上飘"""
    rng = random.Random(77)
    sparks = [(rng.randint(15, 113), rng.randint(0, 127), rng.randint(4, 9)) for _ in range(22)]
    frames = []
    n = 24
    for i in range(n):
        phase = i / n * 2.0 * math.pi
        img = Image.new("RGB", (FRAME_W, FRAME_H), (18, 2, 0))
        d = ImageDraw.Draw(img)
        for eye_i, cx in enumerate((64, 192)):
            cy = 68
            # 多层火焰舌头
            for layer, (rad, col) in enumerate([
                (52, (165, 20, 0)),
                (44, (235, 65, 0)),
                (35, (255, 140, 10)),
                (25, (255, 220, 55)),
                (14, (255, 252, 210)),
            ]):
                pts = []
                for k in range(28):
                    a = k / 28.0 * 2.0 * math.pi
                    up_bias = max(0.0, -math.sin(a))
                    wobble = math.sin(a * 5 + phase * 2 + layer + eye_i) * 5.5 + math.cos(a * 3 - phase * 3) * 3.5
                    r = rad + wobble + up_bias * (14 - layer * 2)
                    pts.append((cx + r * math.cos(a), cy + r * math.sin(a)))
                d.polygon(pts, fill=col)
            # 威严竖瞳
            d.ellipse((cx - 6, cy - 22, cx + 6, cy + 20), fill=(20, 0, 0))
            # 上飘火星
            for sx, sy, sp in sparks:
                y = (sy - i * sp) % 128
                x = sx + (128 if eye_i else 0) + int(4 * math.sin(phase + y * 0.08))
                d.ellipse((x - 2, y - 2, x + 2, y + 2), fill=(255, 210, 70))
        frames.append(img)
    return save_savi("FIRE_EYE", frames, fps=15, quality=76)


def gen_disco_eye() -> tuple[str, bytes]:
    """蹦迪霓虹律动眼：彩虹 EQ 音频柱 + 霓虹光环"""
    palette = [
        (255, 40, 120), (255, 130, 20), (255, 235, 30),
        (30, 255, 130), (20, 220, 255), (140, 90, 255), (255, 60, 230),
    ]
    frames = []
    n = 24
    for i in range(n):
        phase = i / n * 2.0 * math.pi
        beat = 0.5 + 0.5 * math.sin(phase * 4)
        img = Image.new("RGB", (FRAME_W, FRAME_H), (8, 4, 22))
        d = ImageDraw.Draw(img)
        for eye_i, cx in enumerate((64, 192)):
            ox = 128 if eye_i else 0
            # 旋转霓虹光环
            ring_col = palette[(i // 3 + eye_i * 3) % len(palette)]
            rr = int(52 + 5 * beat)
            d.ellipse((cx - rr, 64 - rr, cx + rr, 64 + rr), outline=ring_col, width=4)
            # 7 根彩虹频谱柱
            for b in range(7):
                h = int(20 + 68 * (0.5 + 0.5 * math.sin(phase * 2 + b * 0.9 + eye_i * 1.3)))
                bx0 = ox + 16 + b * 14
                bx1 = bx0 + 10
                by1 = 108
                by0 = by1 - h
                col = palette[(b + i // 2) % len(palette)]
                d.rounded_rectangle((bx0, by0, bx1, by1), radius=3, fill=col)
                d.rectangle((bx0, by0 - 5, bx1, by0 - 2), fill=(255, 255, 255))
        frames.append(img)
    return save_savi("DISCO_EYE", frames, fps=15, quality=76)


# ===================== 2. 桌面状态灯牌 =====================

def gen_marquee(font_path, name: str, text: str, fg, glow, bg, accent) -> tuple[str, bytes]:
    font = ImageFont.truetype(font_path, 46)
    tmp = Image.new("RGB", (10, 10))
    td = ImageDraw.Draw(tmp)
    bb = td.textbbox((0, 0), text, font=font)
    tw, th = bb[2] - bb[0], bb[3] - bb[1]
    span = tw + 80
    frames = []
    n = 36
    for i in range(n):
        phase = i / n * 2.0 * math.pi
        shift = int((i / n) * span)
        img = Image.new("RGB", (FRAME_W, FRAME_H), bg)
        d = ImageDraw.Draw(img)
        # 上下跑马霓虹灯带
        for k in range(16):
            lx = (k * 16 + i * 4) % FRAME_W
            c = accent if (k % 2 == 0) else glow
            d.rectangle((lx, 5, lx + 8, 10), fill=c)
            d.rectangle((FRAME_W - lx - 8, 118, FRAME_W - lx, 123), fill=c)
        # 滚动大字（无缝循环两遍）
        y = (FRAME_H - th) // 2 - 4 + int(3 * math.sin(phase * 2))
        for rep in range(3):
            x = FRAME_W - shift + rep * span - span
            if x + tw < -10 or x > FRAME_W + 10:
                continue
            for dx, dy in [(-2, 0), (2, 0), (0, -2), (0, 2)]:
                d.text((x + dx, y + dy), text, fill=glow, font=font)
            d.text((x, y), text, fill=fg, font=font)
        frames.append(img)
    return save_savi(name, frames, fps=15, quality=76)


# ===================== 3. 双眼互动小游戏 =====================

DIE_PIPS = {
    1: [(0, 0)],
    2: [(-1, -1), (1, 1)],
    3: [(-1, -1), (0, 0), (1, 1)],
    4: [(-1, -1), (1, -1), (-1, 1), (1, 1)],
    5: [(-1, -1), (1, -1), (0, 0), (-1, 1), (1, 1)],
    6: [(-1, -1), (1, -1), (-1, 0), (1, 0), (-1, 1), (1, 1)],
}


def draw_die(d: ImageDraw.ImageDraw, cx: int, cy: int, val: int, glow_color=(0, 230, 255), size: int = 86, jitter=(0, 0)):
    jx, jy = jitter
    cx += jx
    cy += jy
    half = size // 2
    # 霓虹外框发光
    d.rounded_rectangle((cx - half - 4, cy - half - 4, cx + half + 4, cy + half + 4), radius=16, outline=glow_color, width=3)
    d.rounded_rectangle((cx - half, cy - half, cx + half, cy + half), radius=14, fill=(248, 250, 255), outline=(180, 200, 230), width=2)
    step = int(size * 0.27)
    pr = 10 if val == 1 else 8
    pip_col = (230, 32, 48) if val in (1, 4) else (18, 26, 48)
    for px, py in DIE_PIPS[val]:
        x = cx + px * step
        y = cy + py * step
        d.ellipse((x - pr, y - pr, x + pr, y + pr), fill=pip_col)


def gen_dice_pack() -> list[tuple[str, bytes]]:
    paths = []
    # 1) 滚动过渡动画 DICE_ROLL.savi (16帧 @ 15fps = 1.07s)
    rng = random.Random(2026)
    roll_frames = []
    for i in range(16):
        img = Image.new("RGB", (FRAME_W, FRAME_H), (6, 8, 24))
        d = ImageDraw.Draw(img)
        v1 = (i * 2 + 1) % 6 + 1
        v2 = (i * 3 + 4) % 6 + 1
        j1 = (rng.randint(-7, 7), rng.randint(-7, 7))
        j2 = (rng.randint(-7, 7), rng.randint(-7, 7))
        c1 = (255, 80, 200) if i % 2 == 0 else (0, 240, 255)
        c2 = (0, 240, 255) if i % 2 == 0 else (255, 220, 40)
        draw_die(d, 64, 64, v1, glow_color=c1, size=82, jitter=j1)
        draw_die(d, 192, 64, v2, glow_color=c2, size=82, jitter=j2)
        roll_frames.append(img)
    paths.append(save_savi("DICE_ROLL", roll_frames, fps=15, quality=72))

    # 2) 全 36 种真实双骰子组合 D_1_1 .. D_6_6 (6帧柔光呼吸 @ 10fps, 每文件仅 ~18KB)
    for d1 in range(1, 7):
        for d2 in range(1, 7):
            fs = []
            for i in range(6):
                pulse = 0.5 + 0.5 * math.sin(i / 6.0 * 2.0 * math.pi)
                g1 = (int(40 + 180 * pulse), 230, 255)
                g2 = (255, int(170 + 80 * pulse), 50)
                img = Image.new("RGB", (FRAME_W, FRAME_H), (5, 10, 24))
                d = ImageDraw.Draw(img)
                draw_die(d, 64, 64, d1, glow_color=g1, size=88)
                draw_die(d, 192, 64, d2, glow_color=g2, size=88)
                fs.append(img)
            paths.append(save_savi(f"D_{d1}_{d2}", fs, fps=10, quality=70))
    return paths


def gen_rps_pack(font_path) -> list[tuple[str, bytes]]:
    """石头剪刀布 3 套动画"""
    font = ImageFont.truetype(font_path, 30)
    specs = [
        ("RPS_ROCK", "石头", (255, 145, 40), (70, 22, 5)),
        ("RPS_SCISSOR", "剪刀", (60, 235, 255), (5, 32, 48)),
        ("RPS_PAPER", "布", (90, 255, 145), (5, 38, 20)),
    ]
    paths = []
    for name, label, accent, bg in specs:
        frames = []
        for i in range(16):
            phase = i / 16.0 * 2.0 * math.pi
            sc = 1.0 + 0.12 * math.sin(phase * 2)
            img = Image.new("RGB", (FRAME_W, FRAME_H), bg)
            d = ImageDraw.Draw(img)
            for cx in (64, 192):
                # 发光圆圈
                rr = int(50 * sc)
                d.ellipse((cx - rr, 56 - rr, cx + rr, 56 + rr), outline=accent, width=4)
                if name == "RPS_ROCK":
                    # 卡通拳头
                    d.rounded_rectangle((cx - 28, 34, cx + 28, 78), radius=16, fill=(255, 220, 170), outline=(120, 70, 30), width=3)
                    for k in range(3):
                        fx = cx - 14 + k * 14
                        d.line((fx, 36, fx, 56), fill=(150, 95, 50), width=3)
                elif name == "RPS_SCISSOR":
                    # 剪刀 V 字双指 + 拳掌
                    d.line((cx - 6, 56, cx - 22, 18), fill=(255, 228, 185), width=11)
                    d.line((cx + 6, 56, cx + 22, 18), fill=(255, 228, 185), width=11)
                    d.ellipse((cx - 27, 12, cx - 17, 22), fill=(255, 228, 185))
                    d.ellipse((cx + 17, 12, cx + 27, 22), fill=(255, 228, 185))
                    d.rounded_rectangle((cx - 22, 48, cx + 22, 82), radius=12, fill=(255, 220, 170), outline=(120, 70, 30), width=3)
                else:
                    # 五指张开布
                    for dx, top in [(-24, 30), (-12, 18), (0, 15), (12, 19), (24, 34)]:
                        d.line((cx + dx // 2, 56, cx + dx, top), fill=(255, 228, 185), width=9)
                        d.ellipse((cx + dx - 4, top - 4, cx + dx + 4, top + 4), fill=(255, 228, 185))
                    d.rounded_rectangle((cx - 24, 48, cx + 24, 82), radius=12, fill=(255, 220, 170), outline=(120, 70, 30), width=3)
                bb = d.textbbox((0, 0), label, font=font)
                tw = bb[2] - bb[0]
                d.text((cx - tw // 2, 90), label, fill=accent, font=font)
            frames.append(img)
        paths.append(save_savi(name, frames, fps=15, quality=74))
    return paths


def gen_coin_pack(font_path) -> list[tuple[str, bytes]]:
    """抛硬币：高速旋转落地 正(HEADS) / 反(TAILS)"""
    font = ImageFont.truetype(font_path, 48)
    sub_font = ImageFont.truetype(font_path, 16)
    paths = []
    for name, ch, sub, fill_c, rim_c in [
        ("COIN_HEADS", "正", "HEADS", (255, 212, 48), (255, 245, 165)),
        ("COIN_TAILS", "反", "TAILS", (195, 218, 242), (240, 250, 255)),
    ]:
        frames = []
        for i in range(20):
            # 前 10 帧高速旋转，后 10 帧稳稳亮出结果
            if i < 10:
                squash = max(0.12, abs(math.cos(i * 0.95)))
                show_txt = False
            else:
                squash = 1.0
                show_txt = True
            img = Image.new("RGB", (FRAME_W, FRAME_H), (12, 10, 24))
            d = ImageDraw.Draw(img)
            for cx in (64, 192):
                rx = int(44 * squash)
                ry = 44
                d.ellipse((cx - rx, 56 - ry, cx + rx, 56 + ry), fill=fill_c, outline=rim_c, width=4)
                if show_txt:
                    bb = d.textbbox((0, 0), ch, font=font)
                    tw, th = bb[2] - bb[0], bb[3] - bb[1]
                    d.text((cx - tw // 2, 56 - th // 2 - 4), ch, fill=(75, 42, 8), font=font)
                    bb2 = d.textbbox((0, 0), sub, font=sub_font)
                    d.text((cx - (bb2[2] - bb2[0]) // 2, 105), sub, fill=rim_c, font=sub_font)
                    if i % 2 == 0:
                        draw_star(d, cx - 44, 20, 8, 3, i * 0.3, rim_c)
                        draw_star(d, cx + 44, 92, 8, 3, -i * 0.3, rim_c)
            frames.append(img)
        paths.append(save_savi(name, frames, fps=15, quality=74))
    return paths


def render(font_path):
    yield gen_matrix(font_path)
    yield gen_galaxy()
    yield gen_gold_coin(font_path)
    yield gen_fire_eye()
    yield gen_disco_eye()
    yield gen_marquee(font_path, "STATUS_FOCUS", "专注勿扰 FOCUS", (180, 252, 255), (0, 140, 220), (4, 14, 30), (0, 240, 255))
    yield gen_marquee(font_path, "STATUS_FISH",  "摸鱼中... FISHING", (255, 245, 160), (0, 180, 140), (4, 24, 28), (50, 255, 190))
    yield gen_marquee(font_path, "STATUS_RICH",  "恭喜发财 暴富¥¥¥", (255, 242, 140), (220, 35, 20), (32, 4, 4), (255, 210, 40))
    yield from gen_dice_pack()
    yield from gen_rps_pack(font_path)
    yield from gen_coin_pack(font_path)
