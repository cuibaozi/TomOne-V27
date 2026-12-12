"""Offline package interoperability and installation failure checks; no device I/O."""

import hashlib
from pathlib import Path
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "sonix"))
from package_sfw import make_package
from install_tomone import Device, install_sonix, preflight


class PackageTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.base = (ROOT / "sonix/base/sonix_xt25f16b_backup.bin").read_bytes()
        cls.candidate = (ROOT / "downloads/tomx-v31-local.bin").read_bytes()

    def test_published_packages_are_reproduced_with_distinct_disk_and_spi_footers(self):
        for name, image in [("tomx-v31", self.candidate), ("sonix-factory-restore", self.base)]:
            with self.subTest(name=name):
                package = make_package(image, self.base)
                self.assertEqual(package.sfw, (ROOT / "downloads" / (name + ".sfw")).read_bytes())
                self.assertEqual(package.transport, (ROOT / "downloads" / (name + ".spi.bin")).read_bytes())
                self.assertEqual(package.report["write_end"], 0xD2000)
                self.assertNotEqual(package.sfw[-4:], package.transport[-4:])

    def test_corrupt_loaded_code_is_rejected(self):
        image = bytearray(self.candidate)
        image[0x91010] ^= 1
        with self.assertRaises(ValueError):
            make_package(bytes(image), self.base)

    def test_changes_to_the_factory_image_are_rejected(self):
        image = bytearray(self.candidate)
        image[0x10010] ^= 1
        with self.assertRaises(ValueError):
            make_package(bytes(image), self.base)

    def test_resource_changes_outside_loaded_code_are_rejected(self):
        image = bytearray(self.candidate)
        image[0xD1120] ^= 1
        with self.assertRaises(ValueError):
            make_package(bytes(image), self.base)


class PreflightTests(unittest.TestCase):
    def info(self):
        return {"version": "tomone-maint-2", "running": "ota_0", "next": "ota_1",
                "flash_bytes": 0x800000, "spi_count": 3, "provisioning": False,
                "partitions": [{"label": "ota_0", "type": 0, "size": 0x330000},
                               {"label": "ota_1", "type": 0, "size": 0x330000},
                               {"label": "spiffs", "type": 1, "size": 0x180000}]}

    def test_existing_nonstandard_partition_sizes_are_accepted(self):
        preflight(self.info(), b"x" * 2294432, b"x" * 686975)

    def test_small_inactive_application_slot_blocks_installation(self):
        info = self.info()
        info["partitions"][1]["size"] = 32
        with self.assertRaises(ValueError):
            preflight(info, b"x" * 33, b"x")

    def test_small_primary_assets_partition_does_not_fall_back_to_spiffs(self):
        info = self.info()
        info["partitions"].append({"label": "assets", "type": 1, "size": 10})
        with self.assertRaises(ValueError):
            preflight(info, b"x", b"x" * 11)

    def test_provisioning_or_missing_spi_blocks_installation(self):
        for key, value in [("provisioning", True), ("spi_count", 0)]:
            with self.subTest(key=key):
                info = self.info()
                info[key] = value
                with self.assertRaises(ValueError):
                    preflight(info, b"x", b"x")

    def test_device_urls_and_embedded_credentials_are_rejected(self):
        for host in ["http://example.invalid", "user:secret@example.invalid", "example.invalid/path"]:
            with self.assertRaises(ValueError):
                Device(host)


class FakeDevice:
    def __init__(self, wire, trial_blocks=83):
        self.sha = hashlib.sha256(wire).hexdigest()
        self.size = len(wire)
        self.trial_blocks = trial_blocks
        self.calls = []

    def json(self, path, data=None, timeout=45):
        self.calls.append(path)
        if path == "/sonix/stage":
            return {"sha256": self.sha, "write_start": 0x80000, "write_end": 0xD2000, "bytes": self.size}
        if path == "/sonix/transfer":
            return {"sha256": self.sha, "sent": self.size, "chunks_acked": self.trial_blocks,
                    "transfer_verified": True}
        if path == "/sonix/apply":
            return {"sha256": self.sha, "sent": self.size, "chunks_acked": 83,
                    "restart_expected": True, "close_completed": False}
        raise AssertionError(path)

    def rpc(self, command):
        self.calls.append(command)
        return b"TOMX\x03\x01\0\x01"


class TransferTests(unittest.TestCase):
    def wire(self):
        return (ROOT / "downloads/tomx-v31.spi.bin").read_bytes()

    def test_missing_trial_block_ack_prevents_the_apply_command(self):
        wire = self.wire()
        device = FakeDevice(wire, trial_blocks=82)
        with tempfile.TemporaryDirectory() as folder, self.assertRaises(ValueError):
            install_sonix(device, wire, Path(folder))
        self.assertNotIn("/sonix/apply", device.calls)

    def test_successful_restart_without_final_spi_reply_is_confirmed_by_tomx_version(self):
        wire = self.wire()
        device = FakeDevice(wire)
        with tempfile.TemporaryDirectory() as folder:
            install_sonix(device, wire, Path(folder))
            self.assertTrue((Path(folder) / "sonix-installed.json").is_file())
        self.assertEqual(device.calls[-2:], ["/sonix/apply", 0x5361])


if __name__ == "__main__":
    unittest.main()
