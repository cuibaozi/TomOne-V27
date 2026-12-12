"""Verify the public source inventory and its offline build inputs. No device or network I/O."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
from urllib.parse import unquote

ROOT = Path(__file__).resolve().parents[1]
BOARD = Path("firmware/main/boards/talking-tom-v27")
EXCLUDED_DIRS = {"build", "dist", "out", "backups", ".gradle", ".kotlin", "__pycache__",
                 "keystore", "factory_reference", "tom_one_factory", "sonix_sdk",
                 "custom_audio", "custom_eyes", "managed_components", ".venv"}
EXCLUDED_NAMES = {"sdkconfig", "local.properties", "production_log.csv", ".factory_wifi.json",
                  "tom_voice_config.json", "lang_config.h", "HANDOFF_TomOne.md"}
EXCLUDED_TYPES = {".apk", ".aab", ".bin", ".elf", ".img", ".jks", ".pem", ".key", ".keystore",
                  ".log", ".map", ".zip", ".mov", ".mp4", ".wav", ".savi", ".p12", ".pyc", ".mp3", ".mot", ".bak"}
SCOPE = {"android", "assets", "docs", "firmware", "hardware", "scripts", "sonix", ".github", "maintenance", "downloads"}


AUTHOR_MEDIA = {
    Path("assets/est666/EST666.savi"): "4678e11bf94d24f6055b3d4ac5bc0dd5d3950aedc454c50d35d7a02211d2369e",
    Path("assets/est666/EST666-01.mot"): "083645901eca2bbb9bca7fd0f51256c791245075179d53ee8bc87358d33b6a8d",
}

SONIX_BASE = Path("sonix/base/sonix_xt25f16b_backup.bin")
SONIX_BASE_SHA256 = "f5c4bb2715be3811977e0dc63cbfe7cf1522cb34bbbd367e0e0193468bb5afd7"
SONIX_BASE_SLOT_SHA256 = "bc59fa000ebb5218902f9fa729b307778ed2b1cb5b2b61d4c62a84a179aa6a15"
DOWNLOAD_NAMES = (
    "tomone_maintenance.bin", "maintenance-bootloader.bin", "maintenance-partition-table.bin",
    "maintenance-ota-data.bin", "xiaozhi.bin", "generated_assets.bin", "tomx-ext.bin",
    "tomx-v31-local.bin", "tomx-v31.sfw", "tomx-v31.spi.bin", "sonix-factory-restore.sfw",
    "sonix-factory-restore.spi.bin", "TomOne-1.2.6-oss.apk",
)


def inventory():
    if (ROOT / ".git").exists():
        data = subprocess.check_output(["git", "ls-files", "-z"], cwd=ROOT)
        return {Path(x) for x in data.decode("utf-8").split("\0") if x}
    return {p.relative_to(ROOT) for p in ROOT.rglob("*") if p.is_file()
            and not EXCLUDED_DIRS.intersection(p.relative_to(ROOT).parts)}


def main() -> int:
    files = inventory()
    errors = []

    def require(ok, detail):
        if not ok:
            errors.append(str(detail))

    downloads = json.loads((ROOT / "downloads/manifest.json").read_text())["files"]
    require(set(downloads) == set(DOWNLOAD_NAMES), "Recheck the explicit public download inventory")
    require((ROOT / "downloads/SHA256SUMS").read_text() ==
            "".join(f'{entry["sha256"]}  {name}\n' for name, entry in downloads.items()),
            "Public download checksum list differs")
    for name in DOWNLOAD_NAMES:
        require(Path("downloads") / name in files, f"Missing public download {name}")

    for name in ("README.md", "README_EN.md", "LICENSE", "THIRD_PARTY_NOTICES.md",
                 "firmware/LICENSE", "firmware/components/esp-wifi-connect/LICENSE",
                 "firmware/dependencies.lock", "firmware/partitions/v2/8m.csv",
                 "firmware/sdkconfig.defaults", "android/app/build.gradle.kts",
                 "docs/production.md", "docs/support.md", "docs/images/wechat-support.jpg",
                 "sonix/tom_ext_v3.c", "sonix/tom_ext.ld", "sonix/build.py",
                 "sonix/base/README.md", "sonix/base/SHA256SUMS", str(SONIX_BASE),
                 "sonix/package_sfw.py", "scripts/install_tomone.py", "maintenance/README.md",
                 "maintenance/main/maintenance.cc", "maintenance/main/maintenance_core.cc",
                 "maintenance/main/maintenance_core.h", "maintenance/CMakeLists.txt",
                 "maintenance/main/CMakeLists.txt", "maintenance/sdkconfig.defaults",
                 "maintenance/partitions.csv", "maintenance/dependencies.lock",
                 "downloads/README.md", "downloads/manifest.json", "downloads/SHA256SUMS",
                 "assets/effects/generate.py", "assets/effects/reference.sha256",
                 "assets/effects/external_eyes.py", "assets/video/generate.py", "assets/voice.md"):
        require(Path(name) in files, f"Missing {name}")
    for item in AUTHOR_MEDIA:
        require(item in files, f"Missing author artwork {item}")
    for item in sorted(files):
        file = ROOT / item
        if not file.is_file() or file.is_symlink() or ROOT not in file.resolve().parents:
            errors.append(f"Invalid source entry {item}")
            continue
        if item in AUTHOR_MEDIA:
            require(hashlib.sha256(file.read_bytes()).hexdigest() == AUTHOR_MEDIA[item],
                    f"Check the original EST666 asset {item}")
            continue
        if item == SONIX_BASE:
            raw = file.read_bytes()
            require(len(raw) == 0x200000, "Sonix reference base must be exactly 2 MiB")
            require(hashlib.sha256(raw).hexdigest() == SONIX_BASE_SHA256,
                    "Sonix reference base differs from the published original")
            require(hashlib.sha256(raw[0x80000:0xC0000]).hexdigest() == SONIX_BASE_SLOT_SHA256,
                    "Sonix reference base does not match the supported original slot")
            continue
        if item.parent == Path("downloads") and item.name in DOWNLOAD_NAMES:
            raw = file.read_bytes()
            entry = downloads[item.name]
            require(len(raw) == entry["bytes"] and hashlib.sha256(raw).hexdigest() == entry["sha256"],
                    f"Public download differs from its manifest: {item}")
            continue
        if (len(item.parts) > 1 and item.parts[0] not in SCOPE
                or EXCLUDED_DIRS.intersection(item.parts) or item.name in EXCLUDED_NAMES
                or item.suffix.lower() in EXCLUDED_TYPES or item.name.startswith((".env", "._"))):
            errors.append(f"Private or generated file {item}")
        if item == Path("docs/images/wechat-support.jpg"):
            digest = hashlib.sha256(file.read_bytes()).hexdigest()
            require(digest == "61fdc63aaa6b49727cb252d5a48d924092109bf50de9f699819e7fbbe3e1170d",
                    "Verify the author's donation image before changing its SHA-256")
            continue
        if item.suffix == ".ogg":
            require(Path("firmware/main/assets") in item.parents and file.read_bytes().startswith(b"OggS"), item)
            continue
        if item.suffix == ".gif":
            require(item.parent == Path("docs/images") and file.read_bytes().startswith(b"GIF8"), item)
            continue
        try:
            text = file.read_text(encoding="utf-8")
        except UnicodeDecodeError:
            errors.append(f"Unreviewed binary {item}")
            continue
        if item != Path("scripts/check_source.py"):
            require(not re.search(r"/Users/[^/]+/|/Volumes/|/private/var/folders/|/home/[^/]+/", text),
                    f"Local machine path in {item}")
        if item.suffix == ".md":
            links = re.findall(r"\]\(([^)\n]+)\)", text)
            links += re.findall(r'<img\b[^>]*\bsrc="([^"]+)"', text)
            for link in links:
                dest = unquote(link.split("#", 1)[0].strip("<>"))
                if not dest or "://" in dest or dest.startswith("mailto:"):
                    continue
                path = (file.parent / dest).resolve()
                require(ROOT in path.parents and (path.relative_to(ROOT) in files or
                        any(path in (ROOT / child).parents for child in files)), f"Broken link {item} → {dest}")

    if errors:
        print("\n".join(errors), file=sys.stderr)
        return 1
    defaults = (ROOT / "firmware/sdkconfig.defaults").read_text()
    require((ROOT / "sonix/base/SHA256SUMS").read_text() ==
            f"{SONIX_BASE_SHA256}  {SONIX_BASE.name}\n", "Sonix reference checksum list differs")
    for setting in ("BOARD_TYPE_TALKING_TOM_V27=y", "ESPTOOLPY_FLASHSIZE_8MB=y",
                    "SPIRAM=y", 'PARTITION_TABLE_CUSTOM_FILENAME="partitions/v2/8m.csv"'):
        require("CONFIG_" + setting in defaults.splitlines(), "Missing target setting " + setting)
    require(json.loads((ROOT / BOARD / "config.json").read_text())["target"] == "esp32", "Wrong chip")
    android = (ROOT / "android/app/build.gradle.kts").read_text()
    require('applicationId = "com.tomone.companion"' in android, "Android production ID mismatch")
    require('applicationIdSuffix = ".oss"' in android, "Missing independent Android debug ID")
    rows = (ROOT / "assets/effects/reference.sha256").read_text().splitlines()
    require(len(rows) == 103 and len({row.split()[-1] for row in rows if row.strip()}) == 103,
            "Recheck the number of published media recipes")
    for item in files:
        require(not item.name.startswith(("tom_factory", "flash_xt25", "production_manifest")),
                f"Manufacturing file {item}")
    require(not any(word in android for word in ("storePassword", "keyPassword", "signingConfigs")),
            "Production signing configuration must stay outside this project")
    require(len([x for x in files if x.suffix == ".ogg"]) == 37, "Recheck prompt sound provenance")
    if errors:
        print("\n".join(errors), file=sys.stderr)
        return 1
    print(f"OK · {len(files)} files · scope, local links, board defaults and Android identity")
    return 0


if __name__ == "__main__":
    sys.exit(main())
