#include "core.h"
#include "engine.h"
#include "video_chip.h"
#include <QJsonDocument>
#include <QJsonObject>
#include <cstring>

static Core *self(void *ctx) { return static_cast<Core *>(ctx); }

Core::Core(const QString &testFolder)
    : m_keyring(testFolder)
{
    s_only = this;
    m_timer.setSingleShot(true);
    m_timer.setTimerType(Qt::PreciseTimer);
    connect(&m_timer, &QTimer::timeout, this, &dv_tick);

    dv_platform &p = m_platform;
    p.ctx = this;
    p.wake = [](void *ctx) { QMetaObject::invokeMethod(self(ctx), &dv_tick, Qt::QueuedConnection); };
    p.wake_after = [](void *ctx, long long ms) {
        if (ms < 0)
            self(ctx)->m_timer.stop();
        else
            self(ctx)->m_timer.start(int(qMin<long long>(ms, 24 * 3600 * 1000)));
    };
    p.socket_open = [](void *ctx, long long id, const char *url) { self(ctx)->m_sockets.open(id, QString::fromUtf8(url)); };
    p.socket_send = [](void *ctx, long long id, const char *text) { return int(self(ctx)->m_sockets.send(id, QString::fromUtf8(text))); };
    p.socket_close = [](void *ctx, long long id, int code, const char *reason) { self(ctx)->m_sockets.close(id, code, QString::fromUtf8(reason)); };
    p.socket_cancel = [](void *ctx, long long id) { self(ctx)->m_sockets.cancel(id); };

    p.secret_load = [](void *ctx, char *out, int size) {
        QByteArray text;
        switch (self(ctx)->m_keyring.load(text)) {
        case Keyring::Read::None:
            return 0;
        case Keyring::Read::Found:
            if (!text.isEmpty() && text.size() < size) {
                memcpy(out, text.constData(), size_t(text.size()) + 1);
                return int(text.size());
            }
            [[fallthrough]];
        case Keyring::Read::Failed:
            break;
        }
        return -1;
    };
    p.secret_save = [](void *ctx, const char *text) { return int(self(ctx)->m_keyring.save(text)); };
    p.secret_delete = [](void *ctx) { return int(self(ctx)->m_keyring.remove()); };

    p.show = [](void *ctx, const char *name, const char *json) { self(ctx)->show(name, json); };
    p.chime = [](void *ctx) { if (self(ctx)->m_desktop) self(ctx)->m_desktop->chime(); };
    p.in_call = [](void *ctx, int running) { if (self(ctx)->m_desktop) self(ctx)->m_desktop->stayAwake(running); };

    p.engine_open = engine_open;
    p.engine_close = engine_close;
    p.engine_show = [](void *ctx, long long id) { self(ctx)->showEngine(id); };
    p.engine_create = engine_create;
    p.engine_describe = engine_describe;
    p.engine_candidate = engine_candidate;
    p.engine_send = engine_send;
    p.engine_audio = engine_audio;
    p.engine_video = engine_video;
    p.engine_source = engine_source;
    p.engine_next_camera = engine_next_camera;
    p.engine_pick_screen = engine_pick_screen;
    p.engine_output = engine_output;
    p.engine_bitrate = engine_bitrate;
    p.engine_sender = engine_sender;
    p.engine_keyframe = engine_keyframe;
    p.engine_stats = engine_stats;
}

Core::~Core() { stop(); }

bool Core::start(const QString &folder)
{
#ifdef DIRECTVC_TEST
    const int debug = 1, fake = qEnvironmentVariableIntValue("DIRECTVC_TEST_FAKE_DEVICES");
#else
    const int debug = 0, fake = 0;
#endif
    static hw_codecs chip = *videoChip();
#ifdef DIRECTVC_TEST
    if (qEnvironmentVariableIsSet("DIRECTVC_TEST_H264")) // as if the chip knew no H.265
        chip.can_encode = [](int h265) { return h265 ? 0 : videoChip()->can_encode(0); };
#endif
    const engine_host host{this, &chip, dv_engine_event, [](void *ctx, int remote, const picture_view *picture) {
        (remote ? self(ctx)->m_remoteVideo : self(ctx)->m_localVideo).put(*picture);
    }, fake};
    engine_start(&host);
    m_running = dv_start(&m_platform, folder.toUtf8().constData(), APP_VERSION, debug) != 0;
    return m_running;
}

void Core::stop()
{
    if (m_running)
        dv_stop();
    engine_stop();
    m_running = false;
}

void Core::showEngine(long long id)
{
    engine_show(nullptr, id);
    if (id == 0) {
        m_remoteVideo.clear();
        m_localVideo.clear();
    }
}

void Core::act(const QString &what, QVariantMap details)
{
    details.insert(QStringLiteral("do"), what);
    dv_action(QJsonDocument(QJsonObject::fromVariantMap(details)).toJson(QJsonDocument::Compact).constData());
}

void Core::show(const QByteArray &name, const QByteArray &json)
{
    const QVariantMap value = QJsonDocument::fromJson(json).object().toVariantMap();
    // Shown after the shared logic has returned, so a window can answer at once.
    QMetaObject::invokeMethod(this, [this, name, value] {
        if (name == "state") {
            m_state = value;
            emit stateChanged();
        } else if (name == "notice") {
            emit notice(value.value(QStringLiteral("text")).toString());
        } else if (name == "ask") {
            emit asked(value.value(QStringLiteral("what")).toString());
        }
    }, Qt::QueuedConnection);
}
