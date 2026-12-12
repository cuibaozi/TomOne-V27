#pragma once
#include <cstddef>
#include <cstdint>

extern "C" {
size_t make_spi_frame(uint16_t command, const uint8_t* payload, size_t length,
                      uint16_t reply_length, uint8_t* output, size_t capacity);
bool validate_sonix_wire(const uint8_t* wire, size_t length, uint32_t* range);
bool verify_firmware_chunk_ack(bool first, size_t sent, const uint8_t* reply, size_t reply_length);
uint32_t maintenance_sum(const uint8_t* data, size_t length);
uint32_t maintenance_read32(const uint8_t* data);
}
