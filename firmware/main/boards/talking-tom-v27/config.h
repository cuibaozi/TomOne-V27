#ifndef _BOARD_CONFIG_H_
#define _BOARD_CONFIG_H_

#include <driver/gpio.h>

// Talking Tom V27 onboard ESP32-WROVER-E (8MB Flash + 4MB PSRAM)
// Direct internal SPI3 Slave link to custom Sonix SN73200M1N (TOMX v3.1)
#define TOM_SPI_MOSI_GPIO       GPIO_NUM_23
#define TOM_SPI_MISO_GPIO       GPIO_NUM_19
#define TOM_SPI_SCLK_GPIO       GPIO_NUM_18
#define TOM_SPI_CS_GPIO         GPIO_NUM_5
#define TOM_SPI_HANDSHAKE_GPIO  GPIO_NUM_4

#define BOOT_BUTTON_GPIO        GPIO_NUM_0

#define AUDIO_INPUT_SAMPLE_RATE  16000
#define AUDIO_OUTPUT_SAMPLE_RATE 16000

#endif  // _BOARD_CONFIG_H_
