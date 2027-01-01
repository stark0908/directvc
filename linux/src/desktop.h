#pragma once
#include <QDBusMessage>
#include <QObject>
#include <QTimer>

class Core;
class QDBusPendingCallWatcher;
class QWindow;

/** Something the desktop gives under a number and that has to be handed back. */
class Lease : public QObject
{
    Q_OBJECT
public:
    Lease(const char *service, const char *path, const char *giveBack) : m_service(service), m_path(path), m_giveBack(giveBack) {}
    /** Hands back at once: the app is about to end. */
    ~Lease() override;
    void take(const char *method, const QVariantList &arguments);
    void release();
    bool holds(uint number) const { return m_wanted && m_number == number && number != 0; }

private:
    QDBusMessage message(const char *method) const;

    const char *m_service, *m_path, *m_giveBack;
    bool m_wanted = false;
    QDBusPendingCallWatcher *m_answer = nullptr;
    uint m_number = 0;
};

/** What the app asks of the desktop: to show that someone calls, to stay awake during a call, and to play its sounds. */
class Desktop : public QObject
{
    Q_OBJECT
    Q_CLASSINFO("D-Bus Interface", "local.reminder")
public:
    explicit Desktop(Core &core);
    void setWindow(QWindow *window) { m_window = window; }
    void chime();
    void stayAwake(bool on);

    /** Makes this the copy that a second start shows. */
    void offerWindow();
    /** Shows the window of the copy that already runs. */
    static bool showOther();

public slots:
    Q_SCRIPTABLE void showWindow(const QString &token);

private slots:
    void onToken(uint number, const QString &token);
    void onClicked(uint number, const QString &action);

private:
    void onState();

    Core &m_core;
    QWindow *m_window = nullptr;
    QTimer m_ring;
    bool m_ringing = false;
    QString m_token;
    Lease m_awake, m_message;
};
