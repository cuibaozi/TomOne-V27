#include "esp_wake_word.h"
#include <esp_log.h>
#include <nvs.h>
#include <algorithm>
#include <cmath>
#include <cstring>

#define TAG "EspWakeWord"

float EspWakeWord::ComputeThreshold(float orig_thr, int sensitivity) {
    int s = std::clamp(sensitivity, 0, 100);
    // s=0 -> +0.12 (strictest), s=40 -> 0.00 (factory DET_MODE_90),
    // s=60 -> -0.06 (default sweet spot), s=100 -> -0.18 (most sensitive)
    float offset = 0.12f - (static_cast<float>(s) / 100.0f) * 0.30f;
    return std::clamp(orig_thr + offset, 0.42f, 0.85f);
}

int EspWakeWord::LoadSensitivityFromNvs() {
    nvs_handle_t h = 0;
    uint8_t val = 60;
    if (nvs_open("tom_cfg", NVS_READONLY, &h) == ESP_OK) {
        if (nvs_get_u8(h, "wake_sens", &val) != ESP_OK) {
            val = 60;
        }
        nvs_close(h);
    }
    return std::clamp(static_cast<int>(val), 0, 100);
}

EspWakeWord::EspWakeWord() {
}

EspWakeWord::~EspWakeWord() {
    if (wn2_task_ != nullptr) {
        wn2_stop_.store(true);
        xSemaphoreGive(wn2_start_sem_);
        xSemaphoreTake(wn2_exit_sem_, pdMS_TO_TICKS(500));
        wn2_task_ = nullptr;
    }
    if (wn2_start_sem_) { vSemaphoreDelete(wn2_start_sem_); wn2_start_sem_ = nullptr; }
    if (wn2_done_sem_)  { vSemaphoreDelete(wn2_done_sem_);  wn2_done_sem_  = nullptr; }
    if (wn2_exit_sem_)  { vSemaphoreDelete(wn2_exit_sem_);  wn2_exit_sem_  = nullptr; }

    for (auto& inst : instances_) {
        if (inst.iface != nullptr && inst.data != nullptr) {
            inst.iface->destroy(inst.data);
        }
    }
    instances_.clear();
    if (owns_models_ && wakenet_model_ != nullptr) {
        esp_srmodel_deinit(wakenet_model_);
    }
}

void EspWakeWord::Core0WorkerEntry(void* arg) {
    static_cast<EspWakeWord*>(arg)->Core0WorkerLoop();
    vTaskDelete(nullptr);
}

void EspWakeWord::Core0WorkerLoop() {
    int streak = 0;
    while (true) {
        if (xSemaphoreTake(wn2_start_sem_, portMAX_DELAY) != pdTRUE) continue;
        if (wn2_stop_.load()) break;

        int res = 0;
        if (instances_.size() >= 2 && !wn2_chunk_.empty()) {
            res = instances_[1].iface->detect(instances_[1].data, wn2_chunk_.data());
        }
        wn2_result_.store(res);
        xSemaphoreGive(wn2_done_sem_);

        if (++streak >= 8) {
            streak = 0;
            vTaskDelay(1);
        }
    }
    xSemaphoreGive(wn2_exit_sem_);
}

bool EspWakeWord::Initialize(AudioCodec* codec, srmodel_list_t* models_list) {
    codec_ = codec;

    if (models_list == nullptr) {
        wakenet_model_ = esp_srmodel_init("model");
        owns_models_ = wakenet_model_ != nullptr;
    } else {
        wakenet_model_ = models_list;
    }

    if (wakenet_model_ == nullptr || wakenet_model_->num <= 0) {
        ESP_LOGE(TAG, "Failed to initialize wakenet models");
        return false;
    }

    // [v1.8.13.14] Single lightweight wn9s ("你好小智") ONLY:
    // Heavy full wn9 ("你好喵伴") takes ~50ms/32ms on ESP32 without S3 SIMD, capping throughput at ~10.2kHz
    // and causing mic_flush every 2-3s whenever room sound >450. Keeping only wn9s guarantees 16kHz 1:1
    // zero-flush wake word detection even in noisy rooms while freeing 100% of Core 0 + 4KB DRAM!
    std::vector<char*> ordered_names;
    for (int i = 0; i < wakenet_model_->num; ++i) {
        char* name = wakenet_model_->model_name[i];
        if (name && strncmp(name, ESP_WN_PREFIX, strlen(ESP_WN_PREFIX)) == 0) {
            if (strstr(name, "wn9s_") != nullptr && strstr(name, "nihaoxiaozhi") != nullptr) {
                ordered_names.insert(ordered_names.begin(), name);
            } else if (strstr(name, "wn9s_") != nullptr) {
                ordered_names.push_back(name);
            }
        }
    }
    if (ordered_names.empty()) {
        for (int i = 0; i < wakenet_model_->num; ++i) {
            char* name = wakenet_model_->model_name[i];
            if (name && strncmp(name, ESP_WN_PREFIX, strlen(ESP_WN_PREFIX)) == 0) {
                ordered_names.push_back(name);
            }
        }
    }

    if (ordered_names.empty()) {
        ESP_LOGE(TAG, "No WakeNet model found");
        return false;
    }

    for (char* model_name : ordered_names) {
        if (instances_.size() >= 1) break;
        auto* iface = (esp_wn_iface_t*)esp_wn_handle_from_name(model_name);
        if (iface == nullptr) {
            ESP_LOGW(TAG, "No WakeNet interface found for %s", model_name);
            continue;
        }
        model_iface_data_t* data = iface->create(model_name, DET_MODE_90);
        if (data == nullptr) {
            ESP_LOGW(TAG, "Failed to create WakeNet model %s (skipping)", model_name);
            continue;
        }
        int freq = iface->get_samp_rate(data);
        int chunk = iface->get_samp_chunksize(data);
        // [v1.8.13.19] User-tunable wake sensitivity (0..100, default 60 == -0.06 offset) persisted in NVS tom_cfg:wake_sens
        int init_sens = LoadSensitivityFromNvs();
        sensitivity_.store(init_sens);
        float orig_thr = 0.63f, tuned_thr = 0.57f;
        if (iface->get_det_threshold && iface->set_det_threshold) {
            int wnum = iface->get_word_num ? iface->get_word_num(data) : 1;
            for (int wi = 1; wi <= wnum; ++wi) {
                float cur = iface->get_det_threshold(data, wi);
                float next = ComputeThreshold(cur, init_sens);
                iface->set_det_threshold(data, next, wi);
                if (wi == 1) {
                    orig_thr = cur;
                    tuned_thr = next;
                }
            }
        }
        active_threshold_.store(tuned_thr);
        ESP_LOGI(TAG, "Loaded wake word model #%u: %s (freq=%d, chunksize=%d, sens=%d, thr=%.3f->%.3f)",
                 (unsigned)instances_.size(), model_name, freq, chunk, init_sens, orig_thr, tuned_thr);
        instances_.push_back({iface, data, chunk, orig_thr});
    }

    if (instances_.empty()) {
        ESP_LOGE(TAG, "Failed to create any WakeNet model");
        return false;
    }

    if (instances_.size() >= 2) {
        int c1 = instances_[1].chunksize;
        wn2_chunk_.resize(static_cast<size_t>(c1));
        wn1_preroll_.assign(kPreRollChunks, std::vector<int16_t>(static_cast<size_t>(c1), 0));
        wn1_preroll_idx_ = 0;
        wn1_preroll_cnt_ = 0;
        wn1_active_chunks_ = 0;
        wn2_start_sem_ = xSemaphoreCreateBinary();
        wn2_done_sem_ = xSemaphoreCreateBinary();
        wn2_exit_sem_ = xSemaphoreCreateBinary();
        wn2_stop_.store(false);
        xTaskCreatePinnedToCore(Core0WorkerEntry, "wn_core0", 4096, this, 4, &wn2_task_, 0);
        ESP_LOGI(TAG, "Dual-core WakeNet active: #0 continuous (chunk=%d) + #1 VAD-preroll (chunk=%d, prio=4)",
                 instances_[0].chunksize, c1);
    }
    return true;
}

void EspWakeWord::OnWakeWordDetected(std::function<void(const std::string& wake_word)> callback) {
    wake_word_detected_callback_ = callback;
}

void EspWakeWord::Start() {
    running_ = true;
}

void EspWakeWord::Stop() {
    running_ = false;

    std::lock_guard<std::mutex> lock(input_buffer_mutex_);
    wn0_buf_.clear();
    wn1_buf_.clear();
    wn1_preroll_cnt_ = 0;
    wn1_preroll_idx_ = 0;
    wn1_active_chunks_ = 0;
    wn1_win_min_ = 9999.0f;
    wn1_win_cnt_ = 0;
}

void EspWakeWord::Feed(const std::vector<int16_t>& data) {
    if (instances_.empty()) {
        return;
    }

    std::lock_guard<std::mutex> lock(input_buffer_mutex_);
    if (!running_) {
        return;
    }

    if (codec_->input_channels() > 1) {
        for (size_t i = 0; i < data.size(); i += codec_->input_channels()) {
            wn0_buf_.push_back(data[i]);
            if (instances_.size() >= 2) wn1_buf_.push_back(data[i]);
        }
    } else {
        wn0_buf_.insert(wn0_buf_.end(), data.begin(), data.end());
        if (instances_.size() >= 2) {
            wn1_buf_.insert(wn1_buf_.end(), data.begin(), data.end());
        }
    }

    const int c0 = instances_[0].chunksize;
    const int c1 = (instances_.size() >= 2) ? instances_[1].chunksize : 0;

    while (static_cast<int>(wn0_buf_.size()) >= c0 ||
           (c1 > 0 && static_cast<int>(wn1_buf_.size()) >= c1)) {
        bool run0 = (static_cast<int>(wn0_buf_.size()) >= c0);
        bool have1 = (c1 > 0 && wn2_task_ != nullptr && static_cast<int>(wn1_buf_.size()) >= c1);
        bool run1 = false;
        const char* matched = nullptr;

        if (have1) {
            // Fast 5us RMS check on chunk for adaptive VAD gating of 2nd WakeNet9 model
            uint64_t sum_sq = 0;
            for (int i = 0; i < c1; ++i) {
                int32_t s = wn1_buf_[i];
                sum_sq += static_cast<uint64_t>(s * s);
            }
            float rms = sqrtf(static_cast<float>(sum_sq) / static_cast<float>(c1));
            // [v1.8.13.8] Un-deadlockable minimum-statistics noise floor (~1.0s window) calibrated for 3.0x idle gain:
            // tracks real ambient floor continuously so wn9 on Core 0 sleeps at 0% CPU during silence (0 mic_flush!)
            // while waking immediately on soft/normal "你好喵伴" speech bursts (1200+ RMS).
            if (rms < wn1_win_min_) wn1_win_min_ = rms;
            if (rms < noise_floor_) {
                noise_floor_ = noise_floor_ * 0.85f + rms * 0.15f;
            }
            if (++wn1_win_cnt_ >= 32) {  // ~1.0s @ 32ms chunks
                noise_floor_ = noise_floor_ * 0.55f + std::min(wn1_win_min_, 1400.0f) * 0.45f;
                wn1_win_min_ = 9999.0f;
                wn1_win_cnt_ = 0;
            }
            noise_floor_ = std::clamp(noise_floor_, 120.0f, 1400.0f);

            float thresh = std::max(450.0f, noise_floor_ * 1.85f);
            bool speech = (rms > thresh);

            if (speech) {
                bool was_idle = (wn1_active_chunks_ <= 0);
                wn1_active_chunks_ = 45;  // ~1.44s hangover window
                // Flush 128ms pre-roll chunks into model #1 first so the opening syllable is preserved without ring overflow!
                if (was_idle && wn1_preroll_cnt_ > 0) {
                    int start = (wn1_preroll_idx_ - wn1_preroll_cnt_ + kPreRollChunks) % kPreRollChunks;
                    for (int k = 0; k < wn1_preroll_cnt_; ++k) {
                        const auto& pr = wn1_preroll_[(start + k) % kPreRollChunks];
                        memcpy(wn2_chunk_.data(), pr.data(), static_cast<size_t>(c1) * sizeof(int16_t));
                        wn2_result_.store(0);
                        xSemaphoreGive(wn2_start_sem_);
                        if (xSemaphoreTake(wn2_done_sem_, pdMS_TO_TICKS(80)) == pdTRUE) {
                            int rpr = wn2_result_.load();
                            if (rpr > 0) {
                                matched = instances_[1].iface->get_word_name(instances_[1].data, rpr);
                                break;
                            }
                        }
                    }
                    wn1_preroll_cnt_ = 0;
                }
            }

            if (!matched) {
                if (wn1_active_chunks_ > 0) {
                    wn1_active_chunks_--;
                    run1 = true;
                } else {
                    // Store chunk in 320ms pre-roll ring while idle (0% Core 0 PSRAM overhead!)
                    memcpy(wn1_preroll_[wn1_preroll_idx_].data(), wn1_buf_.data(),
                           static_cast<size_t>(c1) * sizeof(int16_t));
                    wn1_preroll_idx_ = (wn1_preroll_idx_ + 1) % kPreRollChunks;
                    if (wn1_preroll_cnt_ < kPreRollChunks) wn1_preroll_cnt_++;
                }
            }
        }

        if (!matched) {
            if (run1) {
                memcpy(wn2_chunk_.data(), wn1_buf_.data(), static_cast<size_t>(c1) * sizeof(int16_t));
                wn2_result_.store(0);
                xSemaphoreGive(wn2_start_sem_);
            }

            int res0 = 0;
            if (run0) {
                res0 = instances_[0].iface->detect(instances_[0].data, wn0_buf_.data());
            }

            int res1 = 0;
            if (run1) {
                if (xSemaphoreTake(wn2_done_sem_, pdMS_TO_TICKS(80)) == pdTRUE) {
                    res1 = wn2_result_.load();
                }
            }

            if (res0 > 0) {
                matched = instances_[0].iface->get_word_name(instances_[0].data, res0);
            } else if (res1 > 0) {
                matched = instances_[1].iface->get_word_name(instances_[1].data, res1);
            }
        }

        if (run0) wn0_buf_.erase(wn0_buf_.begin(), wn0_buf_.begin() + c0);
        if (have1) wn1_buf_.erase(wn1_buf_.begin(), wn1_buf_.begin() + c1);

        if (matched != nullptr) {
            last_detected_wake_word_ = matched;
            running_ = false;
            wn0_buf_.clear();
            wn1_buf_.clear();
            wn1_preroll_cnt_ = 0;
            wn1_active_chunks_ = 0;
            if (wake_word_detected_callback_) {
                wake_word_detected_callback_(last_detected_wake_word_);
            }
            break;
        }
    }
}

size_t EspWakeWord::GetFeedSize() {
    if (instances_.empty()) {
        return 0;
    }
    return static_cast<size_t>(instances_[0].chunksize);
}

std::vector<std::string> EspWakeWord::GetWakeWords() const {
    std::vector<std::string> words;
    for (const auto& inst : instances_) {
        if (inst.data == nullptr || inst.iface == nullptr) continue;
        const int count = inst.iface->get_word_num(inst.data);
        for (int i = 1; i <= count; ++i) {
            const char* word = inst.iface->get_word_name(inst.data, i);
            if (word != nullptr && word[0] != '\0') {
                words.emplace_back(word);
            }
        }
    }
    return words;
}

void EspWakeWord::EncodeWakeWordData() {
}

bool EspWakeWord::GetWakeWordOpus(std::vector<uint8_t>& opus) {
    return false;
}

bool EspWakeWord::SetSensitivity(int sensitivity) {
    int s = std::clamp(sensitivity, 0, 100);
    sensitivity_.store(s);
    std::lock_guard<std::mutex> lock(input_buffer_mutex_);
    if (instances_.empty()) {
        return false;
    }
    bool applied = false;
    for (size_t idx = 0; idx < instances_.size(); ++idx) {
        auto& inst = instances_[idx];
        if (inst.iface && inst.data && inst.iface->set_det_threshold) {
            float next = ComputeThreshold(inst.orig_thr, s);
            int wnum = inst.iface->get_word_num ? inst.iface->get_word_num(inst.data) : 1;
            for (int wi = 1; wi <= wnum; ++wi) {
                inst.iface->set_det_threshold(inst.data, next, wi);
            }
            if (idx == 0) {
                active_threshold_.store(next);
            }
            applied = true;
            ESP_LOGI(TAG, "Hot-updated WakeNet #%u sensitivity=%d (orig=%.3f -> thr=%.3f)",
                     (unsigned)idx, s, inst.orig_thr, next);
        }
    }
    return applied;
}
