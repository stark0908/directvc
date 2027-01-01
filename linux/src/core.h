#pragma once
#include "door.h"
#include "keyring.h"
#include "server_sockets.h"
#include <QObject>
#include <QTimer>
#include <QVariantMap>

/** The shared logic, as the window sees it: [state] to show, and [act] for what the user does. */
class Core : public QObject
{
    Q_OBJECT
    Q_PROPERTY(QVariantMap state READ state NOTIFY stateChanged)
public:
    explicit Core(const QString &testFolder = {});
    ~Core() override;

    bool start(const QString &folder);
    void stop();

    QVariantMap state() const { return m_state; }
    Q_INVOKABLE void act(const QString &what, QVariantMap details = {});

signals:
    void stateChanged();
    void notice(const QString &text);
    /** The window must ask the user: "reset", "settings" or "close". */
    void asked(const QString &what);

private:
    void show(const QByteArray &name, const QByteArray &json);

    dv_platform m_platform{};
    Keyring m_keyring;
    ServerSockets m_sockets;
    QTimer m_timer;
    QVariantMap m_state;
    bool m_running = false;
};
