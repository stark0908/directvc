#include "core.h"
#include <QJsonDocument>
#include <QJsonObject>
#include <cstring>

static Core *self(void *ctx) { return static_cast<Core *>(ctx); }

Core::Core(const QString &testFolder)
    : m_keyring(testFolder)
{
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
    p.chime = [](void *) {};
    p.in_call = [](void *, int) {};

    // Calls come with the next step of the plan. Until then an engine cannot be opened.
    p.engine_open = [](void *, long long, int, const dv_engine_config *) { return 0; };
    p.engine_close = [](void *, long long) {};
    p.engine_show = [](void *, long long) {};
    p.engine_create = [](void *, long long, long long, int, int) {};
    p.engine_describe = [](void *, long long, long long, int, int, const char *) {};
    p.engine_candidate = [](void *, long long, const char *, int, const char *) {};
    p.engine_send = [](void *, long long, const char *) { return 0; };
    p.engine_audio = [](void *, long long, int) {};
    p.engine_video = [](void *, long long, int) {};
    p.engine_source = [](void *, long long, int, int, int, int) {};
    p.engine_next_camera = [](void *, long long) {};
    p.engine_pick_screen = [](void *, long long, int) {};
    p.engine_output = [](void *, long long, int, int, int) {};
    p.engine_bitrate = [](void *, long long, int, int, int) { return 0; };
    p.engine_sender = [](void *, long long, int, int, int) { return 0; };
    p.engine_keyframe = [](void *, long long) {};
    p.engine_stats = [](void *, long long, long long) {};
}

Core::~Core() { stop(); }

bool Core::start(const QString &folder)
{
#ifdef DIRECTVC_TEST
    const int debug = 1;
#else
    const int debug = 0;
#endif
    m_running = dv_start(&m_platform, folder.toUtf8().constData(), APP_VERSION, debug) != 0;
    return m_running;
}

void Core::stop()
{
    if (m_running)
        dv_stop();
    m_running = false;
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
