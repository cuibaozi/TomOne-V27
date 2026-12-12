#include "boot_guard.h"

#include <esp_app_format.h>
#include <esp_log.h>
#include <esp_ota_ops.h>
#include <esp_partition.h>
#include <esp_system.h>
#include <esp_timer.h>
#include <nvs.h>
#include <string.h>

static const char* TAG = "boot_guard";

namespace {

constexpr const char* kNs = "otaguard";
constexpr const char* kKeyTries = "tries";
constexpr const char* kKeySwitched = "switched";
constexpr int kMaxTries = 3;
constexpr int kGoodAfterMs = 20000;

void ReadU8(const char* key, uint8_t& value) {
    nvs_handle_t h;
    if (nvs_open(kNs, NVS_READONLY, &h) != ESP_OK) {
        return;
    }
    nvs_get_u8(h, key, &value);
    nvs_close(h);
}

void WriteU8(const char* key, uint8_t value) {
    nvs_handle_t h;
    if (nvs_open(kNs, NVS_READWRITE, &h) != ESP_OK) {
        return;
    }
    nvs_set_u8(h, key, value);
    nvs_commit(h);
    nvs_close(h);
}

bool HasValidApp(const esp_partition_t* part) {
    if (part == nullptr) {
        return false;
    }
    esp_app_desc_t desc;
    return esp_ota_get_partition_description(part, &desc) == ESP_OK;
}

bool (*s_health)() = nullptr;

void OnGoodTimer(void*) {
    if (s_health != nullptr && !s_health()) {
        ESP_LOGE(TAG, "health check failed, keep try counter untouched");
        return;
    }
    WriteU8(kKeyTries, 0);
    WriteU8(kKeySwitched, 0);
    ESP_LOGI(TAG, "boot stable, try counter cleared");
}

}  // namespace

void BootGuard::SetHealthCheck(bool (*fn)()) {
    s_health = fn;
}

void BootGuard::MarkGood() {
    WriteU8(kKeyTries, 0);
    WriteU8(kKeySwitched, 0);
}

void BootGuard::Init() {
    const esp_partition_t* running = esp_ota_get_running_partition();
    if (running == nullptr ||
        (running->subtype != ESP_PARTITION_SUBTYPE_APP_OTA_0 &&
         running->subtype != ESP_PARTITION_SUBTYPE_APP_OTA_1)) {
        ESP_LOGI(TAG, "not running from an OTA slot, guard idle");
        return;
    }

    uint8_t tries = 0;
    uint8_t switched = 0;
    ReadU8(kKeyTries, tries);
    ReadU8(kKeySwitched, switched);
    ESP_LOGI(TAG, "slot=%s tries=%u switched=%u", running->label, tries, switched);

    if (tries >= kMaxTries && switched == 0) {
        // 先回另一个 OTA 分区；那个不可用就退回 factory 里的原厂固件
        const esp_partition_t* target = esp_ota_get_next_update_partition(nullptr);
        bool target_is_factory = false;
        if (!HasValidApp(target)) {
            target = esp_partition_find_first(ESP_PARTITION_TYPE_APP,
                                              ESP_PARTITION_SUBTYPE_APP_FACTORY, nullptr);
            target_is_factory = true;
        }
        if (HasValidApp(target)) {
            ESP_LOGW(TAG, "%u failed boots, falling back to %s", tries, target->label);
            // 回 OTA 分区时把 switched 置 1，避免两个坏固件来回弹；
            // 回 factory 时清零，给下一次刷进来的固件重新机会。
            WriteU8(kKeySwitched, target_is_factory ? 0 : 1);
            WriteU8(kKeyTries, 0);
            if (esp_ota_set_boot_partition(target) == ESP_OK) {
                esp_restart();
            }
        } else {
            ESP_LOGE(TAG, "no valid fallback app, staying here");
        }
    }

    WriteU8(kKeyTries, tries + 1);

    esp_timer_handle_t timer = nullptr;
    esp_timer_create_args_t args = {};
    args.callback = OnGoodTimer;
    args.name = "boot_good";
    if (esp_timer_create(&args, &timer) == ESP_OK) {
        esp_timer_start_once(timer, (uint64_t)kGoodAfterMs * 1000);
    }
}
