#pragma once
#include "desktop.h"
#include "door.h"
#include "keyring.h"
#include "server_sockets.h"
#include "video_feed.h"
#include <QObject>
#include <QTimer>
#include <QVariantMap>
#include <QQmlEngine>

/** The shared logic, as the window sees it: [state] to show, and [act] for what the user does. */
class Core : public QObject
{
    Q_OBJECT
    QML_NAMED_ELEMENT(App)
    QML_SINGLETON
    Q_PROPERTY(QVariantMap state READ state NOTIFY stateChanged)
    Q_PROPERTY(VideoFeed *remoteVideo READ remoteVideo CONSTANT)
    Q_PROPERTY(VideoFeed *localVideo READ localVideo CONSTANT)
public:
    explicit Core(const QString &testFolder); // without a default, or Qt would make a second one
    ~Core() override;
    /** The window uses the one made in main(). */
    static Core *create(QQmlEngine *, QJSEngine *)
    {
        QJSEngine::setObjectOwnership(s_only, QJSEngine::CppOwnership);
        return s_only;
    }

    bool start(const QString &folder);
    void stop();

    QVariantMap state() const { return m_state; }
    VideoFeed *remoteVideo() { return &m_remoteVideo; }
    VideoFeed *localVideo() { return &m_localVideo; }
#ifdef DIRECTVC_TEST
    /** Shows a state that the shared logic is not in. */
    void pretend(const QVariantMap &state) { m_state = state; emit stateChanged(); }
#endif
    /** Plays the sounds and keeps the laptop awake. */
    void setDesktop(Desktop *desktop) { m_desktop = desktop; }
    Q_INVOKABLE void act(const QString &what, QVariantMap details = {});

signals:
    void stateChanged();
    void notice(const QString &text);
    /** The window must ask the user: "reset", "settings" or "close". */
    void asked(const QString &what);

private:
    void show(const QByteArray &name, const QByteArray &json);

    void showEngine(long long id);

    dv_platform m_platform{};
    Keyring m_keyring;
    ServerSockets m_sockets;
    QTimer m_timer;
    VideoFeed m_remoteVideo, m_localVideo;
    QVariantMap m_state;
    Desktop *m_desktop = nullptr;
    bool m_running = false;
    static inline Core *s_only = nullptr;
};
