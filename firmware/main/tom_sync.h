#ifndef TOM_SYNC_H
#define TOM_SYNC_H

#include <atomic>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>
#include <vector>

#include <driver/gpio.h>
#include <driver/uart.h>
#include <freertos/FreeRTOS.h>
#include <freertos/task.h>
#include <lwip/sockets.h>

class TomSync {
public:
    static TomSync& GetInstance() {
        static TomSync instance;
        return instance;
    }

    // Start hardwired UART link to Talking Tom motherboard (URTX / URRX / GND)
    void InitializeUart(uart_port_t port, gpio_num_t tx_pin, gpio_num_t rx_pin, int baud = 115200);

    // Called once Wi-Fi connects to start background UDP auto-discovery & fallback listener
    void OnNetworkConnected();

    // Register all 13 Embodied Talking Tom v3.1 MCP tools (with voice menu & dynamic extensibility)
    void RegisterMcpTools();

    // Conversation lifecycle hooks
    void OnWakeWord();
    void OnListening(bool playback_idle = false);
    void OnThinking();
    void OnSpeakingStart();
    void OnSpeakingEnd();
    void OnTtsStopWhileIdle();
    void OnInterruptSpeaking();
    void OnPlaybackDrained();
    void OnIdle();
    void OnEmotion(const std::string& emotion);
    void OnUserText(const std::string& text);
    void OnAssistantText(const std::string& text);

    // [Stage 14] On-demand Radiant Starlight Stage audio-reactive singing eyes
    void ArmSingStage(bool en);
    void ClearStickyShow();
    void RefreshSingGraceWindow(int64_t grace_us = 4000000LL);
    bool IsSingStageArmed() const;
    int GetOutputAudioLevel() const { return out_level_avg_.load(); }

    // Real-time PCM lip-sync hook called from AudioService::AudioOutputTask()
    void FeedOutputPcm(const std::vector<int16_t>& pcm);

    // Send a TomLink command (prefers Hard-UART when alive; falls back to Wi-Fi UDP)
    bool SendCommand(const std::string& cmd, bool reliable = false);

    // Query live Talking Tom body telemetry (battery 0..20, charging, mode, timer)
    std::string QueryTomStatus(int timeout_ms = 400);

    // Voice-control Tom's dual-eye visual menu & return live highlighted page/item
    std::string QueryTomMenu(const std::string& menu_cmd, int timeout_ms = 500);

    // Dynamically query Tom's live capability manifest (future-proof extensibility!)
    std::string QueryTomCapabilities(int timeout_ms = 550);

    std::string GetTomIp() const;
    bool IsConnected() const { return local_exec_cb_ || uart_alive_.load() || tom_found_.load(); }
    bool IsUartAlive() const { return uart_alive_.load(); }
    void SetHardwareLipSync(bool en) { hw_lip_sync_.store(en); }
    bool IsSpeakingOrTail() const { return speak_state_.load() || tts_tail_.load(); }
    bool IsMouthLocked() const;
    void SetLocalTransport(std::function<bool(const std::string&)> exec_cb,
                           std::function<std::string()> stat_cb) {
        local_exec_cb_ = std::move(exec_cb);
        local_stat_cb_ = std::move(stat_cb);
        hw_lip_sync_.store(false);
    }

private:
    TomSync() = default;
    ~TomSync() = default;
    TomSync(const TomSync&) = delete;
    TomSync& operator=(const TomSync&) = delete;

    void EnsureSocketLocked();
    void UartRxTask();
    void DiscoveryTask();
    void SendDiscoveryPing();
    void SendRawUart(const char* data, size_t len);
    void SendRawUdp(const char* data, size_t len);
    void SendRawTransport(const char* data, size_t len);
    void HandleIncomingLine(const char* msg, bool from_uart, const sockaddr_in* from_udp);

    static constexpr uint16_t kTomUdpPort = 4530;
    static constexpr uint16_t kXiaozhiRxPort = 4531;
    static constexpr const char* kFallbackTomIp = "127.0.0.1";

    mutable std::mutex mutex_;
    uart_port_t uart_port_ = UART_NUM_MAX;
    TaskHandle_t uart_task_ = nullptr;
    std::atomic<bool> uart_ready_{false};
    std::atomic<bool> uart_alive_{false};
    std::atomic<bool> hw_lip_sync_{false};
    std::function<bool(const std::string&)> local_exec_cb_;
    std::function<std::string()> local_stat_cb_;
    std::atomic<int64_t> last_uart_pong_us_{0};

    int sock_ = -1;
    sockaddr_in tom_addr_{};
    sockaddr_in bcast_addr_{};
    bool has_bcast_ = false;
    TaskHandle_t disc_task_ = nullptr;

    std::string last_stat_str_;
    int64_t last_stat_us_ = 0;
    std::string last_menu_str_;
    int64_t last_menu_us_ = 0;
    std::string last_caps_str_;
    int64_t last_caps_us_ = 0;
    int64_t last_btn_us_ = 0;

    std::atomic<bool> network_ready_{false};
    std::atomic<bool> tom_found_{false};
    std::atomic<bool> speaking_{false};
    // Lip-sync gate: true while device is in Speaking state, or while buffered TTS tail is still
    // playing after a premature tts:stop (server streams faster than real-time!)
    std::atomic<bool> speak_state_{false};
    std::atomic<bool> tts_tail_{false};
    std::atomic<bool> sticky_show_{false};
    std::atomic<bool> menu_open_{false};
    std::atomic<int64_t> menu_open_until_us_{0};
    std::atomic<int64_t> show_lock_until_us_{0};
    std::atomic<int64_t> mouth_lock_until_us_{0};
    std::atomic<int64_t> suppress_popup_until_us_{0};
    std::atomic<int64_t> last_pong_us_{0};

    // Always-on real-time lip-sync state (independent of eye skins / menu)
    std::atomic<int> last_mouth_cmd_{5};
    std::atomic<int64_t> last_pcm_us_{0};
    int64_t last_mouth_send_us_ = 0;
    int64_t mouth_open_since_us_ = 0;
    int32_t env_peak_ = 1600;

    // [Stage 14] Singing stage arming + zero-cost output loudness meter (active only when armed)
    std::atomic<bool> sing_armed_{false};
    std::atomic<bool> sing_turn_blocked_{false};
    // A cloud tool call for this turn must agree with the locally recognized QR request.
    enum class QrIntent { Unspecified, Suppress, Pair, Personal, Contact, Payment, Profile };
    std::atomic<QrIntent> qr_intent_{QrIntent::Unspecified};
    std::atomic<int64_t> sing_expire_us_{0};
    std::atomic<int> out_level_avg_{0};
};

#endif  // TOM_SYNC_H
