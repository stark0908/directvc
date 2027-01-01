#include "fake_sound.h"

#include <math.h>
#include <stdio.h>

#include <atomic>
#include <chrono>
#include <mutex>
#include <random>
#include <thread>

#include "api/make_ref_counted.h"
#include "modules/audio_device/include/audio_device_default.h"

using namespace webrtc;

namespace {
class FakeSound : public webrtc_impl::AudioDeviceModuleDefault<AudioDeviceModule>
{
public:
    ~FakeSound() override { Terminate(); }

    int32_t RegisterAudioCallback(AudioTransport *callback) override
    {
        const std::lock_guard lock(m_lock);
        m_callback = callback;
        return 0;
    }
    int32_t Init() override
    {
        if (!m_running.exchange(true))
            m_thread = std::thread([this] { run(); });
        return 0;
    }
    int32_t Terminate() override
    {
        if (m_running.exchange(false))
            m_thread.join();
        return 0;
    }
    bool Initialized() const override { return m_running; }
    int32_t StartRecording() override { m_recording = true; return 0; }
    int32_t StopRecording() override { m_recording = false; return 0; }
    bool Recording() const override { return m_recording; }
    bool RecordingIsInitialized() const override { return m_recording; }
    int32_t StartPlayout() override { m_playing = true; return 0; }
    int32_t StopPlayout() override { m_playing = false; return 0; }
    bool Playing() const override { return m_playing; }
    bool PlayoutIsInitialized() const override { return m_playing; }

private:
    void run()
    {
        constexpr int rate = 48000, samples = rate / 100;
        int16_t data[samples];
        double heard = 0, pitch = 150, waves[8] = {};
        std::minstd_rand random{std::random_device{}()};
        auto next = std::chrono::steady_clock::now();
        for (int step = 0; m_running; step++) {
            std::this_thread::sleep_until(next += std::chrono::milliseconds(10));
            const std::lock_guard lock(m_lock);
            if (m_recording && m_callback) {
                // Like speech: short syllables of changing height with pauses. Anything steadier, or the
                // same on both sides, would rightly be removed as noise or echo.
                if (step % 20 == 0)
                    pitch = 120 + random() % 180;
                const double loud = step % 20 < 14 ? sin(M_PI * (step % 20) / 14.0) : 0;
                for (int n = 0; n < samples; n++) {
                    double sum = 0;
                    for (int k = 0; k < 8; k++) {
                        waves[k] = fmod(waves[k] + 2 * M_PI * pitch * (k + 1) / rate, 2 * M_PI);
                        sum += sin(waves[k]) / (k + 1);
                    }
                    data[n] = int16_t(9000 * loud * sum);
                }
                uint32_t level = 0;
                m_callback->RecordedDataIsAvailable(data, samples, 2, 1, rate, 0, 0, 0, false, level);
            }
            if (m_playing && m_callback) {
                size_t count = 0;
                int64_t elapsed = 0, ntp = 0;
                m_callback->NeedMorePlayData(samples, 2, 1, rate, data, count, &elapsed, &ntp);
                for (size_t n = 0; n < count; n++)
                    heard += double(data[n]) * data[n];
            }
            if (step % 100 == 99) {
                fprintf(stderr, "SOUND %.0f\n", sqrt(heard / rate));
                heard = 0;
            }
        }
    }

    std::mutex m_lock;
    AudioTransport *m_callback = nullptr;
    std::thread m_thread;
    std::atomic<bool> m_running{false}, m_recording{false}, m_playing{false};
};
}

scoped_refptr<AudioDeviceModule> createFakeSound() { return make_ref_counted<FakeSound>(); }
