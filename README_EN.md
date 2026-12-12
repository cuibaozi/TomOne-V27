# TomOne V27

[中文首页](README.md) · [Illustrated board guide](hardware/README.md) · [Manual setup in Chinese](docs/production.md) · [Support the author](docs/support.md)

TomOne brings voice conversations, animated eyes and moving ears and mouth to a compatible V27 board. The ESP32 handles speech and networking. The second controller drives the displays, audio and motors. Android can pair locally and cast photos or videos to the two displays.

## Recommended setup: maintenance firmware first, then the full version

**Install ESP32 maintenance firmware without Xiaozhi first, then use it to install TOMX, wake-word assets and the full TomOne application.** Local OTA does not require a Xiaozhi account or cloud activation. The Sonix update uses the internal SPI link and original updater, keeping the onboard ESP32, microphone and speaker without a CH341A.

The sequence is: install maintenance firmware → connect and back up → install TOMX v3.1 → write wake-word assets → install the full application through OTA → activate Xiaozhi and start talking. For the first step, use an existing compatible OTA endpoint, or an initial ESP32 serial flash if the chip is blank or has no OTA. A compatible V27, working Sonix SPI communication, a matching original 2 MiB backup and sufficient actual partitions are required.

**The original Sonix reference base is included:** [file, checksums and compatibility](sonix/base/README.md) · [direct 2 MiB download](https://raw.githubusercontent.com/ruhengChen/TomOne-V27/main/sonix/base/sonix_xt25f16b_backup.bin). Use it as the TOMX build input only when the target uses the same original version. It is an original full Flash image and must be packaged for the Sonix updater before software installation.

**Current availability:** `firmware/` contains the full application with Xiaozhi. The separate maintenance firmware and SPI packaging/install tools are not included in this source release. The existing-OTA route using a local temporary maintenance application was verified on one V27; first-time serial setup and a beginner provisioning interface are not covered by that result. See the [two-stage setup, packet format and recovery limits in Chinese](docs/ch341a-bypass.md).

![Generated preview of the stage lights](docs/images/sing_starlight_silky.gif)

## Production source

- [ESP32](firmware/README.md) · v1.8.13.26-OTA, ESP-IDF v6.1.1. Activate the SDK and run `idf.py build` from `firmware/` in a clean checkout. Confirm the board and partitions before any write.
- [TOMX v3.1](sonix/README.md) · Source for the custom Sonix extension. Run `python3 sonix/build.py` with Arm GNU tools on your PATH. Use the included [reference base](sonix/base/README.md) for matching hardware, or your own matching original image, to build a complete local image. Never flash the standalone extension.
- [Android 1.2.6](android/README.md) · Use JDK 17, Gradle 8.11.1 and Android SDK 35. Run `gradle :app:assembleDebug` in `android/` for a separate test application. Production keys are excluded.
- [Artwork](assets/README.md) · Generate 103 effects locally, download the two [original EST666 files](assets/est666/README.md), or use your own textures, video and speech for 11 more files.

Read [hardware requirements](hardware/README.md), [validation notes](docs/validation.md) and [privacy information](docs/privacy.md) before using the software. One original Sonix reference image is included separately from the MIT source contributions; see [third-party notices](THIRD_PARTY_NOTICES.md). Manufacturing utilities, private device records, other firmware backups, proprietary SDKs and the full factory media collection are excluded. This independent project is unaffiliated with the original manufacturer or character rights holders.

[MIT for original code](LICENSE) · [Third-party notices](THIRD_PARTY_NOTICES.md) · [Contributing](CONTRIBUTING.md)
