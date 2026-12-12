# TomOne V27

[中文首页](README.md) · [Illustrated board guide](hardware/README.md) · [Manual setup in Chinese](docs/production.md) · [Support the author](docs/support.md)

TomOne brings voice conversations, animated eyes and moving ears and mouth to a compatible V27 board. The ESP32 handles speech and networking. The second controller drives the displays, audio and motors. Android can pair locally and cast photos or videos to the two displays.

## Install TOMX without a CH341A: verified on one V27

**An existing ESP32 OTA connection and the internal SPI link can install TOMX through the original Sonix updater.** This route was used to install TOMX v3.1, TomOne and wake-word assets while keeping the original microphone, speaker and onboard ESP32, with no Flash removal or added wiring.

It requires working ESP32 application OTA, working Sonix SPI communication and a matching original 2 MiB backup. First install a temporary maintenance application in the inactive ESP32 slot, read the actual partitions and save a backup, then use SPI `0x5340 / 0x5341 / 0x5342` to update the second Sonix image. See the [procedure, packet format and recovery limits in Chinese](docs/ch341a-bypass.md). The maintenance application and SPI packaging tools are not included in this source release; `sonix/build.py` produces an image, not an installable SPI update file.

![Generated preview of the stage lights](docs/images/sing_starlight_silky.gif)

## Production source

- [ESP32](firmware/README.md) · v1.8.13.26-OTA, ESP-IDF v6.1.1. Activate the SDK and run `idf.py build` from `firmware/` in a clean checkout. Confirm the board and partitions before any write.
- [TOMX v3.1](sonix/README.md) · Source for the custom Sonix extension. Run `python3 sonix/build.py` with Arm GNU tools on your PATH. A matching original image from hardware you are authorized to modify is required to build a complete local image. Never flash the standalone extension.
- [Android 1.2.6](android/README.md) · Use JDK 17, Gradle 8.11.1 and Android SDK 35. Run `gradle :app:assembleDebug` in `android/` for a separate test application. Production keys are excluded.
- [Artwork](assets/README.md) · Generate 103 effects locally, download the two [original EST666 files](assets/est666/README.md), or use your own textures, video and speech for 11 more files.

Read [hardware requirements](hardware/README.md), [validation notes](docs/validation.md) and [privacy information](docs/privacy.md) before using the software. Manufacturing utilities, device records, vendor firmware, proprietary SDKs and the full factory media collection are excluded. This independent project is unaffiliated with the original manufacturer or character rights holders.

[MIT for original code](LICENSE) · [Third-party notices](THIRD_PARTY_NOTICES.md) · [Contributing](CONTRIBUTING.md)
