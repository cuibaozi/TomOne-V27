#ifndef ESP_WAKE_WORD_H
#define ESP_WAKE_WORD_H

#include <esp_wn_iface.h>
#include <esp_wn_models.h>
#include <model_path.h>

#include <string>
#include <vector>
#include <functional>
#include <atomic>
#include <mutex>

#include <freertos/FreeRTOS.h>
#include <freertos/semphr.h>
#include <freertos/task.h>

#include "audio_codec.h"
#include "wake_word.h"

class EspWakeWord : public WakeWord {
public:
    EspWakeWord();
    ~EspWakeWord();

    bool Initialize(AudioCodec* codec, srmodel_list_t* models_list);
    void Feed(const std::vector<int16_t>& data);
    void OnWakeWordDetected(std::function<void(const std::string& wake_word)> callback);
    void Start();
    void Stop();
    size_t GetFeedSize();
    void EncodeWakeWordData();
    bool GetWakeWordOpus(std::vector<uint8_t>& opus);
    const std::string& GetLastDetectedWakeWord() const { return last_detected_wake_word_; }
    std::vector<std::string> GetWakeWords() const override;
    bool SetSensitivity(int sensitivity) override;
    int GetSensitivity() const override { return sensitivity_.load(); }
    float GetActiveThreshold() const override { return active_threshold_.load(); }

private:
    struct WnInstance {
        esp_wn_iface_t *iface = nullptr;
        model_iface_data_t *data = nullptr;
        int chunksize = 512;
        float orig_thr = 0.63f;
    };
    static float ComputeThreshold(float orig_thr, int sensitivity);
    static int LoadSensitivityFromNvs();
    std::atomic<int> sensitivity_{60};
    std::atomic<float> active_threshold_{0.57f};
    static void Core0WorkerEntry(void* arg);
    void Core0WorkerLoop();

    std::vector<WnInstance> instances_;
    srmodel_list_t *wakenet_model_ = nullptr;
    bool owns_models_ = false;
    AudioCodec* codec_ = nullptr;
    std::atomic<bool> running_ = false;

    // Parallel Core 0 worker for 2nd WakeNet9 model ("你好喵伴") so dual wake words run 100% real-time!
    TaskHandle_t wn2_task_ = nullptr;
    SemaphoreHandle_t wn2_start_sem_ = nullptr;
    SemaphoreHandle_t wn2_done_sem_ = nullptr;
    SemaphoreHandle_t wn2_exit_sem_ = nullptr;
    std::atomic<bool> wn2_stop_{false};
    std::atomic<int> wn2_result_{0};
    std::vector<int16_t> wn2_chunk_;

    std::function<void(const std::string& wake_word)> wake_word_detected_callback_;
    std::string last_detected_wake_word_;
    // Per-instance buffers so wn9s (480/512) and wn9 (512) work cleanly side-by-side
    std::vector<int16_t> wn0_buf_;
    std::vector<int16_t> wn1_buf_;
    // 4-chunk (~128ms) pre-roll + minimum-statistics noise floor for Core 0 2nd model ("你好喵伴")
    // Keeps 0-flush 16kHz continuous stream in idle while delivering unbroken speech to model #1!
    static constexpr int kPreRollChunks = 4;
    std::vector<std::vector<int16_t>> wn1_preroll_;
    int wn1_preroll_idx_ = 0;
    int wn1_preroll_cnt_ = 0;
    int wn1_active_chunks_ = 0;
    float noise_floor_ = 280.0f;
    float wn1_win_min_ = 9999.0f;
    int wn1_win_cnt_ = 0;
    std::mutex input_buffer_mutex_;
};

#endif
