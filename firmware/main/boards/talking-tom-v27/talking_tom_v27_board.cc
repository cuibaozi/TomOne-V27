#include "wifi_board.h"
#include "application.h"
#include "assets.h"
#include "button.h"
#include "boot_guard.h"
#include "config.h"
#include "display/display.h"
#include "settings.h"
#include "tom_idle_face.h"
#include "tom_repeater.h"
#include "tom_spi_audio_codec.h"
#include "tom_spi_bridge.h"
#include "tom_sync.h"

#include <esp_event.h>
#include <esp_heap_caps.h>
#include <esp_http_server.h>
#include <esp_log.h>
#include <esp_netif.h>
#include <esp_ota_ops.h>
#include <esp_partition.h>
#include <esp_random.h>
#include <esp_system.h>
#include <esp_wifi.h>
#include <lwip/sockets.h>
#include <nvs.h>
#include <ssid_manager.h>
#include <wifi_manager.h>

#include <algorithm>
#include <atomic>
#include <cctype>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>

#define TAG "TalkingTomV27"

namespace {

static httpd_handle_t s_ota_httpd = nullptr;
static TaskHandle_t s_cast_task = nullptr;
static std::atomic<bool> s_cast_active{false};
static std::atomic<bool> s_cast_abort{false};
static std::atomic<bool> s_manual_lcd_hold{false};
static std::atomic<bool> s_ota_active{false};
static std::atomic<bool> s_powering_off{false};
static std::atomic<bool> s_chat_stopping{false};
static std::atomic<bool> s_upload_turbo{false};
static std::atomic<int64_t> s_upload_turbo_until_us{0};
static char s_sta_ip[32] = {0};
static char s_api_token[32] = {0};

// [v1.8.13.16] 3-slot persistent user-uploaded QR codes in NVS ("tom_cfg")
// Slot 1 (idx 0): WeChat/Main (qr_data/qr_lbl/qr_both — backward-compatible with v1.8.13.15)
// Slot 2 (idx 1): Pay/Alipay  (qr2_data/qr2_lbl/qr2_both)
// Slot 3 (idx 2): Profile/Bio (qr3_data/qr3_lbl/qr3_both)
static constexpr int kUserQrSlots = 3;
struct UserQrSlot {
    std::string data;
    std::string label;
    bool both = false;
};
static const char* const kQrDefaultLabels[kUserQrSlots] = { "WECHAT", "PAY ME", "FOLLOW" };
static const char* const kQrDataKeys[kUserQrSlots]      = { "qr_data", "qr2_data", "qr3_data" };
static const char* const kQrLblKeys[kUserQrSlots]       = { "qr_lbl",  "qr2_lbl",  "qr3_lbl"  };
static const char* const kQrBothKeys[kUserQrSlots]      = { "qr_both", "qr2_both", "qr3_both" };
static std::mutex s_user_qr_mutex;
static UserQrSlot s_user_qr[kUserQrSlots] = {
    { "", "WECHAT", false },
    { "", "PAY ME", false },
    { "", "FOLLOW", false }
};

static void InitUserQrFromNvs() {
    nvs_handle_t h = 0;
    if (nvs_open("tom_cfg", NVS_READONLY, &h) != ESP_OK) return;
    int loaded_cnt = 0;
    for (int i = 0; i < kUserQrSlots; ++i) {
        char data_buf[224] = {0};
        size_t dlen = sizeof(data_buf);
        std::string d;
        if (nvs_get_str(h, kQrDataKeys[i], data_buf, &dlen) == ESP_OK) {
            d = data_buf;
        }
        char lbl_buf[32] = {0};
        size_t llen = sizeof(lbl_buf);
        std::string l = kQrDefaultLabels[i];
        if (nvs_get_str(h, kQrLblKeys[i], lbl_buf, &llen) == ESP_OK && lbl_buf[0] != '\0') {
            l = lbl_buf;
        }
        uint8_t both = 0;
        bool b = false;
        if (nvs_get_u8(h, kQrBothKeys[i], &both) == ESP_OK) {
            b = (both != 0);
        }
        {
            std::lock_guard<std::mutex> lk(s_user_qr_mutex);
            s_user_qr[i].data = d;
            s_user_qr[i].label = l;
            s_user_qr[i].both = b;
        }
        if (!d.empty()) {
            ++loaded_cnt;
            ESP_LOGI(TAG, "Loaded User QR slot #%d from NVS (%uB, label=%s, both=%d)",
                     i + 1, (unsigned)d.size(), l.c_str(), b ? 1 : 0);
        }
    }
    nvs_close(h);
    if (loaded_cnt > 0) {
        ESP_LOGI(TAG, "Total %d persistent User QR slot(s) ready", loaded_cnt);
    }
}

static bool SaveUserQrToNvs(int slot_idx, const std::string& data, const std::string& label, bool both) {
    if (slot_idx < 0 || slot_idx >= kUserQrSlots) return false;
    nvs_handle_t h = 0;
    if (nvs_open("tom_cfg", NVS_READWRITE, &h) != ESP_OK) return false;
    std::string clean_lbl = label.empty() ? kQrDefaultLabels[slot_idx] : label.substr(0, 16);
    bool ok = true;
    if (data.empty()) {
        for (const char* key : {kQrDataKeys[slot_idx], kQrLblKeys[slot_idx], kQrBothKeys[slot_idx]}) {
            esp_err_t rc = nvs_erase_key(h, key);
            if (rc != ESP_OK && rc != ESP_ERR_NVS_NOT_FOUND) ok = false;
        }
    } else {
        ok = nvs_set_str(h, kQrDataKeys[slot_idx], data.c_str()) == ESP_OK &&
             nvs_set_str(h, kQrLblKeys[slot_idx], clean_lbl.c_str()) == ESP_OK &&
             nvs_set_u8(h, kQrBothKeys[slot_idx], both ? 1 : 0) == ESP_OK;
    }
    ok = nvs_commit(h) == ESP_OK && ok;
    nvs_close(h);
    if (!ok) return false;
    {
        std::lock_guard<std::mutex> lk(s_user_qr_mutex);
        s_user_qr[slot_idx].data = data;
        s_user_qr[slot_idx].label = clean_lbl;
        s_user_qr[slot_idx].both = both;
    }
    return true;
}

// [E5] Load or generate persistent 16-hex-char LAN auth token in NVS ("tom_auth" / "token")
static void InitLanAuthToken() {
    if (s_api_token[0] != '\0') return;
    nvs_handle_t h = 0;
    bool loaded = false;
    if (nvs_open("tom_auth", NVS_READWRITE, &h) == ESP_OK) {
        size_t len = sizeof(s_api_token);
        if (nvs_get_str(h, "token", s_api_token, &len) == ESP_OK && strlen(s_api_token) >= 8) {
            loaded = true;
        } else {
            uint32_t r1 = esp_random();
            uint32_t r2 = esp_random();
            snprintf(s_api_token, sizeof(s_api_token), "%08lx%08lx", (unsigned long)r1, (unsigned long)r2);
            nvs_set_str(h, "token", s_api_token);
            nvs_commit(h);
        }
        nvs_close(h);
    } else {
        snprintf(s_api_token, sizeof(s_api_token), "%08lx%08lx",
                 (unsigned long)esp_random(), (unsigned long)esp_random());
    }
    ESP_LOGI(TAG, "Local pairing code %s. Use the on-device pairing screen.",
             loaded ? "loaded" : "generated");
}

static bool ConstantTimeTokenEq(const char* candidate, size_t cand_len) {
    size_t expected_len = strlen(s_api_token);
    if (expected_len == 0 || cand_len != expected_len) return false;
    uint8_t diff = 0;
    for (size_t i = 0; i < expected_len; ++i) {
        diff |= static_cast<uint8_t>(candidate[i] ^ s_api_token[i]);
    }
    return diff == 0;
}

static bool CheckHttpAuth(httpd_req_t* req) {
    char tok[64] = {0};
    // 1) Preferred: X-Tom-Token HTTP header
    if (httpd_req_get_hdr_value_str(req, "X-Tom-Token", tok, sizeof(tok)) == ESP_OK) {
        if (ConstantTimeTokenEq(tok, strlen(tok))) return true;
    }
    // 2) Fallback: ?k=<token> query parameter
    char q[512] = {0};
    if (httpd_req_get_url_query_str(req, q, sizeof(q)) == ESP_OK) {
        memset(tok, 0, sizeof(tok));
        if (httpd_query_key_value(q, "k", tok, sizeof(tok)) == ESP_OK) {
            if (ConstantTimeTokenEq(tok, strlen(tok))) return true;
        }
    }
    ESP_LOGW(TAG, "HTTP 401 Unauthorized on %s", req->uri);
    httpd_resp_set_status(req, "401 Unauthorized");
    httpd_resp_set_type(req, "text/plain");
    httpd_resp_sendstr(req, "401 Unauthorized: missing or invalid token (use X-Tom-Token header or ?k=)");
    return false;
}

static void DelayedRestartTask(void*) {
    vTaskDelay(pdMS_TO_TICKS(1200));
    esp_restart();
}

static std::string UrlDecode(const std::string& in) {
    std::string out;
    out.reserve(in.size());
    for (size_t i = 0; i < in.size(); ++i) {
        if (in[i] == '%' && i + 2 < in.size() &&
            std::isxdigit(static_cast<unsigned char>(in[i + 1])) &&
            std::isxdigit(static_cast<unsigned char>(in[i + 2]))) {
            char hex[3] = {in[i + 1], in[i + 2], 0};
            out.push_back(static_cast<char>(strtol(hex, nullptr, 16)));
            i += 2;
        } else if (in[i] == '+') {
            out.push_back(' ');
        } else {
            out.push_back(in[i]);
        }
    }
    return out;
}

static bool RecvExact(int fd, uint8_t* dst, size_t len) {
    size_t got = 0;
    int timeouts = 0;
    while (got < len) {
        if (s_cast_abort.load()) return false;
        int r = lwip_recv(fd, dst + got, len - got, 0);
        if (r < 0) {
            if (errno == EAGAIN || errno == EWOULDBLOCK) {
                // [E3] Exit cleanly after 2 consecutive 5s recv timeouts (~10s) so dead clients
                // never trap Tom in cast mode with wake word & mic disabled!
                if (++timeouts >= 2) {
                    ESP_LOGW(TAG, "Cast recv timed out (%d consecutive timeouts), closing client", timeouts);
                    return false;
                }
                continue;
            }
            return false;
        }
        if (r == 0) return false;
        timeouts = 0;
        got += static_cast<size_t>(r);
    }
    return true;
}

// [v1.8.13.12 / U12] Hardware JPEG firewall for Sonix SN73200M1N (FN_JPEG_DISPLAY).
// Blocks Progressive (SOF2), non-256x128, YUV444, >=65KB, and optimized/non-Annex-K Huffman tables
// (e.g. Android Skia / ffmpeg -huffman optimal) BEFORE touching Sonix SPI so Sonix can NEVER hang/reboot!
static bool IsSafeSonixJpeg(const uint8_t* data, size_t len, const char** reason_out = nullptr) {
    auto fail = [&](const char* r) {
        if (reason_out) *reason_out = r;
        return false;
    };
    if (!data || len < 64 || len >= 65000) return fail("size out of range (64..64999B)");
    if (data[0] != 0xFF || data[1] != 0xD8) return fail("missing SOI");

    bool has_sof0 = false;
    bool has_dqt = false;
    bool has_dht = false;
    bool has_sos = false;
    int dht_tables = 0;

    size_t pos = 2;
    while (pos + 2 <= len) {
        if (data[pos] != 0xFF) return fail("bad marker alignment");
        while (pos < len && data[pos] == 0xFF) pos++;
        if (pos >= len) break;
        uint8_t marker = data[pos++];

        if (marker == 0xD8 || marker == 0xD9 || (marker >= 0xD0 && marker <= 0xD7) || marker == 0x01) {
            if (marker == 0xD9) break;
            continue;
        }
        if (pos + 2 > len) return fail("truncated segment length");
        uint16_t seg_len = (static_cast<uint16_t>(data[pos]) << 8) | data[pos + 1];
        if (seg_len < 2 || pos + seg_len > len) return fail("invalid segment length");
        const uint8_t* seg = data + pos + 2;
        size_t payload_len = seg_len - 2;

        if (marker == 0xC2 || (marker >= 0xC1 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC)) {
            return fail("unsupported SOF (must be baseline SOF0)");
        }
        if (marker == 0xC0) {
            if (payload_len < 15) return fail("short SOF0");
            uint8_t prec = seg[0];
            uint16_t h = (static_cast<uint16_t>(seg[1]) << 8) | seg[2];
            uint16_t w = (static_cast<uint16_t>(seg[3]) << 8) | seg[4];
            uint8_t nc = seg[5];
            if (prec != 8 || w != 256 || h != 128 || nc != 3) {
                return fail("SOF0 must be 8-bit 256x128 3-comp");
            }
            int samp_sum = 0;
            for (int c = 0; c < 3; ++c) {
                uint8_t sf = seg[6 + c * 3 + 1];
                int hi = (sf >> 4) & 0x0F;
                int vi = sf & 0x0F;
                if (hi == 0 || vi == 0) return fail("invalid sampling factor");
                samp_sum += hi * vi;
            }
            // Sonix hardware decoder requires YUV420 (sum=6) or YUV422 (sum=4); rejects YUV444 (sum=3)
            if (samp_sum != 6 && samp_sum != 4) {
                return fail("subsampling must be YUV420 or YUV422");
            }
            has_sof0 = true;
        } else if (marker == 0xDB) {
            size_t p = 0;
            while (p < payload_len) {
                uint8_t pq_tq = seg[p++];
                uint8_t pq = pq_tq >> 4;
                uint8_t tq = pq_tq & 0x0F;
                if (pq != 0 || tq > 1 || p + 64 > payload_len) {
                    return fail("DQT must be 8-bit table 0/1");
                }
                p += 64;
                has_dqt = true;
            }
        } else if (marker == 0xC4) {
            size_t p = 0;
            while (p < payload_len) {
                if (p + 17 > payload_len) return fail("truncated DHT");
                uint8_t tc_th = seg[p++];
                uint8_t tc = tc_th >> 4;
                uint8_t th = tc_th & 0x0F;
                if (tc > 1 || th > 1) return fail("invalid DHT id");
                int sym_sum = 0;
                for (int b = 0; b < 16; ++b) sym_sum += seg[p + b];
                p += 16;
                if (p + static_cast<size_t>(sym_sum) > payload_len) return fail("DHT symbol overflow");
                // Standard Annex-K Huffman tables have exact counts: DC=12, AC=162.
                // Stripped/optimized Huffman tables (Skia / ffmpeg optimal) hang Sonix HW JPEG!
                if ((tc == 0 && sym_sum != 12) || (tc == 1 && sym_sum != 162)) {
                    return fail("non-Annex-K optimized DHT rejected");
                }
                p += static_cast<size_t>(sym_sum);
                dht_tables++;
                has_dht = true;
            }
        } else if (marker == 0xDA) {
            has_sos = true;
            break;
        }
        pos += seg_len;
    }

    if (!has_sof0) return fail("missing SOF0");
    if (!has_dqt) return fail("missing DQT");
    if (!has_dht || dht_tables < 4) return fail("missing standard 4 Annex-K DHT tables");
    if (!has_sos) return fail("missing SOS");
    return true;
}

/*
 * [TOMX v3.0] High-Speed Live Video + Audio TCP Stream Server (Port 8081)
 * Binary framing ("TMV1" + type + flags + u16 len + payload):
 *   type 1: 256x128 Baseline YUV420 JPEG -> Sonix hw JPEG decode + triple-buf dual LCD!
 *   type 2: 16kHz 16-bit mono PCM -> Sonix SNAUD01 DAC (flags bit0 = hw wide lip-sync)
 *   type 3: Solid RGB565 dual-eye fill (u16 left, u16 right)
 *   type 4: Control (sub=0 stop, sub=1 ear 1..3, sub=2 bri 0..100, sub=3 vol 0..100)
 */
static void StopActiveChatAndWait(int max_wait_ms) {
    auto& app = Application::GetInstance();
    auto& bridge = TomSpiBridge::GetInstance();
    auto st = app.GetDeviceState();
    bool need_stop = (st == kDeviceStateConnecting || st == kDeviceStateListening ||
                      st == kDeviceStateSpeaking || st == kDeviceStateNotifying) ||
                     app.GetAudioService().IsAudioProcessorRunning() ||
                     !app.GetAudioService().IsPlaybackIdle();
    if (need_stop) {
        ESP_LOGI(TAG, "Synchronously stopping active chat session (state=%d) before media/power handoff", (int)st);
        s_chat_stopping.store(true);
        app.ForceStopChatToIdleSync(max_wait_ms);
        bridge.ClearPendingForCast();
        vTaskDelay(pdMS_TO_TICKS(50));
        s_chat_stopping.store(false);
        // The transition to Idle happened while wake detection was suppressed. Still
        // photos and text cards don't have the video server's teardown callback.
        app.Schedule([]() {
            auto& app = Application::GetInstance();
            if (app.GetDeviceState() == kDeviceStateIdle &&
                !Board::GetInstance().ShouldSuppressWakeWord() &&
                !app.GetAudioService().IsWakeWordRunning()) {
                app.GetAudioService().EnableWakeWordDetection(true);
            }
        });
    } else {
        bridge.ClearPendingForCast();
    }
}

// [v1.8.13.21] Sliding turbo window for batch Drive 6 uploads:
// Disables Wi-Fi modem sleep (WIFI_PS_NONE), pauses WakeNet & Sonix mic DMA across the whole batch
// -> 2x+ faster HTTP+SPI throughput AND zero upload-time mic_flush! Auto-restores 4.5s after last file (or via UPLOAD:END).
static void EnterUploadTurbo() {
    s_upload_turbo_until_us.store(esp_timer_get_time() + 4500000LL);
    if (!s_upload_turbo.exchange(true)) {
        ESP_LOGI(TAG, "Entering Upload Turbo mode (WIFI_PS_NONE + pause WakeNet/Mic)");
        esp_wifi_set_ps(WIFI_PS_NONE);
        StopActiveChatAndWait(400);
        auto& app = Application::GetInstance();
        auto& bridge = TomSpiBridge::GetInstance();
        app.GetAudioService().EnableWakeWordDetection(false);
        bridge.SetMicEnabled(false);
    }
}

static void ExitUploadTurbo() {
    if (!s_upload_turbo.exchange(false)) {
        return;
    }
    s_upload_turbo_until_us.store(0);
    if (s_cast_active.load() || s_ota_active.load() || s_powering_off.load()) {
        return;
    }
    ESP_LOGI(TAG, "Exiting Upload Turbo mode -> restoring WIFI_PS_MIN_MODEM, mic DMA & WakeNet");
    esp_wifi_set_ps(WIFI_PS_MIN_MODEM);
    auto& bridge = TomSpiBridge::GetInstance();
    bridge.FlushMicPcm();
    bridge.SetMicEnabled(true);
    auto& app = Application::GetInstance();
    if (app.GetDeviceState() == kDeviceStateIdle && !Board::GetInstance().ShouldSuppressWakeWord()) {
        app.GetAudioService().EnableWakeWordDetection(true);
    }
}

static void VideoCastServerTask(void*) {
    uint8_t* rx_buf = static_cast<uint8_t*>(
        heap_caps_malloc(65536, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT));
    if (!rx_buf) {
        ESP_LOGE(TAG, "Failed to alloc PSRAM cast rx buffer");
        vTaskDelete(nullptr);
        return;
    }

    int srv = lwip_socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (srv < 0) {
        free(rx_buf);
        vTaskDelete(nullptr);
        return;
    }
    int opt = 1;
    lwip_setsockopt(srv, SOL_SOCKET, SO_REUSEADDR, &opt, sizeof(opt));

    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_port = htons(8081);
    addr.sin_addr.s_addr = htonl(INADDR_ANY);
    if (lwip_bind(srv, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) < 0 ||
        lwip_listen(srv, 2) < 0) {
        ESP_LOGE(TAG, "TCP :8081 video cast bind/listen failed");
        lwip_close(srv);
        free(rx_buf);
        vTaskDelete(nullptr);
        return;
    }
    ESP_LOGI(TAG, "TomOne Live Video/Audio Cast server ready at tcp://%s:8081", s_sta_ip);

    while (true) {
        sockaddr_in cli_addr{};
        socklen_t cli_len = sizeof(cli_addr);
        int cli = lwip_accept(srv, reinterpret_cast<sockaddr*>(&cli_addr), &cli_len);
        if (cli < 0) {
            vTaskDelay(pdMS_TO_TICKS(50));
            continue;
        }

        int nodelay = 1;
        lwip_setsockopt(cli, IPPROTO_TCP, TCP_NODELAY, &nodelay, sizeof(nodelay));
        // [E3] Enable TCP keepalive to detect abruptly dropped Wi-Fi peers quickly
        int keepalive = 1;
        lwip_setsockopt(cli, SOL_SOCKET, SO_KEEPALIVE, &keepalive, sizeof(keepalive));
#ifdef TCP_KEEPIDLE
        int keepidle = 5;
        lwip_setsockopt(cli, IPPROTO_TCP, TCP_KEEPIDLE, &keepidle, sizeof(keepidle));
#endif
#ifdef TCP_KEEPINTVL
        int keepintvl = 3;
        lwip_setsockopt(cli, IPPROTO_TCP, TCP_KEEPINTVL, &keepintvl, sizeof(keepintvl));
#endif
#ifdef TCP_KEEPCNT
        int keepcnt = 2;
        lwip_setsockopt(cli, IPPROTO_TCP, TCP_KEEPCNT, &keepcnt, sizeof(keepcnt));
#endif
        timeval tv{};
        tv.tv_sec = 5;
        tv.tv_usec = 0;
        lwip_setsockopt(cli, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));

        // [E5] Require first TMV1 frame to be type=0x05 carrying valid LAN auth token
        // BEFORE interrupting wake word, mic DMA, Wi-Fi PS, or live eyes!
        uint8_t hdr[8];
        bool authed = false;
        s_cast_abort.store(false);
        if (RecvExact(cli, hdr, sizeof(hdr)) && memcmp(hdr, "TMV1", 4) == 0 && hdr[4] == 0x05) {
            uint16_t alen = static_cast<uint16_t>(hdr[6]) | (static_cast<uint16_t>(hdr[7]) << 8);
            if (alen > 0 && alen <= 64 && RecvExact(cli, rx_buf, alen)) {
                authed = ConstantTimeTokenEq(reinterpret_cast<const char*>(rx_buf), alen);
            }
        }
        if (!authed) {
            ESP_LOGW(TAG, "Cast :8081 auth failed (expected TMV1 type=0x05 token), rejecting client");
            lwip_close(cli);
            continue;
        }

        ESP_LOGI(TAG, "Live video cast client authenticated & connected!");
        // [F2.6 + G1-3 + v1.8.13.19] Arm s_cast_active FIRST so Idle transitions & cloud packets
        // NEVER re-enable WakeNet or hijack LCD/Speaker, then cleanly terminate any active AI chat!
        s_cast_active.store(true);
        s_manual_lcd_hold.store(false);
        TomIdleFace::GetInstance().Exit(true);
        TomIdleFace::GetInstance().HideInfo();
        if (TomRepeater::GetInstance().IsActive()) {
            TomRepeater::GetInstance().Stop();
        }
        esp_wifi_set_ps(WIFI_PS_NONE);

        auto& app = Application::GetInstance();
        auto& bridge = TomSpiBridge::GetInstance();
        StopActiveChatAndWait(1500);

        // Pause WakeNet & voice processing during live streaming so 100% of Wi-Fi & SPI goes to smooth 20fps video + 16kHz audio!
        app.GetAudioService().EnableVoiceProcessing(false);
        app.GetAudioService().EnableWakeWordDetection(false);
        bridge.ClearPendingForCast();
        bridge.SetMicEnabled(false);
        // [v1.8.13.13] Stop any running Sonix .savi & enter live LCD cleanly BEFORE frame 0 (zero eye<->marquee flicker!)
        bridge.SendSonixText("stopAnimation()");
        bridge.SetLcdLiveMode(true);
        vTaskDelay(pdMS_TO_TICKS(80));

        uint32_t bad_jpg_drops = 0;
        while (RecvExact(cli, hdr, sizeof(hdr))) {
            if (memcmp(hdr, "TMV1", 4) != 0) {
                ESP_LOGW(TAG, "Cast bad magic, closing");
                break;
            }
            uint8_t ftype = hdr[4];
            uint8_t flags = hdr[5];
            uint16_t flen = static_cast<uint16_t>(hdr[6]) | (static_cast<uint16_t>(hdr[7]) << 8);
            if (flen > 0) {
                if (!RecvExact(cli, rx_buf, flen)) break;
            }

            if (ftype == 0x01) {
                // [v1.8.13.12] Hardware JPEG firewall: never feed non-Annex-K/progressive JPEG to Sonix!
                const char* jerr = nullptr;
                if (IsSafeSonixJpeg(rx_buf, flen, &jerr)) {
                    bridge.PushLcdJpeg(rx_buf, flen);
                } else if (++bad_jpg_drops <= 3 || (bad_jpg_drops % 30) == 0) {
                    ESP_LOGW(TAG, "Cast dropped unsafe JPEG (%uB, #%lu): %s",
                             (unsigned)flen, (unsigned long)bad_jpg_drops, jerr ? jerr : "invalid");
                }
            } else if (ftype == 0x02 && flen >= 2) {
                // 16kHz 16-bit mono PCM -> Sonix SNAUD01 speaker (backpressure keeps A/V tightly synced)
                int n_samp = static_cast<int>(flen >> 1);
                const int16_t* pcm = reinterpret_cast<const int16_t*>(rx_buf);
                bool lip = (flags & 0x01) != 0;
                int off = 0;
                while (off < n_samp && !s_cast_abort.load()) {
                    if (bridge.GetSpeakerQueued() > 16000) {
                        vTaskDelay(pdMS_TO_TICKS(15));
                        continue;
                    }
                    int pushed = bridge.PushSpeakerPcm(pcm + off, n_samp - off, lip);
                    off += pushed;
                    if (off < n_samp) vTaskDelay(pdMS_TO_TICKS(10));
                }
            } else if (ftype == 0x03 && flen >= 4) {
                uint16_t cl = static_cast<uint16_t>(rx_buf[0]) | (static_cast<uint16_t>(rx_buf[1]) << 8);
                uint16_t cr = static_cast<uint16_t>(rx_buf[2]) | (static_cast<uint16_t>(rx_buf[3]) << 8);
                bridge.PushLcdSolid(cl, cr);
            } else if (ftype == 0x04 && flen >= 1) {
                uint8_t sub = rx_buf[0];
                uint8_t p1 = (flen >= 2) ? rx_buf[1] : 0;
                if (sub == 0) break;  // graceful stop
                else if (sub == 1) bridge.SendTomExt(0x03, std::clamp((int)p1, 1, 3));
                else if (sub == 2) bridge.SetBrightness(p1);
                else if (sub == 3) bridge.SetHardwareVolume((int)p1);
            }
        }

        lwip_close(cli);
        bridge.StopSpeakerStream();
        bridge.SetLcdLiveMode(false);
        s_cast_active.store(false);
        s_cast_abort.store(false);
        esp_wifi_set_ps(WIFI_PS_MIN_MODEM);
        vTaskDelay(pdMS_TO_TICKS(150));
        // [v1.8.13.19] Always re-enable Sonix mic DMA and WakeNet when Idle (even if cast interrupted an active chat!)
        bridge.FlushMicPcm();
        bridge.SetMicEnabled(true);
        if (app.GetDeviceState() == kDeviceStateIdle && !Board::GetInstance().ShouldSuppressWakeWord()) {
            app.GetAudioService().EnableWakeWordDetection(true);
        }
        ESP_LOGI(TAG, "Live video cast ended, restored alive eyes, mic DMA & wake words");
    }
}

static esp_err_t StatusHandler(httpd_req_t* req) {
    auto& bridge = TomSpiBridge::GetInstance();
    auto& app = Application::GetInstance();
    auto& assets = Assets::GetInstance();

    std::string summary = bridge.GetStatusSummary();
    for (char& ch : summary) {
        if (ch == '"' || ch == '\\') ch = '\'';
    }

    auto& audio_svc = app.GetAudioService();
    auto wws = audio_svc.GetWakeWords();
    std::string ww_str;
    for (size_t i = 0; i < wws.size(); ++i) {
        if (i) ww_str += ",";
        ww_str += wws[i];
    }
    std::string last_ev = bridge.GetLastEvent();
    for (char& ch : last_ev) { if (ch == '"' || ch == '\\') ch = '\''; }
    std::string last_err = app.GetLastErrorMessage();
    for (char& ch : last_err) { if (ch == '"' || ch == '\\' || ch == '\n' || ch == '\r') ch = ' '; }
    std::string up_last = bridge.GetUploadLastName();
    for (char& ch : up_last) { if (ch == '"' || ch == '\\') ch = '\''; }
    std::string up_res = bridge.GetUploadLastResult();
    for (char& ch : up_res) { if (ch == '"' || ch == '\\') ch = '\''; }

    auto& repeater = TomRepeater::GetInstance();
    auto& idle_face = TomIdleFace::GetInstance();
    std::string wx_sum = idle_face.GetWeatherSummary();
    for (char& ch : wx_sum) { if (ch == '"' || ch == '\\') ch = '\''; }
    // Match wireless test results to the same ESP32 that was read over USB.
    uint8_t mac[6] = {};
    char mac_text[18] = {};
    if (esp_wifi_get_mac(WIFI_IF_STA, mac) == ESP_OK) {
        snprintf(mac_text, sizeof(mac_text), "%02x:%02x:%02x:%02x:%02x:%02x",
                 mac[0], mac[1], mac[2], mac[3], mac[4], mac[5]);
    }
    constexpr size_t kStatusSize = 1664;
    char* buf = static_cast<char*>(heap_caps_malloc(kStatusSize, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT));
    if (!buf) buf = static_cast<char*>(malloc(kStatusSize));
    if (!buf) {
        httpd_resp_send_500(req);
        return ESP_FAIL;
    }
    int n = snprintf(
        buf, kStatusSize,
        "{\"fw\":\"TomOne v1.8.13.26-OTA\",\"mac\":\"%s\",\"ip\":\"%s\",\"device_state\":%d,\"sonix_link\":%d,"
        "\"assets_valid\":%s,\"wake_running\":%s,\"wake_words\":\"%s\",\"wake_sens\":%d,\"wake_thr\":%.3f,"
        "\"mic_en\":%s,\"mic_rx\":%lu,\"mic_rd\":%lu,\"mic_flush\":%lu,\"mic_ok\":%lu,\"mic_miss\":%lu,"
        "\"mic_rms\":%d,\"clean_rms\":%d,\"btn_cnt\":%lu,\"last_event\":\"%s\",\"last_err\":\"%s\","
        "\"lcd_live\":%s,\"lcd_sent\":%lu,\"sonix_lcd\":%u,\"sonix_drop\":%u,\"cast_active\":%s,"
        "\"repeater\":%d,\"rep_count\":%lu,\"idle_face\":%d,\"idle_face_frames\":%lu,\"sing_fx\":%d,\"sing_armed\":%d,\"wx\":\"%s\","
        "\"upload_busy\":%d,\"upload_last\":\"%s\",\"upload_result\":\"%s\","
        "\"sonix_ur\":%lu,\"spk_underrun\":%lu,\"tts_ur\":%lu,\"sonix_tr\":%d,\"anim_spk\":%lu,\"anim_in_speech\":%lu,\"mouth_cmds\":%lu,"
        "\"bat\":%d,\"bat_pct\":%d,\"bat_v\":%.2f,\"charging\":%d,\"low_batt\":%d,\"last_batt_warn_s\":%ld,\"auto_off_m\":%u,\"idle_s\":%ld,\"lip_sync\":%s,\"sexy_eyes\":%s,\"free_heap\":%lu,\"free_psram\":%lu,"
        "\"int_free\":%lu,\"int_min_free\":%lu,\"dram_free\":%lu,\"dram_min\":%lu,\"dram_blk\":%lu,\"summary\":\"%s\"}",
        mac_text, s_sta_ip,
        static_cast<int>(app.GetDeviceState()),
        bridge.IsSonixLinkOk() ? 1 : 0,
        assets.partition_valid() ? "true" : "false",
        audio_svc.IsWakeWordRunning() ? "true" : "false",
        ww_str.c_str(),
        audio_svc.GetWakeSensitivity(),
        audio_svc.GetWakeThreshold(),
        bridge.IsMicEnabled() ? "true" : "false",
        static_cast<unsigned long>(bridge.GetMicRxSamples()),
        static_cast<unsigned long>(bridge.GetMicReadSamples()),
        static_cast<unsigned long>(bridge.GetMicFlushes()),
        static_cast<unsigned long>(bridge.GetMicPktOk()),
        static_cast<unsigned long>(bridge.GetMicPktMiss()),
        bridge.GetMicLastRms(),
        bridge.GetMicCleanRms(),
        static_cast<unsigned long>(bridge.GetButtonCount()),
        last_ev.c_str(),
        last_err.c_str(),
        bridge.IsLcdLiveMode() ? "true" : "false",
        static_cast<unsigned long>(bridge.GetLcdFramesSent()),
        static_cast<unsigned>(bridge.GetSonixLcdFrames()),
        static_cast<unsigned>(bridge.GetSonixLcdDrops()),
        s_cast_active.load() ? "true" : "false",
        repeater.IsActive() ? 1 : 0,
        static_cast<unsigned long>(repeater.GetRepeatCount()),
        idle_face.IsActive() ? 1 : 0,
        static_cast<unsigned long>(idle_face.GetFramesSent()),
        idle_face.IsSingEyeActive() ? 1 : 0,
        TomSync::GetInstance().IsSingStageArmed() ? 1 : 0,
        wx_sum.c_str(),
        bridge.IsUploadBusy() ? 1 : 0,
        up_last.c_str(),
        up_res.c_str(),
        static_cast<unsigned long>(bridge.GetSonixUnderruns()),
        static_cast<unsigned long>(bridge.GetSonixUnderruns()),
        static_cast<unsigned long>(bridge.GetTtsUnderruns()),
        bridge.GetSonixTickRate(),
        static_cast<unsigned long>(bridge.GetAnimDuringSpeech()),
        static_cast<unsigned long>(bridge.GetAnimDuringSpeech()),
        static_cast<unsigned long>(bridge.GetMouthCmds()),
        bridge.GetBatteryLevel(),
        bridge.GetCalibratedBatteryPct(),
        bridge.GetBatteryVoltage(),
        bridge.GetCharging(),
        bridge.GetLowBattLevel(),
        static_cast<long>(bridge.GetLastBattWarnSec()),
        static_cast<unsigned>(bridge.GetAutoOffMinutes()),
        static_cast<long>(bridge.GetPowerIdleSec()),
        bridge.IsLipSyncEnabled() ? "true" : "false",
        bridge.IsSexyDefaultEyes() ? "true" : "false",
        static_cast<unsigned long>(esp_get_free_heap_size()),
        static_cast<unsigned long>(heap_caps_get_free_size(MALLOC_CAP_SPIRAM)),
        static_cast<unsigned long>(heap_caps_get_free_size(MALLOC_CAP_INTERNAL)),
        static_cast<unsigned long>(heap_caps_get_minimum_free_size(MALLOC_CAP_INTERNAL)),
        static_cast<unsigned long>(heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT)),
        static_cast<unsigned long>(heap_caps_get_minimum_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT)),
        static_cast<unsigned long>(heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT)),
        summary.c_str());
    httpd_resp_set_type(req, "application/json");
    if (n > 0 && static_cast<size_t>(n) < kStatusSize) {
        httpd_resp_send(req, buf, n);
    } else {
        httpd_resp_send_500(req);
    }
    free(buf);
    return ESP_OK;
}

static esp_err_t RejectConflictingMode(httpd_req_t* req, const char* reason) {
    httpd_resp_set_status(req, "409 Conflict");
    httpd_resp_set_type(req, "text/plain");
    return httpd_resp_sendstr(req, reason);
}

static esp_err_t CmdHandler(httpd_req_t* req) {
    if (!CheckHttpAuth(req)) return ESP_OK;
    char* query = static_cast<char*>(malloc(512));
    if (!query) {
        httpd_resp_send_500(req);
        return ESP_FAIL;
    }
    std::string cmd;
    if (httpd_req_get_url_query_str(req, query, 512) == ESP_OK) {
        char val[384] = {0};
        if (httpd_query_key_value(query, "c", val, sizeof(val)) == ESP_OK) {
            cmd = UrlDecode(val);
        }
    }
    free(query);

    if (cmd.empty()) {
        httpd_resp_send_err(req, HTTPD_400_BAD_REQUEST, "missing c");
        return ESP_OK;
    }
    if (s_cast_active.load() && (cmd == "SYS:SHOW_TOKEN" || cmd.rfind("SYS:SHOW_QR", 0) == 0)) {
        return RejectConflictingMode(req, "CAST_ACTIVE");
    }
    bool ok = false;
    if (cmd.rfind("WX:", 0) == 0) {
        TomIdleFace::GetInstance().SetWeatherOverride(cmd.substr(3));
        ok = true;
    } else if (cmd.rfind("SING:", 0) == 0) {
        std::string sub = cmd.substr(5);
        bool en = (sub == "ON" || sub == "on" || sub == "1");
        TomSync::GetInstance().ArmSingStage(en);
        if (!en) TomIdleFace::GetInstance().ExitSingEye();
        ok = true;
    } else if (cmd.rfind("WAKE_SENS:", 0) == 0) {
        int val = std::clamp(atoi(cmd.substr(10).c_str()), 0, 100);
        ok = Application::GetInstance().GetAudioService().SetWakeSensitivity(val);
    } else if (cmd == "CHAT:STOP") {
        // [v1.8.13.20] Synchronous pre-cast chat teardown: cleanly exits Listening/Speaking/Connecting to Idle!
        StopActiveChatAndWait(1500);
        auto& app = Application::GetInstance();
        if (app.GetDeviceState() == kDeviceStateIdle && !Board::GetInstance().ShouldSuppressWakeWord()) {
            app.GetAudioService().EnableWakeWordDetection(true);
        }
        ok = true;
    } else if (cmd == "UPLOAD:END") {
        ExitUploadTurbo();
        ok = true;
    } else {
        // [v1.8.13.12] Release manual still photo/text card when user triggers an eye/show/mode command!
        bool keep_hold = (cmd == "STAT" || cmd == "CAPS" ||
                          cmd.rfind("VOL:", 0) == 0 || cmd.rfind("BRI:", 0) == 0 ||
                          cmd.rfind("E:", 0) == 0 || cmd.rfind("M:", 0) == 0 ||
                          cmd.rfind("AUTO_OFF:", 0) == 0 || cmd.rfind("LIP:", 0) == 0 ||
                          cmd.rfind("WAKE_SENS:", 0) == 0);
        if (!keep_hold && s_manual_lcd_hold.exchange(false)) {
            TomSpiBridge::GetInstance().SetLcdLiveMode(false);
        }
        if (!keep_hold && cmd.rfind("SYS:", 0) != 0 && TomIdleFace::GetInstance().IsUserQrShown()) {
            TomIdleFace::GetInstance().HideInfo();
        }
        ok = TomSpiBridge::GetInstance().ExecuteCommand(cmd);
    }
    httpd_resp_set_type(req, "text/plain; charset=utf-8");
    httpd_resp_sendstr(req, ok ? "OK" : "ERR");
    return ESP_OK;
}

static esp_err_t ToggleHandler(httpd_req_t* req) {
    if (!CheckHttpAuth(req)) return ESP_OK;
    if (s_cast_active.load()) return RejectConflictingMode(req, "CAST_ACTIVE");
    if (TomRepeater::GetInstance().IsActive()) {
        return RejectConflictingMode(req, "REPEATER_ACTIVE");
    }
    if (Board::GetInstance().ShouldSuppressChat()) return RejectConflictingMode(req, "BUSY");
    Application::GetInstance().ToggleChatState();
    httpd_resp_set_type(req, "text/plain");
    httpd_resp_sendstr(req, "OK");
    return ESP_OK;
}

static esp_err_t LcdSolidHandler(httpd_req_t* req) {
    if (!CheckHttpAuth(req)) return ESP_OK;
    uint16_t cl = 0xF800, cr = 0x07FF;
    char q[128] = {0};
    if (httpd_req_get_url_query_str(req, q, sizeof(q)) == ESP_OK) {
        char v[16] = {0};
        if (httpd_query_key_value(q, "l", v, sizeof(v)) == ESP_OK) cl = static_cast<uint16_t>(strtoul(v, nullptr, 16));
        if (httpd_query_key_value(q, "r", v, sizeof(v)) == ESP_OK) cr = static_cast<uint16_t>(strtoul(v, nullptr, 16));
    }
    StopActiveChatAndWait(1200);
    auto& bridge = TomSpiBridge::GetInstance();
    s_manual_lcd_hold.store(true);
    TomIdleFace::GetInstance().Exit(true);
    TomIdleFace::GetInstance().HideInfo();
    bridge.NoteActivity();
    bridge.SendSonixText("stopAnimation()");
    bridge.SetLcdLiveMode(true);
    vTaskDelay(pdMS_TO_TICKS(60));
    bridge.PushLcdSolid(cl, cr);
    httpd_resp_set_type(req, "text/plain");
    httpd_resp_sendstr(req, "OK");
    return ESP_OK;
}

static esp_err_t LcdJpegHandler(httpd_req_t* req) {
    if (!CheckHttpAuth(req)) return ESP_FAIL;
    if (req->content_len < 64 || req->content_len >= 65000) {
        httpd_resp_send_err(req, HTTPD_400_BAD_REQUEST, "invalid jpeg size (64..64999B)");
        return ESP_FAIL;
    }
    uint8_t* jpg = static_cast<uint8_t*>(
        heap_caps_malloc(static_cast<size_t>(req->content_len), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT));
    if (!jpg) {
        httpd_resp_send_500(req);
        return ESP_FAIL;
    }
    int rem = req->content_len;
    size_t off = 0;
    bool ok = true;
    int timeouts = 0;
    while (rem > 0) {
        int r = httpd_req_recv(req, reinterpret_cast<char*>(jpg + off), rem);
        if (r <= 0) {
            if (r == HTTPD_SOCK_ERR_TIMEOUT && ++timeouts <= 3) continue;
            ok = false;
            break;
        }
        timeouts = 0;
        off += static_cast<size_t>(r);
        rem -= r;
    }
    const char* jerr = nullptr;
    if (ok && !IsSafeSonixJpeg(jpg, off, &jerr)) {
        ESP_LOGW(TAG, "HTTP /api/lcd/jpeg rejected unsafe JPEG (%uB): %s",
                 (unsigned)off, jerr ? jerr : "invalid");
        free(jpg);
        std::string msg = std::string("unsafe sonix jpeg: ") + (jerr ? jerr : "invalid");
        httpd_resp_set_status(req, "400 Bad Request");
        httpd_resp_set_type(req, "text/plain");
        httpd_resp_sendstr(req, msg.c_str());
        return ESP_OK;
    }
    if (ok) {
        StopActiveChatAndWait(1200);
        auto& bridge = TomSpiBridge::GetInstance();
        s_manual_lcd_hold.store(true);
        TomIdleFace::GetInstance().Exit(true);
        TomIdleFace::GetInstance().HideInfo();
        bridge.NoteActivity();
        bridge.SendSonixText("stopAnimation()");
        bridge.SetLcdLiveMode(true);
        vTaskDelay(pdMS_TO_TICKS(60));
        ok = bridge.PushLcdJpeg(jpg, off);
        if (!ok) {
            s_manual_lcd_hold.store(false);
        }
    }
    free(jpg);
    if (!ok) {
        httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "jpeg push failed");
        return ESP_FAIL;
    }
    httpd_resp_set_type(req, "text/plain");
    httpd_resp_sendstr(req, "OK");
    return ESP_OK;
}

static esp_err_t LcdExitHandler(httpd_req_t* req) {
    if (!CheckHttpAuth(req)) return ESP_OK;
    s_cast_abort.store(true);
    s_manual_lcd_hold.store(false);
    TomIdleFace::GetInstance().HideInfo();
    TomSpiBridge::GetInstance().SetLcdLiveMode(false);
    httpd_resp_set_type(req, "text/plain");
    httpd_resp_sendstr(req, "OK");
    return ESP_OK;
}

// [v1.8.13.16] GET /api/qr -> returns metadata of all 3 permanently stored User QR slots (backward-compatible top-level slot 1 + slots[])
static esp_err_t QrGetHandler(httpd_req_t* req) {
    if (!CheckHttpAuth(req)) return ESP_OK;
    UserQrSlot snap[kUserQrSlots];
    {
        std::lock_guard<std::mutex> lk(s_user_qr_mutex);
        for (int i = 0; i < kUserQrSlots; ++i) {
            snap[i] = s_user_qr[i];
        }
    }
    for (int i = 0; i < kUserQrSlots; ++i) {
        for (char& c : snap[i].label) { if (c == '"' || c == '\\') c = ' '; }
    }
    char resp[768];
    int n = snprintf(
        resp, sizeof(resp),
        "{\"has_qr\":%s,\"label\":\"%s\",\"both\":%s,\"len\":%u,\"slots\":["
        "{\"slot\":1,\"has_qr\":%s,\"label\":\"%s\",\"both\":%s,\"len\":%u},"
        "{\"slot\":2,\"has_qr\":%s,\"label\":\"%s\",\"both\":%s,\"len\":%u},"
        "{\"slot\":3,\"has_qr\":%s,\"label\":\"%s\",\"both\":%s,\"len\":%u}]}",
        snap[0].data.empty() ? "false" : "true", snap[0].label.c_str(), snap[0].both ? "true" : "false", (unsigned)snap[0].data.size(),
        snap[0].data.empty() ? "false" : "true", snap[0].label.c_str(), snap[0].both ? "true" : "false", (unsigned)snap[0].data.size(),
        snap[1].data.empty() ? "false" : "true", snap[1].label.c_str(), snap[1].both ? "true" : "false", (unsigned)snap[1].data.size(),
        snap[2].data.empty() ? "false" : "true", snap[2].label.c_str(), snap[2].both ? "true" : "false", (unsigned)snap[2].data.size());
    httpd_resp_set_type(req, "application/json");
    httpd_resp_send(req, resp, n > 0 ? std::min(n, (int)sizeof(resp) - 1) : 0);
    return ESP_OK;
}

// [v1.8.13.16] POST /api/qr?slot=1..3&label=WECHAT&both=0&show=1 (body = UTF-8 QR content 1..200B, or clear=1)
static esp_err_t QrPostHandler(httpd_req_t* req) {
    if (!CheckHttpAuth(req)) return ESP_FAIL;
    int slot_num = 1;
    std::string label;
    bool both = false;
    bool show_now = true;
    bool clear_req = false;

    char q[256] = {0};
    if (httpd_req_get_url_query_str(req, q, sizeof(q)) == ESP_OK) {
        char val[64] = {0};
        if (httpd_query_key_value(q, "slot", val, sizeof(val)) == ESP_OK) {
            slot_num = atoi(val);
        }
        memset(val, 0, sizeof(val));
        if (httpd_query_key_value(q, "label", val, sizeof(val)) == ESP_OK) {
            std::string dec = UrlDecode(val);
            std::string ascii;
            for (unsigned char ch : dec) {
                if (ch >= 0x20 && ch <= 0x7E) ascii.push_back(static_cast<char>(ch));
            }
            if (!ascii.empty()) label = ascii.substr(0, 16);
        }
        memset(val, 0, sizeof(val));
        if (httpd_query_key_value(q, "both", val, sizeof(val)) == ESP_OK) {
            both = (val[0] == '1' || val[0] == 't' || val[0] == 'T');
        }
        memset(val, 0, sizeof(val));
        if (httpd_query_key_value(q, "show", val, sizeof(val)) == ESP_OK) {
            show_now = !(val[0] == '0' || val[0] == 'f' || val[0] == 'F');
        }
        memset(val, 0, sizeof(val));
        if (httpd_query_key_value(q, "clear", val, sizeof(val)) == ESP_OK) {
            clear_req = (val[0] == '1');
        }
    }

    if (slot_num < 1 || slot_num > kUserQrSlots) {
        httpd_resp_set_status(req, "400 Bad Request");
        httpd_resp_set_type(req, "text/plain");
        httpd_resp_sendstr(req, "slot must be 1..3");
        return ESP_OK;
    }
    int slot_idx = slot_num - 1;
    if (label.empty()) {
        label = kQrDefaultLabels[slot_idx];
    }

    if (clear_req) {
        if (!SaveUserQrToNvs(slot_idx, "", kQrDefaultLabels[slot_idx], false)) {
            httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "QR_CLEAR_FAILED");
            return ESP_OK;
        }
        TomIdleFace::GetInstance().HideInfo();
        httpd_resp_set_type(req, "text/plain");
        httpd_resp_sendstr(req, "OK CLEARED");
        return ESP_OK;
    }

    if (req->content_len <= 0 || req->content_len > 200) {
        httpd_resp_set_status(req, "400 Bad Request");
        httpd_resp_set_type(req, "text/plain");
        httpd_resp_sendstr(req, "QR content must be 1..200 bytes");
        return ESP_OK;
    }

    std::string payload(static_cast<size_t>(req->content_len), '\0');
    int rem = req->content_len;
    size_t off = 0;
    while (rem > 0) {
        int r = httpd_req_recv(req, &payload[off], rem);
        if (r <= 0) {
            if (r == HTTPD_SOCK_ERR_TIMEOUT) continue;
            httpd_resp_send_500(req);
            return ESP_FAIL;
        }
        off += static_cast<size_t>(r);
        rem -= r;
    }
    while (!payload.empty() && (payload.back() == '\r' || payload.back() == '\n' || payload.back() == ' ')) {
        payload.pop_back();
    }
    if (!TomIdleFace::CanEncodeUserQr(payload)) {
        httpd_resp_set_status(req, "400 Bad Request");
        httpd_resp_set_type(req, "text/plain");
        httpd_resp_sendstr(req, "QR content too long for 128x128 round eye (max QR v7 / ~154B)");
        return ESP_OK;
    }
    if (!SaveUserQrToNvs(slot_idx, payload, label, both)) {
        httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "QR_SAVE_FAILED");
        return ESP_FAIL;
    }
    if (show_now) {
        s_manual_lcd_hold.store(false);
        TomIdleFace::GetInstance().ShowUserQr(payload, label, both, 0);
    }
    httpd_resp_set_type(req, "text/plain");
    httpd_resp_sendstr(req, "OK");
    return ESP_OK;
}

static esp_err_t MicWavHandler(httpd_req_t* req) {
    if (!CheckHttpAuth(req)) return ESP_OK;
    constexpr int kSamples = 24000;
    int16_t* pcm = static_cast<int16_t*>(heap_caps_malloc(kSamples * sizeof(int16_t), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT));
    if (!pcm) {
        httpd_resp_send_500(req);
        return ESP_FAIL;
    }
    int got = TomSpiBridge::GetInstance().CaptureMicWav(pcm, kSamples, 3000);
    uint32_t data_bytes = static_cast<uint32_t>(got) * 2U;
    uint32_t riff_size = 36U + data_bytes;
    uint8_t hdr[44] = {
        'R','I','F','F',
        (uint8_t)(riff_size & 0xFF), (uint8_t)((riff_size >> 8) & 0xFF), (uint8_t)((riff_size >> 16) & 0xFF), (uint8_t)((riff_size >> 24) & 0xFF),
        'W','A','V','E','f','m','t',' ', 16,0,0,0, 1,0, 1,0,
        0x80,0x3E,0,0, 0x00,0x7D,0,0, 2,0, 16,0,
        'd','a','t','a',
        (uint8_t)(data_bytes & 0xFF), (uint8_t)((data_bytes >> 8) & 0xFF), (uint8_t)((data_bytes >> 16) & 0xFF), (uint8_t)((data_bytes >> 24) & 0xFF)
    };
    httpd_resp_set_type(req, "audio/wav");
    httpd_resp_send_chunk(req, reinterpret_cast<const char*>(hdr), sizeof(hdr));
    if (data_bytes > 0) {
        httpd_resp_send_chunk(req, reinterpret_cast<const char*>(pcm), data_bytes);
    }
    httpd_resp_send_chunk(req, nullptr, 0);
    free(pcm);
    return ESP_OK;
}

// [E2] Always restore Wi-Fi PS, wake word, and cast abort flag after any failed OTA/assets update!
static void RestoreAfterFailedUpdate() {
    s_ota_active.store(false);
    esp_wifi_set_ps(WIFI_PS_MIN_MODEM);
    auto& app = Application::GetInstance();
    if (app.GetDeviceState() == kDeviceStateIdle) {
        app.GetAudioService().EnableWakeWordDetection(true);
    }
    s_cast_abort.store(false);
    ESP_LOGW(TAG, "Restored Wi-Fi PS & wake word after failed update");
}

static esp_err_t OtaUpdateHandler(httpd_req_t* req) {
    if (!CheckHttpAuth(req)) return ESP_FAIL;
    if (TomSpiBridge::GetInstance().IsUploadBusy()) {
        httpd_resp_set_status(req, "409 Conflict");
        httpd_resp_set_type(req, "text/plain");
        httpd_resp_sendstr(req, "BUSY");
        return ESP_OK;
    }
    const esp_partition_t* update_part = esp_ota_get_next_update_partition(nullptr);
    if (!update_part) {
        httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "no ota partition");
        return ESP_FAIL;
    }
    if (req->content_len <= 0 || static_cast<size_t>(req->content_len) > update_part->size) {
        httpd_resp_send_err(req, HTTPD_400_BAD_REQUEST, "invalid ota size");
        return ESP_FAIL;
    }
    ESP_LOGI(TAG, "Wi-Fi OTA app start: %d bytes -> %s (0x%lx)",
             req->content_len, update_part->label, (unsigned long)update_part->address);

    s_ota_active.store(true);
    s_cast_abort.store(true);
    s_manual_lcd_hold.store(false);
    TomIdleFace::GetInstance().Exit(true);
    if (TomRepeater::GetInstance().IsActive()) {
        TomRepeater::GetInstance().Stop();
    }
    esp_wifi_set_ps(WIFI_PS_NONE);
    StopActiveChatAndWait(350);
    Application::GetInstance().GetAudioService().EnableWakeWordDetection(false);
    vTaskDelay(pdMS_TO_TICKS(100));

    esp_ota_handle_t ota_handle = 0;
    esp_err_t err = esp_ota_begin(update_part, OTA_WITH_SEQUENTIAL_WRITES, &ota_handle);
    if (err != ESP_OK) {
        RestoreAfterFailedUpdate();
        httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "esp_ota_begin failed");
        return ESP_FAIL;
    }

    uint8_t* buf = static_cast<uint8_t*>(malloc(4096));
    if (!buf) {
        esp_ota_abort(ota_handle);
        RestoreAfterFailedUpdate();
        httpd_resp_send_500(req);
        return ESP_FAIL;
    }

    int remaining = req->content_len;
    bool ok = (remaining > 0);
    int timeouts = 0;
    while (remaining > 0) {
        int to_read = std::min(remaining, 4096);
        int r = httpd_req_recv(req, reinterpret_cast<char*>(buf), to_read);
        if (r <= 0) {
            if (r == HTTPD_SOCK_ERR_TIMEOUT && ++timeouts <= 3) continue;
            ok = false;
            break;
        }
        timeouts = 0;
        if (esp_ota_write(ota_handle, buf, r) != ESP_OK) {
            ok = false;
            break;
        }
        remaining -= r;
    }
    free(buf);

    if (!ok) {
        esp_ota_abort(ota_handle);
        RestoreAfterFailedUpdate();
        httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "ota write failed");
        return ESP_FAIL;
    }
    if (esp_ota_end(ota_handle) != ESP_OK || esp_ota_set_boot_partition(update_part) != ESP_OK) {
        RestoreAfterFailedUpdate();
        httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "ota verify/boot failed");
        return ESP_FAIL;
    }

    ESP_LOGI(TAG, "Wi-Fi OTA app complete, restarting...");
    httpd_resp_set_type(req, "text/plain");
    httpd_resp_sendstr(req, "OK");
    xTaskCreate(DelayedRestartTask, "ota_rst", 2048, nullptr, 5, nullptr);
    return ESP_OK;
}

static esp_err_t AssetsUpdateHandler(httpd_req_t* req) {
    if (!CheckHttpAuth(req)) return ESP_FAIL;
    if (TomSpiBridge::GetInstance().IsUploadBusy()) {
        httpd_resp_set_status(req, "409 Conflict");
        httpd_resp_set_type(req, "text/plain");
        httpd_resp_sendstr(req, "BUSY");
        return ESP_OK;
    }
    const esp_partition_t* part = esp_partition_find_first(ESP_PARTITION_TYPE_ANY, ESP_PARTITION_SUBTYPE_ANY, "assets");
    if (!part) {
        part = esp_partition_find_first(ESP_PARTITION_TYPE_ANY, ESP_PARTITION_SUBTYPE_ANY, "spiffs");
    }
    if (!part || req->content_len < 12 || static_cast<size_t>(req->content_len) > part->size) {
        httpd_resp_send_err(req, HTTPD_400_BAD_REQUEST, "invalid assets partition or size");
        return ESP_FAIL;
    }
    ESP_LOGI(TAG, "Wi-Fi OTA assets start: %d bytes -> %s (0x%lx)",
             req->content_len, part->label, (unsigned long)part->address);

    s_ota_active.store(true);
    s_cast_abort.store(true);
    s_manual_lcd_hold.store(false);
    TomIdleFace::GetInstance().Exit(true);
    if (TomRepeater::GetInstance().IsActive()) {
        TomRepeater::GetInstance().Stop();
    }
    esp_wifi_set_ps(WIFI_PS_NONE);
    StopActiveChatAndWait(350);
    Application::GetInstance().GetAudioService().EnableWakeWordDetection(false);
    vTaskDelay(pdMS_TO_TICKS(150));

    uint8_t* buf = static_cast<uint8_t*>(malloc(4096));
    if (!buf) {
        RestoreAfterFailedUpdate();
        httpd_resp_send_500(req);
        return ESP_FAIL;
    }
    int remaining = req->content_len;
    size_t offset = 0;
    size_t erased_up_to = 0;
    bool ok = true;
    bool header_checked = false;
    uint8_t hdr_buf[12] = {0};
    size_t hdr_got = 0;
    int sectors = 0;
    int timeouts = 0;
    while (remaining > 0) {
        int to_read = std::min(remaining, 4096);
        int r = httpd_req_recv(req, reinterpret_cast<char*>(buf), to_read);
        if (r <= 0) {
            if (r == HTTPD_SOCK_ERR_TIMEOUT && ++timeouts <= 3) continue;
            ok = false;
            break;
        }
        timeouts = 0;

        // [E2] Validate assets.bin 12-byte header BEFORE erasing a single flash sector!
        if (!header_checked) {
            size_t need = 12 - hdr_got;
            size_t take = std::min(need, static_cast<size_t>(r));
            memcpy(hdr_buf + hdr_got, buf, take);
            hdr_got += take;
            if (hdr_got < 12) {
                // Still collecting first 12 bytes before erasing anything
                remaining -= r;
                continue;
            }
            uint32_t stored_files = 0, stored_chksum = 0, stored_len = 0;
            memcpy(&stored_files, hdr_buf + 0, 4);
            memcpy(&stored_chksum, hdr_buf + 4, 4);
            memcpy(&stored_len, hdr_buf + 8, 4);
            if (stored_files == 0 || stored_files > 2048 ||
                stored_chksum > 0xFFFFU ||
                stored_len == 0 ||
                stored_len > part->size - 12 ||
                (12U + stored_len) > static_cast<uint32_t>(req->content_len)) {
                ESP_LOGE(TAG, "Rejected invalid assets header: files=%lu chksum=0x%lx len=%lu content=%d",
                         (unsigned long)stored_files, (unsigned long)stored_chksum,
                         (unsigned long)stored_len, req->content_len);
                free(buf);
                RestoreAfterFailedUpdate();
                httpd_resp_send_err(req, HTTPD_400_BAD_REQUEST, "invalid assets header");
                return ESP_FAIL;
            }
            header_checked = true;
            // If header arrived split across tiny reads, write the buffered prefix first
            if (offset == 0 && take < 12) {
                if (esp_partition_erase_range(part, 0, 4096) != ESP_OK ||
                    esp_partition_write(part, 0, hdr_buf, 12 - take) != ESP_OK) {
                    ok = false;
                    break;
                }
                erased_up_to = 4096;
                offset = 12 - take;
                sectors = 1;
            }
        }

        while (erased_up_to < offset + static_cast<size_t>(r)) {
            if (esp_partition_erase_range(part, erased_up_to, 4096) != ESP_OK) {
                ok = false;
                break;
            }
            erased_up_to += 4096;
            if ((++sectors & 7) == 0) vTaskDelay(1);
        }
        if (!ok) break;
        if (esp_partition_write(part, offset, buf, r) != ESP_OK) {
            ok = false;
            break;
        }
        offset += static_cast<size_t>(r);
        remaining -= r;
    }
    free(buf);

    if (!ok) {
        RestoreAfterFailedUpdate();
        if (erased_up_to > 0) {
            ESP_LOGE(TAG, "Assets upload failed mid-write (%u/%d B) — assets partition is corrupted, please re-upload complete assets.bin!",
                     (unsigned)offset, req->content_len);
            httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR,
                                "assets partition corrupted, re-upload complete assets.bin");
        } else {
            httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "assets write failed");
        }
        return ESP_FAIL;
    }
    ESP_LOGI(TAG, "Wi-Fi OTA assets complete (%u bytes), restarting...", (unsigned)offset);
    httpd_resp_set_type(req, "text/plain");
    httpd_resp_sendstr(req, "OK");
    xTaskCreate(DelayedRestartTask, "ota_rst", 2048, nullptr, 5, nullptr);
    return ESP_OK;
}

static uint32_t ReadU32LE(const uint8_t* p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

// [L1-4] Strict Baseline JPEG marker check: must start with FFD8, have SOF0 (FFC0), NO SOF2 (FFC2), <64KB.
static bool ValidateBaselineJpeg(const uint8_t* p, size_t len) {
    if (len < 16 || len >= 65536 || p[0] != 0xFF || p[1] != 0xD8) return false;
    bool has_sof0 = false;
    size_t pos = 2;
    while (pos + 2 <= len) {
        if (p[pos] != 0xFF) return false;
        while (pos < len && p[pos] == 0xFF) pos++;
        if (pos >= len) break;
        uint8_t marker = p[pos++];
        if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
            continue;
        }
        if (marker == 0xD9 || marker == 0xDA) {
            break;  // EOI or SOS (entropy data begins)
        }
        if (marker == 0xC0) {
            has_sof0 = true;
        } else if (marker == 0xC2) {
            return false;  // Progressive JPEG forbidden on Sonix hw decoder!
        }
        if (pos + 2 > len) return false;
        uint16_t seg_len = ((uint16_t)p[pos] << 8) | (uint16_t)p[pos + 1];
        if (seg_len < 2 || pos + seg_len > len) return false;
        pos += seg_len;
    }
    return has_sof0;
}

static bool ValidateSaviAsset(const uint8_t* data, size_t len, const char** err_out) {
    if (len < 48 || memcmp(data, "SAVI", 4) != 0) {
        *err_out = "BAD_FORMAT: bad SAVI magic";
        return false;
    }
    uint32_t flags   = ReadU32LE(data + 8);
    uint32_t nf      = ReadU32LE(data + 16);
    uint32_t w       = ReadU32LE(data + 20);
    uint32_t h       = ReadU32LE(data + 24);
    uint32_t idx_off = ReadU32LE(data + 32);
    uint32_t idx_sz  = ReadU32LE(data + 36);
    if (flags == 0 || w != 256 || h != 128 || nf < 1 || nf > 600) {
        *err_out = "BAD_FORMAT: SAVI header invalid (need 256x128, 1..600 frames)";
        return false;
    }
    if (idx_off < 48 || idx_sz != 4U * nf || (uint64_t)idx_off + idx_sz > len) {
        *err_out = "BAD_FORMAT: SAVI index table out of bounds";
        return false;
    }
    uint32_t table_end = idx_off + idx_sz;
    uint32_t prev_off = 0;
    for (uint32_t i = 0; i < nf; ++i) {
        uint32_t cur = ReadU32LE(data + idx_off + i * 4U);
        uint32_t nxt = (i + 1 < nf) ? ReadU32LE(data + idx_off + (i + 1) * 4U) : (uint32_t)len;
        if (cur < table_end || cur >= len || nxt > len || nxt <= cur) {
            *err_out = "BAD_FORMAT: SAVI frame offsets not monotonic/in-bounds";
            return false;
        }
        if (i > 0 && cur <= prev_off) {
            *err_out = "BAD_FORMAT: SAVI frame offsets not strictly increasing";
            return false;
        }
        prev_off = cur;
        if (!ValidateBaselineJpeg(data + cur, nxt - cur)) {
            *err_out = "BAD_FORMAT: SAVI frame not Baseline JPEG (<64KB, SOF0, no SOF2)";
            return false;
        }
    }
    return true;
}

static bool ValidateMp3Asset(const uint8_t* data, size_t len, const char** err_out) {
    if (len < 128) {
        *err_out = "BAD_FORMAT: MP3 too small";
        return false;
    }
    bool has_id3 = (data[0] == 'I' && data[1] == 'D' && data[2] == '3');
    bool has_sync = (data[0] == 0xFF && (data[1] & 0xE0) == 0xE0);
    if (!has_id3 && !has_sync) {
        *err_out = "BAD_FORMAT: MP3 missing ID3 or frame sync";
        return false;
    }
    return true;
}

static bool ValidateMotAsset(const uint8_t* data, size_t len, const char** err_out) {
    if (len < 8 || len > 4096) {
        *err_out = "BAD_FORMAT: MOT size must be 8..4096B";
        return false;
    }
    for (size_t i = 0; i < len; ++i) {
        uint8_t c = data[i];
        if (c != '\r' && c != '\n' && c != '\t' && (c < 0x20 || c > 0x7E)) {
            *err_out = "BAD_FORMAT: MOT must be pure ASCII";
            return false;
        }
    }
    if (memcmp(data, "Time,", 5) != 0) {
        *err_out = "BAD_FORMAT: MOT must start with Time,";
        return false;
    }
    bool has_end = false;
    for (size_t i = 0; i + 3 <= len; ++i) {
        if (memcmp(data + i, "End", 3) == 0) {
            has_end = true;
            break;
        }
    }
    if (!has_end) {
        *err_out = "BAD_FORMAT: MOT missing End";
        return false;
    }
    return true;
}

// Optional multipart/form-data extractor (in-place inside upload_buf_, zero extra RAM!)
static bool ExtractMultipartFileInPlace(uint8_t* buf, size_t total_len, const char* content_type,
                                        std::string& filename_out, size_t& file_len_out) {
    const char* bpos = strstr(content_type, "boundary=");
    if (!bpos) return false;
    std::string boundary = "--";
    bpos += 9;
    if (*bpos == '"') {
        bpos++;
        while (*bpos && *bpos != '"') boundary.push_back(*bpos++);
    } else {
        while (*bpos && *bpos != ';' && *bpos != ' ' && *bpos != '\r' && *bpos != '\n') {
            boundary.push_back(*bpos++);
        }
    }
    if (boundary.size() < 4 || boundary.size() > 80) return false;

    auto find_seq = [&](size_t start, const char* pat, size_t plen) -> size_t {
        if (plen == 0 || start + plen > total_len) return std::string::npos;
        for (size_t i = start; i + plen <= total_len; ++i) {
            if (buf[i] == (uint8_t)pat[0] && memcmp(buf + i, pat, plen) == 0) return i;
        }
        return std::string::npos;
    };

    size_t p0 = find_seq(0, boundary.c_str(), boundary.size());
    if (p0 == std::string::npos) return false;
    size_t hdr_start = p0 + boundary.size();
    size_t hdr_end = find_seq(hdr_start, "\r\n\r\n", 4);
    if (hdr_end == std::string::npos) return false;

    if (filename_out.empty()) {
        std::string hdr(reinterpret_cast<const char*>(buf + hdr_start), hdr_end - hdr_start);
        size_t fn = hdr.find("filename=\"");
        if (fn != std::string::npos) {
            fn += 10;
            size_t fn_end = hdr.find('"', fn);
            if (fn_end != std::string::npos) {
                filename_out = hdr.substr(fn, fn_end - fn);
            }
        }
    }

    size_t body_start = hdr_end + 4;
    std::string end_mark = "\r\n" + boundary;
    size_t body_end = find_seq(body_start, end_mark.c_str(), end_mark.size());
    if (body_end == std::string::npos || body_end <= body_start) return false;

    size_t flen = body_end - body_start;
    memmove(buf, buf + body_start, flen);
    file_len_out = flen;
    return true;
}

// [L1-4] POST /api/upload?name=<filename> (supports raw octet-stream + optional multipart/form-data)
static esp_err_t UploadAssetHandler(httpd_req_t* req) {
    if (!CheckHttpAuth(req)) return ESP_FAIL;

    auto send_plain = [&](const char* status, const std::string& msg) -> esp_err_t {
        httpd_resp_set_status(req, status);
        httpd_resp_set_type(req, "text/plain");
        httpd_resp_sendstr(req, msg.c_str());
        return ESP_OK;
    };

    auto& bridge = TomSpiBridge::GetInstance();
    size_t cap = 0;
    bool busy = false;
    uint8_t* buf = bridge.AcquireUploadBuffer(&cap, &busy);
    if (!buf) {
        if (busy) return send_plain("409 Conflict", "BUSY");
        return send_plain("503 Service Unavailable", "NO_BUF");
    }

    if (req->content_len <= 0) {
        bridge.ReleaseUploadBuffer();
        return send_plain("400 Bad Request", "BAD_FORMAT: empty body");
    }
    if (static_cast<size_t>(req->content_len) > cap) {
        bridge.ReleaseUploadBuffer();
        return send_plain("413 Payload Too Large", "PAYLOAD_TOO_LARGE");
    }

    // Parse optional ?name=<filename>
    std::string raw_name;
    char q[256] = {0};
    if (httpd_req_get_url_query_str(req, q, sizeof(q)) == ESP_OK) {
        char val[128] = {0};
        if (httpd_query_key_value(q, "name", val, sizeof(val)) == ESP_OK) {
            raw_name = UrlDecode(val);
        }
    }

    char ctype[160] = {0};
    bool is_multipart = (httpd_req_get_hdr_value_str(req, "Content-Type", ctype, sizeof(ctype)) == ESP_OK &&
                         strstr(ctype, "multipart/form-data") != nullptr);

    // If raw upload (not multipart), fail fast on bad filename BEFORE receiving 1.5MB!
    std::string clean_name;
    if (!is_multipart) {
        if (!TomSpiBridge::SanitizeSonixFilename(raw_name, clean_name)) {
            bridge.ReleaseUploadBuffer();
            return send_plain("400 Bad Request", "BAD_NAME");
        }
    }

    // [v1.8.13.21] Enter sliding turbo upload session (WIFI_PS_NONE + pause WakeNet/Mic for 0 mic_flush & max throughput)
    EnterUploadTurbo();

    // Pause conflicting live features cleanly before heavy recv + SPI write
    TomIdleFace::GetInstance().Exit(true);
    if (TomRepeater::GetInstance().IsActive()) {
        TomRepeater::GetInstance().Stop();
    }

    size_t remaining = static_cast<size_t>(req->content_len);
    size_t got = 0;
    int timeouts = 0;
    bool recv_ok = true;
    while (remaining > 0) {
        size_t to_read = std::min<size_t>(remaining, 16384U);
        int r = httpd_req_recv(req, reinterpret_cast<char*>(buf + got), to_read);
        if (r <= 0) {
            if (r == HTTPD_SOCK_ERR_TIMEOUT && ++timeouts <= 3) continue;
            recv_ok = false;
            break;
        }
        timeouts = 0;
        got += static_cast<size_t>(r);
        remaining -= static_cast<size_t>(r);
    }
    if (!recv_ok) {
        bridge.ReleaseUploadBuffer();
        return send_plain("400 Bad Request", "RECV_FAIL");
    }

    size_t file_len = got;
    if (is_multipart) {
        if (!ExtractMultipartFileInPlace(buf, got, ctype, raw_name, file_len)) {
            bridge.ReleaseUploadBuffer();
            return send_plain("400 Bad Request", "BAD_FORMAT: invalid multipart");
        }
        if (!TomSpiBridge::SanitizeSonixFilename(raw_name, clean_name)) {
            bridge.ReleaseUploadBuffer();
            return send_plain("400 Bad Request", "BAD_NAME");
        }
    }

    // Strict per-extension validation BEFORE touching Sonix!
    const char* err_msg = "BAD_FORMAT";
    bool valid = false;
    size_t dot = clean_name.rfind('.');
    std::string ext = (dot != std::string::npos) ? clean_name.substr(dot) : "";
    if (ext == ".savi") {
        valid = ValidateSaviAsset(buf, file_len, &err_msg);
    } else if (ext == ".mp3") {
        valid = ValidateMp3Asset(buf, file_len, &err_msg);
    } else if (ext == ".mot") {
        valid = ValidateMotAsset(buf, file_len, &err_msg);
    } else {
        bridge.ReleaseUploadBuffer();
        return send_plain("400 Bad Request", "BAD_NAME");
    }
    if (!valid) {
        ESP_LOGW(TAG, "L1 upload rejected (%s, %uB): %s", clean_name.c_str(), (unsigned)file_len, err_msg);
        bridge.ReleaseUploadBuffer();
        return send_plain("400 Bad Request", err_msg);
    }

    int timeout_ms = 15000 + static_cast<int>(file_len / 2048U) * 35;
    auto res = bridge.CommitUploadBuffer(clean_name, file_len, timeout_ms);
    if (s_upload_turbo.load()) {
        s_upload_turbo_until_us.store(esp_timer_get_time() + 4500000LL);
    }
    switch (res) {
        case TomSpiBridge::SonixWriteResult::OK: {
            char ok_msg[96];
            snprintf(ok_msg, sizeof(ok_msg), "OK %s %u", clean_name.c_str(), (unsigned)file_len);
            return send_plain("200 OK", ok_msg);
        }
        case TomSpiBridge::SonixWriteResult::BUSY:
            return send_plain("409 Conflict", "BUSY");
        case TomSpiBridge::SonixWriteResult::BAD_NAME:
            return send_plain("400 Bad Request", "BAD_NAME");
        case TomSpiBridge::SonixWriteResult::TIMEOUT:
            return send_plain("504 Gateway Timeout", "TIMEOUT");
        case TomSpiBridge::SonixWriteResult::NO_BUF:
            return send_plain("503 Service Unavailable", "NO_BUF");
        default:
            return send_plain("500 Internal Server Error", TomSpiBridge::SonixWriteResultName(res));
    }
}

// SsidManager::Clear has no result. Confirm each persisted key is absent too,
// keeping the unrelated Wi-Fi settings (including advanced options) intact.
static bool ClearSavedWifi() {
    nvs_handle_t h = 0;
    if (nvs_open("wifi", NVS_READWRITE, &h) != ESP_OK) return false;
    SsidManager::GetInstance().Clear();
    bool ok = true;
    for (int index = 0; index < 10; ++index) {
        std::string suffix = index == 0 ? "" : std::to_string(index);
        for (const char* prefix : {"ssid", "password", "channel"}) {
            auto key = std::string(prefix) + suffix;
            esp_err_t rc = nvs_erase_key(h, key.c_str());
            if (rc != ESP_OK && rc != ESP_ERR_NVS_NOT_FOUND) ok = false;
        }
    }
    ok = nvs_commit(h) == ESP_OK && ok;
    nvs_close(h);
    if (!ok || nvs_open("tom_wifi", NVS_READWRITE, &h) != ESP_OK) return false;
    ok = nvs_erase_all(h) == ESP_OK && nvs_commit(h) == ESP_OK;
    nvs_close(h);
    return ok;
}

// [v1.8.13.18] Safe personal-data-only reset for gifting/handing off TomOne!
// Clears ONLY personal NVS data (3 QR slots, weather city cache, saved Wi-Fi SSIDs incl. legacy tom_wifi,
// and rotates LAN Token), then reboots directly into Wi-Fi QR setup mode.
// NEVER touches firmware, partition table, wake-word assets, or Sonix Drive 6 animations/audio!
static esp_err_t FactoryResetHandler(httpd_req_t* req) {
    if (!CheckHttpAuth(req)) return ESP_FAIL;
    if (TomSpiBridge::GetInstance().IsUploadBusy() || s_ota_active.load()) {
        httpd_resp_set_status(req, "409 Conflict");
        httpd_resp_set_type(req, "text/plain");
        httpd_resp_sendstr(req, "BUSY");
        return ESP_OK;
    }
    auto& face = TomIdleFace::GetInstance();
    if (!face.TryPauseWeatherSync()) return RejectConflictingMode(req, "WEATHER_BUSY");
    auto fail = [&](const char* item) {
        face.ResumeWeatherSync();
        face.ShowText("RESET", "FAILED", 5000);
        httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, item);
        return ESP_OK;
    };
    ESP_LOGW(TAG, "Personal privacy reset requested via /api/factory_reset");
    s_cast_abort.store(true);
    s_manual_lcd_hold.store(false);

    // 1) Clear all 3 permanent User QR slots
    for (int i = 0; i < kUserQrSlots; ++i) {
        if (!SaveUserQrToNvs(i, "", kQrDefaultLabels[i], false)) {
            char item[32];
            snprintf(item, sizeof(item), "QR_%d_CLEAR_FAILED", i + 1);
            return fail(item);
        }
    }

    // 2) Clear cached weather city/geolocation so new owner auto-locates their real city
    if (!face.ClearWeatherGeoCache()) return fail("WEATHER_CLEAR_FAILED");

    // 3) Clear saved Wi-Fi credentials (both modern SsidManager and legacy tom_wifi namespace)
    if (!ClearSavedWifi()) return fail("WIFI_CLEAR_FAILED");

    // 4) Rotate LAN auth token so old phone cannot control the handed-off device
    {
        uint32_t r1 = esp_random();
        uint32_t r2 = esp_random();
        char next_token[sizeof(s_api_token)] = {};
        snprintf(next_token, sizeof(next_token), "%08lx%08lx", (unsigned long)r1, (unsigned long)r2);
        nvs_handle_t h = 0;
        if (nvs_open("tom_auth", NVS_READWRITE, &h) != ESP_OK) return fail("PAIRING_RESET_FAILED");
        bool ok = nvs_set_str(h, "token", next_token) == ESP_OK && nvs_commit(h) == ESP_OK;
        nvs_close(h);
        if (!ok) return fail("PAIRING_RESET_FAILED");
        if (xTaskCreate(DelayedRestartTask, "tom_rst", 2048, nullptr, 5, nullptr) != pdPASS) {
            return fail("REBOOT_FAILED");
        }
        memcpy(s_api_token, next_token, sizeof(s_api_token));
    }

    TomIdleFace::GetInstance().ShowText("RESET OK", "WIFI SET", 5000);
    httpd_resp_set_type(req, "text/plain");
    httpd_resp_sendstr(req, "OK RESET_REBOOTING");
    return ESP_OK;
}

static void StartLocalOtaServer() {
    if (s_ota_httpd == nullptr) {
        httpd_config_t cfg = HTTPD_DEFAULT_CONFIG();
        cfg.server_port = 8080;
        cfg.ctrl_port = 32770;
        cfg.stack_size = 5120;
        cfg.max_uri_handlers = 14;
        cfg.lru_purge_enable = true;
        cfg.recv_wait_timeout = 30;
        cfg.send_wait_timeout = 15;
        if (httpd_start(&s_ota_httpd, &cfg) == ESP_OK) {
            const httpd_uri_t uris[] = {
                {"/api/status", HTTP_GET, StatusHandler, nullptr},
                {"/api/cmd", HTTP_GET, CmdHandler, nullptr},
                {"/api/toggle", HTTP_GET, ToggleHandler, nullptr},
                {"/api/mic_wav", HTTP_GET, MicWavHandler, nullptr},
                {"/api/lcd/solid", HTTP_GET, LcdSolidHandler, nullptr},
                {"/api/lcd/jpeg", HTTP_POST, LcdJpegHandler, nullptr},
                {"/api/lcd/exit", HTTP_GET, LcdExitHandler, nullptr},
                {"/api/qr", HTTP_GET, QrGetHandler, nullptr},
                {"/api/qr", HTTP_POST, QrPostHandler, nullptr},
                {"/api/factory_reset", HTTP_POST, FactoryResetHandler, nullptr},
                {"/api/upload", HTTP_POST, UploadAssetHandler, nullptr},
                {"/do_update", HTTP_POST, OtaUpdateHandler, nullptr},
                {"/do_update_assets", HTTP_POST, AssetsUpdateHandler, nullptr},
            };
            for (const auto& u : uris) {
                httpd_register_uri_handler(s_ota_httpd, &u);
            }
            ESP_LOGI(TAG, "Local device service ready on port 8080");
        }
    }
    if (s_cast_task == nullptr) {
        xTaskCreatePinnedToCore(VideoCastServerTask, "tom_cast", 4096, nullptr, 6, &s_cast_task, 0);
    }
}

static void OnGotIp(void*, esp_event_base_t, int32_t, void* event_data) {
    auto* ev = static_cast<ip_event_got_ip_t*>(event_data);
    snprintf(s_sta_ip, sizeof(s_sta_ip), IPSTR, IP2STR(&ev->ip_info.ip));
    ESP_LOGI(TAG, "Got STA IP: %s", s_sta_ip);
    esp_ota_mark_app_valid_cancel_rollback();
    StartLocalOtaServer();
}

static void ImportLegacyTomWifiCredentials() {
    auto& ssid_mgr = SsidManager::GetInstance();
    if (!ssid_mgr.GetSsidList().empty()) {
        return;
    }
    nvs_handle_t h = 0;
    if (nvs_open("tom_wifi", NVS_READONLY, &h) != ESP_OK) {
        return;
    }
    char ssid[64] = {0};
    char pass[64] = {0};
    size_t slen = sizeof(ssid);
    size_t plen = sizeof(pass);
    esp_err_t es = nvs_get_str(h, "ssid", ssid, &slen);
    nvs_get_str(h, "pass", pass, &plen);
    nvs_close(h);

    if (es == ESP_OK && ssid[0] != '\0') {
        ESP_LOGI(TAG, "Auto-imported Wi-Fi SSID '%s' from legacy tom_wifi NVS!", ssid);
        ssid_mgr.AddSsid(ssid, pass);
    }
}

}  // namespace

class TalkingTomV27Board : public WifiBoard {
private:
    Display* display_ = nullptr;
    Button boot_button_;
    // [H3 + v1.6.1] 5 presses within 4.5s -> Wi-Fi config (sliding window decoupled from single-click timer!)
    int64_t click_times_[5] = {0};
    int     click_idx_ = 0;
    int64_t pending_single_click_us_ = 0;
    std::atomic<int64_t> pending_voice_wifi_cfg_us_{0};
    std::atomic<bool>    came_from_wifi_cfg_{false};

    void LaunchWifiConfigWithFeedback() {
        auto& bridge = TomSpiBridge::GetInstance();
        bridge.SendSonixText("playEffect(sfx_click)");
        vTaskDelay(pdMS_TO_TICKS(160));
        bridge.SendSonixText("playEffect(sfx_click)");
        TomIdleFace::GetInstance().ShowText("WIFI SET", "TalkingTom", 2500);
        EnterWifiConfigMode();
    }

    void PollBoardTimers() {
        TomIdleFace::GetInstance().Tick();
        int64_t now = esp_timer_get_time();

        // [H3 + v1.6.1] Delayed single-click dispatch after 600ms (NEVER wipes sliding 5-click timestamps!)
        if (pending_single_click_us_ > 0 && now >= pending_single_click_us_) {
            pending_single_click_us_ = 0;
            TomSpiBridge::GetInstance().SendSonixText("playEffect(sfx_click)");
            auto& app = Application::GetInstance();
            if (app.GetDeviceState() == kDeviceStateStarting) {
                EnterWifiConfigMode();
            } else {
                app.ToggleChatState();
            }
        }

        // [H3] Voice "进入配网模式" 3-second delayed entry (lets TTS confirmation finish first)
        int64_t vwc = pending_voice_wifi_cfg_us_.load();
        if (vwc > 0 && now >= vwc) {
            if (pending_voice_wifi_cfg_us_.compare_exchange_strong(vwc, 0)) {
                LaunchWifiConfigWithFeedback();
            }
        }

        // [v1.8.13.21] Auto-exit Upload Turbo 4.5s after last uploaded file finishes
        if (s_upload_turbo.load() && !TomSpiBridge::GetInstance().IsUploadBusy()) {
            int64_t until = s_upload_turbo_until_us.load();
            if (until > 0 && now >= until) {
                ExitUploadTurbo();
            }
        }
    }

    bool RecordClickAndCheckCombo(int64_t now) {
        click_times_[click_idx_ % 5] = now;
        click_idx_++;
        if (click_idx_ >= 5 && (now - click_times_[(click_idx_ - 5) % 5] <= 4500000LL)) {
            click_idx_ = 0;
            memset(click_times_, 0, sizeof(click_times_));
            pending_single_click_us_ = 0;
            ESP_LOGI(TAG, "5-click Wi-Fi config combo detected!");
            LaunchWifiConfigWithFeedback();
            return true;
        }
        return false;
    }

    void TriggerChatOrConfig() {
        TomIdleFace::GetInstance().Exit(true);
        if (IsInWifiConfigMode()) {
            return;
        }
        // A press that dismisses an overlay still belongs to the five-press gesture.
        int64_t now = esp_timer_get_time();
        if (RecordClickAndCheckCombo(now)) return;
        pending_single_click_us_ = 0;
        // [v1.8.13.11 + v1.8.13.15] Short press while LAN Token or User QR is shown dismisses it cleanly!
        if (TomIdleFace::GetInstance().IsTokenShown() || TomIdleFace::GetInstance().IsUserQrShown()) {
            TomIdleFace::GetInstance().HideInfo();
            return;
        }
        // [v1.8.13.12] Short press while Photo/Text Card is held exits live LCD & returns to alive eyes!
        if (s_manual_lcd_hold.exchange(false)) {
            TomSpiBridge::GetInstance().SetLcdLiveMode(false);
            return;
        }
        // Short press during live video casting cleanly stops casting and returns to AI chat!
        if (s_cast_active.load()) {
            s_cast_abort.store(true);
            return;
        }
        // [F2] Short press during offline repeater mode exits back to idle AI mode!
        if (TomRepeater::GetInstance().IsActive()) {
            TomSpiBridge::GetInstance().SendSonixText("playEffect(sfx_click)");
            TomRepeater::GetInstance().Stop();
            return;
        }
        // [v1.8.13.1] Short press during DJ party / MV loop / continuous show immediately stops show & audio!
        if (TomSpiBridge::GetInstance().IsShowPlaying()) {
            TomSpiBridge::GetInstance().StopActiveShow(true);
            TomSync::GetInstance().ClearStickyShow();
            return;
        }
        auto& app = Application::GetInstance();
        // Boot-time press enters Wi-Fi config immediately as before
        if (app.GetDeviceState() == kDeviceStateStarting) {
            click_idx_ = 0;
            pending_single_click_us_ = 0;
            TomSpiBridge::GetInstance().SendSonixText("playEffect(sfx_click)");
            EnterWifiConfigMode();
            return;
        }

        // [F1 + H3] Short press while speaking = INSTANT cut-off + listen (ZERO delay!)
        if (app.GetDeviceState() == kDeviceStateSpeaking) {
            pending_single_click_us_ = 0;
            app.InterruptAndListen();
            return;
        }

        // Hold single-click action for 600ms so rapid 5-click presses don't toggle chat mid-combo
        pending_single_click_us_ = now + 600000LL;
    }

protected:
    // [H2] Rename hotspot & router DHCP hostname to TalkingTom-XXXX!
    virtual std::string GetWifiSsidPrefix() const override { return "TalkingTom"; }

    // [H1 + H4 + K1] Show dual-eye Wi-Fi/Token UI (SoftAP ch11 HT20 & gentle scan handled in local esp-wifi-connect)
    virtual void OnNetworkEvent(NetworkEvent event, const std::string& data = "") override {
        WifiBoard::OnNetworkEvent(event, data);
        auto& face = TomIdleFace::GetInstance();
        if (event == NetworkEvent::WifiConfigModeEnter) {
            s_manual_lcd_hold.store(false);
            came_from_wifi_cfg_.store(true);
            // [v1.8.13.18] Automatically clear cached weather city when re-provisioning Wi-Fi (great for moving cities!)
            face.ClearWeatherGeoCache();
            auto& wm = WifiManager::GetInstance();
            face.ShowWifiConfig(wm.GetApSsid(), wm.GetApWebUrl());
        } else if (event == NetworkEvent::WifiConfigModeExit) {
            face.ShowText("WIFI SET", "CONNECT", 8000);
        } else if (event == NetworkEvent::Connected) {
            if (came_from_wifi_cfg_.exchange(false)) {
                face.ShowWifiOkThenToken(data, s_api_token, s_sta_ip);
            } else if (face.IsInfoActive()) {
                face.ShowText("WIFI OK", data, 2000);
            }
        }
    }

public:
    TalkingTomV27Board() : boot_button_(BOOT_BUTTON_GPIO) {
        BootGuard::SetHealthCheck([]() {
            return s_ota_httpd != nullptr && TomSpiBridge::GetInstance().IsSonixLinkOk();
        });
        BootGuard::Init();
        InitLanAuthToken();
        InitUserQrFromNvs();
        display_ = new NoDisplay();

        auto& bridge = TomSpiBridge::GetInstance();
        bridge.Initialize();

        bridge.SetEarButtonCallback([this]() { TriggerChatOrConfig(); });
        bridge.SetActivityCallback([]() { TomIdleFace::GetInstance().Exit(false); });
        bridge.SetIdleTickCallback([this]() { PollBoardTimers(); });
        bridge.SetNightCheckCallback([]() { return TomIdleFace::GetInstance().IsNightHoursNow(); });
        bridge.SetLowBattBlockedCallback([]() {
            return s_cast_active.load() || s_manual_lcd_hold.load() || s_ota_active.load() ||
                   TomIdleFace::GetInstance().IsInfoActive();
        });
        bridge.SetLowBattVisualCallback([](int pct) {
            TomIdleFace::GetInstance().ShowLowBatteryFlash(pct);
        });
        bridge.SetAutoOffBusyCallback([this]() {
            return (Application::GetInstance().GetDeviceState() != kDeviceStateIdle) ||
                   s_cast_active.load() || s_ota_active.load() || s_powering_off.load() ||
                   s_upload_turbo.load() ||
                   IsInWifiConfigMode() || TomIdleFace::GetInstance().IsInfoActive();
        });
        bridge.SetPowerOffStateCallback([]() -> int {
            auto st = Application::GetInstance().GetDeviceState();
            if (st == kDeviceStateSpeaking || st == kDeviceStateNotifying) return 2;
            if (st == kDeviceStateListening || st == kDeviceStateConnecting) return 1;
            return 0;
        });
        bridge.SetPowerOffPreCleanCallback([]() {
            s_powering_off.store(true);
            s_cast_abort.store(true);
            s_manual_lcd_hold.store(false);
            TomIdleFace::GetInstance().Exit(true);
            TomIdleFace::GetInstance().HideInfo();
            if (TomRepeater::GetInstance().IsActive()) {
                TomRepeater::GetInstance().Stop();
            }
            StopActiveChatAndWait(300);
            auto& asvc = Application::GetInstance().GetAudioService();
            asvc.EnableVoiceProcessing(false);
            asvc.EnableWakeWordDetection(false);
        });
        bridge.SetPowerOffPostCallback([]() {
            s_powering_off.store(false);
        });
        bridge.SetSysActionCallback([this](const std::string& sub) -> bool {
            if (sub == "WIFI_CONFIG") {
                s_manual_lcd_hold.store(false);
                pending_voice_wifi_cfg_us_.store(esp_timer_get_time() + 3000000LL);
                return true;
            }
            if (sub == "SHOW_TOKEN") {
                if (s_cast_active.load()) return false;
                s_manual_lcd_hold.store(false);
                TomIdleFace::GetInstance().ShowToken(s_api_token, 60000, s_sta_ip);
                return true;
            }
            if (sub == "SHOW_QR" || sub == "SHOW_QR:1" || sub == "SHOW_QR:2" || sub == "SHOW_QR:3") {
                if (s_cast_active.load()) return false;
                int req_idx = -1;
                if (sub.size() == 9 && sub[7] == ':') {
                    req_idx = sub[8] - '1';
                }
                UserQrSlot chosen;
                int chosen_idx = -1;
                {
                    std::lock_guard<std::mutex> lk(s_user_qr_mutex);
                    if (req_idx >= 0 && req_idx < kUserQrSlots) {
                        if (!s_user_qr[req_idx].data.empty()) {
                            chosen = s_user_qr[req_idx];
                            chosen_idx = req_idx;
                        }
                    } else {
                        for (int i = 0; i < kUserQrSlots; ++i) {
                            if (!s_user_qr[i].data.empty()) {
                                chosen = s_user_qr[i];
                                chosen_idx = i;
                                break;
                            }
                        }
                    }
                }
                s_manual_lcd_hold.store(false);
                if (chosen_idx < 0 || chosen.data.empty()) {
                    std::string title = (req_idx >= 0) ? ("NO QR " + std::to_string(req_idx + 1)) : "NO QR";
                    TomIdleFace::GetInstance().ShowText(title, "USE APP", 4000);
                    return false;
                }
                TomIdleFace::GetInstance().ShowUserQr(chosen.data, chosen.label, chosen.both, 0);
                return true;
            }
            if (sub == "HIDE_INFO" || sub == "HIDE_TOKEN" || sub == "HIDE_QR") {
                TomIdleFace::GetInstance().HideInfo();
                return true;
            }
            return false;
        });
        bridge.SetIdleFaceCallback([](const std::string& sub) -> bool {
            auto& face = TomIdleFace::GetInstance();
            if (sub == "SHOW" || sub == "ON") {
                return face.ShowNow();
            }
            if (sub == "HIDE" || sub == "OFF") {
                TomSpiBridge::GetInstance().NoteActivity();
                face.Exit(true);
                return true;
            }
            if (sub == "WEATHER") {
                if (face.IsInfoActive() || !face.ShowNow()) return false;
                face.SetWeatherOverride("AUTO");
                face.SetWeatherOverride("REFRESH");
                return true;
            }
            if (sub.rfind("DELAY:", 0) == 0) {
                int sec = std::clamp(atoi(sub.substr(6).c_str()), 0, 3600);
                face.SetDelaySeconds(static_cast<uint16_t>(sec));
                return true;
            }
            if (sub == "NIGHT:ON") {
                face.SetNightModeEnabled(true);
                return true;
            }
            if (sub == "NIGHT:OFF") {
                face.SetNightModeEnabled(false);
                return true;
            }
            return false;
        });
        bridge.SetRepeaterCallback([](const std::string& sub) -> bool {
            auto& rep = TomRepeater::GetInstance();
            if (sub == "START" || sub == "ON") {
                if (s_cast_active.load()) return false;
                TomIdleFace::GetInstance().Exit(true);
                return rep.Start();
            }
            if (sub == "STOP" || sub == "OFF" || sub == "EXIT") {
                rep.Stop();
                return true;
            }
            if (sub == "AUTO_ON") {
                TomRepeater::SetOfflineAutoEnabled(true);
                return true;
            }
            if (sub == "AUTO_OFF") {
                TomRepeater::SetOfflineAutoEnabled(false);
                return true;
            }
            return false;
        });
        boot_button_.OnClick([this]() { TriggerChatOrConfig(); });

        auto& sync = TomSync::GetInstance();
        sync.SetLocalTransport(
            [](const std::string& cmd) { return TomSpiBridge::GetInstance().ExecuteCommand(cmd); },
            []() { return TomSpiBridge::GetInstance().GetStatusSummary(); });
        // [B2] Enable Sonix TOMX v3.1 hardware native lip-sync (MUST be after SetLocalTransport!)
        sync.SetHardwareLipSync(true);
        sync.RegisterMcpTools();

        TomIdleFace::GetInstance().Initialize([]() { return s_cast_active.load() || s_manual_lcd_hold.load(); });

        ESP_LOGI(TAG, "TomOne v1.8.13.26 All-in-One Board initialized");
    }

    virtual bool ShouldSuppressChat() const override {
        return s_cast_active.load() || s_ota_active.load() || s_powering_off.load() ||
               s_chat_stopping.load() || s_upload_turbo.load() || TomRepeater::GetInstance().IsActive();
    }

    virtual bool ShouldSuppressWakeWord() const override {
        return ShouldSuppressChat();
    }

    virtual void OnInterruptSpeaking() override {
        auto& bridge = TomSpiBridge::GetInstance();
        bridge.StopSpeakerStream();
        bridge.ExecuteCommand("SPEAK_END");
    }

    virtual void OnActivationCode(const std::string& code) override {
        s_manual_lcd_hold.store(false);
        TomIdleFace::GetInstance().ShowActivationCode(code);
    }

    virtual void OnActivationDone() override {
        TomIdleFace::GetInstance().HideActivationIfShown();
    }

    virtual void OnDeviceStateChanged(DeviceState new_state) override {
        auto& bridge = TomSpiBridge::GetInstance();
        auto& face = TomIdleFace::GetInstance();
        if (new_state != kDeviceStateSpeaking) {
            face.ExitSingEye();
        }
        if (new_state != kDeviceStateIdle) {
            if (s_manual_lcd_hold.exchange(false)) {
                bridge.SetLcdLiveMode(false);
            }
            face.Exit(false);
            bridge.NoteActivity();
        } else {
            // Reset idle countdown when returning to Idle
            bridge.NoteActivity();
        }
    }

    virtual void OnAudioChannelOpenFailed() override {
        // [F2 optional] Auto-enter offline repeater when server connect fails (NVS tom_cfg:offline_rep, default OFF)
        if (TomRepeater::IsOfflineAutoEnabled() && !s_cast_active.load()) {
            ESP_LOGI(TAG, "Server connect failed + offline_rep enabled -> entering offline repeater!");
            TomRepeater::GetInstance().Start();
        }
    }

    virtual void StartNetwork() override {
        ImportLegacyTomWifiCredentials();
        {
            Settings wifi_settings("wifi", true);
            std::string ota_url = wifi_settings.GetString("ota_url");
            if (ota_url.rfind("http://192.168.", 0) == 0 || ota_url.rfind("http://10.", 0) == 0) {
                ESP_LOGI(TAG, "Clearing temporary local OTA URL: %s", ota_url.c_str());
                wifi_settings.SetString("ota_url", "");
            }
        }
        esp_err_t ev_err = esp_event_loop_create_default();
        if (ev_err != ESP_OK && ev_err != ESP_ERR_INVALID_STATE) {
            ESP_LOGW(TAG, "esp_event_loop_create_default err=%d", (int)ev_err);
        }
        esp_event_handler_register(IP_EVENT, IP_EVENT_STA_GOT_IP, &OnGotIp, nullptr);
        WifiBoard::StartNetwork();
    }

    virtual AudioCodec* GetAudioCodec() override {
        static TomSpiAudioCodec audio_codec;
        return &audio_codec;
    }

    virtual Display* GetDisplay() override {
        return display_;
    }

    virtual bool GetBatteryLevel(int& level, bool& charging, bool& discharging) override {
        auto& bridge = TomSpiBridge::GetInstance();
        int pct = bridge.GetCalibratedBatteryPct();
        if (pct < 0) return false;
        level = pct;
        charging = (bridge.GetCharging() > 0);
        discharging = !charging;
        return true;
    }
};

DECLARE_BOARD(TalkingTomV27Board);
