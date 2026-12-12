#!/usr/bin/env python3
"""Package a matching V27 image for the original Sonix updater, offline."""

import argparse
from dataclasses import dataclass
import hashlib
import json
from pathlib import Path
import struct
import zlib


ROOT = Path(__file__).resolve().parents[1]
BACKUP = ROOT / "sonix/base/sonix_xt25f16b_backup.bin"
BASE_SHA256 = "f5c4bb2715be3811977e0dc63cbfe7cf1522cb34bbbd367e0e0193468bb5afd7"
SLOT_START, WINDOW_END, FLASH_BYTES, BLOCK_SIZE = 0x80000, 0xF0000, 0x200000, 0x1000


@dataclass(frozen=True)
class SfwPackage:
    sfw: bytes
    transport: bytes
    report: dict


def digest(data):
    return hashlib.sha256(data).hexdigest()


def sonix_crc(data):
    return sum(zlib.crc32(data[i:i + 0x10000]) for i in range(0, len(data), 0x10000)) & 0xFFFFFFFF


def check_backup(original):
    if len(original) != FLASH_BYTES or digest(original) != BASE_SHA256:
        raise ValueError("The backup must match the published original V27 reference base")


def load_regions(image, footer_start):
    if len(image) != FLASH_BYTES or image[SLOT_START:SLOT_START + 8] != b"SN_FWIN\0":
        raise ValueError("A complete 2 MiB image with the original Slot 2 header is required")
    if struct.unpack_from("<I", image, SLOT_START + 0x10)[0] != 0x60081000 or \
            struct.unpack_from("<I", image, SLOT_START + 0x18)[0] != 1:
        raise ValueError("Slot 2 entry address or CRC mode differs")
    regions = []
    expected = ((0, 0x81000, 0x5AC8, 0x5AC8), (0x10000000, 0x91000, 0x22444, 0x2F000))
    for index in range(8):
        runtime, source, size, crc = struct.unpack_from("<IIII", image, SLOT_START + 0x20 + index * 16)
        if index >= 2:
            if size:
                raise ValueError("Unexpected additional Slot 2 load region")
            continue
        want_runtime, offset, minimum, maximum = expected[index]
        if runtime != want_runtime or source != 0x60000000 + offset or not minimum <= size <= maximum:
            raise ValueError("Slot 2 load addresses or region size differ from the supported layout")
        if offset + size > footer_start or sonix_crc(image[offset:offset + size]) != crc:
            raise ValueError("Slot 2 region crosses the footer or has an invalid CRC")
        regions.append((offset, offset + size))
    return regions


def make_package(image, original):
    check_backup(original)
    regions = load_regions(image, WINDOW_END - 4)
    if image[:SLOT_START] != original[:SLOT_START] or image[WINDOW_END:] != original[WINDOW_END:]:
        raise ValueError("Factory image, shared boot area or later resources were changed")
    allowed = regions + [(SLOT_START + 0x28, SLOT_START + 0x30),
                         (SLOT_START + 0x38, SLOT_START + 0x40)]
    for offset in range(SLOT_START, WINDOW_END):
        if image[offset] != original[offset] and not any(start <= offset < end for start, end in allowed):
            raise ValueError(f"A byte outside the supported code regions changed at {offset:#x}")
    last_used = WINDOW_END
    while last_used > SLOT_START and image[last_used - 1] == 0xFF:
        last_used -= 1
    required = max(last_used, *(end for _, end in regions))
    write_end = (required + 4 + BLOCK_SIZE - 1) // BLOCK_SIZE * BLOCK_SIZE
    if write_end > WINDOW_END or image[write_end - 4:write_end] != b"\xff" * 4:
        raise ValueError("No empty padding for the footer and its erase block")
    load_regions(image, write_end - 4)
    payload = image[SLOT_START:write_end - 4]
    checksum = sum(payload) & 0xFFFFFFFF
    sfw = payload + struct.pack("<I", checksum)
    prefix = struct.pack("<I", len(payload))
    transport = prefix + payload + struct.pack("<I", (checksum + sum(prefix)) & 0xFFFFFFFF)
    report = {
        "source_image_sha256": digest(image), "base_sha256": BASE_SHA256,
        "sfw_sha256": digest(sfw), "transport_sha256": digest(transport),
        "payload_bytes": len(payload), "sfw_bytes": len(sfw), "transport_bytes": len(transport),
        "write_start": SLOT_START, "write_end": write_end,
        "transport_blocks_4k": (len(transport) + BLOCK_SIZE - 1) // BLOCK_SIZE,
        "final_transport_block_bytes": len(transport) % BLOCK_SIZE or BLOCK_SIZE,
        "final_transport_sum": sum(transport) & 0xFFFFFFFF,
        "original_regions_preserved": True, "region_crcs_valid": True,
    }
    return SfwPackage(sfw, transport, report)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, default=ROOT / "downloads/tomx-v31-local.bin")
    parser.add_argument("--backup", type=Path, default=BACKUP)
    parser.add_argument("--output", type=Path, default=ROOT / "out/sfw",
                        help="New output directory; existing directories are never overwritten")
    args = parser.parse_args()
    if args.output.exists():
        parser.error("Output exists; choose a new directory")
    try:
        original = args.backup.read_bytes()
        candidate = args.candidate.read_bytes()
        packages = [("tomx-v31", make_package(candidate, original)),
                    ("sonix-factory-restore", make_package(original, original))]
    except (OSError, ValueError) as error:
        parser.error(str(error))
    args.output.mkdir(parents=True)
    for name, package in packages:
        (args.output / (name + ".sfw")).write_bytes(package.sfw)
        (args.output / (name + ".spi.bin")).write_bytes(package.transport)
        (args.output / (name + ".json")).write_text(json.dumps(package.report, indent=2) + "\n")
    print(json.dumps({"output": str(args.output), "packages": [p.report for _, p in packages]}, indent=2))


if __name__ == "__main__":
    main()
