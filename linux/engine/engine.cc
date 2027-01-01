#include "engine.h"

#include <atomic>
#include <map>
#include <memory>
#include <mutex>
#include <sstream>
#include <string>
#include <utility>

#include "api/audio/create_audio_device_module.h"
#include "api/create_modular_peer_connection_factory.h"
#include "api/enable_media_with_defaults.h"
#include "api/environment/environment_factory.h"
#include "api/field_trials.h"
#include "api/jsep.h"
#include "api/make_ref_counted.h"
#include "api/peer_connection_interface.h"
#include "api/set_local_description_observer_interface.h"
#include "api/set_remote_description_observer_interface.h"
#include "api/stats/rtc_stats_collector_callback.h"
#include "api/stats/rtc_stats_report.h"
#include "capture.h"
#include "codecs.h"
#include "fake_sound.h"
#include "rtc_base/ssl_adapter.h"
#include "rtc_base/thread.h"

using namespace webrtc;

namespace {
engine_host host;
std::mutex showing; // held while a picture is handed over, so none arrives after its engine is hidden
long long shown = 0;

void report(long long id, int kind, long long request = 0, int number = 0, const std::string &extra = {}, const std::string &text = {})
{
    host.event(id, kind, request, number, extra.c_str(), text.c_str());
}

/** Hands pictures to the window while their engine is the shown one. */
class Screen : public VideoSinkInterface<VideoFrame>
{
public:
    Screen(long long id, bool remote) : m_id(id), m_remote(remote) {}
    void OnFrame(const VideoFrame &frame) override
    {
        const std::lock_guard lock(showing);
        if (shown != m_id)
            return;
        const auto buffer = frame.video_frame_buffer();
        picture_view view{};
        view.width = buffer->width();
        view.height = buffer->height();
        view.rotation = frame.rotation();
        if (const auto colors = frame.color_space()) {
            view.bt709 = colors->matrix() == ColorSpace::MatrixID::kBT709;
            view.full_range = colors->range() == ColorSpace::RangeID::kFull;
        }
        if (buffer->type() == VideoFrameBuffer::Type::kNV12) {
            const auto *nv12 = buffer->GetNV12();
            view.y = nv12->DataY();
            view.u = nv12->DataUV();
            view.y_stride = nv12->StrideY();
            view.u_stride = nv12->StrideUV();
            return host.picture(host.ctx, m_remote, &view);
        }
        const auto i420 = buffer->ToI420();
        if (!i420)
            return;
        view.y = i420->DataY();
        view.u = i420->DataU();
        view.v = i420->DataV();
        view.y_stride = i420->StrideY();
        view.u_stride = i420->StrideU();
        view.v_stride = i420->StrideV();
        host.picture(host.ctx, m_remote, &view);
    }

private:
    const long long m_id;
    const bool m_remote;
};

/** The answer to one request. Used once. */
class Answer : public CreateSessionDescriptionObserver, public SetLocalDescriptionObserverInterface,
               public SetRemoteDescriptionObserverInterface, public RTCStatsCollectorCallback
{
public:
    Answer(long long id, long long request) : m_id(id), m_request(request) {}

    void OnSuccess(SessionDescriptionInterface *made) override
    {
        const std::unique_ptr<SessionDescriptionInterface> description(made);
        std::string text;
        description->ToString(&text) ? done(text) : failed("description");
    }
    void OnFailure(RTCError error) override { failed(error.message()); }
    void OnSetLocalDescriptionComplete(RTCError error) override { error.ok() ? done() : failed(error.message()); }
    void OnSetRemoteDescriptionComplete(RTCError error) override { error.ok() ? done() : failed(error.message()); }
    void OnStatsDelivered(const scoped_refptr<const RTCStatsReport> &all) override { done(all->ToJson()); }

    void failed(const std::string &why) { report(m_id, DV_ENGINE_FAILED, m_request, 0, {}, why); }

private:
    void done(const std::string &text = {}) { report(m_id, DV_ENGINE_DONE, m_request, 0, {}, text); }

    const long long m_id, m_request;
};

class Engine : PeerConnectionObserver, DataChannelObserver
{
public:
    Engine(long long id, const dv_engine_config &config)
        : m_id(id), m_local(id, false), m_remote(id, true), m_network(Thread::CreateWithSocketServer()), m_signaling(Thread::Create())
    {
        m_network->SetName("network", nullptr);
        m_network->Start();
        m_signaling->SetName("signaling", nullptr);
        m_signaling->Start();

        PeerConnectionFactoryDependencies parts;
        const Environment env = CreateEnvironment(std::make_unique<FieldTrials>(config.field_trials));
        parts.env = env;
        parts.network_thread = m_network.get();
        parts.signaling_thread = m_signaling.get();
        // The network thread is also WebRTC's worker thread, where the sound device must be made.
        parts.adm = m_network->BlockingCall([&] {
            return host.fake_devices ? createFakeSound() : CreateAudioDeviceModule(env, AudioDeviceModule::kPlatformDefaultAudio);
        });
        parts.video_encoder_factory = createEncoders(host.chip, [id] { report(id, DV_ENGINE_ENCODER_LOST); });
        parts.video_decoder_factory = createDecoders(host.chip, [id] { report(id, DV_ENGINE_DECODER_LOST); });
        EnableMediaWithDefaults(parts);
        m_factory = CreateModularPeerConnectionFactory(std::move(parts));
    }

    ~Engine() override
    {
        m_capture.reset();
        if (m_channel)
            m_channel->UnregisterObserver();
        if (m_connection)
            m_connection->Close();
        m_channel = nullptr;
        m_audio = nullptr;
        m_video = nullptr;
        m_videoSender = nullptr;
        m_remoteVideo = nullptr;
        m_connection = nullptr;
        m_factory = nullptr;
        m_signaling->Stop();
        m_network->Stop();
    }

    bool open(bool offerer, const dv_engine_config &config)
    {
        if (!m_factory)
            return false;
        PeerConnectionInterface::RTCConfiguration rtc;
        std::istringstream servers(config.stun_servers);
        for (std::string url; servers >> url;) {
            PeerConnectionInterface::IceServer server;
            server.urls.push_back(url);
            rtc.servers.push_back(server);
        }
        rtc.sdp_semantics = SdpSemantics::kUnifiedPlan;
        rtc.bundle_policy = PeerConnectionInterface::kBundlePolicyMaxBundle;
        rtc.rtcp_mux_policy = PeerConnectionInterface::kRtcpMuxPolicyRequire;
        rtc.continual_gathering_policy = PeerConnectionInterface::GATHER_CONTINUALLY;
        rtc.tcp_candidate_policy = PeerConnectionInterface::kTcpCandidatePolicyDisabled;
        rtc.ice_candidate_pool_size = config.candidate_pool_size;
        rtc.max_ipv6_networks = config.max_ipv6_networks;
        rtc.ice_connection_receiving_timeout = config.receiving_timeout_ms;
        rtc.ice_backup_candidate_pair_ping_interval = config.backup_ping_interval_ms;
        // Only AES-256-GCM. The patch of this WebRTC makes AES-256 possible at all.
        CryptoOptions crypto;
        crypto.srtp.enable_gcm_crypto_suites = true;
        crypto.srtp.prefer_gcm_crypto_suites = true;
        crypto.srtp.enable_aes128_sha1_80_crypto_cipher = false;
        crypto.srtp.enable_aes128_sha1_32_crypto_cipher = false;
        crypto.srtp.enable_encrypted_rtp_header_extensions = true;
        rtc.crypto_options = crypto;

        auto made = m_factory->CreatePeerConnectionOrError(rtc, PeerConnectionDependencies(this));
        if (!made.ok())
            return false;
        m_connection = made.MoveValue();

        // Both stay off until the shared logic has checked the encryption.
        AudioOptions sound;
        sound.echo_cancellation = sound.noise_suppression = sound.auto_gain_control = sound.highpass_filter = true;
        m_audio = m_factory->CreateAudioTrack("directvc_audio", m_factory->CreateAudioSource(sound).get());
        m_audio->set_enabled(false);
        m_source = make_ref_counted<PictureSource>();
        m_video = m_factory->CreateVideoTrack(m_source, "directvc_video");
        m_video->set_enabled(false);
        m_video->AddOrUpdateSink(&m_local, VideoSinkWants());
        const auto audio = m_connection->AddTrack(m_audio, {"directvc_stream"});
        const auto video = m_connection->AddTrack(m_video, {"directvc_stream"});
        if (!audio.ok() || !video.ok())
            return false;
        m_videoSender = video.value();

        RtpParameters sending = audio.value()->GetParameters();
        for (auto &encoding : sending.encodings) {
            encoding.min_bitrate_bps = encoding.max_bitrate_bps = config.audio_bitrate;
            encoding.bitrate_priority = config.audio_priority;
        }
        audio.value()->SetParameters(sending);

        if (offerer) {
            DataChannelInit ordered;
            auto channel = m_connection->CreateDataChannelOrError("directvc-control", &ordered);
            if (!channel.ok())
                return false;
            use(channel.MoveValue());
        }
        m_capture = std::make_unique<Capture>(m_source, host.fake_devices, [id = m_id](int kind, int number, const std::string &extra) {
            report(id, kind, 0, number, extra);
        });
        return true;
    }

    /** Ends what the user would notice at once: pictures, camera and sound. The rest may take a moment. */
    void mute()
    {
        if (m_video)
            m_video->RemoveSink(&m_local);
        if (m_audio)
            m_audio->set_enabled(false);
        if (m_video)
            m_video->set_enabled(false);
    }

    void create(long long request, bool offer, bool iceRestart)
    {
        PeerConnectionInterface::RTCOfferAnswerOptions options;
        options.offer_to_receive_audio = options.offer_to_receive_video = 1;
        options.ice_restart = iceRestart;
        const auto answer = make_ref_counted<Answer>(m_id, request);
        offer ? m_connection->CreateOffer(answer.get(), options) : m_connection->CreateAnswer(answer.get(), {});
    }

    void describe(long long request, bool local, bool offer, const char *sdp)
    {
        const auto answer = make_ref_counted<Answer>(m_id, request);
        auto description = CreateSessionDescription(offer ? SdpType::kOffer : SdpType::kAnswer, sdp);
        if (!description)
            return answer->failed("unreadable");
        if (local)
            m_connection->SetLocalDescription(std::move(description), answer);
        else
            m_connection->SetRemoteDescription(std::move(description), answer);
    }

    void candidate(const char *mid, int line, const char *text)
    {
        if (auto candidate = IceCandidate::Create(mid, line, text))
            m_connection->AddIceCandidate(std::move(candidate), [](RTCError) {});
    }

    bool send(const char *text)
    {
        return m_channel && m_channel->state() == DataChannelInterface::kOpen && m_channel->Send(DataBuffer(std::string(text)));
    }

    void audio(bool on) { m_audio->set_enabled(on); }
    void video(bool on) { m_video->set_enabled(on); }
    Capture &capture() { return *m_capture; }
    void limit(int width, int height, int fps) { m_source->limit(width, height, fps); }

    bool bitrate(int min, int start, int max)
    {
        BitrateSettings wanted;
        wanted.min_bitrate_bps = min;
        if (start > 0)
            wanted.start_bitrate_bps = start;
        wanted.max_bitrate_bps = max;
        return m_connection->SetBitrate(wanted).ok();
    }

    bool sender(int min, int max, int fps)
    {
        RtpParameters sending = m_videoSender->GetParameters();
        // The shared logic chooses the size; WebRTC must not change it by itself. As on the phone.
        sending.degradation_preference = DegradationPreference::MAINTAIN_RESOLUTION;
        for (auto &encoding : sending.encodings) {
            encoding.min_bitrate_bps = min;
            encoding.max_bitrate_bps = max;
            encoding.max_framerate = fps;
        }
        return m_videoSender->SetParameters(sending).ok();
    }

    void keyframe() { m_videoSender->GenerateKeyFrame({}); }
    void stats(long long request) { m_connection->GetStats(make_ref_counted<Answer>(m_id, request).get()); }

private:
    void use(scoped_refptr<DataChannelInterface> channel)
    {
        m_channel = std::move(channel);
        m_channel->RegisterObserver(this);
    }

    // All of these come on the signaling thread, or for the channel on the network thread.
    void OnSignalingChange(PeerConnectionInterface::SignalingState) override {}
    void OnIceCandidate(const IceCandidate *candidate) override
    {
        report(m_id, DV_ENGINE_CANDIDATE, 0, candidate->sdp_mline_index(), candidate->sdp_mid(), candidate->ToString());
    }
    void OnIceGatheringChange(PeerConnectionInterface::IceGatheringState state) override
    {
        if (state == PeerConnectionInterface::kIceGatheringComplete)
            report(m_id, DV_ENGINE_GATHERED);
    }
    void OnIceConnectionChange(PeerConnectionInterface::IceConnectionState state) override
    {
        report(m_id, DV_ENGINE_ICE, 0, 0, {}, std::string(PeerConnectionInterface::AsString(state)));
    }
    void OnConnectionChange(PeerConnectionInterface::PeerConnectionState state) override
    {
        report(m_id, DV_ENGINE_CONNECTION, 0, 0, {}, std::string(PeerConnectionInterface::AsString(state)));
    }
    void OnTrack(scoped_refptr<RtpTransceiverInterface> transceiver) override
    {
        if (transceiver->media_type() != MediaType::VIDEO)
            return;
        m_remoteVideo = scoped_refptr<VideoTrackInterface>(static_cast<VideoTrackInterface *>(transceiver->receiver()->track().get()));
        m_remoteVideo->AddOrUpdateSink(&m_remote, VideoSinkWants());
    }
    void OnDataChannel(scoped_refptr<DataChannelInterface> channel) override
    {
        use(std::move(channel));
        OnStateChange(); // it may already be open
    }
    void OnStateChange() override
    {
        const bool open = m_channel->state() == DataChannelInterface::kOpen;
        if (open != m_channelOpen.exchange(open))
            report(m_id, DV_ENGINE_CHANNEL, 0, open);
    }
    void OnMessage(const DataBuffer &message) override
    {
        report(m_id, DV_ENGINE_MESSAGE, 0, 0, {}, std::string(message.data.cdata<char>(), message.data.size()));
    }

    const long long m_id;
    Screen m_local, m_remote;
    const std::unique_ptr<Thread> m_network, m_signaling;
    scoped_refptr<PeerConnectionFactoryInterface> m_factory;
    scoped_refptr<PeerConnectionInterface> m_connection;
    scoped_refptr<AudioTrackInterface> m_audio;
    scoped_refptr<PictureSource> m_source;
    scoped_refptr<VideoTrackInterface> m_video, m_remoteVideo;
    scoped_refptr<RtpSenderInterface> m_videoSender;
    scoped_refptr<DataChannelInterface> m_channel;
    std::atomic<bool> m_channelOpen{false};
    std::unique_ptr<Capture> m_capture;
};

std::map<long long, std::unique_ptr<Engine>> engines;
std::unique_ptr<Thread> cleanup; // closing takes a moment, and the window must not wait for it

Engine *find(long long id)
{
    const auto it = engines.find(id);
    return it == engines.end() ? nullptr : it->second.get();
}
}

void engine_start(const engine_host *given)
{
    host = *given;
    InitializeSSL();
    cleanup = Thread::Create();
    cleanup->SetName("cleanup", nullptr);
    cleanup->Start();
}

void engine_stop(void)
{
    if (!cleanup)
        return;
    while (!engines.empty())
        engine_close(nullptr, engines.begin()->first);
    cleanup->BlockingCall([] {});
    cleanup->Stop();
    cleanup.reset();
}

int engine_open(void *, long long id, int offerer, const dv_engine_config *config)
{
    auto engine = std::make_unique<Engine>(id, *config);
    if (!engine->open(offerer, *config))
        return 0;
    engines[id] = std::move(engine);
    return 1;
}

void engine_close(void *, long long id)
{
    const auto it = engines.find(id);
    if (it == engines.end())
        return;
    it->second->mute();
    cleanup->PostTask([engine = std::move(it->second)]() mutable { engine.reset(); });
    engines.erase(it);
}

void engine_show(void *, long long id)
{
    const std::lock_guard lock(showing);
    shown = id;
}

void engine_create(void *, long long id, long long request, int offer, int ice_restart)
{
    if (auto *e = find(id))
        e->create(request, offer, ice_restart);
}

void engine_describe(void *, long long id, long long request, int local, int offer, const char *sdp)
{
    if (auto *e = find(id))
        e->describe(request, local, offer, sdp);
}

void engine_candidate(void *, long long id, const char *mid, int mline, const char *candidate)
{
    if (auto *e = find(id))
        e->candidate(mid, mline, candidate);
}

int engine_send(void *, long long id, const char *text)
{
    auto *e = find(id);
    return e && e->send(text);
}

void engine_audio(void *, long long id, int on)
{
    if (auto *e = find(id))
        e->audio(on);
}

void engine_video(void *, long long id, int on)
{
    if (auto *e = find(id))
        e->video(on);
}

void engine_source(void *, long long id, int source, int width, int height, int fps)
{
    if (auto *e = find(id))
        e->capture().show(source, width, height, fps);
}

void engine_next_camera(void *, long long id)
{
    if (auto *e = find(id))
        e->capture().nextCamera();
}

void engine_pick_screen(void *, long long id, int on)
{
    if (auto *e = find(id))
        e->capture().pickScreen(on);
}

void engine_output(void *, long long id, int width, int height, int fps)
{
    if (auto *e = find(id))
        e->limit(width, height, fps);
}

int engine_bitrate(void *, long long id, int min, int start, int max)
{
    auto *e = find(id);
    return e && e->bitrate(min, start, max);
}

int engine_sender(void *, long long id, int min, int max, int fps)
{
    auto *e = find(id);
    return e && e->sender(min, max, fps);
}

void engine_keyframe(void *, long long id)
{
    if (auto *e = find(id))
        e->keyframe();
}

void engine_stats(void *, long long id, long long request)
{
    if (auto *e = find(id))
        e->stats(request);
}
