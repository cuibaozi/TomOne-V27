"""Synthesize local mono MP3 sound effects from numerical waveforms."""

import math
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

import numpy as np

SR = 44100
WARM_EQ = "equalizer=f=3800:t=q:w=1.4:g=-4.5,highshelf=f=5800:g=-5.5,bass=g=2.5:f=220,alimiter=limit=0.90"


def encode(signal, target: Path, audio_filter=WARM_EQ, bitrate="64k"):
    raw = (np.clip(signal, -0.95, 0.95) * 32767.0).astype("<i2").tobytes()
    command = [
        "ffmpeg", "-nostdin", "-loglevel", "error",
        "-f", "s16le", "-ar", str(SR), "-ac", "1", "-i", "pipe:0",
    ]
    if audio_filter:
        command.extend(["-af", audio_filter])
    command.extend(["-c:a", "libmp3lame", "-b:a", bitrate, "-ar", str(SR), "-ac", "1", str(target)])
    subprocess.run(command, input=raw, check=True)
    return target


def encode_music(signal, target: Path):
    return encode(signal, target, "highpass=f=180,lowpass=f=11000,alimiter=limit=0.92")


def soft_tone(freq: float, dur: float, amp: float = 0.45, attack: float = 0.012, decay: float = 4.5) -> np.ndarray:
    t = np.linspace(0, dur, int(SR * dur), endpoint=False)
    # 温润电钢琴/木琴音色（基频 + 少量柔和二次泛音，无刺耳高频）
    wave = np.sin(2 * np.pi * freq * t) + 0.22 * np.sin(4 * np.pi * freq * t) * np.exp(-t * 8.0)
    env = np.minimum(1.0, t / max(0.002, attack)) * np.exp(-t * decay)
    # 末尾柔和淡出避免咔嗒声
    fade = int(min(len(t), 0.02 * SR))
    if fade > 0:
        env[-fade:] *= np.linspace(1.0, 0.0, fade)
    return wave * env * amp


def midi_hz(m: int) -> float:
    return 440.0 * (2.0 ** ((m - 69) / 12.0))


def gen_chimes(folder):
    # 1) sfx_boot.mp3: 治愈温润四音上行和弦 C5 -> E5 -> G5 -> C6 (0.85s)
    dur = 0.88
    buf = np.zeros(int(SR * dur))
    for st, m, nl, dec in [(0.00, 72, 0.35, 6.0), (0.11, 76, 0.35, 6.0), (0.22, 79, 0.38, 5.5), (0.34, 84, 0.52, 4.2)]:
        s0 = int(st * SR)
        seg = soft_tone(midi_hz(m), nl, amp=0.42, decay=dec)
        end = min(len(buf), s0 + len(seg))
        buf[s0:end] += seg[: end - s0]
    encode(buf, folder / "sfx_boot.mp3")

    # 2) sfx_bye.mp3: 柔和晚安三音下行和弦 G5 -> E5 -> C5 (0.95s)
    dur = 0.96
    buf = np.zeros(int(SR * dur))
    for st, m, nl, dec in [(0.00, 79, 0.36, 5.0), (0.18, 76, 0.38, 4.8), (0.38, 72, 0.56, 3.8)]:
        s0 = int(st * SR)
        seg = soft_tone(midi_hz(m), nl, amp=0.40, decay=dec)
        end = min(len(buf), s0 + len(seg))
        buf[s0:end] += seg[: end - s0]
    encode(buf, folder / "sfx_bye.mp3")

    # 3) sfx_click.mp3: 极简清脆气泡木琴切幕音 (0.18s)
    dur = 0.18
    t = np.linspace(0, dur, int(SR * dur), endpoint=False)
    f = 660.0 + 380.0 * (1.0 - np.exp(-t * 32.0))
    phase = 2 * np.pi * np.cumsum(f) / SR
    env = np.minimum(1.0, t / 0.006) * np.exp(-t * 22.0)
    encode(np.sin(phase) * env * 0.48, folder / "sfx_click.mp3")


def synth_muyu_mp3(out_mp3: Path):
    """合成清脆通透的真实木鱼敲击音 (44.1kHz mono MP3)。"""
    sr = SR
    dur = 0.55
    t = np.linspace(0, dur, int(sr * dur), endpoint=False)
    # 空心木鱼特征：基频 ~640Hz + 强谐振腔 ~1260Hz + 轻敲击瞬态 ~2350Hz，快速指数衰减
    sig = (
        0.58 * np.sin(2 * np.pi * 645 * t) * np.exp(-15.0 * t)
        + 0.34 * np.sin(2 * np.pi * 1265 * t) * np.exp(-24.0 * t)
        + 0.16 * np.sin(2 * np.pi * 2380 * t) * np.exp(-52.0 * t)
    )
    # 2ms 柔和起音防爆音
    attack = int(sr * 0.002)
    sig[:attack] *= np.linspace(0.0, 1.0, attack)
    sig = sig / (np.max(np.abs(sig)) + 1e-6) * 0.88
    encode(sig, out_mp3, audio_filter=None, bitrate="96k")


def build_confirm_chime(folder) -> Path:
    """合成 44.1kHz 单声道确认音 sfx_ok.mp3。"""
    sr = SR
    dur = 0.42
    t = np.linspace(0, dur, int(sr * dur), endpoint=False)
    sig = np.zeros_like(t)

    # 两颗清脆木琴/铃铛暖音：C6(1046.5Hz) -> G6(1568Hz)
    for start, freq, amp in [(0.00, 1046.5, 0.48), (0.095, 1568.0, 0.52)]:
        m = t >= start
        dt = t[m] - start
        env = np.minimum(1.0, dt / 0.006) * np.exp(-dt * 11.5)
        tone = (
            np.sin(2 * np.pi * freq * dt)
            + 0.28 * np.sin(2 * np.pi * freq * 2.0 * dt) * np.exp(-dt * 18.0)
        )
        sig[m] += tone * env * amp
    encode(sig, folder / "sfx_ok.mp3")


def glass_bell(freq: float, dur: float, amp: float = 0.35, decay: float = 4.2) -> np.ndarray:
    """Warm crystalline FM bell tailored for small speaker (rich low-mid, zero harsh piercing)."""
    n = int(SR * dur)
    t = np.linspace(0.0, dur, n, endpoint=False)
    attack = np.minimum(1.0, t / 0.010)
    env = attack * np.exp(-t * decay)
    mod = 0.45 * np.exp(-t * (decay * 2.2)) * np.sin(2.0 * math.pi * (freq * 2.0) * t)
    w = (
        0.68 * np.sin(2.0 * math.pi * freq * t + mod)
        + 0.22 * np.sin(2.0 * math.pi * (freq * 2.0) * t) * np.exp(-t * 6.5)
        + 0.10 * np.sin(2.0 * math.pi * (freq * 0.5) * t) * np.exp(-t * 3.0)
    )
    fade = min(n, int(0.025 * SR))
    if fade > 0:
        env[-fade:] *= np.linspace(1.0, 0.0, fade)
    return w * env * amp


def encode_bell(buf: np.ndarray, out_mp3: Path):
    buf = np.tanh(buf * 1.15)
    peak = float(np.max(np.abs(buf)))
    if peak > 1e-6:
        buf = buf * (0.78 / peak)
    encode(buf, out_mp3, "highpass=f=110,lowpass=f=7500", "96k")


def gen_boot_sfx(folder) -> Path:
    """1.60s Cyber-Optical Ignition: 0..0.38s laser power-up glide -> 0.36..1.60s Dmaj9 glass lock-on."""
    dur = 1.60
    n = int(SR * dur)
    t = np.linspace(0.0, dur, n, endpoint=False)
    buf = np.zeros(n, dtype=np.float64)

    # Phase 1: Warm optical charge-up sweep (0.00 -> 0.44s, matches laser slit expansion)
    n1 = int(0.46 * SR)
    t1 = np.linspace(0.0, 0.46, n1, endpoint=False)
    f1 = 155.0 + 430.0 * (t1 / 0.46) ** 1.7
    ph1 = 2.0 * math.pi * np.cumsum(f1) / SR
    env1 = np.minimum(1.0, t1 / 0.05) * np.exp(-np.maximum(0.0, t1 - 0.30) * 14.0)
    buf[:n1] += (0.55 * np.sin(ph1) + 0.25 * np.sin(ph1 * 2.0)) * env1 * 0.36

    # Phase 2: Futuristic aperture lock-on arpeggio (D5 -> A5 -> C#6 -> E6, glassy luxury harmony)
    notes = [
        (0.32, 62, 0.95, 0.34, 3.0),  # D4/D5 foundation
        (0.34, 74, 0.95, 0.38, 3.2),  # D5
        (0.48, 81, 0.90, 0.34, 3.4),  # A5
        (0.62, 85, 0.85, 0.28, 3.6),  # C#6
        (0.76, 88, 0.82, 0.26, 3.5),  # E6 shimmer lock
    ]
    for st, midi, nl, amp, dec in notes:
        s0 = int(st * SR)
        seg = glass_bell(midi_hz(midi), nl, amp=amp, decay=dec)
        end = min(n, s0 + len(seg))
        buf[s0:end] += seg[: end - s0]

    # Subtle warm pad swell under the chord (0.34 -> 1.55s)
    pad_env = np.clip((t - 0.32) / 0.18, 0.0, 1.0) * np.exp(-np.maximum(0.0, t - 0.55) * 2.8)
    buf += (
        0.14 * np.sin(2.0 * math.pi * midi_hz(62) * t)
        + 0.10 * np.sin(2.0 * math.pi * midi_hz(69) * t)
    ) * pad_env

    # Smooth end fade
    fade = int(0.06 * SR)
    buf[-fade:] *= np.linspace(1.0, 0.0, fade)

    out = folder / "sfx_bootfx.mp3"
    encode_bell(buf, out)
    return out


def gen_bye_sfx(folder) -> Path:
    """1.30s Warm Amber Eclipse Sleep: gentle descending glass notes + smooth power-down glide."""
    dur = 1.30
    n = int(SR * dur)
    t = np.linspace(0.0, dur, n, endpoint=False)
    buf = np.zeros(n, dtype=np.float64)

    # Descending calm farewell tones (E6 -> B5 -> A5 -> D5)
    notes = [
        (0.00, 81, 0.55, 0.28, 4.5),  # A5
        (0.16, 78, 0.55, 0.28, 4.4),  # F#5
        (0.34, 74, 0.72, 0.34, 3.6),  # D5
        (0.36, 62, 0.85, 0.30, 3.0),  # D4 warm bass resolve
    ]
    for st, midi, nl, amp, dec in notes:
        s0 = int(st * SR)
        seg = glass_bell(midi_hz(midi), nl, amp=amp, decay=dec)
        end = min(n, s0 + len(seg))
        buf[s0:end] += seg[: end - s0]

    # Warm power-down energy glide (0.32 -> 1.25s, matches eyelid closing to amber ember)
    s_g = int(0.32 * SR)
    ng = n - s_g
    tg = np.linspace(0.0, ng / SR, ng, endpoint=False)
    fg = 340.0 * np.exp(-tg * 1.15) + 95.0
    phg = 2.0 * math.pi * np.cumsum(fg) / SR
    envg = np.minimum(1.0, tg / 0.08) * np.exp(-tg * 3.1)
    buf[s_g:] += (0.72 * np.sin(phg) + 0.20 * np.sin(phg * 2.0)) * envg * 0.30

    fade = int(0.08 * SR)
    buf[-fade:] *= np.linspace(1.0, 0.0, fade)

    out = folder / "sfx_byefx.mp3"
    encode_bell(buf, out)
    return out


def gen_synth_tracks(folder) -> list[Path]:
    sr = SR
    paths = []

    # 1) dj_party.mp3: 15s 128 BPM EDM 蹦迪神曲
    bpm = 128.0
    beat_s = 60.0 / bpm
    dur = beat_s * 32  # 8 bars = 15.0s
    t = np.linspace(0, dur, int(sr * dur), endpoint=False)
    mix = np.zeros_like(t)

    # 4-on-the-floor kick + clap
    for b in range(32):
        s0 = int(b * beat_s * sr)
        kl = int(0.16 * sr)
        kt = np.linspace(0, 0.16, kl, endpoint=False)
        kfreq = 165.0 * np.exp(-kt * 26.0) + 52.0
        kphase = 2 * np.pi * np.cumsum(kfreq) / sr
        kick = np.sin(kphase) * np.exp(-kt * 18.0) * 0.65
        end = min(len(mix), s0 + kl)
        mix[s0:end] += kick[: end - s0]
        if b % 2 == 1:
            cl = int(0.09 * sr)
            rng = np.random.default_rng(b + 100)
            clap = rng.uniform(-1, 1, cl) * np.exp(-np.linspace(0, 1, cl) * 28.0) * 0.25
            e2 = min(len(mix), s0 + cl)
            mix[s0:e2] += clap[: e2 - s0]

    # Punchy bass & catchy lead arpeggio (A minor -> F -> C -> G)
    chords = [
        (45, [69, 72, 76, 81]),  # Am
        (41, [65, 69, 72, 77]),  # F
        (48, [72, 76, 79, 84]),  # C
        (43, [67, 71, 74, 79]),  # G
    ]
    step_s = beat_s / 2.0  # eighth notes
    for step in range(64):
        bar = (step // 8) % 4
        bass_m, arp = chords[bar]
        s0 = int(step * step_s * sr)
        sl = int(step_s * 0.92 * sr)
        st = np.linspace(0, step_s * 0.92, sl, endpoint=False)
        # Sawtooth-like synth bass
        bf = midi_hz(bass_m + (12 if step % 2 == 1 else 0))
        bass = (np.sin(2 * np.pi * bf * st) + 0.45 * np.sin(4 * np.pi * bf * st)) * np.exp(-st * 7.5) * 0.26
        # Bright lead arp
        lf = midi_hz(arp[(step + bar) % len(arp)])
        lead = (np.sin(2 * np.pi * lf * st) + 0.35 * np.sign(np.sin(2 * np.pi * lf * st))) * np.exp(-st * 6.5) * 0.24
        end = min(len(mix), s0 + sl)
        mix[s0:end] += (bass + lead)[: end - s0]
    paths.append(encode_music(mix * 0.95, folder / "dj_party.mp3"))

    # 2) dj_cyber.mp3: 15s 125 BPM 8-bit 像素游戏电音
    bpm2 = 125.0
    step2 = (60.0 / bpm2) / 4.0  # 16th notes
    total_steps = 128
    dur2 = total_steps * step2
    mix2 = np.zeros(int(sr * dur2))
    melody = [76, 0, 79, 81, 0, 84, 81, 79, 76, 0, 74, 72, 74, 76, 0, 0] * 8
    bassline = [57, 57, 69, 57, 53, 53, 65, 53, 60, 60, 72, 60, 55, 55, 67, 55] * 8
    for idx in range(total_steps):
        s0 = int(idx * step2 * sr)
        sl = int(step2 * 0.88 * sr)
        st = np.linspace(0, step2 * 0.88, sl, endpoint=False)
        sig = np.zeros(sl)
        if melody[idx] > 0:
            f = midi_hz(melody[idx])
            sig += np.where(np.sin(2 * np.pi * f * st) >= 0, 1.0, -1.0) * np.exp(-st * 11.0) * 0.24
        bf = midi_hz(bassline[idx])
        sig += (2.0 / np.pi) * np.arcsin(np.sin(2 * np.pi * bf * st)) * np.exp(-st * 6.0) * 0.30
        if idx % 4 == 0:
            kt = st
            sig += np.sin(2 * np.pi * np.cumsum(140 * np.exp(-kt * 32) + 55) / sr) * np.exp(-kt * 22) * 0.45
        end = min(len(mix2), s0 + sl)
        mix2[s0:end] += sig[: end - s0]
    paths.append(encode_music(mix2 * 0.95, folder / "dj_cyber.mp3"))

    # 3) timer_alarm.mp3: 5.2s 清脆愉悦桌面提醒铃声
    dur3 = 5.2
    mix3 = np.zeros(int(sr * dur3))
    notes = [
        (0.00, 72, 0.20), (0.18, 76, 0.20), (0.36, 79, 0.22), (0.58, 84, 0.45),
        (1.30, 72, 0.20), (1.48, 76, 0.20), (1.66, 79, 0.22), (1.88, 84, 0.45),
        (2.60, 74, 0.18), (2.78, 79, 0.18), (2.96, 83, 0.20), (3.18, 86, 0.45),
        (3.85, 84, 0.18), (4.05, 88, 0.55), (4.45, 91, 0.65),
    ]
    for start_t, mn, nl in notes:
        s0 = int(start_t * sr)
        sl = int(nl * sr)
        st = np.linspace(0, nl, sl, endpoint=False)
        f = midi_hz(mn)
        bell = (np.sin(2 * np.pi * f * st) + 0.35 * np.sin(4 * np.pi * f * st) + 0.15 * np.sin(6 * np.pi * f * st))
        env = np.minimum(1.0, st / 0.008) * np.exp(-st * 5.2)
        end = min(len(mix3), s0 + sl)
        mix3[s0:end] += (bell * env * 0.50)[: end - s0]
    paths.append(encode_music(mix3, folder / "timer_alarm.mp3"))

    return paths


def render():
    with TemporaryDirectory(prefix="tomone-audio-") as temp:
        folder = Path(temp)
        gen_chimes(folder)
        synth_muyu_mp3(folder / "sfx_muyu.mp3")
        build_confirm_chime(folder)
        gen_boot_sfx(folder)
        gen_bye_sfx(folder)
        gen_synth_tracks(folder)
        for target in sorted(folder.glob("*.mp3")):
            yield target.name, target.read_bytes()
