#pragma once
#include <atomic>
#include <functional>
#include <memory>
#include <string>

#include "api/scoped_refptr.h"
#include "api/video/adapted_video_track_source.h"
#include "modules/desktop_capture/desktop_capturer.h"
#include "modules/video_capture/video_capture.h"
#include "rtc_base/thread.h"

typedef struct _GMainContext GMainContext;

/** The pictures this laptop sends, already limited to the size and rate the call can carry. */
class PictureSource : public webrtc::AdaptedVideoTrackSource
{
public:
    PictureSource() : AdaptedVideoTrackSource(2) {}
    void limit(int width, int height, int fps);
    void push(const webrtc::scoped_refptr<webrtc::VideoFrameBuffer> &picture, webrtc::VideoRotation rotation);

    bool is_screencast() const override { return false; }
    std::optional<bool> needs_denoising() const override { return false; }
    SourceState state() const override { return kLive; }
    bool remote() const override { return false; }
};

/** Feeds a [PictureSource] from the camera or from a screen the user picked. Works on its own thread. */
class Capture : webrtc::VideoSinkInterface<webrtc::VideoFrame>, webrtc::DesktopCapturer::Callback
{
public:
    /** [event] gets a DV_ENGINE_* kind with its number and extra text. */
    using Event = std::function<void(int kind, int number, const std::string &extra)>;
    Capture(webrtc::scoped_refptr<PictureSource> out, bool fake, Event event);
    ~Capture() override;

    void show(int source, int width, int height, int fps);
    void nextCamera();
    void pickScreen(bool on);

private:
    struct Wanted { int source = 0, width = 0, height = 0, fps = 0; };

    void openCamera();
    void closeCamera();
    void drawFake(int generation, int number);
    void watchCamera(int generation);
    void closeScreen();
    void readAnswers();
    void readScreen(int generation);
    void drawFakeScreen(int generation, int number);
    void OnFrame(const webrtc::VideoFrame &frame) override;
    void OnCaptureResult(webrtc::DesktopCapturer::Result result, std::unique_ptr<webrtc::DesktopFrame> frame) override;

    const webrtc::scoped_refptr<PictureSource> m_out;
    const bool m_fake;
    const Event m_event;
    const std::unique_ptr<webrtc::Thread> m_thread;

    // Used on m_thread only, except for the atomic ones.
    Wanted m_wanted;
    int m_device = 0;
    bool m_cameraOpen = false;
    int m_cameraGeneration = 0;
    webrtc::scoped_refptr<webrtc::VideoCaptureModule> m_camera;
    std::atomic<int> m_cameraPictures{0};
    std::atomic<bool> m_cameraFullRange{false};
    GMainContext *m_context = nullptr;
    std::unique_ptr<webrtc::DesktopCapturer> m_screen;
    int m_screenGeneration = 0;
    int m_screenWidth = 0, m_screenHeight = 0;
    bool m_screenGone = false;
};
