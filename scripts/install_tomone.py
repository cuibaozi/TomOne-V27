#!/usr/bin/env python3
"""Install the published V27 reference files through TomOne maintenance firmware."""

import argparse
import hashlib
import json
from pathlib import Path
import re
import time
import urllib.error
import urllib.request


ROOT = Path(__file__).resolve().parents[1]
DOWNLOADS = ROOT / "downloads"


class Device:
    def __init__(self, host, port=8080, token=None):
        if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9.-]*", host) or not 1 <= port <= 65535:
            raise ValueError("Use a device IP or hostname, without a URL, path or embedded credentials")
        self.host, self.port, self.token = host, port, token

    def request(self, path, data=None, timeout=45, headers=None):
        values = dict(headers or {})
        if self.token:
            values["X-Tom-Token"] = self.token
        request = urllib.request.Request(f"http://{self.host}:{self.port}{path}", data=data,
                                         headers=values, method="POST" if data is not None else "GET")
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return response.read()

    def json(self, path, data=None, timeout=45, headers=None):
        return json.loads(self.request(path, data, timeout, headers))

    def rpc(self, command):
        return self.request(f"/spi?command={command:04x}&reply=128", b"\0" * 8)


def file_data(directory, name):
    manifest = json.loads((directory / "manifest.json").read_text())
    entry = manifest["files"][name]
    data = (directory / name).read_bytes()
    if len(data) != entry["bytes"] or hashlib.sha256(data).hexdigest() != entry["sha256"]:
        raise ValueError(f"File size or SHA-256 differs: {name}")
    return data


def save(directory, name, value):
    directory.mkdir(parents=True, exist_ok=True)
    (directory / name).write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n")


def preflight(info, application, assets):
    if not str(info.get("version", "")).startswith("tomone-maint-"):
        raise ValueError("Install the maintenance application first")
    if info.get("provisioning"):
        raise ValueError("Finish Wi-Fi setup and reconnect the computer to the same home network first")
    if info.get("flash_bytes") != 0x800000:
        raise ValueError("This reference installation supports 8 MiB ESP32 Flash")
    parts = info.get("partitions", [])
    running = info.get("running")
    inactive = [p for p in parts if p.get("type") == 0 and p.get("label") != running
                and p.get("label") == info.get("next")]
    resources = [p for p in parts if p.get("type") == 1 and p.get("label") in {"assets", "spiffs"}]
    if len(inactive) != 1 or len(application) > inactive[0].get("size", 0):
        raise ValueError("The actual inactive application partition cannot hold this application")
    resource = next((p for p in resources if p.get("label") == "assets"),
                    resources[0] if resources else None)
    if resource is None or len(assets) > resource.get("size", 0):
        raise ValueError("The actual resource partition cannot hold the wake-word assets")
    if not info.get("spi_count", 0):
        raise ValueError("No completed Sonix SPI transaction; do not install")


def backup(device, directory, info):
    directory.mkdir(parents=True, exist_ok=True)
    name = "esp32-backup-" + time.strftime("%Y%m%d-%H%M%S") + ".bin"
    target = directory / name
    data = device.request("/backup.bin", timeout=180)
    if len(data) != info.get("flash_bytes"):
        raise ValueError("ESP32 backup is incomplete; installation stopped")
    with target.open("xb") as output:
        output.write(data)
    report = {"file": name, "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(),
              "maintenance_status": info}
    save(directory, "backup.json", report)
    print(f"ESP32 备份已保存：{target}", flush=True)
    return report


def wait_status(device, path, predicate, seconds=90):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        try:
            result = device.json(path, timeout=5)
            if predicate(result):
                return result
        except (urllib.error.URLError, TimeoutError, ConnectionError, ValueError):
            pass
        time.sleep(1)
    raise RuntimeError("Restart not confirmed; check the device status before repeating a write")


def has_tomx(device):
    reply = device.rpc(0x5361)
    offset = reply.find(b"TOMX", 0, 32)
    return offset >= 0 and reply[offset + 4:offset + 8] == b"\x03\x01\0\x01"


def install_sonix(device, wire, directory, restore=False):
    digest = hashlib.sha256(wire).hexdigest()
    staged = device.json("/sonix/stage", wire, timeout=120)
    if staged.get("sha256") != digest or staged.get("write_start") != 0x80000 or \
            staged.get("write_end") != 0xD2000 or staged.get("bytes") != len(wire):
        raise ValueError("Staged Sonix package or write range differs from the published reference")
    transferred = device.json("/sonix/transfer", b"", timeout=180)
    if not transferred.get("transfer_verified") or transferred.get("sha256") != digest or \
            transferred.get("sent") != len(wire) or \
            transferred.get("chunks_acked") != (len(wire) + 4095) // 4096:
        raise ValueError("Sonix trial transfer did not acknowledge every block; update stopped")
    save(directory, "sonix-transfer.json", transferred)
    applied = device.json("/sonix/apply", b"", timeout=180)
    save(directory, "sonix-apply.json", applied)
    if applied.get("sha256") != digest or not applied.get("restart_expected") or applied.get("sent") != len(wire) or \
            applied.get("chunks_acked") != (len(wire) + 4095) // 4096:
        raise ValueError("Sonix update did not complete all blocks; check status before another write")
    if restore:
        print("松翰恢复包已提交；原厂重启与功能需在设备上确认。", flush=True)
        return
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        try:
            if has_tomx(device):
                save(directory, "sonix-installed.json", {"tomx_version": "3.1", "sha256": digest})
                return
        except (urllib.error.URLError, TimeoutError, ConnectionError):
            pass
        time.sleep(1)
    raise RuntimeError("TOMX 3.1 was not confirmed; check the device before repeating the update")


def write_image(device, path, data):
    result = device.json(path, data, timeout=180,
                         headers={"X-Image-SHA256": hashlib.sha256(data).hexdigest(),
                                  "Content-Type": "application/octet-stream"})
    if not result.get("written"):
        raise RuntimeError("The maintenance application did not confirm the image write")
    return result


def install(device, directory, output):
    application = file_data(directory, "xiaozhi.bin")
    assets = file_data(directory, "generated_assets.bin")
    wire = file_data(directory, "tomx-v31.spi.bin")
    file_data(directory, "sonix-factory-restore.spi.bin")
    info = device.json("/status")
    preflight(info, application, assets)
    backup(device, output, info)
    if not has_tomx(device):
        print("安装松翰 TOMX v3.1…", flush=True)
        install_sonix(device, wire, output)
    print("安装唤醒资源…", flush=True)
    result = write_image(device, "/assets", assets)
    if not result.get("readback_matches"):
        raise RuntimeError("Wake-word resources did not pass readback")
    save(output, "assets-installed.json", result)
    print("OTA 安装 TomOne 完整版…", flush=True)
    result = write_image(device, "/do_update", application)
    save(output, "application-uploaded.json", result)
    final = wait_status(device, "/api/status", lambda value: str(value.get("fw", "")).startswith("TomOne"))
    save(output, "application-status.json", final)
    print("完整版重启后已回复状态。请按 README 完成小智激活和实物功能检查。", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["status", "bootstrap", "backup", "install", "restore-sonix", "return", "wifi"])
    parser.add_argument("--host", required=True, help="Your device IP or hostname; no default device address")
    parser.add_argument("--port", type=int, default=8080)
    parser.add_argument("--package-dir", type=Path, default=DOWNLOADS)
    parser.add_argument("--backup-dir", type=Path, default=ROOT / ".tomone-install")
    parser.add_argument("--auth-file", type=Path, help="Optional local file containing the current device LAN token")
    args = parser.parse_args()
    try:
        token = args.auth_file.read_text().strip() if args.auth_file else None
        if token is not None and not re.fullmatch(r"[0-9a-fA-F]{16}", token):
            raise ValueError("The authentication file must contain the 16-character device pairing code")
        device = Device(args.host, args.port, token)
        if args.action == "status":
            result = device.json("/status")
            print(json.dumps(result, ensure_ascii=False, indent=2))
        elif args.action == "bootstrap":
            data = file_data(args.package_dir, "tomone_maintenance.bin")
            device.request("/do_update", data, timeout=180,
                           headers={"X-Image-SHA256": hashlib.sha256(data).hexdigest(),
                                    "Content-Type": "application/octet-stream"})
            device.port = 8080
            wait_status(device, "/status", lambda value: value.get("version") == "tomone-maint-2")
            print("维护版已启动。完成配网后运行 install。")
        elif args.action == "backup":
            backup(device, args.backup_dir, device.json("/status"))
        elif args.action == "install":
            install(device, args.package_dir, args.backup_dir)
        elif args.action == "restore-sonix":
            wire = file_data(args.package_dir, "sonix-factory-restore.spi.bin")
            backup(device, args.backup_dir, device.json("/status"))
            install_sonix(device, wire, args.backup_dir, restore=True)
        else:
            path = "/return" if args.action == "return" else "/wifi/setup"
            print(json.dumps(device.json(path, b""), ensure_ascii=False, indent=2))
    except (OSError, ValueError, KeyError, RuntimeError) as error:
        parser.exit(1, f"安装已停止：{error}\n")


if __name__ == "__main__":
    main()
