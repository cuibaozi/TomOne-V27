#include "maintenance_core.h"
#include "wifi_configuration_ap.h"

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

#include <driver/gpio.h>
#include <driver/spi_slave.h>
#include <esp_app_format.h>
#include <esp_event.h>
#include <esp_flash.h>
#include <esp_heap_caps.h>
#include <esp_http_server.h>
#include <esp_log.h>
#include <esp_netif.h>
#include <esp_ota_ops.h>
#include <esp_partition.h>
#include <esp_system.h>
#include <esp_timer.h>
#include <esp_wifi.h>
#include <freertos/FreeRTOS.h>
#include <freertos/semphr.h>
#include <freertos/task.h>
#include <psa/crypto.h>
#include <nvs_flash.h>
#include <soc/gpio_struct.h>

namespace {
constexpr char kTag[] = "TomMaintenance";
constexpr char kTomxSha[] = "881a53991edca0c256b50221d7736503963520a2e82016f13d0f6cb0d5756aeb";
constexpr char kRestoreSha[] = "88e7841d159f97b38a8b0141195abd1c6650a9078182a17c09fcdeb950e17c07";
constexpr uint8_t kHeartbeat[] = {0x83, 0xEF, 0x90, 0x60, 0, 0, 0, 0};
constexpr size_t kDmaSize = 0x2100;
constexpr gpio_num_t kCs = GPIO_NUM_5;
constexpr spi_host_device_t kHost = SPI3_HOST;
using Buffer = std::unique_ptr<uint8_t, decltype(&heap_caps_free)>;
SemaphoreHandle_t s_spi_mutex;
uint8_t* s_tx;
uint8_t* s_rx;
spi_slave_transaction_t s_transaction;
bool s_in_flight;
std::atomic<bool> s_online{false};
std::atomic<bool> s_update_active{false};
std::atomic<bool> s_force_handshake{false};
std::atomic<bool> s_provisioning{false};
std::atomic<bool> s_config_requested{false};
std::atomic<int64_t> s_last_request{0};
std::atomic<uint32_t> s_spi_count{0};
std::atomic<uint32_t> s_spi_bits{0};
std::atomic<uint32_t> s_fw{0};
const esp_partition_t* s_previous;
uint32_t s_flash_size;
Buffer s_wire(nullptr, heap_caps_free);
size_t s_wire_length;
std::string s_wire_sha;
bool s_transferred;
std::unique_ptr<WifiConfigurationAp> s_config_ap;

struct SpiLock {
    bool held;
    explicit SpiLock(TickType_t wait = portMAX_DELAY)
        : held(s_spi_mutex && xSemaphoreTake(s_spi_mutex, wait) == pdTRUE) {}
    ~SpiLock() { if (held) xSemaphoreGive(s_spi_mutex); }
};

void IRAM_ATTR OnSetup(spi_slave_transaction_t*) { GPIO.out_w1tc = 1U << 4; }
void IRAM_ATTR OnDone(spi_slave_transaction_t*) { GPIO.out_w1ts = 1U << 4; }

bool Exchange(uint16_t command, const uint8_t* payload, size_t length,
              std::vector<uint8_t>& reply, uint16_t reply_size = 128) {
    if (!s_tx || !s_rx) return false;
    if (s_in_flight) {
        spi_slave_transaction_t* previous = nullptr;
        if (spi_slave_get_trans_result(kHost, &previous, pdMS_TO_TICKS(300)) != ESP_OK) return false;
        s_in_flight = false;
    }
    size_t total = make_spi_frame(command, payload, length, reply_size, s_tx, kDmaSize);
    if (!total) return false;
    int64_t deadline = esp_timer_get_time() + 500000;
    while (gpio_get_level(kCs) == 0 && esp_timer_get_time() < deadline) vTaskDelay(1);
    std::memset(s_rx, 0, total);
    s_transaction = {};
    s_transaction.length = total * 8;
    s_transaction.tx_buffer = s_tx;
    s_transaction.rx_buffer = s_rx;
    if (spi_slave_queue_trans(kHost, &s_transaction, pdMS_TO_TICKS(200)) != ESP_OK) return false;
    s_in_flight = true;
    spi_slave_transaction_t* done = nullptr;
    if (spi_slave_get_trans_result(kHost, &done, pdMS_TO_TICKS(1800)) != ESP_OK) return false;
    s_in_flight = false;
    s_spi_bits.store(done->trans_len);
    s_spi_count.fetch_add(1);
    if (done->trans_len < total * 8) return false;
    size_t offset = 8 + ((length + 3) & ~size_t(3));
    reply.assign(s_rx + offset, s_rx + offset + reply_size);
    return true;
}

uint16_t ReplyType(const std::vector<uint8_t>& reply, size_t& body) {
    body = 2;
    if (reply.size() < 6) return 0;
    uint16_t type = reply[0] | (uint16_t(reply[1]) << 8);
    if (type == 0) {
        body = 6;
        type = reply[2] | (uint16_t(reply[3]) << 8);
    }
    return type;
}

void DrainScripts(std::vector<uint8_t>& reply) {
    size_t body;
    if (ReplyType(reply, body) != 0x4532 || reply.size() < body + 4) return;
    uint32_t length = maintenance_read32(reply.data() + body);
    if (length > 65536) return;
    for (uint32_t offset = 0; offset < length; offset += 2030) {
        uint32_t request[2] = {offset, 2040};
        if (!Exchange(0x4533, reinterpret_cast<uint8_t*>(request), sizeof(request), reply, 2040)) return;
    }
    uint8_t zero[8] = {};
    Exchange(0x4534, zero, sizeof(zero), reply, 2040);
}

void SpiWorker(void*) {
    bool handshake = false;
    for (;;) {
        {
            SpiLock lock(pdMS_TO_TICKS(30));
            if (lock.held) {
                if (s_force_handshake.exchange(false)) handshake = false;
                std::vector<uint8_t> reply;
                if (Exchange(handshake ? 0x5353 : 0x5354, kHeartbeat, sizeof(kHeartbeat), reply)) {
                    handshake = true;
                    size_t body;
                    if (ReplyType(reply, body) == 0x5353 && reply.size() >= body + 4)
                        s_fw.store(maintenance_read32(reply.data() + body));
                    DrainScripts(reply);
                }
            }
        }
        vTaskDelay(pdMS_TO_TICKS(180));
    }
}

void ReturnPrevious(void*) {
    vTaskDelay(pdMS_TO_TICKS(400));
    esp_app_desc_t description;
    if (s_previous && esp_ota_get_partition_description(s_previous, &description) == ESP_OK &&
        esp_ota_set_boot_partition(s_previous) == ESP_OK) esp_restart();
    vTaskDelete(nullptr);
}

void Restart(void*) {
    vTaskDelay(pdMS_TO_TICKS(500));
    esp_restart();
}

void StartProvisioning() {
    if (s_provisioning.exchange(true)) return;
    s_online.store(false);
    esp_wifi_stop();
    s_config_ap = std::make_unique<WifiConfigurationAp>();
    s_config_ap->SetSsidPrefix("TomOne-Maint");
    s_config_ap->SetLanguage("zh-CN");
    s_config_ap->OnExitRequested([]() {
        xTaskCreate(Restart, "wifi_restart", 2048, nullptr, 3, nullptr);
    });
    s_config_ap->Start();
    ESP_LOGI(kTag, "Connect to %s and open http://192.168.4.1 to configure Wi-Fi",
             s_config_ap->GetSsid().c_str());
}

void RecoveryWorker(void*) {
    int64_t boot = esp_timer_get_time();
    for (;;) {
        vTaskDelay(pdMS_TO_TICKS(1000));
        int64_t now = esp_timer_get_time();
        if (!s_update_active.load() && (s_config_requested.exchange(false) ||
            (!s_online.load() && !s_provisioning.load() && now - boot > 60000000)))
            StartProvisioning();
        if (!s_provisioning.load() && !s_update_active.load() &&
            now - std::max(boot, s_last_request.load()) > 1800000000LL)
            ReturnPrevious(nullptr);
    }
}

void WifiEvent(void*, esp_event_base_t base, int32_t id, void*) {
    if (base == WIFI_EVENT && (id == WIFI_EVENT_STA_START || id == WIFI_EVENT_STA_DISCONNECTED)) {
        s_online.store(false);
        if (!s_provisioning.load()) esp_wifi_connect();
    }
    if (base == IP_EVENT && id == IP_EVENT_STA_GOT_IP) s_online.store(true);
}

bool StartWifi() {
    ESP_ERROR_CHECK(esp_netif_init());
    ESP_ERROR_CHECK(esp_event_loop_create_default());
    esp_netif_create_default_wifi_sta();
    wifi_init_config_t init = WIFI_INIT_CONFIG_DEFAULT();
    ESP_ERROR_CHECK(esp_wifi_init(&init));
    wifi_config_t config = {};
    nvs_handle_t handle;
    bool loaded = false;
    if (nvs_open("wifi", NVS_READONLY, &handle) == ESP_OK) {
        for (int i = 0; i < 10 && !loaded; ++i) {
            char ssid_key[12], password_key[16], ssid[33] = {}, password[65] = {};
            std::snprintf(ssid_key, sizeof(ssid_key), i ? "ssid%d" : "ssid", i);
            std::snprintf(password_key, sizeof(password_key), i ? "password%d" : "password", i);
            size_t ssid_size = sizeof(ssid), password_size = sizeof(password);
            if (nvs_get_str(handle, ssid_key, ssid, &ssid_size) == ESP_OK &&
                nvs_get_str(handle, password_key, password, &password_size) == ESP_OK && ssid[0]) {
                std::memcpy(config.sta.ssid, ssid, std::min(std::strlen(ssid), sizeof(config.sta.ssid)));
                std::memcpy(config.sta.password, password,
                            std::min(std::strlen(password), sizeof(config.sta.password)));
                loaded = true;
            }
        }
        nvs_close(handle);
    }
    if (!loaded && esp_wifi_get_config(WIFI_IF_STA, &config) == ESP_OK) loaded = config.sta.ssid[0];
    ESP_ERROR_CHECK(esp_event_handler_register(WIFI_EVENT, ESP_EVENT_ANY_ID, WifiEvent, nullptr));
    ESP_ERROR_CHECK(esp_event_handler_register(IP_EVENT, IP_EVENT_STA_GOT_IP, WifiEvent, nullptr));
    ESP_ERROR_CHECK(esp_wifi_set_storage(WIFI_STORAGE_RAM));
    if (!loaded) {
        StartProvisioning();
        return true;
    }
    ESP_ERROR_CHECK(esp_wifi_set_mode(WIFI_MODE_STA));
    ESP_ERROR_CHECK(esp_wifi_set_config(WIFI_IF_STA, &config));
    ESP_ERROR_CHECK(esp_wifi_start());
    esp_wifi_set_ps(WIFI_PS_NONE);
    return true;
}

std::string Sha(const uint8_t* data, size_t length) {
    uint8_t digest[32];
    size_t digest_length = 0;
    if (psa_hash_compute(PSA_ALG_SHA_256, data, length, digest, sizeof(digest), &digest_length) != PSA_SUCCESS ||
        digest_length != sizeof(digest)) return "";
    char output[65];
    for (size_t i = 0; i < sizeof(digest); ++i) std::snprintf(output + i * 2, 3, "%02x", digest[i]);
    return output;
}

Buffer Receive(httpd_req_t* request, size_t maximum) {
    Buffer data(nullptr, heap_caps_free);
    if (request->content_len <= 0 || size_t(request->content_len) > maximum) return data;
    data.reset(static_cast<uint8_t*>(heap_caps_malloc(request->content_len, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT)));
    if (!data) return data;
    size_t offset = 0;
    int64_t deadline = esp_timer_get_time() + 180000000;
    while (offset < size_t(request->content_len) && esp_timer_get_time() < deadline) {
        int received = httpd_req_recv(request, reinterpret_cast<char*>(data.get() + offset),
                                      std::min<size_t>(16384, request->content_len - offset));
        if (received == HTTPD_SOCK_ERR_TIMEOUT) continue;
        if (received <= 0) { data.reset(); return data; }
        offset += received;
    }
    if (offset != size_t(request->content_len)) data.reset();
    return data;
}

esp_err_t Json(httpd_req_t* request, const std::string& value) {
    s_last_request.store(esp_timer_get_time());
    httpd_resp_set_type(request, "application/json");
    return httpd_resp_send(request, value.data(), value.size());
}

esp_err_t Fail(httpd_req_t* request, const char* message) {
    httpd_resp_set_status(request, "400 Bad Request");
    return Json(request, std::string("{\"error\":\"") + message + "\"}");
}

esp_err_t Info(httpd_req_t* request) {
    const esp_partition_t* running = esp_ota_get_running_partition();
    char line[512];
    std::snprintf(line, sizeof(line),
        "{\"version\":\"tomone-maint-2\",\"running\":\"%s\",\"next\":\"%s\","
        "\"flash_bytes\":%lu,\"psram_free\":%u,\"spi_count\":%lu,\"spi_bits\":%lu,"
        "\"sonix_fw\":%lu,\"wire_staged\":%s,\"transferred\":%s,\"provisioning\":%s,\"partitions\":[",
        running ? running->label : "", s_previous ? s_previous->label : "",
        static_cast<unsigned long>(s_flash_size), heap_caps_get_free_size(MALLOC_CAP_SPIRAM),
        static_cast<unsigned long>(s_spi_count.load()), static_cast<unsigned long>(s_spi_bits.load()),
        static_cast<unsigned long>(s_fw.load()), s_wire ? "true" : "false", s_transferred ? "true" : "false",
        s_provisioning.load() ? "true" : "false");
    std::string result = line;
    bool first = true;
    esp_partition_iterator_t iterator = esp_partition_find(ESP_PARTITION_TYPE_ANY, ESP_PARTITION_SUBTYPE_ANY, nullptr);
    while (iterator) {
        const esp_partition_t* p = esp_partition_get(iterator);
        std::snprintf(line, sizeof(line), "%s{\"label\":\"%s\",\"type\":%u,\"subtype\":%u,\"offset\":%lu,\"size\":%lu}",
            first ? "" : ",", p->label, p->type, p->subtype,
            static_cast<unsigned long>(p->address), static_cast<unsigned long>(p->size));
        result += line;
        first = false;
        iterator = esp_partition_next(iterator);
    }
    result += "]}";
    return Json(request, result);
}

esp_err_t Backup(httpd_req_t* request) {
    s_last_request.store(esp_timer_get_time());
    Buffer chunk(static_cast<uint8_t*>(heap_caps_malloc(4096, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT)), heap_caps_free);
    if (!chunk) return Fail(request, "no backup buffer");
    httpd_resp_set_type(request, "application/octet-stream");
    for (uint32_t offset = 0; offset < s_flash_size; offset += 4096) {
        size_t count = std::min<uint32_t>(4096, s_flash_size - offset);
        if (esp_flash_read(esp_flash_default_chip, chunk.get(), offset, count) != ESP_OK ||
            httpd_resp_send_chunk(request, reinterpret_cast<char*>(chunk.get()), count) != ESP_OK) return ESP_FAIL;
    }
    return httpd_resp_send_chunk(request, nullptr, 0);
}

esp_err_t Rpc(httpd_req_t* request) {
    char query[96] = {}, command_text[12] = {}, reply_text[12] = {};
    if (httpd_req_get_url_query_str(request, query, sizeof(query)) != ESP_OK ||
        httpd_query_key_value(query, "command", command_text, sizeof(command_text)) != ESP_OK)
        return Fail(request, "command required");
    char* end;
    unsigned long command = std::strtoul(command_text, &end, 16);
    if (*end || command > 65535) return Fail(request, "bad command");
    bool allowed = command == 0x5353 || command == 0x5354 || command == 0x4530 ||
        (command >= 0x4540 && command <= 0x4542) || (command >= 0x5361 && command <= 0x5364);
    if (!allowed) return Fail(request, "command is not available through RPC");
    uint16_t reply_size = 128;
    if (httpd_query_key_value(query, "reply", reply_text, sizeof(reply_text)) == ESP_OK) {
        unsigned long value = std::strtoul(reply_text, &end, 10);
        if (*end || value < 8 || value > 2040) return Fail(request, "bad reply size");
        reply_size = value;
    }
    auto data = Receive(request, 4096);
    if (!data) return Fail(request, "bad payload");
    SpiLock lock;
    std::vector<uint8_t> reply;
    if (!lock.held || !Exchange(command, data.get(), request->content_len, reply, reply_size))
        return Fail(request, "SPI transaction did not complete");
    s_last_request.store(esp_timer_get_time());
    httpd_resp_set_type(request, "application/octet-stream");
    return httpd_resp_send(request, reinterpret_cast<const char*>(reply.data()), reply.size());
}

esp_err_t Stage(httpd_req_t* request) {
    auto data = Receive(request, 0x70004);
    uint32_t range[3];
    if (!data || !validate_sonix_wire(data.get(), request->content_len, range))
        return Fail(request, "invalid Sonix transport or load-region CRC");
    std::string hash = Sha(data.get(), request->content_len);
    if (hash != kTomxSha && hash != kRestoreSha) return Fail(request, "use a published reference SPI package");
    s_wire = std::move(data);
    s_wire_length = request->content_len;
    s_wire_sha = hash;
    s_transferred = false;
    char report[256];
    std::snprintf(report, sizeof(report), "{\"sha256\":\"%s\",\"write_start\":%lu,\"write_end\":%lu,\"bytes\":%u,\"flash_written\":false}",
        hash.c_str(), static_cast<unsigned long>(range[0]), static_cast<unsigned long>(range[1]), s_wire_length);
    return Json(request, report);
}

esp_err_t Transfer(httpd_req_t* request) {
    if (!s_wire) return Fail(request, "stage a package first");
    bool apply = std::strcmp(request->uri, "/sonix/apply") == 0;
    if (apply && !s_transferred) return Fail(request, "transfer and verify the staged file first");
    SpiLock lock;
    if (!lock.held) return Fail(request, "SPI unavailable");
    s_update_active.store(true);
    std::vector<uint8_t> reply;
    constexpr char filename[] = "tomone.sfw";
    bool ok = Exchange(0x5340, reinterpret_cast<const uint8_t*>(filename), sizeof(filename), reply);
    uint32_t first_ack = ok && reply.size() >= 4 ? maintenance_read32(reply.data()) : 0xFFFFFFFF;
    ok = ok && first_ack == 1;
    size_t sent = 0;
    size_t chunks_acked = 0;
    for (; ok && sent < s_wire_length;) {
        size_t count = std::min<size_t>(4096, s_wire_length - sent);
        ok = Exchange(0x5341, s_wire.get() + sent, count, reply);
        if (ok) ok = verify_firmware_chunk_ack(sent == 0, count, reply.data(), reply.size());
        if (ok) chunks_acked++;
        sent += ok ? count : 0;
    }
    uint32_t checksum = maintenance_sum(s_wire.get(), s_wire_length);
    if (!apply) checksum ^= 0xA5A5A5A5;
    bool close_completed = false;
    uint32_t close_ack = 0xFFFFFFFF;
    if (ok) {
        close_completed = Exchange(0x5342, reinterpret_cast<uint8_t*>(&checksum), sizeof(checksum), reply);
        if (close_completed && reply.size() >= 4) close_ack = maintenance_read32(reply.data());
    }
    if (apply && ok) s_force_handshake.store(true);
    s_transferred = !apply && ok && close_completed && close_ack == 0;
    s_update_active.store(false);
    char report[384];
    std::snprintf(report, sizeof(report),
        "{\"sha256\":\"%s\",\"sent\":%u,\"chunks_acked\":%u,\"open_raw\":%lu,\"close_completed\":%s,\"close_raw\":%lu,\"checksum_intentionally_invalid\":%s,\"restart_expected\":%s,\"transfer_verified\":%s}",
        s_wire_sha.c_str(), sent, chunks_acked, static_cast<unsigned long>(first_ack), close_completed ? "true" : "false",
        static_cast<unsigned long>(close_ack), apply ? "false" : "true", apply && ok ? "true" : "false",
        s_transferred ? "true" : "false");
    if (!ok) httpd_resp_set_status(request, "502 Bad Gateway");
    return Json(request, report);
}

bool HeaderShaMatches(httpd_req_t* request, const uint8_t* data, size_t length) {
    char expected[65];
    return httpd_req_get_hdr_value_str(request, "X-Image-SHA256", expected, sizeof(expected)) == ESP_OK &&
           std::strlen(expected) == 64 && Sha(data, length) == expected;
}

esp_err_t Assets(httpd_req_t* request) {
    const esp_partition_t* partition = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_ANY, "assets");
    if (!partition)
        partition = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_ANY, "spiffs");
    if (!partition) return Fail(request, "assets partition is missing");
    auto data = Receive(request, partition->size);
    if (!data || !HeaderShaMatches(request, data.get(), request->content_len)) return Fail(request, "asset digest mismatch");
    size_t erase = (request->content_len + 4095) & ~size_t(4095);
    if (erase > partition->size || esp_partition_erase_range(partition, 0, erase) != ESP_OK ||
        esp_partition_write(partition, 0, data.get(), request->content_len) != ESP_OK) return Fail(request, "asset write failed");
    Buffer readback(static_cast<uint8_t*>(heap_caps_malloc(request->content_len, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT)), heap_caps_free);
    if (!readback || esp_partition_read(partition, 0, readback.get(), request->content_len) != ESP_OK ||
        Sha(readback.get(), request->content_len) != Sha(data.get(), request->content_len)) return Fail(request, "asset readback failed");
    return Json(request, "{\"written\":true,\"readback_matches\":true}");
}

esp_err_t Update(httpd_req_t* request) {
    const esp_partition_t* partition = esp_ota_get_next_update_partition(nullptr);
    if (!partition) return Fail(request, "no inactive application");
    auto data = Receive(request, partition->size);
    if (!data || data.get()[0] != 0xE9 || !HeaderShaMatches(request, data.get(), request->content_len))
        return Fail(request, "application size or digest mismatch");
    esp_ota_handle_t handle;
    if (esp_ota_begin(partition, request->content_len, &handle) != ESP_OK) return Fail(request, "OTA begin failed");
    esp_err_t result = esp_ota_write(handle, data.get(), request->content_len);
    if (result != ESP_OK) { esp_ota_abort(handle); return Fail(request, "OTA write failed"); }
    if (esp_ota_end(handle) != ESP_OK || esp_ota_set_boot_partition(partition) != ESP_OK)
        return Fail(request, "application validation failed");
    Json(request, "{\"written\":true,\"rebooting\":true}");
    vTaskDelay(pdMS_TO_TICKS(400));
    esp_restart();
    return ESP_OK;
}

esp_err_t Return(httpd_req_t* request) {
    Json(request, "{\"returning\":true}");
    xTaskCreate(ReturnPrevious, "return", 3072, nullptr, 3, nullptr);
    return ESP_OK;
}

esp_err_t WifiSetup(httpd_req_t* request) {
    if (s_update_active.load()) return Fail(request, "finish the active update first");
    s_config_requested.store(true);
    return Json(request, "{\"configure_wifi\":true,\"portal\":\"http://192.168.4.1\"}");
}

esp_err_t Pair(httpd_req_t* request) {
    auto data = Receive(request, 16);
    if (!data || request->content_len != 16) return Fail(request, "pairing value must contain 16 hex characters");
    char token[17] = {};
    for (size_t i = 0; i < 16; ++i) {
        char value = static_cast<char>(data.get()[i]);
        if (!((value >= '0' && value <= '9') || (value >= 'a' && value <= 'f')))
            return Fail(request, "invalid pairing value");
        token[i] = value;
    }
    nvs_handle_t handle;
    if (nvs_open("tom_auth", NVS_READWRITE, &handle) != ESP_OK) return Fail(request, "cannot open pairing storage");
    esp_err_t result = nvs_set_str(handle, "token", token);
    if (result == ESP_OK) result = nvs_commit(handle);
    nvs_close(handle);
    if (result != ESP_OK) return Fail(request, "pairing storage failed");
    return Json(request, "{\"stored\":true}");
}

void StartHttp() {
    httpd_config_t config = HTTPD_DEFAULT_CONFIG();
    config.server_port = 8080;
    config.ctrl_port = 32770;
    config.stack_size = 8192;
    config.max_uri_handlers = 12;
    config.recv_wait_timeout = 15;
    config.send_wait_timeout = 15;
    config.lru_purge_enable = true;
    httpd_handle_t server;
    ESP_ERROR_CHECK(httpd_start(&server, &config));
    const httpd_uri_t routes[] = {
        {.uri = "/status", .method = HTTP_GET, .handler = Info, .user_ctx = nullptr},
        {.uri = "/backup.bin", .method = HTTP_GET, .handler = Backup, .user_ctx = nullptr},
        {.uri = "/spi", .method = HTTP_POST, .handler = Rpc, .user_ctx = nullptr},
        {.uri = "/sonix/stage", .method = HTTP_POST, .handler = Stage, .user_ctx = nullptr},
        {.uri = "/sonix/transfer", .method = HTTP_POST, .handler = Transfer, .user_ctx = nullptr},
        {.uri = "/sonix/apply", .method = HTTP_POST, .handler = Transfer, .user_ctx = nullptr},
        {.uri = "/assets", .method = HTTP_POST, .handler = Assets, .user_ctx = nullptr},
        {.uri = "/do_update", .method = HTTP_POST, .handler = Update, .user_ctx = nullptr},
        {.uri = "/return", .method = HTTP_POST, .handler = Return, .user_ctx = nullptr},
        {.uri = "/pair", .method = HTTP_POST, .handler = Pair, .user_ctx = nullptr},
        {.uri = "/wifi/setup", .method = HTTP_POST, .handler = WifiSetup, .user_ctx = nullptr},
    };
    for (const auto& route : routes) ESP_ERROR_CHECK(httpd_register_uri_handler(server, &route));
}
}  // namespace

extern "C" void app_main() {
    s_previous = esp_ota_get_next_update_partition(nullptr);
    esp_flash_get_size(esp_flash_default_chip, &s_flash_size);
    if (nvs_flash_init() != ESP_OK) { ReturnPrevious(nullptr); return; }
    if (psa_crypto_init() != PSA_SUCCESS) { ReturnPrevious(nullptr); return; }
    s_spi_mutex = xSemaphoreCreateMutex();
    s_tx = static_cast<uint8_t*>(heap_caps_malloc(kDmaSize, MALLOC_CAP_DMA | MALLOC_CAP_INTERNAL));
    s_rx = static_cast<uint8_t*>(heap_caps_malloc(kDmaSize, MALLOC_CAP_DMA | MALLOC_CAP_INTERNAL));
    if (!s_spi_mutex || !s_tx || !s_rx) { ReturnPrevious(nullptr); return; }
    gpio_set_level(GPIO_NUM_4, 1);
    gpio_config_t ready = {};
    ready.pin_bit_mask = 1ULL << 4;
    ready.mode = GPIO_MODE_OUTPUT;
    ESP_ERROR_CHECK(gpio_config(&ready));
    gpio_set_level(GPIO_NUM_4, 1);
    spi_bus_config_t bus = {};
    bus.mosi_io_num = 23;
    bus.miso_io_num = 19;
    bus.sclk_io_num = 18;
    bus.quadwp_io_num = -1;
    bus.quadhd_io_num = -1;
    bus.max_transfer_sz = kDmaSize;
    spi_slave_interface_config_t slave = {};
    slave.spics_io_num = kCs;
    slave.mode = 0;
    slave.queue_size = 1;
    slave.post_setup_cb = OnSetup;
    slave.post_trans_cb = OnDone;
    if (spi_slave_initialize(kHost, &bus, &slave, SPI_DMA_CH_AUTO) != ESP_OK) { ReturnPrevious(nullptr); return; }
    xTaskCreatePinnedToCore(SpiWorker, "sonix_spi", 4096, nullptr, 8, nullptr, 1);
    if (!StartWifi()) { ReturnPrevious(nullptr); return; }
    StartHttp();
    xTaskCreate(RecoveryWorker, "recovery", 4096, nullptr, 2, nullptr);
    esp_ota_mark_app_valid_cancel_rollback();
    ESP_LOGI(kTag, "TomOne maintenance application ready");
}
