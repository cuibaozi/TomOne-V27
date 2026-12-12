#ifndef _TOM_UDP_AUDIO_CODEC_H
#define _TOM_UDP_AUDIO_CODEC_H

#include "audio_codec.h"

#include <atomic>
#include <cstdint>
#include <mutex>
#include <string>
#include <vector>

/**
 * TomUdpAudioCodec — Virtual AudioCodec that streams 16kHz 16-bit mono PCM
 * bidirectionally over LAN UDP (port 4532) to Talking Tom V27's custom
 * Sonix SN73200M1N (TOMX v2.0) onboard SNAUD01 microphone & speaker!
 *
 * Zero I2S hardware (no INMP441, no MAX98357A) required on the ESP32-S3!
 */
class TomUdpAudioCodec : public AudioCodec {
public:
    explicit TomUdpAudioCodec(uint16_t tom_audio_port = 4532,
                              const char* fallback_ip = "127.0.0.1");
    ~TomUdpAudioCodec() override;

    void Start() override;
    void SetOutputVolume(int volume) override;
    void EnableInput(bool enable) override;
    void EnableOutput(bool enable) override;

protected:
    int Read(int16_t* dest, int samples) override;
    int Write(const int16_t* data, int samples) override;

private:
    static constexpr size_t RX_RING_SAMPLES = 8192;  // 16 KB = 512ms @ 16kHz
    static constexpr size_t RX_RING_MASK = RX_RING_SAMPLES - 1;

    bool EnsureSocket();
    bool ResolveTomAddr(uint32_t& out_ip_be);
    void SendMicCtrl(bool enable);
    void SendSpkStop();
    void DrainUdpToRing();

    uint16_t tom_audio_port_;
    std::string fallback_ip_;

    int sock_ = -1;
    uint16_t local_port_ = 0;
    std::mutex sock_mutex_;

    std::vector<int16_t> rx_ring_;
    uint32_t rx_wpos_ = 0;
    uint32_t rx_rpos_ = 0;

    int64_t next_tx_us_ = 0;
    int64_t last_mic_keepalive_us_ = 0;
    int64_t last_rx_pkt_us_ = 0;
    std::atomic<int64_t> last_tx_us_{0};
    std::atomic<bool> spk_playing_{false};
};

#endif  // _TOM_UDP_AUDIO_CODEC_H
