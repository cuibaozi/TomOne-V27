# TomOne V27 · No Flash Clip Required

> **Install without a flash clip or CH341A.** Use the onboard ESP32 and internal SPI link: install maintenance firmware first, then TOMX, wake-word assets and the full application. See the [downloads and installation steps](downloads/README.md).
>
> This requires a compatible V27 with a matching original base and working Sonix firmware. The initial maintenance installation uses an existing OTA endpoint or ESP32 serial flashing.

## ⭐ Support this free project with a Star

> **If TomOne has helped you, please consider giving it a [Star](https://github.com/ruhengChen/TomOne-V27) at the top right!** The source code, firmware and guides are shared at no cost, with ongoing time spent on development, testing and documentation. Your Star encourages this work and helps more people discover the project. Thank you for supporting TomOne.

[中文首页](README.md) · [Firmware and APK downloads](downloads/README.md) · [Illustrated board guide](hardware/README.md) · [Manual setup in Chinese](docs/production.md) · [Support the author](docs/support.md)

TomOne brings voice conversations, animated eyes and moving ears and mouth to a compatible V27 board. The ESP32 handles speech and networking. The second controller drives the displays, audio and motors. Android can pair locally and cast photos or videos to the two displays.

## Install without a flash clip: maintenance firmware first, then the full version

**Install ESP32 maintenance firmware without Xiaozhi first, then use it to install TOMX, wake-word assets and the full TomOne application.** Local OTA does not require a Xiaozhi account or cloud activation. The Sonix update uses the internal SPI link and original updater, keeping the onboard ESP32, microphone and speaker without a CH341A.

The sequence is: install maintenance firmware → connect and back up → install TOMX v3.1 → write wake-word assets → install the full application through OTA → activate Xiaozhi and start talking. For the first step, use an existing compatible OTA endpoint, or an initial ESP32 serial flash if the chip is blank or has no OTA. A compatible V27, working Sonix SPI communication, a matching original 2 MiB backup and sufficient actual partitions are required.

**The original Sonix reference base is included:** [file, checksums and compatibility](sonix/base/README.md) · [direct 2 MiB download](https://raw.githubusercontent.com/ruhengChen/TomOne-V27/main/sonix/base/sonix_xt25f16b_backup.bin). Use it as the TOMX build input only when the target uses the same original version. It is an original full Flash image and must be packaged for the Sonix updater before software installation.

**Installation sources and reference downloads are now included:** [maintenance firmware](maintenance/README.md), [SPI packager](sonix/package_sfw.py), [installer](scripts/install_tomone.py), and [compiled firmware, wake assets, TOMX and recovery packages, and an installable community APK](downloads/README.md). Matching devices can use the downloads without compiling. Maintenance v2 adds hotspot Wi-Fi provisioning; it and the APK have been built, but the new provisioning path, first-time serial setup and this APK have not been retested on hardware. The previous existing-OTA installation was verified on one V27.

From the extracted repository root, replace `DEVICE_IP` with your device address and run `python3 scripts/install_tomone.py bootstrap --host DEVICE_IP` through an existing compatible OTA endpoint. Finish Wi-Fi setup, then run `status` and `install` with the same script. A blank ESP32 needs its initial serial installation first. Read the [complete download and installation guide in Chinese](downloads/README.md).

![Generated preview of the stage lights](docs/images/sing_starlight_silky.gif)

## Production source

- [Maintenance](maintenance/README.md) · tomone-maint-2, independent of Xiaozhi, with Wi-Fi provisioning, backup and installation endpoints.
- [ESP32](firmware/README.md) · v1.8.13.26-OTA. Use the reference download or activate ESP-IDF and run `idf.py build` from `firmware/` in a clean checkout. Confirm the board and partitions before any write.
- [TOMX v3.1](sonix/README.md) · Source for the custom Sonix extension. Run `python3 sonix/build.py` with Arm GNU tools on your PATH. Use the included [reference base](sonix/base/README.md) for matching hardware, or your own matching original image, to build a complete local image. Never flash the standalone extension.
- [Android 1.2.6](android/README.md) · Use JDK 17, Gradle 8.11.1 and Android SDK 35. Run `gradle :app:assembleDebug` in `android/` for a separate test application. Production keys are excluded.
- [Artwork](assets/README.md) · Generate 103 effects locally, download the two [original EST666 files](assets/est666/README.md), or use your own textures, video and speech for 11 more files.

Read [hardware requirements](hardware/README.md), [validation notes](docs/validation.md) and [privacy information](docs/privacy.md) before using the software. Original Sonix content and compiled third-party components retain their own licenses; see [third-party notices](THIRD_PARTY_NOTICES.md). Batch manufacturing utilities, private device records, personal firmware backups, signing keys, proprietary SDKs and self-supplied media are excluded. This independent project is unaffiliated with the original manufacturer or character rights holders.

[MIT for original code](LICENSE) · [Third-party notices](THIRD_PARTY_NOTICES.md) · [Contributing](CONTRIBUTING.md)
