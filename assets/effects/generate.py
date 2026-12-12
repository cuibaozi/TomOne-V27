"""Generate selected device effects locally. No device connection is made."""

import argparse
from hashlib import sha256
from importlib import import_module
from pathlib import Path
import shutil
import sys
from tempfile import TemporaryDirectory

GROUPS = ("lights", "conversation", "games", "panels", "tones", "gestures", "iris")
HERE = Path(__file__).resolve().parent


def resolve_font(user_path):
    """Prefer a local CJK font. Never fetch or bundle a font."""
    if user_path:
        candidates = [user_path.expanduser()]
    else:
        candidates = [
            Path("/System/Library/Fonts/STHeiti Medium.ttc"),
            Path("/System/Library/Fonts/Hiragino Sans GB.ttc"),
            Path("/System/Library/Fonts/PingFang.ttc"),
            Path("/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"),
            Path("C:/Windows/Fonts/msyh.ttc"),
        ]
    for font in candidates:
        if font.is_file():
            return str(font)
    raise ValueError("未找到中文字体。用 --font 指定本机支持中文的 TTF、TTC 或 OTF 文件。")


def reference():
    groups = {g: {} for g in GROUPS}
    for entry in (HERE / "reference.sha256").read_text(encoding="ascii").splitlines():
        digest, group, name = entry.split()
        groups[group][name] = digest
    return groups


def generate(output, groups, font_file=None):
    """Stage new files separately, validate the file list, then write to a new directory."""
    if output.exists():
        raise ValueError(f"输出路径已存在，请换用新目录以保留以前的结果：{output}")
    font = resolve_font(font_file) if {"games", "panels"}.intersection(groups) else None
    if "tones" in groups and not shutil.which("ffmpeg"):
        raise ValueError("合成音效需要带 libmp3lame 编码器的 FFmpeg，也可只选择画面组。")

    known = reference()
    differences, total = [], 0
    output.parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=output.parent) as work:
        staging = Path(work) / "effects"
        staging.mkdir()
        for group in groups:
            generator = import_module(group).render
            expected = known[group]
            files = set()
            print(f"{group} …", flush=True)
            args = (font,) if group in {"games", "panels"} else ()
            for name, blob in generator(*args):
                if name not in expected or Path(name).name != name or not blob:
                    raise ValueError(f"未预期的文件或空内容：{group}/{name}")
                with (staging / name).open("xb") as file:
                    file.write(blob)
                files.add(name)
                if sha256(blob).hexdigest() != expected[name]:
                    differences.append(name)
            if files != expected.keys():
                raise ValueError(f"{group} 缺少文件：{sorted(expected.keys() - files)}")
            total += len(files)
        staging.rename(output)

    print(f"已写入 {total} 个文件到 {output}。与参考摘要一致 {total - len(differences)}/{total}。")
    if differences:
        print("以下结果与参考摘要不同，请核对字体、编解码器及依赖版本：")
        print("\n".join(differences))
    return differences


def main():
    parser = argparse.ArgumentParser(description="离线生成 V27 双屏动画、动作轨迹和合成音效。")
    parser.add_argument("--out", type=Path, required=True, help="新的输出目录")
    parser.add_argument("--group", choices=GROUPS, action="append", help="重复此参数选择多组，默认生成全部")
    parser.add_argument("--font", type=Path, help="用于 games 和 panels 的本机中文字体")
    parser.add_argument("--strict", action="store_true", help="有摘要不同时保留结果并返回退出码 1")
    args = parser.parse_args()
    try:
        differences = generate(args.out, tuple(dict.fromkeys(args.group or GROUPS)), args.font)
    except (ValueError, OSError) as error:
        parser.error(str(error))
    return int(args.strict and bool(differences))


if __name__ == "__main__":
    sys.exit(main())
