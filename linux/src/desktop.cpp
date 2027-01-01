#include "desktop.h"
#include "core.h"
#include "look.h"
#include <QDBusConnection>
#include <QDBusPendingCallWatcher>
#include <QDBusPendingReply>
#include <QThreadPool>
#include <QWindow>
#include <cmath>
#include <numbers>
#include <pulse/simple.h>
#include <vector>

static constexpr const char *kMessages = "org.freedesktop.Notifications", *kMessagesPath = "/org/freedesktop/Notifications";
static constexpr const char *kScreen = "org.freedesktop.ScreenSaver", *kScreenPath = "/org/freedesktop/ScreenSaver";
static constexpr const char *kOwn = "local.reminder", *kOwnPath = "/window";

// Both services name their interface like themselves.
QDBusMessage Lease::message(const char *method) const
{
    return QDBusMessage::createMethodCall(QLatin1StringView(m_service), QLatin1StringView(m_path), QLatin1StringView(m_service), QLatin1StringView(method));
}

void Lease::take(const char *method, const QVariantList &arguments)
{
    m_wanted = true;
    if (m_answer || m_number != 0)
        return;
    QDBusMessage call = message(method);
    call.setArguments(arguments);
    m_answer = new QDBusPendingCallWatcher(QDBusConnection::sessionBus().asyncCall(call, 5000), this);
    connect(m_answer, &QDBusPendingCallWatcher::finished, this, [this] {
        const QDBusPendingReply<uint> reply = *m_answer;
        std::exchange(m_answer, nullptr)->deleteLater();
        if (reply.isError()) {
            qWarning("%s: %s", m_service, qPrintable(reply.error().message()));
            return;
        }
        m_number = reply.value();
        if (!m_wanted) // no longer needed by the time the answer came
            release();
    });
}

Lease::~Lease()
{
    if (m_answer) {
        m_answer->waitForFinished();
        const QDBusPendingReply<uint> reply = *m_answer;
        m_number = reply.isError() ? 0 : reply.value();
    }
    if (m_number == 0)
        return;
    QDBusMessage call = message(m_giveBack);
    call << m_number;
    QDBusConnection::sessionBus().call(call, QDBus::Block, 1000); // a message just sent could be lost when the process ends
}

void Lease::release()
{
    m_wanted = false;
    if (m_number == 0)
        return;
    QDBusMessage call = message(m_giveBack);
    call << m_number;
    QDBusConnection::sessionBus().send(call);
    m_number = 0;
}

Desktop::Desktop(Core &core)
    : m_core(core)
    , m_awake(kScreen, kScreenPath, "UnInhibit")
    , m_message(kMessages, kMessagesPath, "CloseNotification")
{
    connect(&core, &Core::stateChanged, this, &Desktop::onState);
    m_ring.setInterval(2000);
    connect(&m_ring, &QTimer::timeout, this, &Desktop::chime);
    QDBusConnection bus = QDBusConnection::sessionBus();
    const QString service = QLatin1StringView(kMessages), path = QLatin1StringView(kMessagesPath);
    bus.connect(service, path, service, QStringLiteral("ActivationToken"), this, SLOT(onToken(uint, QString)));
    bus.connect(service, path, service, QStringLiteral("ActionInvoked"), this, SLOT(onClicked(uint, QString)));
}

/** The shared logic sounds once when a call comes in; a laptop is often not in front of anyone, so it goes on. */
void Desktop::onState()
{
    const bool ringing = m_core.state().value(QStringLiteral("screen")).toMap().value(QStringLiteral("type")) == QStringLiteral("IncomingCall");
    if (ringing == m_ringing)
        return;
    m_ringing = ringing;
    if (!ringing) {
        m_ring.stop();
        m_message.release();
        return;
    }
    m_ring.start();
    if (!m_window || m_window->isActive())
        return;
    m_window->alert(0);
    // Without a name: the message may show on a locked screen.
    m_message.take("Notify", {QStringLiteral("Reminder"), 0u, QStringLiteral("reminder"), QStringLiteral("Reminder"), Look().say(QStringLiteral("label_1_s_is_calling")),
        QStringList{QStringLiteral("default"), QStringLiteral("Open")},
        QVariantMap{{QStringLiteral("urgency"), QVariant::fromValue<uchar>(2)}, {QStringLiteral("desktop-entry"), QStringLiteral("reminder")},
                    {QStringLiteral("category"), QStringLiteral("call.incoming")}, {QStringLiteral("transient"), true}}, 0});
}

void Desktop::onToken(uint number, const QString &token)
{
    if (m_message.holds(number))
        m_token = token;
}

void Desktop::onClicked(uint number, const QString &)
{
    if (m_message.holds(number))
        showWindow(std::exchange(m_token, {}));
}

void Desktop::showWindow(const QString &token)
{
    if (!m_window)
        return;
    if (!token.isEmpty())
        qputenv("XDG_ACTIVATION_TOKEN", token.toUtf8()); // the desktop's leave to come to the front
    m_window->setWindowStates(m_window->windowStates() & ~Qt::WindowMinimized);
    m_window->show();
    m_window->raise();
    m_window->requestActivate();
}

void Desktop::stayAwake(bool on)
{
    if (on)
        m_awake.take("Inhibit", {QStringLiteral("Reminder"), QStringLiteral("Call in progress")});
    else
        m_awake.release();
}

void Desktop::offerWindow()
{
    QDBusConnection bus = QDBusConnection::sessionBus();
    bus.registerObject(QLatin1StringView(kOwnPath), this, QDBusConnection::ExportScriptableSlots);
    bus.registerService(QLatin1StringView(kOwn));
}

bool Desktop::showOther()
{
    QDBusMessage call = QDBusMessage::createMethodCall(QLatin1StringView(kOwn), QLatin1StringView(kOwnPath), QLatin1StringView(kOwn), QStringLiteral("showWindow"));
    call << qEnvironmentVariable("XDG_ACTIVATION_TOKEN");
    return QDBusConnection::sessionBus().call(call, QDBus::Block, 2000).type() == QDBusMessage::ReplyMessage;
}

/** The phone's short beep. */
void Desktop::chime()
{
#ifdef DIRECTVC_TEST
    if (qEnvironmentVariableIntValue("DIRECTVC_TEST_FAKE_DEVICES")) {
        fprintf(stderr, "CHIME\n");
        return;
    }
#endif
    QThreadPool::globalInstance()->start([] {
        constexpr int rate = 48000, length = rate * 15 / 100, edge = rate / 200;
        std::vector<int16_t> sound(length);
        for (int i = 0; i < length; ++i) {
            const double t = 2 * std::numbers::pi * i / rate, loud = std::min({1.0, double(i) / edge, double(length - i) / edge});
            sound[size_t(i)] = int16_t(6000 * loud * (std::sin(400 * t) + std::sin(450 * t)));
        }
        const pa_sample_spec format{PA_SAMPLE_S16LE, rate, 1};
        if (pa_simple *out = pa_simple_new(nullptr, "Reminder", PA_STREAM_PLAYBACK, nullptr, "Call", &format, nullptr, nullptr, nullptr)) {
            pa_simple_write(out, sound.data(), sound.size() * sizeof(int16_t), nullptr);
            pa_simple_drain(out, nullptr);
            pa_simple_free(out);
        }
    });
}
