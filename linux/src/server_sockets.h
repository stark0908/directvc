#pragma once
#include <QObject>
#include <QSslConfiguration>
#include <map>
#include <memory>

class QWebSocket;

/** The connections to the server that the shared logic asks for, each with its own number. */
class ServerSockets : public QObject
{
    Q_OBJECT
public:
    ServerSockets();
    ~ServerSockets() override;

    void open(qint64 id, const QString &url);
    bool send(qint64 id, const QString &text);
    void close(qint64 id, int code, const QString &reason);
    void cancel(qint64 id);

private:
    void finish(qint64 id);

    struct Link;
    std::map<qint64, std::unique_ptr<Link>> m_links;
    QSslConfiguration m_tls;
};
