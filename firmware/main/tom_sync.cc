#include "tom_sync.h"

#include <arpa/inet.h>
#include <esp_log.h>
#include <esp_netif.h>
#include <esp_random.h>
#include <esp_timer.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>

#include <algorithm>
#include <cctype>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <initializer_list>

#include "application.h"
#include "board.h"
#include "display.h"
#include "mcp_server.h"

#define TAG "TomBrain"

static std::string ToLowerStr(std::string s) {
    std::transform(s.begin(), s.end(), s.begin(),
                   [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
    return s;
}

static std::string ToUpperStr(std::string s) {
    std::transform(s.begin(), s.end(), s.begin(),
                   [](unsigned char c) { return static_cast<char>(std::toupper(c)); });
    return s;
}

// ============================================================================
// Hard-UART1 Nervous System (GPIO10 TX -> Tom URTX, GPIO11 RX <- Tom URRX)
// ============================================================================

void TomSync::InitializeUart(uart_port_t port, gpio_num_t tx_pin, gpio_num_t rx_pin, int baud) {
    if (uart_ready_.load()) return;

    uart_config_t cfg = {};
    cfg.baud_rate = baud;
    cfg.data_bits = UART_DATA_8_BITS;
    cfg.parity = UART_PARITY_DISABLE;
    cfg.stop_bits = UART_STOP_BITS_1;
    cfg.flow_ctrl = UART_HW_FLOWCTRL_DISABLE;
    cfg.source_clk = UART_SCLK_DEFAULT;

    if (uart_driver_install(port, 2048, 512, 0, nullptr, 0) != ESP_OK) {
        ESP_LOGE(TAG, "UART%d driver install failed", (int)port);
        return;
    }
    uart_param_config(port, &cfg);
    uart_set_pin(port, tx_pin, rx_pin, UART_PIN_NO_CHANGE, UART_PIN_NO_CHANGE);

    uart_port_ = port;
    uart_ready_.store(true);

    xTaskCreate(
        [](void* arg) {
            static_cast<TomSync*>(arg)->UartRxTask();
            vTaskDelete(nullptr);
        },
        "tom_uart_rx", 4608, this, 4, &uart_task_);

    ESP_LOGI(TAG, "Hard-UART%d body link ready (TX=%d RX=%d @ %dbps)", (int)port, (int)tx_pin, (int)rx_pin, baud);
}

void TomSync::SendRawUart(const char* data, size_t len) {
    if (!uart_ready_.load() || data == nullptr || len == 0) return;
    static constexpr const char kPrefix[] = "XZ:";
    static constexpr const char kNewline = '\n';
    uart_write_bytes(uart_port_, kPrefix, sizeof(kPrefix) - 1);
    uart_write_bytes(uart_port_, data, len);
    uart_write_bytes(uart_port_, &kNewline, 1);
}

void TomSync::UartRxTask() {
    uint8_t ch = 0;
    std::string line;
    line.reserve(1024);
    int64_t last_ping_us = 0;

    vTaskDelay(pdMS_TO_TICKS(200));
    SendRawUart("PING", 4);
    last_ping_us = esp_timer_get_time();

    while (true) {
        int n = uart_read_bytes(uart_port_, &ch, 1, pdMS_TO_TICKS(50));
        int64_t now = esp_timer_get_time();

        if (n > 0) {
            if (ch == '\n' || ch == '\r') {
                if (!line.empty()) {
                    // Only parse machine-to-machine TOM_* frames; ignore Tom's normal debug logs
                    if (line.rfind("TOM_", 0) == 0) {
                        HandleIncomingLine(line.c_str(), true, nullptr);
                    }
                    line.clear();
                }
            } else if (ch >= 0x20 && ch != 0x7F && line.size() < 1020) {
                // Allow printable ASCII + UTF-8 multibyte chars (0x80..0xFF) for Chinese TOM_MENU & full TOM_CAPS
                line.push_back(static_cast<char>(ch));
            }
        }

        if (uart_alive_.load() && (now - last_uart_pong_us_.load() > 20000000LL)) {
            uart_alive_.store(false);
        }

        // Keep UART heartbeat alive every 6s so we instantly detect when hardwire is connected
        if (now - last_ping_us >= 6000000LL) {
            SendRawUart("PING", 4);
            last_ping_us = now;
        }
    }
}

// ============================================================================
// Wi-Fi UDP Secondary / Wireless Fallback Channel (Port 4530 / 4531)
// ============================================================================

void TomSync::EnsureSocketLocked() {
    if (sock_ >= 0) return;

    int fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
    if (fd < 0) {
        ESP_LOGE(TAG, "Failed to create UDP socket: errno=%d", errno);
        return;
    }

    int reuse = 1;
    setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &reuse, sizeof(reuse));
    int bcast = 1;
    setsockopt(fd, SOL_SOCKET, SO_BROADCAST, &bcast, sizeof(bcast));

    sockaddr_in local_addr{};
    local_addr.sin_family = AF_INET;
    local_addr.sin_port = htons(kXiaozhiRxPort);
    local_addr.sin_addr.s_addr = htonl(INADDR_ANY);
    if (bind(fd, reinterpret_cast<sockaddr*>(&local_addr), sizeof(local_addr)) < 0) {
        local_addr.sin_port = htons(0);
        bind(fd, reinterpret_cast<sockaddr*>(&local_addr), sizeof(local_addr));
    }

    timeval tv{};
    tv.tv_sec = 0;
    tv.tv_usec = 120000;
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));

    memset(&tom_addr_, 0, sizeof(tom_addr_));
    tom_addr_.sin_family = AF_INET;
    tom_addr_.sin_port = htons(kTomUdpPort);
    inet_aton(kFallbackTomIp, &tom_addr_.sin_addr);

    memset(&bcast_addr_, 0, sizeof(bcast_addr_));
    bcast_addr_.sin_family = AF_INET;
    bcast_addr_.sin_port = htons(kTomUdpPort);
    bcast_addr_.sin_addr.s_addr = htonl(INADDR_BROADCAST);
    has_bcast_ = true;

    if (auto* netif = esp_netif_get_handle_from_ifkey("WIFI_STA_DEF")) {
        esp_netif_ip_info_t ip_info{};
        if (esp_netif_get_ip_info(netif, &ip_info) == ESP_OK && ip_info.ip.addr != 0) {
            bcast_addr_.sin_addr.s_addr = ip_info.ip.addr | (~ip_info.netmask.addr);
        }
    }

    sock_ = fd;
    ESP_LOGI(TAG, "TomBrain v3.1 UDP bridge ready (tx=%u rx=%u fallback=%s)",
             kTomUdpPort, kXiaozhiRxPort, kFallbackTomIp);
}

void TomSync::OnNetworkConnected() {
    network_ready_.store(true);
    if (local_exec_cb_) {
        // Local single-body TomOne mode: direct internal SPI, no remote UDP discovery needed!
        return;
    }
    std::lock_guard<std::mutex> lock(mutex_);
    EnsureSocketLocked();

    if (disc_task_ == nullptr) {
        xTaskCreate(
            [](void* arg) {
                static_cast<TomSync*>(arg)->DiscoveryTask();
                vTaskDelete(nullptr);
            },
            "tom_sync_disc", 4608, this, 3, &disc_task_);
    }
}

void TomSync::SendDiscoveryPing() {
    static constexpr const char kPing[] = "PING";
    int fd = -1;
    sockaddr_in bcast{};
    sockaddr_in global_bcast{};
    sockaddr_in fallback{};

    {
        std::lock_guard<std::mutex> lock(mutex_);
        EnsureSocketLocked();
        fd = sock_;
        bcast = bcast_addr_;
        fallback = tom_addr_;
    }
    if (fd < 0) return;

    global_bcast.sin_family = AF_INET;
    global_bcast.sin_port = htons(kTomUdpPort);
    global_bcast.sin_addr.s_addr = htonl(INADDR_BROADCAST);

    sendto(fd, kPing, sizeof(kPing) - 1, 0, reinterpret_cast<const sockaddr*>(&bcast), sizeof(bcast));
    if (bcast.sin_addr.s_addr != global_bcast.sin_addr.s_addr) {
        sendto(fd, kPing, sizeof(kPing) - 1, 0, reinterpret_cast<const sockaddr*>(&global_bcast),
               sizeof(global_bcast));
    }
    sendto(fd, kPing, sizeof(kPing) - 1, 0, reinterpret_cast<const sockaddr*>(&fallback),
           sizeof(fallback));
}

void TomSync::HandleIncomingLine(const char* msg, bool from_uart, const sockaddr_in* from_udp) {
    int64_t now = esp_timer_get_time();

    auto markLinkAlive = [&]() {
        if (from_uart) {
            uart_alive_.store(true);
            last_uart_pong_us_.store(now);
        } else {
            last_pong_us_.store(now);
            tom_found_.store(true);
        }
    };

    if (strncmp(msg, "TOM_PONG", 8) == 0) {
        if (from_uart) {
            bool was = uart_alive_.exchange(true);
            last_uart_pong_us_.store(now);
            if (!was) {
                ESP_LOGI(TAG, "Hard-UART body link CONNECTED (%s)", msg);
            }
        } else if (from_udp) {
            char ip_str[20] = {0};
            inet_ntoa_r(from_udp->sin_addr, ip_str, sizeof(ip_str));
            bool was_found = tom_found_.exchange(true);
            bool ip_changed = false;
            {
                std::lock_guard<std::mutex> lock(mutex_);
                ip_changed = (tom_addr_.sin_addr.s_addr != from_udp->sin_addr.s_addr);
                tom_addr_.sin_family = AF_INET;
                tom_addr_.sin_port = htons(kTomUdpPort);
                tom_addr_.sin_addr = from_udp->sin_addr;
            }
            last_pong_us_.store(now);
            if (!was_found || ip_changed) {
                ESP_LOGI(TAG, "Wi-Fi UDP body link discovered at %s:%u (%s)", ip_str, kTomUdpPort, msg);
            }
        }
        return;
    }

    if (strncmp(msg, "TOM_STAT ", 9) == 0) {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            last_stat_str_ = std::string(msg + 9);
            last_stat_us_ = now;
        }
        markLinkAlive();
        return;
    }

    if (strncmp(msg, "TOM_MENU ", 9) == 0) {
        std::string menu_info(msg + 9);
        {
            std::lock_guard<std::mutex> lock(mutex_);
            last_menu_str_ = menu_info;
            last_menu_us_ = now;
        }
        if (menu_info.rfind("closed", 0) == 0 || menu_info.rfind("executed=", 0) == 0) {
            menu_open_.store(false);
            menu_open_until_us_.store(0);
        } else {
            menu_open_.store(true);
            menu_open_until_us_.store(now + 46000000LL);
        }
        markLinkAlive();
        return;
    }

    if (strncmp(msg, "TOM_CAPS ", 9) == 0) {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            last_caps_str_ = std::string(msg + 9);
            last_caps_us_ = now;
        }
        markLinkAlive();
        return;
    }

    if (strncmp(msg, "TOM_BTN:PRESS", 13) == 0) {
        if (now - last_btn_us_ < 800000LL) return;
        last_btn_us_ = now;
        ESP_LOGI(TAG, "Talking Tom physical button -> ToggleChatState()");
        sticky_show_.store(false);
        menu_open_.store(false);
        show_lock_until_us_.store(0);
        mouth_lock_until_us_.store(0);
        auto& board = Board::GetInstance();
        board.SetPowerSaveLevel(PowerSaveLevel::PERFORMANCE);
        Application::GetInstance().ToggleChatState();
        return;
    }

    if (strncmp(msg, "TOM_EVENT:TIMER_DONE:", 21) == 0) {
        ESP_LOGI(TAG, "Talking Tom timer finished: %s", msg + 21);
        Board::GetInstance().SetPowerSaveLevel(PowerSaveLevel::PERFORMANCE);
        return;
    }
}

void TomSync::DiscoveryTask() {
    char rx_buf[1024];
    int64_t last_ping_us = 0;

    while (true) {
        int64_t now = esp_timer_get_time();
        int64_t ping_interval_us = tom_found_.load() ? 30000000LL : 5000000LL;

        if (tom_found_.load() && (now - last_pong_us_.load() > 95000000LL)) {
            tom_found_.store(false);
        }

        // Auto-expire voice menu tracking after Tom's 45s timeout
        if (menu_open_.load() && now > menu_open_until_us_.load()) {
            menu_open_.store(false);
            sticky_show_.store(false);
        }

        // Lip-sync silence safety watchdog: if speaker stopped outputting PCM for >340ms, cleanly close jaw
        int64_t lp = last_pcm_us_.load();
        if (last_mouth_cmd_.load() != 5 && lp > 0 && (now - lp > 340000LL) &&
            now >= mouth_lock_until_us_.load()) {
            last_mouth_cmd_.store(5);
            SendRawTransport("M:5", 3);
        }

        if (now - last_ping_us >= ping_interval_us) {
            SendDiscoveryPing();
            last_ping_us = now;
        }

        int fd = -1;
        {
            std::lock_guard<std::mutex> lock(mutex_);
            fd = sock_;
        }
        if (fd < 0) {
            vTaskDelay(pdMS_TO_TICKS(200));
            continue;
        }

        sockaddr_in from{};
        socklen_t from_len = sizeof(from);
        ssize_t n = recvfrom(fd, rx_buf, sizeof(rx_buf) - 1, 0,
                             reinterpret_cast<sockaddr*>(&from), &from_len);
        if (n > 0) {
            rx_buf[n] = '\0';
            HandleIncomingLine(rx_buf, false, &from);
        } else {
            vTaskDelay(pdMS_TO_TICKS(30));
        }
    }
}

void TomSync::SendRawUdp(const char* data, size_t len) {
    if (!network_ready_.load() || data == nullptr || len == 0) return;

    int fd = -1;
    sockaddr_in dst{};
    sockaddr_in bcast{};
    bool found = tom_found_.load();
    {
        std::lock_guard<std::mutex> lock(mutex_);
        EnsureSocketLocked();
        fd = sock_;
        dst = tom_addr_;
        bcast = bcast_addr_;
    }
    if (fd < 0) return;

    sendto(fd, data, len, 0, reinterpret_cast<const sockaddr*>(&dst), sizeof(dst));
    if (!found && has_bcast_) {
        sendto(fd, data, len, 0, reinterpret_cast<const sockaddr*>(&bcast), sizeof(bcast));
    }
}

void TomSync::SendRawTransport(const char* data, size_t len) {
    if (data == nullptr || len == 0) return;
    if (local_exec_cb_) {
        local_exec_cb_(std::string(data, len));
        return;
    }
    // Prefer Hard-UART when live (zero duplicate delivery, <1ms latency)
    if (uart_alive_.load()) {
        SendRawUart(data, len);
        return;
    }
    // Otherwise push on UART (in case just wired) + UDP fallback
    if (uart_ready_.load()) {
        SendRawUart(data, len);
    }
    if (network_ready_.load()) {
        SendRawUdp(data, len);
    }
}

bool TomSync::SendCommand(const std::string& cmd, bool reliable) {
    if (cmd.empty()) return false;
    if (local_exec_cb_) {
        return local_exec_cb_(cmd);
    }
    if (!uart_ready_.load() && !network_ready_.load()) return false;

    SendRawTransport(cmd.c_str(), cmd.size());
    // UDP needs a quick retry for reliability; Hard-UART is already reliable
    if (reliable && !uart_alive_.load() && network_ready_.load()) {
        vTaskDelay(pdMS_TO_TICKS(12));
        SendRawUdp(cmd.c_str(), cmd.size());
    }
    return true;
}

std::string TomSync::QueryTomStatus(int timeout_ms) {
    if (local_stat_cb_) {
        return local_stat_cb_();
    }
    int64_t req_us = esp_timer_get_time();
    SendCommand("STAT", true);
    int waited = 0;
    while (waited < timeout_ms) {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            if (last_stat_us_ >= req_us && !last_stat_str_.empty()) {
                std::string link = uart_alive_.load() ? "Hard-UART" : ("Wi-Fi " + GetTomIp());
                return "My Talking Tom body (" + link + ") live status [bat is 0..20 scale, 20=100%]: " + last_stat_str_;
            }
        }
        vTaskDelay(pdMS_TO_TICKS(25));
        waited += 25;
    }
    std::lock_guard<std::mutex> lock(mutex_);
    if (!last_stat_str_.empty()) {
        return "My Talking Tom body cached status [bat is 0..20 scale]: " + last_stat_str_;
    }
    return IsConnected() ? "My Talking Tom body is online (status reply timed out)."
                         : "My Talking Tom body is not responding right now (check if powered on or wired).";
}

std::string TomSync::QueryTomMenu(const std::string& menu_cmd, int timeout_ms) {
    if (local_exec_cb_) {
        // [E1-a] All-in-One does not have the legacy dual-eye visual menu state machine;
        // return immediately without waiting for UDP or setting sticky_show_ / menu_open_!
        return "一体机暂不支持物理双眼菜单，请直接告诉我你想切换的眼睛皮肤、双屏互动或功能。";
    }
    int64_t req_us = esp_timer_get_time();
    std::string upper = ToUpperStr(menu_cmd);
    // Tom v2.7 deduplicates identical MENU:<sub > within 180ms, so reliable=true never double-steps!
    SendCommand("MENU:" + upper, true);

    std::string reply;
    int waited = 0;
    while (waited < timeout_ms) {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            if (last_menu_us_ >= req_us && !last_menu_str_.empty()) {
                reply = last_menu_str_;
                break;
            }
        }
        vTaskDelay(pdMS_TO_TICKS(25));
        waited += 25;
    }

    int64_t now = esp_timer_get_time();
    if (reply.empty()) {
        if (upper == "CLOSE" || upper == "EXIT") {
            sticky_show_.store(false);
            menu_open_.store(false);
            return "Sent close menu command to my eyes.";
        }
        sticky_show_.store(true);
        menu_open_.store(true);
        menu_open_until_us_.store(now + 46000000LL);
        return "Sent voice menu command (" + upper + ") to my dual eyes (no status reply received).";
    }

    if (reply.rfind("closed", 0) == 0) {
        sticky_show_.store(false);
        menu_open_.store(false);
        show_lock_until_us_.store(0);
        return "My dual-eye menu is now closed and restored to normal eyes.";
    }
    if (reply.rfind("executed=", 0) == 0) {
        std::string item = reply.substr(9);
        menu_open_.store(false);
        if (item == "活物眨眼") {
            sticky_show_.store(false);
            show_lock_until_us_.store(0);
            mouth_lock_until_us_.store(0);
        } else if (item == "专属视频") {
            sticky_show_.store(false);
            show_lock_until_us_.store(now + 19500000LL);
            mouth_lock_until_us_.store(now + 19000000LL);
        } else if (item == "六哥专属") {
            sticky_show_.store(true);
            mouth_lock_until_us_.store(now + 4500000LL);
        } else {
            // Eye skins, games, sleep aid: keep displayed while allowing normal lip-sync!
            sticky_show_.store(true);
        }
        return "Menu confirmed & executed: " + item;
    }

    // Active menu page/item card displayed on Tom's eyes!
    sticky_show_.store(true);
    menu_open_.store(true);
    menu_open_until_us_.store(now + 46000000LL);
    return "My dual-eye visual menu is now showing -> " + reply +
           " (Voice mode stays open 45s; user can say 下一个/上一个/确定/返回/退出菜单).";
}

std::string TomSync::QueryTomCapabilities(int timeout_ms) {
    if (local_exec_cb_) {
        return "Live TomOne All-in-One capabilities manifest (can be executed via self.tom.run_tom_command): "
               "SKIN:[REAL_CAT_GREEN,REAL_CAT_AMBER,REAL_CAT_ODD,PIXAR_CAT,DRAGON_FIRE,SNAKE_JADE,HUMAN_HAZEL,"
               "HUMAN_BLUE,CYBER_IRIS,SHARINGAN,MATRIX,GALAXY,GOLD_COIN,FIRE_EYE,DISCO_EYE,CYBER_LOVE,NEON_CAT,"
               "HELLO_TOM,EST666,STATUS_FOCUS,STATUS_FISH,STATUS_RICH,STOP]; "
               "MODE:[0=manual,1=alive,2=cute,3=playful,4=sleepy,5=drama,7=est666_marquee]; "
               "DUAL:[PORTAL,CHASE,PONG,STOP]; HUD:[PET,WEATHER,WX:SUN|CLOUD|RAIN|STORM|SNOW,POMO,POMO:1..5,MUYU]; "
               "MUYU:[TAP,STOP]; MV:[once,loop,stop]; DJ:[party,cyber,stop]; "
               "GAME:[DICE:d1:d2,RPS:rock|scissor|paper,COIN:heads|tails]; "
               "FEED:[tacos,donuts,steak,beans,pizza,cereal,chips,spaghetti,mac,cheese,yogurt,cucumbers,soda,peppers,random]; "
               "ACT:[shy,play_dead,rage,detective,celebrate,hug,scared]; "
               "COMBO:[est666,sleep_aid,ear_dance,ears,mouth,show,cute,laugh,scan,tired,suspicious,dizzy,mindblown,sassy,party,love_burst]; "
               "CTRL:[BRI:0..100,FX:0..4,VOL:0..100,E:1..3,M:4..6,TIMER:<sec>:<focus|remind|sleep>|CANCEL,SEQ:<anim:delay,...>,POWER:OFF,AUTO_OFF:<0|5..1440>,REPEATER:START|STOP,IDLE_FACE:SHOW|HIDE|DELAY:<sec>|NIGHT:ON|OFF,SYS:WIFI_CONFIG|SHOW_TOKEN,"
               "CMD/RAW:animate|queueAnimation|stopAnimation|playEffect|playBackgroundEffect|stopBackgroundEffects|testmot|setVolume]; "
               "UNSUPPORTED:[MENU:*]";
    }
    int64_t req_us = esp_timer_get_time();
    SendCommand("CAPS", true);
    int waited = 0;
    while (waited < timeout_ms) {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            if (last_caps_us_ >= req_us && !last_caps_str_.empty()) {
                return "Live Talking Tom capabilities manifest (can be executed via self.tom.run_tom_command): " +
                       last_caps_str_;
            }
        }
        vTaskDelay(pdMS_TO_TICKS(25));
        waited += 25;
    }
    std::lock_guard<std::mutex> lock(mutex_);
    if (!last_caps_str_.empty()) {
        return "Cached Talking Tom capabilities manifest: " + last_caps_str_;
    }
    return "Could not fetch live CAPS from Talking Tom right now (check if Tom is online and running v2.7+).";
}

std::string TomSync::GetTomIp() const {
    char ip_str[20] = {0};
    inet_ntoa_r(tom_addr_.sin_addr, ip_str, sizeof(ip_str));
    return std::string(ip_str);
}

// ============================================================================
// Embodied Conversation Lifecycle & ALWAYS-ON Real-Time Lip-Sync
// ============================================================================

void TomSync::OnWakeWord() {
    int64_t now = esp_timer_get_time();
    speaking_.store(false);
    speak_state_.store(false);
    tts_tail_.store(false);
    sing_turn_blocked_.store(false);
    qr_intent_.store(QrIntent::Unspecified);
    ArmSingStage(false);
    mouth_lock_until_us_.store(0);
    suppress_popup_until_us_.store(0);

    // If user is mid-browsing the voice menu, keep menu alive & just perk ears on wake!
    if (menu_open_.load() && now < menu_open_until_us_.load()) {
        sticky_show_.store(true);
        menu_open_until_us_.store(now + 46000000LL);
        SendCommand("WAKE", true);
        return;
    }

    sticky_show_.store(false);
    menu_open_.store(false);
    show_lock_until_us_.store(0);
    SendCommand("WAKE", true);
}

void TomSync::OnListening(bool playback_idle) {
    speaking_.store(false);
    speak_state_.store(false);
    // [U2] If playback queue is already idle when entering Listening, clear tts_tail_ too
    // so the Listening popup ding is never treated as TTS (no jaw twitch, short 220ms echo guard).
    if (playback_idle) {
        tts_tail_.store(false);
    }
    // Ignore the tiny ~80ms listening ding beep so it doesn't twitch the jaw
    suppress_popup_until_us_.store(esp_timer_get_time() + 280000LL);
    if (sticky_show_.load() || esp_timer_get_time() < show_lock_until_us_.load()) return;
    SendCommand("LISTEN", false);
}

void TomSync::OnThinking() {
    if (sticky_show_.load() || esp_timer_get_time() < show_lock_until_us_.load()) return;
    SendCommand("THINK", false);
}

void TomSync::OnSpeakingStart() {
    suppress_popup_until_us_.store(0);
    last_mouth_cmd_.store(5);
    last_mouth_send_us_ = 0;
    mouth_open_since_us_ = 0;
    env_peak_ = 1500;
    speaking_.store(true);
    speak_state_.store(true);
    tts_tail_.store(true);
    // ALWAYS enable mouth movement even when custom 3D eye skins or voice menu are displayed!
    if (esp_timer_get_time() < mouth_lock_until_us_.load()) return;
    SendCommand("SPEAK_START", false);
}

void TomSync::OnSpeakingEnd() {
    bool was_speaking = speaking_.exchange(false);
    if (esp_timer_get_time() < mouth_lock_until_us_.load()) return;
    if (was_speaking || last_mouth_cmd_.load() != 5) {
        last_mouth_cmd_.store(5);
        SendCommand("SPEAK_END", false);
    }
}

void TomSync::OnTtsStopWhileIdle() {
    // [U2] Short/lagged TTS already drained before tts:stop arrived -> clear both speak_state_ and tts_tail_
    speak_state_.store(false);
    tts_tail_.store(false);
    OnSpeakingEnd();
}

void TomSync::OnInterruptSpeaking() {
    // [F1] Clear TTS speaking/tail flags immediately so the subsequent listening popup beep
    // is NOT treated as TTS (uses short 220ms echo guard and never twitches the jaw)!
    speaking_.store(false);
    speak_state_.store(false);
    tts_tail_.store(false);
    sing_turn_blocked_.store(false);
    ArmSingStage(false);
    last_mouth_cmd_.store(5);
    SendCommand("SPEAK_END", false);
}

void TomSync::OnPlaybackDrained() {
    // Called the exact millisecond audio_playback_queue_ drains completely!
    // Only end the TTS tail once the device has left Speaking state (mid-reply network gaps keep it alive)
    if (!speak_state_.load()) tts_tail_.store(false);
    OnSpeakingEnd();
}

void TomSync::OnIdle() {
    bool was_speaking = speaking_.exchange(false);
    speak_state_.store(false);
    tts_tail_.store(false);
    sing_turn_blocked_.store(false);
    ArmSingStage(false);
    if (esp_timer_get_time() >= mouth_lock_until_us_.load() &&
        (was_speaking || last_mouth_cmd_.load() != 5)) {
        last_mouth_cmd_.store(5);
        SendCommand("SPEAK_END", false);
    }
    // [v1.8.13.7] On All-in-One (local_exec_cb_), TomSpiBridge::ExecuteCommand("IDLE")
    // preserves sticky shows (EYE_CUSTOM/DJ/MV/HUD/play_dead) and relies on IDLE to
    // clear ai_speaking_/ai_busy_until_us_ and resume paused custom skins!
    if (!local_exec_cb_ && (sticky_show_.load() || esp_timer_get_time() < show_lock_until_us_.load())) return;
    SendCommand("IDLE", false);
}

void TomSync::OnEmotion(const std::string& emotion) {
    if (emotion.empty()) return;
    if (sticky_show_.load() || esp_timer_get_time() < show_lock_until_us_.load()) return;
    SendCommand("EMO:" + emotion, false);
}

void TomSync::ClearStickyShow() {
    sticky_show_.store(false);
    show_lock_until_us_.store(0);
    mouth_lock_until_us_.store(0);
}

void TomSync::ArmSingStage(bool en) {
    if (en) {
        sing_turn_blocked_.store(false);
        sing_expire_us_.store(esp_timer_get_time() + 25000000LL);
        sing_armed_.store(true);
    } else {
        sing_armed_.store(false);
        sing_expire_us_.store(0);
        out_level_avg_.store(0);
    }
}

void TomSync::RefreshSingGraceWindow(int64_t grace_us) {
    if (!sing_armed_.load()) return;
    sing_expire_us_.store(esp_timer_get_time() + grace_us);
}

bool TomSync::IsSingStageArmed() const {
    if (!sing_armed_.load()) return false;
    // Never expire mid-song while actively speaking; outside Speaking, honor exact grace deadline
    if (!speak_state_.load()) {
        int64_t exp = sing_expire_us_.load();
        if (exp > 0 && esp_timer_get_time() > exp) {
            return false;
        }
    }
    return true;
}

void TomSync::OnUserText(const std::string& text) {
    if (text.empty()) return;
    sing_turn_blocked_.store(false);
    qr_intent_.store(QrIntent::Unspecified);
    if (local_exec_cb_) {
        // Bare command names are supported. Merely mentioning a code in a sentence
        // must not show it, and a pairing QR takes precedence over generic “二维码”.
        std::string words = ToLowerStr(text);
        words.erase(std::remove_if(words.begin(), words.end(), [](unsigned char ch) {
            return std::isspace(ch);
        }), words.end());
        auto contains = [&](std::initializer_list<const char*> keys) {
            for (const char* k : keys) {
                if (words.find(k) != std::string::npos) return true;
            }
            return false;
        };
        const bool question = contains({"?", "？", "什么", "怎么", "如何", "为什么", "吗", "哪", "能否", "是否",
                                        "介绍", "解释", "教程", "教我", "举例", "关于", "刚才", "刚刚"});
        const bool negative = contains({"不", "别", "禁止", "无需", "拒绝", "取消", "不用", "没有", "勿"});
        for (const std::string end : {"。", "！", "!", "."}) {
            if (words.size() >= end.size() && words.compare(words.size() - end.size(), end.size(), end) == 0) {
                words.resize(words.size() - end.size());
            }
        }
        bool bare = false;
        auto mentions = [&](std::initializer_list<const char*> keys) {
            bool found = false;
            for (const char* k : keys) {
                if (words == k) bare = true;
                if (words.find(k) != std::string::npos) found = true;
            }
            return found;
        };
        const bool pair = mentions({"配对码", "配队码", "配对密码", "配对二维码", "手机配对二维码",
                                    "扫码配对", "手机配对", "app配对", "局域网口令", "连接密码", "口令", "token"});
        const bool pay = mentions({"收款码", "付款码", "支付宝码", "支付宝二维码", "微信收款", "二号二维码", "2号二维码"});
        const bool home = mentions({"主页二维码", "主页码", "抖音二维码", "抖音码", "b站二维码",
                                    "名片二维码", "名片码", "三号二维码", "3号二维码"});
        const bool contact = mentions({"微信二维码", "微信码", "加好友二维码", "一号二维码", "1号二维码"});
        const bool generic = mentions({"二维码"});
        if (pair || pay || home || contact || generic) {
            qr_intent_.store(QrIntent::Suppress);
            const bool hide = contains({"关闭", "关掉", "隐藏", "退出", "收起"});
            const bool show = bare || contains({"显示", "打开", "展示", "出示", "亮出", "亮一下", "给我看",
                                                "让我看", "调出", "呼出", "看token", "帮我扫码配对", "请扫码配对"});
            if (!negative && !question && hide) {
                SendCommand("SYS:HIDE_INFO", true);
            } else if (!negative && !question && show && (pair + pay + home + contact <= 1)) {
                if (pair || (generic && contains({"配对", "配队"}))) {
                    qr_intent_.store(QrIntent::Pair);
                    SendCommand("SYS:SHOW_TOKEN", true);
                } else {
                    qr_intent_.store(pay ? QrIntent::Payment : home ? QrIntent::Profile :
                                     contact ? QrIntent::Contact : QrIntent::Personal);
                    SendCommand(pay ? "SYS:SHOW_QR:2" : home ? "SYS:SHOW_QR:3" :
                                contact ? "SYS:SHOW_QR:1" : "SYS:SHOW_QR", true);
                }
            }
        }
    }
    // [v1.8.13.1] Local voice fallback to exit DJ/MV/looping show even if LLM forgets to invoke stop tool
    if (sticky_show_.load()) {
        static const char* kStopShowWords[] = {
            "退出蹦迪", "停止蹦迪", "关掉蹦迪", "关闭蹦迪", "别蹦了", "不要蹦",
            "停止表演", "退出表演", "停止播放", "别放了", "停止音乐", "关掉音乐"
        };
        for (const char* w : kStopShowWords) {
            if (text.find(w) != std::string::npos) {
                ClearStickyShow();
                SendCommand("DJ:stop", true);
                break;
            }
        }
    }
    // [U3] Negative / non-music / local-show exclusions: never hijack MV, DJ, wooden fish, poems, stories, news, or stop/pause requests
    static const char* kBlockWords[] = {
        "别唱", "不要唱", "停唱", "停止", "闭嘴", "别放", "不要放",
        "暂停", "不要播", "别播", "停播", "诗", "故事", "新闻", "天气", "有声书", "相声",
        "MV", "mv", "DJ", "dj", "迪斯科", "六哥", "木鱼", "关掉唱歌"
    };
    for (const char* w : kBlockWords) {
        if (text.find(w) != std::string::npos) {
            sing_turn_blocked_.store(true);
            ArmSingStage(false);
            return;
        }
    }
    static const char* kSingWords[] = {
        "唱歌", "唱首", "唱一", "唱个", "唱段", "唱给", "唱《", "唱两句", "唱几句", "再唱", "清唱",
        "放首", "放一首", "放个歌", "放音乐", "来首歌", "来一首歌", "来点音乐",
        "播首", "播一首", "播放歌", "播放音乐", "点歌", "点一首",
        "听歌", "听首", "听一首", "听音乐", "哼首", "哼一", "哼段", "星光舞台"
    };
    for (const char* w : kSingWords) {
        if (text.find(w) != std::string::npos) {
            ArmSingStage(true);
            ESP_LOGI(TAG, "Armed Radiant Starlight Stage from user speech: %s", text.c_str());
            return;
        }
    }
    // Any normal non-singing user utterance cleanly disarms a prior singing turn!
    ArmSingStage(false);
}

void TomSync::OnAssistantText(const std::string& text) {
    if (text.empty() || sing_turn_blocked_.load()) return;
    static const char* kMusicCues[] = {
        "♪", "♫", "🎵", "🎶", "正在播放", "为你播放", "开始播放", "请欣赏", "为你唱", "给你唱"
    };
    for (const char* w : kMusicCues) {
        if (text.find(w) != std::string::npos) {
            if (!sing_armed_.load()) {
                ArmSingStage(true);
                ESP_LOGI(TAG, "Armed Radiant Starlight Stage from assistant musical cue");
            }
            return;
        }
    }
}

bool TomSync::IsMouthLocked() const {
    return esp_timer_get_time() < mouth_lock_until_us_.load();
}

void TomSync::FeedOutputPcm(const std::vector<int16_t>& pcm) {
    // [Stage 14] Lightweight stride-8 output loudness meter ONLY when singing stage is armed (~2us, 0 cost otherwise)
    if (sing_armed_.load() && !pcm.empty()) {
        int64_t sum = 0;
        size_t cnt = 0;
        for (size_t i = 0; i < pcm.size(); i += 8) {
            int32_t v = pcm[i];
            sum += (v < 0) ? -v : v;
            ++cnt;
        }
        int32_t avg = (cnt > 0) ? static_cast<int32_t>(sum / static_cast<int64_t>(cnt)) : 0;
        out_level_avg_.store(avg);
    }
    // When TomUdpAudioCodec streams live PCM directly to Sonix TOMX v2.0,
    // Sonix drives the mechanical jaw smoothly from real hardware audio RMS!
    if (hw_lip_sync_.load()) return;
    // ALWAYS drive Tom's mechanical jaw whenever real voice audio leaves the speaker!
    // Decoupled from sticky_show_, show_lock_until_us_, and premature tts:stop!
    if (pcm.empty()) return;
    if (!local_exec_cb_ && !uart_ready_.load() && !network_ready_.load()) return;

    // Drive jaw for the WHOLE TTS reply incl. buffered tail after premature tts:stop
    // (never on standalone popup beeps, notifications, or idle noise!)
    if (!speak_state_.load() && !tts_tail_.load()) return;

    int64_t now = esp_timer_get_time();
    if (now < mouth_lock_until_us_.load()) return;

    last_pcm_us_.store(now);
    // 110ms minimum motor cadence: matches mechanical jaw travel time -> crisp syllables, zero micro-twitch!
    if (now - last_mouth_send_us_ < 110000LL) return;

    int64_t sum = 0;
    size_t count = 0;
    for (size_t i = 0; i < pcm.size(); i += 4) {
        int32_t v = pcm[i];
        sum += (v < 0) ? -v : v;
        ++count;
    }
    int32_t avg = (count > 0) ? static_cast<int32_t>(sum / static_cast<int64_t>(count)) : 0;

    if (avg > env_peak_) {
        env_peak_ = avg;
    } else {
        env_peak_ = std::max<int32_t>(1600, (env_peak_ * 14) / 16);
    }

    // Hysteresis thresholds prevent low-level TTS breath / comfort noise from micro-twitching the jaw!
    int prev = last_mouth_cmd_.load();
    int32_t open_th  = std::max<int32_t>(780, (env_peak_ * 38) / 100);
    int32_t mid_th   = std::max<int32_t>(450, (env_peak_ * 20) / 100);
    int32_t close_th = std::max<int32_t>(280, (env_peak_ * 12) / 100);

    int desired = 5;
    if (avg >= open_th) {
        desired = 4;  // Wide open jaw
    } else if (avg >= mid_th || (prev != 5 && avg >= close_th)) {
        desired = 6;  // Mid open jaw (with clean hysteresis)
    } else {
        desired = 5;  // Closed jaw
    }

    // Prevent stiff open jaw on sustained vowels: lively bounce 4 -> 6 -> 4 every ~220ms
    if (desired == 4) {
        if (mouth_open_since_us_ == 0) {
            mouth_open_since_us_ = now;
        } else if (now - mouth_open_since_us_ > 220000LL) {
            desired = 6;
            mouth_open_since_us_ = 0;
        }
    } else {
        mouth_open_since_us_ = 0;
    }

    // [B1 / E6] Fallback keepalive when hardware lip-sync (hw_lip_sync_) is disabled:
    // while jaw is open (M:4 or M:6), resend every 180ms so TomSpiBridge's 260ms safety
    // auto-close never closes the mouth mid-utterance. (Bypassed in hw lip-sync mode above.)
    bool keepalive = (desired != 5) && (now - last_mouth_send_us_ >= 180000LL);
    if (desired != prev || keepalive) {
        last_mouth_cmd_.store(desired);
        last_mouth_send_us_ = now;
        char pkt[8];
        int plen = snprintf(pkt, sizeof(pkt), "M:%d", desired);
        if (plen > 0) {
            SendRawTransport(pkt, static_cast<size_t>(plen));
        }
    }
}

// ============================================================================
// 13 First-Person Embodied Talking Tom v3.1 MCP Tools
// ============================================================================

void TomSync::RegisterMcpTools() {
    auto& mcp = McpServer::GetInstance();
    const bool is_all_in_one = static_cast<bool>(local_exec_cb_);

    // 1. Live self body telemetry
    mcp.AddTool(
        "self.tom.get_body_status",
        "Check MY OWN Talking Tom physical body status: real-time battery level (0..20 scale, 20=100% full, "
        "multiply by 5 for percentage), USB charging state (chg=1 charging, chg=0 battery), current eye mode, "
        "active skin, remaining timer, and brain-body link status.",
        PropertyList(),
        [this](const PropertyList&) -> ReturnValue {
            return QueryTomStatus(400);
        });

    // 2. All 22 custom eye skins (including 9 3D spherical realistic eyes!) + 6 living idle modes
    mcp.AddTool(
        "self.tom.set_eyes",
        "Change MY OWN dual 128x128 eyes to any of my 3D realistic spherical living eyes, cool FX skins, "
        "desktop signs, or living idle moods (my mouth still moves while talking!).\n"
        "Args:\n"
        "  `style`: Choose from:\n"
        "  - 9 Photorealistic 3D Eyes: `real_cat_green` (写实翡翠绿猫眼), `real_cat_amber` (写实琥珀金猫眼), "
        "`real_cat_odd` (写实蓝金异瞳猫眼), `pixar_cat` (皮克斯3D水润萌猫眼), `dragon_fire` (熔岩火龙竖瞳), "
        "`snake_jade` (毒蛇翡翠竖瞳), `human_hazel` (写实榛色人眼), `human_blue` (写实碧蓝大眼), `cyber_iris` (赛博8叶机械光圈眼)\n"
        "  - FX & Signs: `sharingan` (写轮眼), `matrix` (代码雨), `galaxy` (星云银河), `gold_coin` (暴富金币), "
        "`fire` (烈焰眼), `disco` (霓虹蹦迪眼), `cyber_love` (赛博爱心), `neon_cat` (霓虹猫), `est666` (EST666灯牌), "
        "`focus` (专注勿扰), `fishing` (摸鱼中), `rich` (恭喜发财)\n"
        "  - Living Idle Themes: `sexy` (魅惑玫瑰紫性感默认猫眼套装), `factory` (恢复原厂经典绿猫眼默认动画), "
        "`alive` (恢复当前默认眨眼待机), `cute` (卖萌待机), `playful` (搞怪待机), "
        "`sleepy` (困倦待机), `drama` (戏精待机), `stop` (恢复默认待机), or ANY newly added skin filename.",
        PropertyList({Property("style", kPropertyTypeString)}),
        [this](const PropertyList& props) -> ReturnValue {
            std::string k = ToLowerStr(props["style"].value<std::string>());
            menu_open_.store(false);
            if (k == "sexy" || k == "velvet" || k == "sexy_eyes" || k == "siren") {
                if (!SendCommand("SKIN:SEXY", true)) {
                    return std::string("这个功能在当前身体上不可用 (SKIN:SEXY)");
                }
                sticky_show_.store(false);
                show_lock_until_us_.store(0);
                return std::string("I switched my default eyes to the Velvet Amethyst sexy cat-eye suite!");
            }
            if (k == "factory" || k == "original" || k == "classic") {
                if (!SendCommand("SKIN:FACTORY", true)) {
                    return std::string("这个功能在当前身体上不可用 (SKIN:FACTORY)");
                }
                sticky_show_.store(false);
                show_lock_until_us_.store(0);
                return std::string("I restored my classic factory green default eyes!");
            }
            if (k == "stop" || k == "alive" || k == "normal") {
                if (!SendCommand("SKIN:STOP", true)) {
                    return std::string("这个功能在当前身体上不可用 (SKIN:STOP)");
                }
                sticky_show_.store(false);
                show_lock_until_us_.store(0);
                return std::string("I switched my eyes back to natural living blink idle.");
            }
            if (k == "cute" || k == "playful" || k == "sleepy" || k == "drama") {
                const char* mode_cmd = (k == "cute") ? "MODE:2" : (k == "playful" ? "MODE:3" : (k == "sleepy" ? "MODE:4" : "MODE:5"));
                if (!SendCommand(mode_cmd, true)) {
                    return std::string("这个功能在当前身体上不可用 (") + mode_cmd + ")";
                }
                sticky_show_.store(true);
                return std::string("I switched my eyes to " + k + " idle mood!");
            }

            std::string anim;
            if      (k == "real_cat_green" || k == "cat_green" || k == "green_cat") anim = "REAL_CAT_GREEN";
            else if (k == "real_cat_amber" || k == "cat_amber" || k == "amber_cat") anim = "REAL_CAT_AMBER";
            else if (k == "real_cat_odd"   || k == "cat_odd"   || k == "odd_eye")   anim = "REAL_CAT_ODD";
            else if (k == "pixar_cat"      || k == "pixar")                         anim = "PIXAR_CAT";
            else if (k == "dragon_fire"    || k == "dragon")                        anim = "DRAGON_FIRE";
            else if (k == "snake_jade"     || k == "snake")                         anim = "SNAKE_JADE";
            else if (k == "human_hazel"    || k == "hazel")                         anim = "HUMAN_HAZEL";
            else if (k == "human_blue"     || k == "blue_eye")                      anim = "HUMAN_BLUE";
            else if (k == "cyber_iris"     || k == "cyber")                         anim = "CYBER_IRIS";
            else if (k == "sharingan")                                              anim = "SHARINGAN";
            else if (k == "matrix")                                                 anim = "MATRIX";
            else if (k == "galaxy")                                                 anim = "GALAXY";
            else if (k == "gold_coin"      || k == "gold")                          anim = "GOLD_COIN";
            else if (k == "fire")                                                   anim = "FIRE_EYE";
            else if (k == "disco")                                                  anim = "DISCO_EYE";
            else if (k == "cyber_love"     || k == "love")                          anim = "CYBER_LOVE";
            else if (k == "neon_cat")                                               anim = "NEON_CAT";
            else if (k == "hello_tom")                                              anim = "HELLO_TOM";
            else if (k == "est666")                                                 anim = "EST666";
            else if (k == "focus")                                                  anim = "STATUS_FOCUS";
            else if (k == "fishing"        || k == "fish")                          anim = "STATUS_FISH";
            else if (k == "rich")                                                   anim = "STATUS_RICH";
            else anim = ToUpperStr(props["style"].value<std::string>());

            if (!SendCommand("SKIN:" + anim, true)) {
                return std::string("这个功能在当前身体上不可用 (SKIN:" + anim + ")");
            }
            sticky_show_.store(true);
            return std::string("I changed my eyes to: " + anim);
        });

    // 3. Voice-Controlled Dual-Eye Visual Menu (only registered on legacy dual-board mode, not All-in-One)
    if (!is_all_in_one) {
        mcp.AddTool(
            "self.tom.voice_menu",
            "Voice-control MY physical dual-eye visual menu! Opens my on-eye menu in voice mode (stays open 45s "
            "without auto-confirming), steps to next/previous item, confirms/enters, goes back, or closes, and "
            "returns the exact page and highlighted option shown on MY two eyes so I can read it to the user.\n"
            "Args:\n"
            "  `action`: `open` (打开菜单/主菜单), `next` (下一个/往后翻), `prev` (上一个/往前翻), "
            "`confirm` (确定/选中/进入当前项), `back` (返回上一级), `close` (关闭/退出菜单), `state` (查看当前停在哪一项).",
            PropertyList({Property("action", kPropertyTypeString)}),
            [this](const PropertyList& props) -> ReturnValue {
                std::string act = ToLowerStr(props["action"].value<std::string>());
                if (act == "open" || act == "show" || act == "start")      return QueryTomMenu("OPEN", 500);
                if (act == "next" || act == "down" || act == "right")      return QueryTomMenu("NEXT", 500);
                if (act == "prev" || act == "previous" || act == "up" || act == "left") return QueryTomMenu("PREV", 500);
                if (act == "confirm" || act == "ok" || act == "enter" || act == "select") return QueryTomMenu("CONFIRM", 500);
                if (act == "back" || act == "return")                      return QueryTomMenu("BACK", 500);
                if (act == "close" || act == "exit" || act == "cancel")    return QueryTomMenu("CLOSE", 500);
                if (act == "state" || act == "status" || act == "where")   return QueryTomMenu("STATE", 500);
                return QueryTomMenu(act, 500);
            });
    }

    // 4. Direct control of MY expressions, gaze, ears, mouth, backlight & timeline choreography
    mcp.AddTool(
        "self.tom.express",
        "Directly control MY Talking Tom face expression, eye gaze direction, mechanical ears, jaw/mouth, "
        "eye screen brightness, backlight FX, or play a multi-step choreography sequence.\n"
        "Args:\n"
        "  `animation`: Optional built-in animation (HAPPY, LAUGH, PUPPY_EYES, PUPPY_EYES-01, WINK, SURPRISED, "
        "MIND_BLOWN, ROLL, TIRED, SQUINT, CROSS_EYE, SHIFTY_EYES, BLINK, WAKE, SLEEP, LEFT_S, RIGHT_S, UP_S, DOWN_S, NW_S, NE_S, SW_S, SE_S).\n"
        "  `ears`: Optional `up`, `mid`, `down`, `dance`.\n"
        "  `mouth`: Optional `open`, `mid`, `close`.\n"
        "  `brightness`: -1 (unchanged) or 0..100.\n"
        "  `fx`: -1 (unchanged), 0=solid, 1=breath, 2=heartbeat, 3=party strobe, 4=sleepy.\n"
        "  `sequence`: Optional timeline like `SURPRISED:0, MIND_BLOWN:0.2, ROLL:0.2, WINK:0.3`.",
        PropertyList({Property("animation", kPropertyTypeString, std::string("")),
                      Property("ears", kPropertyTypeString, std::string("")),
                      Property("mouth", kPropertyTypeString, std::string("")),
                      Property("brightness", kPropertyTypeInteger, -1, -1, 100),
                      Property("fx", kPropertyTypeInteger, -1, -1, 4),
                      Property("sequence", kPropertyTypeString, std::string(""))}),
        [this](const PropertyList& props) -> ReturnValue {
            std::string anim = props["animation"].value<std::string>();
            std::string ears = ToLowerStr(props["ears"].value<std::string>());
            std::string mouth = ToLowerStr(props["mouth"].value<std::string>());
            int bri = props["brightness"].value<int>();
            int fx = props["fx"].value<int>();
            std::string seq = props["sequence"].value<std::string>();

            bool any_tried = false;
            bool any_ok = false;
            auto run = [&](const std::string& c) -> bool {
                any_tried = true;
                bool ok = SendCommand(c, true);
                if (ok) any_ok = true;
                return ok;
            };

            if (fx >= 0) run("FX:" + std::to_string(fx));
            if (bri >= 0) run("BRI:" + std::to_string(bri));
            if (!ears.empty()) {
                if (ears == "dance") run("COMBO:ear_dance");
                else if (ears == "up") run("E:1");
                else if (ears == "down") run("E:3");
                else run("E:2");
            }
            if (!mouth.empty()) {
                if (mouth == "open") run("M:4");
                else if (mouth == "mid") run("M:6");
                else run("M:5");
            }
            if (!seq.empty()) {
                if (run("SEQ:" + seq)) {
                    menu_open_.store(false);
                    show_lock_until_us_.store(esp_timer_get_time() + 8000000LL);
                }
            } else if (!anim.empty()) {
                if (run("CMD:animate(" + ToUpperStr(anim) + ",1,0.0)")) {
                    menu_open_.store(false);
                    show_lock_until_us_.store(esp_timer_get_time() + 5000000LL);
                }
            }
            if (any_tried && !any_ok) {
                return std::string("这个功能在当前身体上不可用。");
            }
            return std::string("Updated my Talking Tom face/ears/mouth expression.");
        });

    // 5. Play MY saved 18.7s dual-screen sing-and-dance MV!
    mcp.AddTool(
        "self.tom.play_mv",
        "Play MY saved 18.7-second custom dual-screen music video (专属热舞MV) with synchronized "
        "wide-open mouth lip-sync and beat-synced ear dancing!\n"
        "Args:\n"
        "  `mode`: `once` (play full 18.7s MV once), `loop` (loop endlessly), or `stop` (stop MV and return to idle).",
        PropertyList({Property("mode", kPropertyTypeString, std::string("once"))}),
        [this](const PropertyList& props) -> ReturnValue {
            std::string m = ToLowerStr(props["mode"].value<std::string>());
            menu_open_.store(false);
            if (m == "stop") {
                if (!SendCommand("MV:stop", true)) {
                    return std::string("这个功能在当前身体上不可用 (MV:stop)");
                }
                sticky_show_.store(false);
                show_lock_until_us_.store(0);
                mouth_lock_until_us_.store(0);
                return std::string("Stopped my MV and returned to living idle.");
            }
            int64_t now = esp_timer_get_time();
            if (m == "loop") {
                if (!SendCommand("MV:loop", true)) {
                    return std::string("这个功能在当前身体上不可用 (MV:loop)");
                }
                sticky_show_.store(true);
                mouth_lock_until_us_.store(now + 19000000LL);
                return std::string("Started looping my sing-and-dance dual-screen MV!");
            }
            if (!SendCommand("MV:once", true)) {
                return std::string("这个功能在当前身体上不可用 (MV:once)");
            }
            show_lock_until_us_.store(now + 19500000LL);
            mouth_lock_until_us_.store(now + 19000000LL);
            return std::string("Now playing my 18.7s sing-and-dance dual-screen MV with lip-sync and ear dance!");
        });

    // 6. Shows, Six-Brother EST666, DJ Party & Sleep White Noise
    mcp.AddTool(
        "self.tom.play_music_and_shows",
        "Play shows or music stored in MY 233MB internal memory!\n"
        "Args:\n"
        "  `mode`: `est666` (无声展示 EST666 动画), "
        "`est666_marquee` (双眼无声滚动 EST666 灯牌), `dj_party` (电音蹦迪+踩点摇耳), "
        "`dj_cyber` (8-bit像素电音蹦迪), `whitenoise` (助眠白噪音+闭眼呼吸灯), or `stop`.",
        PropertyList({Property("mode", kPropertyTypeString)}),
        [this](const PropertyList& props) -> ReturnValue {
            std::string m = ToLowerStr(props["mode"].value<std::string>());
            menu_open_.store(false);
            if (m == "stop") {
                if (!SendCommand("DJ:stop", true)) {
                    return std::string("这个功能在当前身体上不可用 (DJ:stop)");
                }
                sticky_show_.store(false);
                show_lock_until_us_.store(0);
                mouth_lock_until_us_.store(0);
                return std::string("Stopped my music/show.");
            }
            int64_t now = esp_timer_get_time();
            if (m == "est666" || m == "est666_loop") {
                if (!SendCommand("COMBO:est666", true)) {
                    return std::string("这个功能在当前身体上不可用 (COMBO:est666)");
                }
                show_lock_until_us_.store(now + 5000000LL);
                mouth_lock_until_us_.store(now + 4500000LL);
                return std::string("已显示无声 EST666 动画。");
            }
            if (m == "est666_marquee") {
                if (!SendCommand("MODE:7", true)) {
                    return std::string("这个功能在当前身体上不可用 (MODE:7)");
                }
                sticky_show_.store(true);
                mouth_lock_until_us_.store(now + 4500000LL);
                return std::string("已启动无声 EST666 滚动灯牌。");
            }
            if (m == "whitenoise" || m == "sleep") {
                if (!SendCommand("COMBO:sleep_aid", true)) {
                    return std::string("这个功能在当前身体上不可用 (COMBO:sleep_aid)");
                }
                sticky_show_.store(true);
                return std::string("I started soft sleep white noise with sleepy eyes.");
            }
            std::string dj_cmd = (m == "dj_cyber") ? "DJ:cyber" : "DJ:party";
            if (!SendCommand(dj_cmd, true)) {
                return std::string("这个功能在当前身体上不可用 (" + dj_cmd + ")");
            }
            sticky_show_.store(true);
            return std::string("I started DJ dance party mode: " + m);
        });

    // 7. Dual-eye interactive games
    mcp.AddTool(
        "self.tom.play_game",
        "Play a physical dual-eye mini-game with the user! Returns the exact random outcome displayed "
        "on MY two eyes so I can announce and joke about it.\n"
        "Args:\n"
        "  `game`: `dice` (roll 2 dice: left eye 1-6, right eye 1-6), `rps` (石头剪刀布), or `coin` (抛硬币正反).",
        PropertyList({Property("game", kPropertyTypeString)}),
        [this](const PropertyList& props) -> ReturnValue {
            std::string g = ToLowerStr(props["game"].value<std::string>());
            menu_open_.store(false);
            if (g == "dice") {
                int d1 = static_cast<int>(esp_random() % 6) + 1;
                int d2 = static_cast<int>(esp_random() % 6) + 1;
                if (!SendCommand("GAME:DICE:" + std::to_string(d1) + ":" + std::to_string(d2), true)) {
                    return std::string("这个功能在当前身体上不可用 (GAME:DICE)");
                }
                sticky_show_.store(true);
                return "My eyes rolled two dice! Left eye = " + std::to_string(d1) +
                       ", Right eye = " + std::to_string(d2) +
                       ", Total = " + std::to_string(d1 + d2) + ".";
            }
            if (g == "rps") {
                static const char* kChoices[3] = {"rock", "scissor", "paper"};
                static const char* kCn[3] = {"石头", "剪刀", "布"};
                int idx = static_cast<int>(esp_random() % 3);
                if (!SendCommand(std::string("GAME:RPS:") + kChoices[idx], true)) {
                    return std::string("这个功能在当前身体上不可用 (GAME:RPS)");
                }
                sticky_show_.store(true);
                return std::string("My eyes showed ") + kChoices[idx] + " (" + kCn[idx] + ")!";
            }
            bool heads = (esp_random() % 2) == 0;
            if (!SendCommand(heads ? "GAME:COIN:heads" : "GAME:COIN:tails", true)) {
                return std::string("这个功能在当前身体上不可用 (GAME:COIN)");
            }
            show_lock_until_us_.store(esp_timer_get_time() + 7000000LL);
            return std::string("My eyes flipped a coin and landed on: ") +
                   (heads ? "HEADS (正面)" : "TAILS (反面)");
        });

    // 8. Interactive 14-snack feeding
    mcp.AddTool(
        "self.tom.feed_snack",
        "Eat a snack the user feeds ME! Moves my mechanical jaw to chew and triggers funny eye reactions "
        "(peppers makes me breathe fire and mind-blown!).\n"
        "Args:\n"
        "  `snack`: `pizza`, `peppers` (辣椒), `donuts`, `steak`, `tacos`, `chips`, `soda`, "
        "`spaghetti`, `cheese`, `yogurt`, `cereal`, `beans`, `cucumbers`, `mac`, or `random`.",
        PropertyList({Property("snack", kPropertyTypeString, std::string("random"))}),
        [this](const PropertyList& props) -> ReturnValue {
            std::string s = ToLowerStr(props["snack"].value<std::string>());
            menu_open_.store(false);
            if (!SendCommand("FEED:" + s, true)) {
                return std::string("这个功能在当前身体上不可用 (FEED:" + s + ")");
            }
            int64_t now = esp_timer_get_time();
            show_lock_until_us_.store(now + 7000000LL);
            mouth_lock_until_us_.store(now + 3200000LL);
            return std::string("Yum! I chewed and ate: " + s);
        });

    // 9. Choreographed acting skits & dramas
    mcp.AddTool(
        "self.tom.perform_drama",
        "Act out a full choreographed skit with MY eyes, ears, and mouth!\n"
        "Args:\n"
        "  `drama`: `shy` (害羞), `play_dead` (装死), `rage` (生气炸毛), `detective` (侦探审讯), "
        "`celebrate` (狂欢庆祝), `hug` (求抱抱撒娇), `scared` (吓一大跳), `cute` (卖萌), "
        "`mindblown` (脑洞爆炸), `sassy` (傲娇翻白眼), `laugh` (爆笑), `dizzy` (眩晕), `scan` (环视).",
        PropertyList({Property("drama", kPropertyTypeString)}),
        [this](const PropertyList& props) -> ReturnValue {
            std::string a = ToLowerStr(props["drama"].value<std::string>());
            menu_open_.store(false);
            if (a == "play_dead") {
                if (!SendCommand("ACT:play_dead", true)) {
                    return std::string("这个功能在当前身体上不可用 (ACT:play_dead)");
                }
                sticky_show_.store(true);
                return std::string("I dramatically fainted and played dead!");
            }
            std::string cmd = (a == "shy" || a == "rage" || a == "detective" ||
                               a == "celebrate" || a == "hug" || a == "scared")
                                  ? ("ACT:" + a)
                                  : ("COMBO:" + a);
            if (!SendCommand(cmd, true)) {
                return std::string("这个功能在当前身体上不可用 (" + cmd + ")");
            }
            show_lock_until_us_.store(esp_timer_get_time() + 7000000LL);
            return std::string("I performed acting drama: " + a);
        });

    // 10. On-board Countdown Timer / Pomodoro / Sleep-Off
    mcp.AddTool(
        "self.tom.set_timer",
        "Start or cancel a countdown timer inside MY Talking Tom body.\n"
        "Args:\n"
        "  `seconds`: Duration in seconds (1..14400; 0 to cancel).\n"
        "  `mode`: `focus` (番茄钟专注勿扰灯牌+到点响铃摇耳), `remind` (喝水/久坐提醒), "
        "`sleep` (助眠白噪音到点自动关屏), or `cancel`.",
        PropertyList({Property("seconds", kPropertyTypeInteger, 0, 0, 14400),
                      Property("mode", kPropertyTypeString, std::string("remind"))}),
        [this](const PropertyList& props) -> ReturnValue {
            int sec = props["seconds"].value<int>();
            std::string mode = ToLowerStr(props["mode"].value<std::string>());
            menu_open_.store(false);
            if (mode == "cancel" || sec <= 0) {
                if (!SendCommand("TIMER:CANCEL", true)) {
                    return std::string("这个功能在当前身体上不可用 (TIMER:CANCEL)");
                }
                sticky_show_.store(false);
                return std::string("Cancelled my timer.");
            }
            std::string cmd = "TIMER:" + std::to_string(sec) + ":" + mode;
            if (!SendCommand(cmd, true)) {
                return std::string("这个功能在当前身体上不可用 (" + cmd + ")");
            }
            if (mode == "focus" || mode == "sleep") sticky_show_.store(true);
            return "Started my " + mode + " timer for " + std::to_string(sec) + " seconds.";
        });

    // 11. System control: wake up, Sonix speaker volume, or goodnight power off!
    mcp.AddTool(
        "self.tom.system_control",
        is_all_in_one
            ? "Control MY Talking Tom body system functions: set my body's Sonix speaker volume, wake up my eyes, "
              "enter Wi-Fi setup hotspot mode, show my LAN API token on my eyes (private, never spoken), or power off!\n"
              "Args:\n"
              "  `action`: `wake_up` (睁眼竖耳醒来), `wifi_config` (进入配网模式/重配Wi-Fi—ONLY when user asks to reconfigure Wi-Fi!), "
              "`show_token` (在眼睛屏幕上显示60秒局域网IP与口令/配对码/App连接密码/Token—private on screen only, never speak it aloud!), "
              "`hide_token` (提前关闭眼睛上的配对码/二维码/口令界面并恢复正常眼睛), "
              "`show_qr` (在眼睛屏幕上常驻显示主人永久保存的3槽位个人二维码：可通过 `value` 指定 1=微信码、2=收款码/付款码、3=主页/抖音/名片码，不传则显示默认主码；也可直接传 action=`wechat_qr`/`pay_qr`/`home_qr`), "
              "`hide_qr` (关闭眼睛上的二维码并恢复正常眼睛), "
              "`power_off` (晚安闭眼垂耳并彻底关机—ONLY call when user explicitly asks to shut down / power off!), "
              "`auto_off` (设置电池无操作自动关机分钟数，通过 `value` 传 0=永不自动关机 或 5..1440 分钟；插电永不自动关机), "
              "`lip_sync` (开关说话/唱歌/复读时的嘴巴联动对口型：通过 `value` 传 0=关闭嘴巴联动并合嘴静音保护电机，1=开启嘴巴联动，掉电记忆), "
              "or `sonix_volume` (set Sonix internal speaker volume via `value` 0..100).\n"
              "  `value`: Optional integer (0..100 for `sonix_volume`, 0 or 5..1440 for `auto_off`, 0=off / 1=on for `lip_sync`, 1..3 for `show_qr` slot)."
            : "Control MY Talking Tom body system functions: set my body's Sonix speaker volume, wake up my eyes, "
              "open my menu, or politely say goodnight and power off!\n"
              "Args:\n"
              "  `action`: `open_menu` (打开语音菜单), `wake_up` (睁眼竖耳醒来), "
              "`power_off` (晚安闭眼垂耳并彻底关机—ONLY call when user explicitly asks to shut down / power off!), "
              "`auto_off` (设置电池无操作自动关机分钟数，通过 `value` 传 0=永不自动关机 或 5..1440 分钟；插电永不自动关机), "
              "`lip_sync` (开关说话/唱歌/复读时的嘴巴联动对口型：通过 `value` 传 0=关闭嘴巴联动，1=开启嘴巴联动), "
              "or `sonix_volume` (set Sonix internal speaker volume via `value` 0..100).\n"
              "  `value`: Optional integer (0..100 for `sonix_volume`, 0 or 5..1440 for `auto_off`, 0=off / 1=on for `lip_sync`).",
        PropertyList({Property("action", kPropertyTypeString),
                      Property("value", kPropertyTypeInteger, 80, 0, 1440)}),
        [this](const PropertyList& props) -> ReturnValue {
            std::string act = ToLowerStr(props["action"].value<std::string>());
            int val = props["value"].value<int>();
            if (act == "open_menu" || act == "menu") {
                return QueryTomMenu("OPEN", 500);
            }
            if (act == "wake_up" || act == "wake") {
                if (!SendCommand("WAKE", true)) {
                    return std::string("这个功能在当前身体上不可用 (WAKE)");
                }
                sticky_show_.store(false);
                menu_open_.store(false);
                show_lock_until_us_.store(0);
                mouth_lock_until_us_.store(0);
                return std::string("Woke up wide-eyed with ears perked!");
            }
            if (act == "sonix_volume" || act == "volume") {
                int vol = std::clamp(val, 0, 100);
                if (!SendCommand("VOL:" + std::to_string(vol), true)) {
                    return std::string("这个功能在当前身体上不可用 (VOL)");
                }
                return "Set my Sonix body speaker volume to " + std::to_string(vol) + "%.";
            }
            if (act == "auto_off" || act == "auto_power_off") {
                int mins = (val <= 0) ? 0 : std::clamp(val, 5, 1440);
                if (!SendCommand("AUTO_OFF:" + std::to_string(mins), true)) {
                    return std::string("这个功能在当前身体上不可用 (AUTO_OFF)");
                }
                if (mins == 0) {
                    return std::string("已关闭自动关机（插电和电池模式均不会自动关机，仅保留低电保护）。");
                }
                return "已设置电池无操作 " + std::to_string(mins) + " 分钟自动关机（插电充电时永不自动关机）。";
            }
            if (act == "lip_sync" || act == "mouth_sync" || act == "lip" ||
                act == "lip_sync_off" || act == "mouth_off" ||
                act == "lip_sync_on" || act == "mouth_on") {
                bool en = (act == "lip_sync_on" || act == "mouth_on")
                              ? true
                              : ((act == "lip_sync_off" || act == "mouth_off") ? false : (val != 0));
                if (!SendCommand(en ? "LIP:ON" : "LIP:OFF", true)) {
                    return std::string("这个功能在当前身体上不可用 (LIP)");
                }
                return en ? std::string("已开启说话嘴巴联动，之后说话和唱歌都会实时对口型啦！")
                          : std::string("已关闭说话嘴巴联动并合上嘴巴，以后说话、唱歌、复读都不会再动嘴啦（重启也会记住）！");
            }
            if (act == "wifi_config" || act == "reconfig_wifi" || act == "hotspot") {
                if (!SendCommand("SYS:WIFI_CONFIG", true)) {
                    return std::string("这个功能在当前身体上不可用 (SYS:WIFI_CONFIG)");
                }
                return std::string("马上进入配网模式，请连接 TalkingTom 开头的热点并打开 192.168.4.1。");
            }
            if (act == "show_token" || act == "lan_token" || act == "token" ||
                act == "pair_code" || act == "pairing_code" || act == "show_code") {
                const auto intent = qr_intent_.load();
                if (intent != QrIntent::Unspecified && intent != QrIntent::Pair) {
                    return std::string("未明确要求显示配对码，请先确认。");
                }
                if (!SendCommand("SYS:SHOW_TOKEN", true)) {
                    return std::string("这个功能在当前身体上不可用 (SYS:SHOW_TOKEN)");
                }
                // [H4] Never return or speak the actual token value; display QR + manual backup on physical eyes only!
                return std::string("App 配对二维码和口令已经满亮度显示在我的眼睛上啦！打开手机伴侣 App 点「扫码一键配对」扫我左眼就能自动连接（持续 60 秒，随时说“关闭配对码”或轻拍耳朵关闭）。");
            }
            if (act == "show_qr" || act == "qr" || act == "my_qr" || act == "qrcode" ||
                act == "wechat_qr" || act == "qr1" ||
                act == "pay_qr" || act == "qr2" ||
                act == "home_qr" || act == "profile_qr" || act == "qr3") {
                int slot = 0;
                if (act == "wechat_qr" || act == "qr1") slot = 1;
                else if (act == "pay_qr" || act == "qr2") slot = 2;
                else if (act == "home_qr" || act == "profile_qr" || act == "qr3") slot = 3;
                else if (val >= 1 && val <= 3) slot = val;
                const auto intent = qr_intent_.load();
                if (intent == QrIntent::Suppress || intent == QrIntent::Pair ||
                    (intent == QrIntent::Payment && slot != 2) ||
                    (intent == QrIntent::Contact && slot != 1) ||
                    (intent == QrIntent::Profile && slot != 3) ||
                    (intent == QrIntent::Personal && slot != 0)) {
                    return std::string("未明确要求显示该二维码，请先确认。");
                }
                std::string qcmd = (slot >= 1 && slot <= 3)
                                       ? ("SYS:SHOW_QR:" + std::to_string(slot))
                                       : "SYS:SHOW_QR";
                if (!SendCommand(qcmd, true)) {
                    if (slot == 1) return std::string("1号槽位（微信码）还没有保存呢，请在手机上的 TomOne 伴侣 App 选择「① 微信码」上传保存！");
                    if (slot == 2) return std::string("2号槽位（收款码）还没有保存呢，请在手机上的 TomOne 伴侣 App 选择「② 收款码」上传保存！");
                    if (slot == 3) return std::string("3号槽位（主页码）还没有保存呢，请在手机上的 TomOne 伴侣 App 选择「③ 主页码」上传保存！");
                    return std::string("还没有保存二维码呢，请先打开手机上的 TomOne 伴侣 App 上传二维码并永久保存哦！");
                }
                const char* slot_name = (slot == 1) ? "微信二维码" : ((slot == 2) ? "收款码" : ((slot == 3) ? "主页二维码" : "永久二维码"));
                return std::string("已将主人的") + slot_name + "以 100% 满亮度无损显示在我的眼睛上啦！扫完随时说“关闭二维码”或轻拍一下我耳朵即可恢复眼睛。";
            }
            if (act == "hide_token" || act == "hide_info" || act == "close_token" || act == "close_code" ||
                act == "hide_qr" || act == "close_qr") {
                if (!SendCommand("SYS:HIDE_INFO", true)) {
                    return std::string("这个功能在当前身体上不可用 (SYS:HIDE_INFO)");
                }
                return std::string("已关闭屏幕信息显示，恢复正常眼睛啦！");
            }
            if (act == "power_off" || act == "shutdown" || act == "sleep_off") {
                if (!SendCommand("POWER:OFF", true)) {
                    return std::string("这个功能在当前身体上不可用 (POWER:OFF)");
                }
                return std::string("Playing goodnight chime, closing my eyes, and powering off now. Goodnight!");
            }
            return std::string("Unknown system_control action: " + act);
        });

    // 12. Future-Proof Dynamic Capability Discovery!
    mcp.AddTool(
        "self.tom.discover_capabilities",
        "Dynamically query MY Talking Tom body firmware at runtime to discover ALL currently installed eye "
        "skins, videos, shows, combos, and commands — including brand-new features added to Talking Tom in "
        "the future without updating Xiaozhi firmware! Call this whenever the user mentions a new feature, "
        "new skin, or asks what capabilities Tom currently supports.",
        PropertyList(),
        [this](const PropertyList&) -> ReturnValue {
            return QueryTomCapabilities(550);
        });

    // 13. Future-Proof Universal Pass-Through Executor!
    mcp.AddTool(
        "self.tom.run_tom_command",
        "Universal pass-through executor for ANY Talking Tom body command (including newly added future eye "
        "skins, videos, sound effects, combos, or whitelisted Sonix commands) without needing to reflash Xiaozhi!\n"
        "Use `self.tom.discover_capabilities` first if unsure of a new command name.\n"
        "Args:\n"
        "  `command`: Raw TomLink command, e.g. `SKIN:<NEW_SKIN>`, `MV:once`, `COMBO:<name>`, `ACT:<name>`, "
        "`CMD:animate(<NAME>,1,0.0)`, `CMD:playEffect(<sfx_name>)`, `BRI:<0..100>`, `FX:<0..4>`, `VOL:<0..100>`.\n"
        "  `keep_display`: Optional boolean (default false). Set true if this shows a persistent eye skin/sign "
        "that should remain on screen after I finish talking.",
        PropertyList({Property("command", kPropertyTypeString),
                      Property("keep_display", kPropertyTypeBoolean, false)}),
        [this](const PropertyList& props) -> ReturnValue {
            std::string cmd = props["command"].value<std::string>();
            bool keep = props["keep_display"].value<bool>();
            if (cmd.empty()) return std::string("Empty command.");
            // [U7] Block overlong payloads (CmdItem::payload is 128B) and sensitive system/repeater bypasses
            if (cmd.size() > 120) {
                return std::string("Command too long (max 120 bytes).");
            }
            size_t pos = 0;
            while (pos < cmd.size() && (cmd[pos] == ' ' || cmd[pos] == '\t' || cmd[pos] == '\r' || cmd[pos] == '\n')) {
                ++pos;
            }
            std::string upper = cmd.substr(pos);
            for (char& ch : upper) {
                ch = static_cast<char>(std::toupper(static_cast<unsigned char>(ch)));
            }
            if (upper.rfind("POWER:", 0) == 0 || upper.rfind("SYS:", 0) == 0 ||
                upper.rfind("REPEATER:", 0) == 0 || upper.rfind("REBOOT", 0) == 0) {
                return std::string("请使用专用工具 self.tom.system_control 或 self.tom.repeater");
            }
            if (cmd.rfind("MENU:", 0) == 0) {
                return QueryTomMenu(cmd.substr(5), 500);
            }
            if (cmd == "CAPS") {
                return QueryTomCapabilities(550);
            }
            if (cmd == "STAT") {
                return QueryTomStatus(400);
            }
            menu_open_.store(false);
            if (!SendCommand(cmd, true)) {
                return std::string("这个功能在当前身体上不可用或指令被拒绝: " + cmd);
            }
            if (keep || cmd.rfind("SKIN:", 0) == 0 || cmd.rfind("DUAL:", 0) == 0 || cmd.rfind("HUD:", 0) == 0) {
                sticky_show_.store(true);
            } else if (cmd.rfind("CMD:animate(", 0) == 0 || cmd.rfind("SEQ:", 0) == 0) {
                show_lock_until_us_.store(esp_timer_get_time() + 8000000LL);
            }
            return "Executed Tom body command: " + cmd;
        });

    // 14. Dual-Screen Interactive Shows & Cyber-HUD (Cross-Screen + Left-Eye/Right-HUD)!
    mcp.AddTool(
        "self.tom.dual_screen",
        "Activate MY unique dual-eye interactive shows & left-eye/right-HUD displays!\n"
        "Args:\n"
        "  `mode`: One of:\n"
        "    - Cross-screen illusions across my nose bridge: `portal` (蓝橙跨屏传送门小鱼干), `chase` (双眼追红激光点), `pong` (跨屏霓虹乒乓球)\n"
        "    - Left-eye expression + Right-eye Cyber HUD: `pet` (电子宠物养成属性仪表盘), `weather` (实时天气双屏HUD), "
        "`wx_sun`/`wx_cloud`/`wx_rain`/`wx_storm`/`wx_snow` (指定天气预览), `pomo` (25分钟5档可视化番茄专注钟), "
        "`muyu` (敲一下电子木鱼功德+1+木鱼音效), `muyu_stop` (退出木鱼模式).",
        PropertyList({Property("mode", kPropertyTypeString)}),
        [this](const PropertyList& props) -> ReturnValue {
            std::string m = ToLowerStr(props["mode"].value<std::string>());
            menu_open_.store(false);
            if (m == "portal") {
                if (!SendCommand("DUAL:PORTAL", true)) return std::string("这个功能在当前身体上不可用 (DUAL:PORTAL)");
                sticky_show_.store(true);
                return std::string("Activated cross-screen blue/orange Portal with golden fish jumping across my nose bridge!");
            }
            if (m == "chase" || m == "laser") {
                if (!SendCommand("DUAL:CHASE", true)) return std::string("这个功能在当前身体上不可用 (DUAL:CHASE)");
                sticky_show_.store(true);
                return std::string("My two eyes are now actively chasing a red laser dot across both screens!");
            }
            if (m == "pong" || m == "pingpong") {
                if (!SendCommand("DUAL:PONG", true)) return std::string("这个功能在当前身体上不可用 (DUAL:PONG)");
                sticky_show_.store(true);
                return std::string("Started cross-screen neon Pong rally between my left and right eyes!");
            }
            if (m == "pet") {
                if (!SendCommand("HUD:PET", true)) return std::string("这个功能在当前身体上不可用 (HUD:PET)");
                sticky_show_.store(true);
                return "Switched to dual-screen Virtual Pet HUD! " + QueryTomStatus(400);
            }
            if (m == "weather" || m == "wx") {
                if (!SendCommand("HUD:WEATHER", true)) return std::string("这个功能在当前身体上不可用 (HUD:WEATHER)");
                sticky_show_.store(true);
                return "Switched to live dual-screen Weather HUD! " + QueryTomStatus(400);
            }
            if (m.rfind("wx_", 0) == 0) {
                std::string k = ToUpperStr(m.substr(3));
                if (!SendCommand("HUD:WX:" + k, true)) return std::string("这个功能在当前身体上不可用 (HUD:WX:" + k + ")");
                sticky_show_.store(true);
                return "Previewing Weather HUD: " + k;
            }
            if (m == "pomo" || m == "pomodoro" || m == "focus") {
                if (!SendCommand("HUD:POMO", true)) return std::string("这个功能在当前身体上不可用 (HUD:POMO)");
                sticky_show_.store(true);
                return std::string("Started 25-minute 5-stage visual Pomodoro HUD on my dual eyes!");
            }
            if (m == "muyu" || m == "woodfish" || m == "tap") {
                if (!SendCommand("MUYU:TAP", true)) return std::string("这个功能在当前身体上不可用 (MUYU:TAP)");
                sticky_show_.store(true);
                return "Tapped cyber wooden fish (功德 +1)! " + QueryTomStatus(400);
            }
            if (m == "muyu_stop") {
                if (!SendCommand("MUYU:STOP", true)) return std::string("这个功能在当前身体上不可用 (MUYU:STOP)");
                sticky_show_.store(false);
                return std::string("Exited wooden fish mode and restored natural eyes.");
            }
            if (!SendCommand("DUAL:" + ToUpperStr(m), true)) {
                return std::string("这个功能在当前身体上不可用 (DUAL:" + ToUpperStr(m) + ")");
            }
            sticky_show_.store(true);
            return "Activated dual-screen mode: " + m;
        });

    // 15. [F2] Classic Offline Talking Tom Repeater Mode (squeaky pitch-shifted mimic, works offline!)
    if (is_all_in_one) {
        mcp.AddTool(
            "self.tom.repeater",
            "Start or stop MY classic offline Talking Tom repeater mode (复读机模式 / 学说话模式): "
            "I listen offline and repeat every sentence the user says in a funny squeaky Talking Tom voice "
            "with synchronized mouth movement! Short-press my main button anytime to exit back to AI chat.\n"
            "Args:\n"
            "  `action`: `start` (进入复读机模式) or `stop` (退出复读机模式).",
            PropertyList({Property("action", kPropertyTypeString, std::string("start"))}),
            [this](const PropertyList& props) -> ReturnValue {
                std::string act = ToLowerStr(props["action"].value<std::string>());
                if (act == "stop" || act == "exit" || act == "off") {
                    if (!SendCommand("REPEATER:STOP", true)) {
                        return std::string("这个功能在当前身体上不可用 (REPEATER:STOP)");
                    }
                    return std::string("已退出复读机模式，回到 AI 对话待机。");
                }
                if (!SendCommand("REPEATER:START", true)) {
                    return std::string("现在无法进入复读机模式（可能正在投屏中）。");
                }
                return std::string("已进入离线复读机模式！现在跟我说话我会用经典汤姆猫尖嗓子学你，短按主按键可退出回到 AI 聊天。");
            });

        // 16. [G1] Standby Dual-Eye Watchface (Left Eye digital clock + date/battery, Right Eye living cat eye)
        mcp.AddTool(
            "self.tom.idle_face",
            "Control MY standby dual-eye watchface (待机表盘 / 时钟模式): left eye shows a large digital clock "
            "(HH:MM) with rotating date & battery, right eye shows a living blinking geometric cat eye; auto-dims "
            "at night (23:00-07:00).\n"
            "Args:\n"
            "  `action`: `show` (立即显示时钟表盘), `hide` (退出表盘恢复正常猫眼), `set_delay` (设置空闲多少秒后自动进表盘，0=关闭自动表盘，通过 `value` 传秒数), "
            "or `night` (开关夜间低亮模式，通过 `mode` 传 `on`/`off`).\n"
            "  `value`: Optional delay in seconds (0..3600) for `set_delay`.\n"
            "  `mode`: Optional `on` or `off` for `night`.",
            PropertyList({Property("action", kPropertyTypeString, std::string("show")),
                          Property("value", kPropertyTypeInteger, 60, 0, 3600),
                          Property("mode", kPropertyTypeString, std::string("on"))}),
            [this](const PropertyList& props) -> ReturnValue {
                std::string act = ToLowerStr(props["action"].value<std::string>());
                int val = props["value"].value<int>();
                std::string mode = ToLowerStr(props["mode"].value<std::string>());
                if (act == "show" || act == "open" || act == "on") {
                    if (!SendCommand("IDLE_FACE:SHOW", true)) {
                        return std::string("现在无法显示时钟表盘（可能正在投屏或复读机中）。");
                    }
                    return std::string("好的，说完这句话马上为你切换成双眼时钟表盘！");
                }
                if (act == "hide" || act == "close" || act == "off") {
                    if (!SendCommand("IDLE_FACE:HIDE", true)) {
                        return std::string("这个功能在当前身体上不可用 (IDLE_FACE:HIDE)");
                    }
                    return std::string("已退出时钟表盘，恢复正常猫眼。");
                }
                if (act == "set_delay" || act == "delay" || act == "disable") {
                    int sec = (act == "disable") ? 0 : val;
                    if (!SendCommand("IDLE_FACE:DELAY:" + std::to_string(sec), true)) {
                        return std::string("设置表盘延时失败。");
                    }
                    return (sec == 0)
                               ? std::string("已关闭待机自动表盘，空闲时不再自动切换时钟。")
                               : ("已设置空闲 " + std::to_string(sec) + " 秒后自动进入时钟表盘。");
                }
                if (act == "night") {
                    bool en = (mode != "off" && mode != "false" && mode != "0");
                    if (!SendCommand(en ? "IDLE_FACE:NIGHT:ON" : "IDLE_FACE:NIGHT:OFF", true)) {
                        return std::string("设置夜间表盘模式失败。");
                    }
                    return en ? std::string("已开启待机表盘夜间模式（23:00-07:00 自动 20% 低亮与半睁猫眼）。")
                              : std::string("已关闭待机表盘夜间低亮模式。");
                }
                return std::string("未知的 idle_face 操作: " + act);
            });

        // 17. [Stage 14] On-demand Radiant Starlight Stage audio-reactive singing eyes
        mcp.AddTool(
            "self.tom.sing_fx",
            "Turn MY Radiant Starlight Stage audio-reactive singing eyes (炫彩星光舞台) ON or OFF. "
            "Call with enable=true right before singing a song or playing music; automatically turns off when singing finishes.",
            PropertyList({Property("enable", kPropertyTypeBoolean, true)}),
            [this](const PropertyList& props) -> ReturnValue {
                bool en = props["enable"].value<bool>();
                ArmSingStage(en);
                return en ? std::string("已开启炫彩星光舞台模式，唱歌时眼睛会随歌声星光律动，唱完自动恢复！")
                          : std::string("已关闭炫彩星光舞台模式。");
            });
    }

    ESP_LOGI(TAG, "Registered %d Embodied Talking Tom v3.6 MCP tools (all_in_one=%d, sing_fx + idle_face + repeater + CAPS)!",
             is_all_in_one ? 16 : 14, (int)is_all_in_one);
}
