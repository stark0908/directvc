#include "capture.h"

#include <glib.h>
#include <math.h>
#include <string.h>

#include <algorithm>
#include <condition_variable>
#include <mutex>
#include <vector>

#include "api/video/i420_buffer.h"
#include "door.h"
#include "modules/desktop_capture/desktop_capture_options.h"
#include "modules/desktop_capture/desktop_frame.h"
#include "modules/video_capture/video_capture_factory.h"
#include "rtc_base/time_utils.h"
#include "third_party/libyuv/include/libyuv.h"

using namespace webrtc;

namespace {
// A new call may begin while the one before is still closing, and the camera can only be open once.
std::mutex cameraLock;
std::condition_variable cameraFree;
bool cameraTaken = false;

constexpr TimeDelta cameraCheck = TimeDelta::Seconds(3);
constexpr int smallestSide = 128; // what video chips accept for H.265

/** Webcams that send JPEG pictures use all values from 0 to 255; video calls expect 16 to 235. */
void limitRange(I420Buffer &picture)
{
    const auto each = [](uint8_t *data, int stride, int width, int height, int scale, int offset) {
        for (int row = 0; row < height; row++, data += stride)
            for (int x = 0; x < width; x++)
                data[x] = uint8_t((data[x] * scale + offset) >> 16);
    };
    // y' = 16 + y * 219 / 255 and c' = 128 + (c - 128) * 224 / 255, in 1/65536 steps and rounded.
    each(picture.MutableDataY(), picture.StrideY(), picture.width(), picture.height(), 56284, (16 << 16) + 32768);
    for (uint8_t *plane : {picture.MutableDataU(), picture.MutableDataV()})
        each(plane, picture.StrideU(), picture.ChromaWidth(), picture.ChromaHeight(), 57569, (128 << 16) - 128 * 57569 + 32768);
}
}

void PictureSource::limit(int width, int height, int fps)
{
    const std::pair<int, int> wide{std::max(width, height), std::min(width, height)}, tall{wide.second, wide.first};
    video_adapter()->OnOutputFormatRequest(wide, width * height, tall, width * height, fps);
}

void PictureSource::push(const scoped_refptr<VideoFrameBuffer> &picture, VideoRotation rotation)
{
    const int64_t now = TimeMicros();
    int width, height, cropWidth, cropHeight, x, y;
    if (!AdaptFrame(picture->width(), picture->height(), now, &width, &height, &cropWidth, &cropHeight, &x, &y))
        return;
    auto out = picture;
    if (width != picture->width() || height != picture->height())
        out = picture->CropAndScale(x, y, cropWidth, cropHeight, width, height);
    if (width < smallestSide || height < smallestSide) { // such as a shared toolbar
        auto padded = I420Buffer::Create(std::max(width, smallestSide), std::max(height, smallestSide));
        I420Buffer::SetBlack(padded.get());
        const auto from = out->ToI420();
        libyuv::I420Copy(from->DataY(), from->StrideY(), from->DataU(), from->StrideU(), from->DataV(), from->StrideV(),
            padded->MutableDataY(), padded->StrideY(), padded->MutableDataU(), padded->StrideU(), padded->MutableDataV(), padded->StrideV(), width, height);
        out = padded;
    }
    OnFrame(VideoFrame::Builder().set_video_frame_buffer(out).set_rotation(rotation).set_timestamp_us(now).build());
}

Capture::Capture(scoped_refptr<PictureSource> out, bool fake, Event event)
    : m_out(std::move(out)), m_fake(fake), m_event(std::move(event)), m_thread(Thread::Create())
{
    m_thread->SetName("capture", nullptr);
    m_thread->Start();
    // The system's answers about a shared screen must arrive on this thread, not in the window's.
    m_thread->BlockingCall([this] {
        m_context = g_main_context_new();
        g_main_context_push_thread_default(m_context);
    });
}

Capture::~Capture()
{
    m_thread->BlockingCall([this] {
        closeCamera();
        closeScreen();
        g_main_context_pop_thread_default(m_context);
        g_main_context_unref(m_context);
    });
    m_thread->Stop();
}

void Capture::show(int source, int width, int height, int fps)
{
    m_thread->PostTask([this, wanted = Wanted{source, width, height, fps}] {
        const bool same = m_cameraOpen && wanted.source == DV_SOURCE_CAMERA && wanted.width == m_wanted.width
            && wanted.height == m_wanted.height && wanted.fps == m_wanted.fps;
        m_wanted = wanted;
        if (same)
            return;
        closeCamera();
        if (wanted.source == DV_SOURCE_CAMERA)
            openCamera();
    });
}

void Capture::nextCamera()
{
    m_thread->PostTask([this] {
        if (!m_cameraOpen)
            return;
        m_device++;
        closeCamera();
        openCamera();
    });
}

void Capture::openCamera()
{
    {
        std::unique_lock lock(cameraLock);
        if (!m_fake && !cameraFree.wait_for(lock, std::chrono::seconds(3), [] { return !cameraTaken; }))
            return m_event(DV_ENGINE_CAMERA_LOST, 0, "");
        cameraTaken = cameraTaken || !m_fake;
    }
    m_cameraOpen = true;
    const int generation = ++m_cameraGeneration;
    if (m_fake)
        return drawFake(generation, 0);

    const std::unique_ptr<VideoCaptureModule::DeviceInfo> info(VideoCaptureFactory::CreateDeviceInfo());
    const int count = info ? int(info->NumberOfDevices()) : 0;
    bool open = false;
    // If one cannot be used, the next one may.
    for (int attempt = 0; attempt < count && !open; attempt++) {
        m_device = (m_device + (attempt > 0)) % count;
        char name[256], id[1024];
        VideoCaptureCapability wanted, best;
        wanted.width = m_wanted.width;
        wanted.height = m_wanted.height;
        wanted.maxFPS = m_wanted.fps;
        wanted.videoType = VideoType::kI420;
        if (info->GetDeviceName(uint32_t(m_device), name, sizeof name, id, sizeof id) != 0
            || info->GetBestMatchedCapability(id, wanted, best) < 0)
            continue;
        m_camera = VideoCaptureFactory::Create(id);
        if (!m_camera)
            continue;
        m_camera->RegisterCaptureDataCallback(static_cast<VideoSinkInterface<VideoFrame> *>(this));
        m_cameraFullRange = best.videoType == VideoType::kMJPEG;
        open = m_camera->StartCapture(best) == 0;
        if (!open) {
            m_camera->DeRegisterCaptureDataCallback();
            m_camera = nullptr;
        }
    }
    if (!open) {
        closeCamera();
        return m_event(DV_ENGINE_CAMERA_LOST, 0, "");
    }
    m_cameraPictures = 1; // the first check is a whole period away
    watchCamera(generation);
}

/** An unplugged or blocked camera gives no error, only no more pictures. */
void Capture::watchCamera(int generation)
{
    if (generation != m_cameraGeneration || !m_cameraOpen)
        return;
    if (m_cameraPictures.exchange(0) == 0) {
        closeCamera();
        return m_event(DV_ENGINE_CAMERA_LOST, 0, "");
    }
    m_thread->PostDelayedTask([this, generation] { watchCamera(generation); }, cameraCheck);
}

void Capture::closeCamera()
{
    if (!m_cameraOpen)
        return;
    m_cameraOpen = false;
    if (m_camera) {
        m_camera->StopCapture();
        m_camera->DeRegisterCaptureDataCallback();
        m_camera = nullptr;
    }
    if (!m_fake) {
        const std::lock_guard lock(cameraLock);
        cameraTaken = false;
        cameraFree.notify_all();
    }
}

void Capture::OnFrame(const VideoFrame &frame)
{
    m_cameraPictures++;
    auto picture = I420Buffer::Copy(*frame.video_frame_buffer()->ToI420());
    if (m_cameraFullRange)
        limitRange(*picture);
    m_out->push(picture, frame.rotation());
}

/** A moving picture with its number as 16 black or white squares along the top, for tests. */
void Capture::drawFake(int generation, int number)
{
    if (generation != m_cameraGeneration || !m_cameraOpen)
        return;
    const int width = m_wanted.width, height = m_wanted.height;
    auto picture = I420Buffer::Create(width, height);
    for (int y = 0; y < height; y++) {
        uint8_t *row = picture->MutableDataY() + y * picture->StrideY();
        for (int x = 0; x < width; x++)
            row[x] = uint8_t(60 + (((x + number * 4) / 64 + y / 64) & 1) * 60 + ((x + y) & 63));
    }
    for (int y = 0; y < height / 2; y++) {
        memset(picture->MutableDataU() + y * picture->StrideU(), 90 + y * 70 / height, size_t(width / 2));
        memset(picture->MutableDataV() + y * picture->StrideV(), 150 - y * 60 / height, size_t(width / 2));
    }
    const int square = width / 16;
    for (int bit = 0; bit < 16; bit++)
        for (int y = 0; y < square; y++)
            memset(picture->MutableDataY() + y * picture->StrideY() + bit * square, (number >> bit) & 1 ? 235 : 16, size_t(square));
    m_out->push(picture, m_device % 2 ? kVideoRotation_90 : kVideoRotation_0);
    m_thread->PostDelayedHighPrecisionTask([this, generation, number] { drawFake(generation, number + 1); }, TimeDelta::Millis(1000 / m_wanted.fps));
}

void Capture::pickScreen(bool on)
{
    m_thread->PostTask([this, on] {
        closeScreen();
        if (!on)
            return;
        if (m_fake)
            return drawFakeScreen(++m_screenGeneration, 0);
        auto options = DesktopCaptureOptions::CreateDefault();
        options.set_allow_pipewire(true);
        options.set_prefer_cursor_embedded(true);
        m_screen = DesktopCapturer::CreateGenericCapturer(options);
        if (!m_screen)
            return m_event(DV_ENGINE_SCREEN_STOPPED, 0, "");
        m_screen->SetMaxFrameRate(30);
        m_screen->Start(this); // the system now asks the user
        readScreen(++m_screenGeneration);
    });
}

/** A shared strip like a toolbar, lower than what the video chip accepts, for tests. */
void Capture::drawFakeScreen(int generation, int number)
{
    if (generation != m_screenGeneration)
        return;
    auto frame = std::make_unique<BasicDesktopFrame>(DesktopSize(1200, 50));
    for (int y = 0; y < 50; y++)
        memset(frame->data() + y * frame->stride(), (number * 4 + y) & 0xff, size_t(frame->stride()));
    OnCaptureResult(DesktopCapturer::Result::SUCCESS, std::move(frame));
    m_thread->PostDelayedHighPrecisionTask([this, generation, number] { drawFakeScreen(generation, number + 1); }, TimeDelta::Millis(33));
}

void Capture::readAnswers()
{
    while (g_main_context_iteration(m_context, false)) { }
}

void Capture::closeScreen()
{
    m_screen = nullptr;
    readAnswers();
    m_screenGeneration++;
    m_screenWidth = m_screenHeight = 0;
    m_screenGone = false;
}

void Capture::readScreen(int generation)
{
    if (generation != m_screenGeneration || !m_screen)
        return;
    readAnswers();
    m_screen->CaptureFrame();
    if (m_screenGone) {
        closeScreen();
        return m_event(DV_ENGINE_SCREEN_STOPPED, 0, "");
    }
    m_thread->PostDelayedHighPrecisionTask([this, generation] { readScreen(generation); }, TimeDelta::Millis(33));
}

void Capture::OnCaptureResult(DesktopCapturer::Result result, std::unique_ptr<DesktopFrame> frame)
{
    if (result == DesktopCapturer::Result::ERROR_PERMANENT)
        m_screenGone = true; // the capturer is still running its own code here
    if (result != DesktopCapturer::Result::SUCCESS || !frame)
        return;
    const int width = frame->size().width() & ~1, height = frame->size().height() & ~1;
    if (width < 2 || height < 2)
        return;
    if (width != m_screenWidth || height != m_screenHeight) {
        m_screenWidth = width;
        m_screenHeight = height;
        m_event(DV_ENGINE_SCREEN_STARTED, width, std::to_string(height));
    }
    if (m_wanted.source != DV_SOURCE_SCREEN)
        return; // picked, but not to be sent yet
    auto picture = I420Buffer::Create(width, height);
    libyuv::ARGBToI420(frame->data(), frame->stride(), picture->MutableDataY(), picture->StrideY(), picture->MutableDataU(),
        picture->StrideU(), picture->MutableDataV(), picture->StrideV(), width, height);
    m_out->push(picture, kVideoRotation_0);
}
