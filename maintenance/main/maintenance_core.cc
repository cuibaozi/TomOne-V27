#include "maintenance_core.h"
#include <cstring>

extern "C" bool verify_firmware_chunk_ack(bool first, size_t sent, const uint8_t* reply,
                                           size_t reply_length) {
    if (!reply || reply_length < 3 || sent < (first ? 4u : 1u)) return false;
    size_t written = sent - (first ? 4u : 0u);
    return reply[0] == 'A' && reply[1] == 'S' && reply[2] == (written & 0xFF);
}

extern "C" uint32_t maintenance_read32(const uint8_t* data) {
    return static_cast<uint32_t>(data[0]) | (static_cast<uint32_t>(data[1]) << 8) |
           (static_cast<uint32_t>(data[2]) << 16) | (static_cast<uint32_t>(data[3]) << 24);
}

extern "C" uint32_t maintenance_sum(const uint8_t* data, size_t length) {
    uint32_t sum = 0;
    for (size_t i = 0; i < length; ++i) sum += data[i];
    return sum;
}

static uint32_t crc32(const uint8_t* data, size_t length) {
    uint32_t crc = 0xFFFFFFFF;
    for (size_t i = 0; i < length; ++i) {
        crc ^= data[i];
        for (int j = 0; j < 8; ++j) crc = (crc >> 1) ^ ((0u - (crc & 1)) & 0xEDB88320);
    }
    return ~crc;
}

static uint32_t sonix_crc(const uint8_t* data, size_t length) {
    uint32_t sum = 0;
    while (length > 0) {
        size_t take = length < 0x10000 ? length : 0x10000;
        sum += crc32(data, take);
        data += take;
        length -= take;
    }
    return sum;
}

extern "C" size_t make_spi_frame(uint16_t command, const uint8_t* payload, size_t length,
                                  uint16_t reply_length, uint8_t* output, size_t capacity) {
    if (!output || (length && !payload) || length > 4096 || reply_length < 8 || reply_length > 2040)
        return 0;
    size_t padded = (length + 3) & ~size_t(3);
    size_t total = 8 + padded + reply_length;
    if (total > capacity) return 0;
    std::memset(output, 0, total);
    output[0] = 0xAA;
    output[1] = 0x55;
    output[2] = length & 0xFF;
    output[3] = length >> 8;
    output[4] = command & 0xFF;
    output[5] = command >> 8;
    output[6] = reply_length & 0xFF;
    output[7] = reply_length >> 8;
    if (length) std::memcpy(output + 8, payload, length);
    return total;
}

extern "C" bool validate_sonix_wire(const uint8_t* wire, size_t length, uint32_t* range) {
    if (!wire || !range || length < 0x1004 || length > 0x70004 || (length - 4) % 0x1000)
        return false;
    size_t payload_length = length - 8;
    const uint8_t* payload = wire + 4;
    if (maintenance_read32(wire) != payload_length ||
        maintenance_read32(wire + length - 4) != maintenance_sum(wire, length - 4)) return false;
    if (std::memcmp(payload, "SN_FWIN\0", 8) != 0 ||
        maintenance_read32(payload + 0x10) != 0x60081000 ||
        maintenance_read32(payload + 0x18) != 1) return false;

    for (size_t i = 0; i < 8; ++i) {
        const uint8_t* region = payload + 0x20 + i * 16;
        uint32_t runtime = maintenance_read32(region);
        uint32_t source = maintenance_read32(region + 4);
        uint32_t size = maintenance_read32(region + 8);
        uint32_t stored = maintenance_read32(region + 12);
        if (i >= 2) {
            if (size) return false;
            continue;
        }
        if (i == 0 && (runtime != 0 || source != 0x60081000 || size != 0x5AC8)) return false;
        if (i == 1 && (runtime != 0x10000000 || source != 0x60091000 ||
                       size < 0x22444 || size > 0x2F000)) return false;
        size_t offset = source - 0x60080000;
        if (offset > payload_length || size > payload_length - offset) return false;
        if (sonix_crc(payload + offset, size) != stored) return false;
    }
    range[0] = 0x80000;
    range[1] = 0x80000 + length - 4;
    range[2] = length - 4;
    return true;
}
