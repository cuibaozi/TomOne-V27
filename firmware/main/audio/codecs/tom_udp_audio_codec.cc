#include "tom_udp_audio_codec.h"
#include "tom_sync.h"

#include <esp_log.h>
#include <esp_timer.h>
#include <freertos/FreeRTOS.h>
#include <freertos/task.h>
#include <lwip/inet.h>
#include <lwip/sockets.h>

#include <algorithm>
#include <cstring>

#define TAG "TomUdpAudio"

TomUdpAudioCodec::TomUdpAudioCodec(uint16_t tom_audio_port, const char* fallback_ip)
    : tom_audio_port_(tom_audio_port),
      fallback_ip_(fallback_ip ? fallback_ip : "127.0.0.1"),
      rx_ring_(RX_RING_SAMPLES, 0) {
    duplex_ = true;
    input_reference_ = false;
    input_sample_rate_ = 16000;
    output_sample_rate_ = 16000;
    input_channels_ = 1;
    output_channels_ = 1;
    output_volume_ = 85;
}

TomUdpAudioCodec::~TomUdpAudioCodec() {
    if (sock_ >= 0) {
        SendMicCtrl(false);
        close(sock_);
        sock_ = -1;
    }
}

void TomUdpAudioCodec::Start() {
    AudioCodec::Start();
    // Sonix TOMX v2.0 handles real-time hardware RMS lip-sync directly from PCM!
    TomSync::GetInstance().SetHardwareLipSync(true);
    ESP_LOGI(TAG, "TomUdpAudioCodec ready (16kHz mono duplex -> Tom UDP:%u, fallback=%s)",
             tom_audio_port_, fallback_ip_.c_str());
}

bool TomUdpAudioCodec::EnsureSocket() {
    if (sock_ >= 0) return true;

    int fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
    if (fd < 0) return false;

    struct sockaddr_in bind_addr = {};
    bind_addr.sin_family = AF_INET;
    bind_addr.sin_addr.s_addr = htonl(INADDR_ANY);
    bind_addr.sin_port = htons(4533);  // Fixed local RX port for Tom mic stream
    if (bind(fd, (struct sockaddr*)&bind_addr, sizeof(bind_addr)) < 0) {
        bind_addr.sin_port = 0;  // Fallback to ephemeral port
        if (bind(fd, (struct sockaddr*)&bind_addr, sizeof(bind_addr)) < 0) {
            close(fd);
            return false;
        }
    }

    struct sockaddr_in actual = {};
    socklen_t alen = sizeof(actual);
    if (getsockname(fd, (struct sockaddr*)&actual, &alen) == 0) {
        local_port_ = ntohs(actual.sin_port);
    } else {
        local_port_ = 4533;
    }

    int flags = fcntl(fd, F_GETFL, 0);
    if (flags >= 0) {
        fcntl(fd, F_SETFL, flags | O_NONBLOCK);
    }

    sock_ = fd;
    ESP_LOGI(TAG, "Audio UDP socket bound on local port %u", local_port_);
    return true;
}

bool TomUdpAudioCodec::ResolveTomAddr(uint32_t& out_ip_be) {
    std::string ip = TomSync::GetInstance().GetTomIp();
    if (ip.empty() || ip == "0.0.0.0") {
        ip = fallback_ip_;
    }
    struct in_addr addr = {};
    if (inet_aton(ip.c_str(), &addr) == 0 || addr.s_addr == 0) {
        return false;
    }
    out_ip_be = addr.s_addr;
    return true;
}

void TomUdpAudioCodec::SendMicCtrl(bool enable) {
    std::lock_guard<std::mutex> lk(sock_mutex_);
    if (!EnsureSocket()) return;
    uint32_t ip_be = 0;
    if (!ResolveTomAddr(ip_be)) return;

    struct sockaddr_in dst = {};
    dst.sin_family = AF_INET;
    dst.sin_addr.s_addr = ip_be;
    dst.sin_port = htons(tom_audio_port_);

    if (enable) {
        uint8_t cmd[6] = {
            'M', 'I', 'C', '1',
            (uint8_t)(local_port_ & 0xFF),
            (uint8_t)((local_port_ >> 8) & 0xFF)
        };
        sendto(sock_, cmd, sizeof(cmd), 0, (struct sockaddr*)&dst, sizeof(dst));
    } else {
        uint8_t cmd[4] = {'M', 'I', 'C', '0'};
        sendto(sock_, cmd, sizeof(cmd), 0, (struct sockaddr*)&dst, sizeof(dst));
    }
}

void TomUdpAudioCodec::SendSpkStop() {
    std::lock_guard<std::mutex> lk(sock_mutex_);
    if (!EnsureSocket()) return;
    uint32_t ip_be = 0;
    if (!ResolveTomAddr(ip_be)) return;

    struct sockaddr_in dst = {};
    dst.sin_family = AF_INET;
    dst.sin_addr.s_addr = ip_be;
    dst.sin_port = htons(tom_audio_port_);
    uint8_t cmd[4] = {'S', 'P', 'K', '0'};
    sendto(sock_, cmd, sizeof(cmd), 0, (struct sockaddr*)&dst, sizeof(dst));
}

void TomUdpAudioCodec::SetOutputVolume(int volume) {
    AudioCodec::SetOutputVolume(volume);
    if (volume > 0) {
        int v = std::max(11, std::min(100, volume));
        TomSync::GetInstance().SendCommand("VOL:" + std::to_string(v), true);
    }
}

void TomUdpAudioCodec::EnableInput(bool enable) {
    if (enable == input_enabled_) return;
    AudioCodec::EnableInput(enable);
    if (enable) {
        rx_rpos_ = rx_wpos_;
        last_mic_keepalive_us_ = 0;
        SendMicCtrl(true);
    } else {
        SendMicCtrl(false);
    }
}

void TomUdpAudioCodec::EnableOutput(bool enable) {
    if (enable == output_enabled_) return;
    AudioCodec::EnableOutput(enable);
    spk_playing_.store(enable);
    if (enable) {
        last_tx_us_.store(esp_timer_get_time());
    } else {
        // Let Tom's remaining ~100ms DMA tail finish naturally; Sonix auto-stops DAC on silence!
        last_tx_us_.store(esp_timer_get_time());
    }
}

void TomUdpAudioCodec::DrainUdpToRing() {
    if (sock_ < 0) return;
    uint8_t pkt[1500];
    while (true) {
        int n = recvfrom(sock_, pkt, sizeof(pkt), MSG_DONTWAIT, nullptr, nullptr);
        if (n < 2) break;
        last_rx_pkt_us_ = esp_timer_get_time();
        size_t ns = (size_t)(n >> 1);
        for (size_t i = 0; i < ns; ++i) {
            int16_t s = (int16_t)((uint16_t)pkt[i * 2] | ((uint16_t)pkt[i * 2 + 1] << 8));
            rx_ring_[rx_wpos_ & RX_RING_MASK] = s;
            rx_wpos_++;
        }
        // Keep ring bounded to freshest audio (low latency!)
        if (rx_wpos_ - rx_rpos_ > 2400) {  // >150ms backlog -> trim to 60ms
            rx_rpos_ = rx_wpos_ - 960;
        }
    }
}

int TomUdpAudioCodec::Read(int16_t* dest, int samples) {
    if (!dest || samples <= 0) return 0;

    int64_t now = esp_timer_get_time();
    if (sock_ < 0) {
        std::lock_guard<std::mutex> lk(sock_mutex_);
        EnsureSocket();
    }

    // Periodic MIC1 keepalive every 2.5s (or faster if no RX for >1.2s)
    int64_t ka_period = (now - last_rx_pkt_us_ > 1200000LL) ? 1000000LL : 2500000LL;
    if (input_enabled_ && (now - last_mic_keepalive_us_ >= ka_period)) {
        last_mic_keepalive_us_ = now;
        SendMicCtrl(true);
    }

    // Echo guard: Tom's speaker is 5cm from Tom's onboard mic.
    // Mute captured mic while Xiaozhi is outputting voice + 420ms acoustic tail!
    bool echo_mute = spk_playing_.load() || (now - last_tx_us_.load() < 420000LL);
    if (echo_mute) {
        DrainUdpToRing();
        rx_rpos_ = rx_wpos_;
        memset(dest, 0, (size_t)samples * sizeof(int16_t));
        int wait_ms = std::max(1, samples / 16);
        vTaskDelay(pdMS_TO_TICKS(wait_ms));
        return samples;
    }

    // Wait up to frame_ms + 8ms for enough live mic samples from Tom
    int64_t deadline = now + ((int64_t)samples * 1000000LL / 16000LL) + 8000LL;
    while (true) {
        DrainUdpToRing();
        if ((int)(rx_wpos_ - rx_rpos_) >= samples) break;
        if (esp_timer_get_time() >= deadline) break;
        vTaskDelay(pdMS_TO_TICKS(4));
    }

    uint32_t avail = rx_wpos_ - rx_rpos_;
    int take = std::min(samples, (int)avail);
    for (int i = 0; i < take; ++i) {
        // Gentle +6dB digital boost (clamp safe) so WakeNet hears clearly at 1~2m distance
        int32_t v = (int32_t)rx_ring_[rx_rpos_ & RX_RING_MASK] * 2;
        if (v > 32767) v = 32767;
        else if (v < -32768) v = -32768;
        dest[i] = (int16_t)v;
        rx_rpos_++;
    }
    if (take < samples) {
        memset(dest + take, 0, (size_t)(samples - take) * sizeof(int16_t));
    }
    return samples;
}

int TomUdpAudioCodec::Write(const int16_t* data, int samples) {
    if (!data || samples <= 0) return 0;

    int64_t now = esp_timer_get_time();
    last_tx_us_.store(now);

    if (output_volume_ <= 0) {
        int wait_ms = std::max(1, samples / 16);
        vTaskDelay(pdMS_TO_TICKS(wait_ms));
        return samples;
    }

    uint32_t ip_be = 0;
    {
        std::lock_guard<std::mutex> lk(sock_mutex_);
        if (!EnsureSocket() || !ResolveTomAddr(ip_be)) {
            int wait_ms = std::max(1, samples / 16);
            vTaskDelay(pdMS_TO_TICKS(wait_ms));
            return samples;
        }
    }

    struct sockaddr_in dst = {};
    dst.sin_family = AF_INET;
    dst.sin_addr.s_addr = ip_be;
    dst.sin_port = htons(tom_audio_port_);

    // Send in <= 640-sample (1280B = 40ms) UDP chunks
    uint8_t tx_buf[1280];
    int offset = 0;
    while (offset < samples) {
        int chunk = std::min(640, samples - offset);
        for (int i = 0; i < chunk; ++i) {
            int16_t s = data[offset + i];
            tx_buf[i * 2] = (uint8_t)(s & 0xFF);
            tx_buf[i * 2 + 1] = (uint8_t)((s >> 8) & 0xFF);
        }
        {
            std::lock_guard<std::mutex> lk(sock_mutex_);
            if (sock_ >= 0) {
                sendto(sock_, tx_buf, (size_t)chunk * 2, 0, (struct sockaddr*)&dst, sizeof(dst));
            }
        }
        offset += chunk;
    }

    // Smooth real-time pacing with 100ms pre-fill lead so Tom's ring buffer never underruns
    now = esp_timer_get_time();
    if (now - next_tx_us_ > 250000LL || next_tx_us_ == 0) {
        next_tx_us_ = now - 100000LL;  // 100ms initial pre-fill lead!
    }
    next_tx_us_ += (int64_t)samples * 1000000LL / 16000LL;
    int64_t sleep_us = next_tx_us_ - now;
    if (sleep_us > 2000LL) {
        vTaskDelay(pdMS_TO_TICKS((uint32_t)(sleep_us / 1000LL)));
    }
    last_tx_us_.store(esp_timer_get_time());
    return samples;
}
