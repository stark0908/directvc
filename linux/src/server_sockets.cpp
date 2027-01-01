#include "server_sockets.h"
#include "door.h"
#include <QFile>
#include <QMetaEnum>
#include <QSslCertificate>
#include <QTimer>
#include <QWebSocket>

// The same times as on the phone.
static constexpr int connectTimeoutMs = 5000;
static constexpr int pingEveryMs = 20000;
static constexpr int closeTimeoutMs = 5000;
static constexpr qint64 largestMessage = 1024 * 1024;

struct ServerSockets::Link {
    QWebSocket socket;
    QTimer limit; // for connecting and for closing
    QTimer ping;
    bool answered = true;
    bool closing = false;
};

ServerSockets::ServerSockets()
    : m_tls(QSslConfiguration::defaultConfiguration())
{
#ifdef DIRECTVC_TEST
    const QString ca = qEnvironmentVariable("DIRECTVC_TEST_CA");
    if (!ca.isEmpty())
        m_tls.addCaCertificates(ca);
#endif
}

ServerSockets::~ServerSockets()
{
    for (auto &[id, link] : m_links)
        link->socket.disconnect(this);
}

void ServerSockets::open(qint64 id, const QString &url)
{
    auto &link = *(m_links[id] = std::make_unique<Link>());
    auto *socket = &link.socket;
    socket->setSslConfiguration(m_tls);
    socket->setMaxAllowedIncomingMessageSize(largestMessage);
    socket->setMaxAllowedIncomingFrameSize(largestMessage);

    connect(socket, &QWebSocket::connected, this, [this, id] {
        auto &link = *m_links.at(id);
        link.limit.stop();
        link.ping.start(pingEveryMs);
        dv_socket_event(id, DV_SOCKET_OPEN, 0, nullptr);
    });
    connect(socket, &QWebSocket::textMessageReceived, this, [id](const QString &text) {
        dv_socket_event(id, DV_SOCKET_TEXT, 0, text.toUtf8().constData());
    });
    connect(socket, &QWebSocket::pong, this, [this, id] { m_links.at(id)->answered = true; });
    connect(socket, &QWebSocket::disconnected, this, [this, id, socket] {
        const auto code = socket->closeCode();
        // Without a close message from the server the line was simply cut.
        if (socket->error() == QAbstractSocket::UnknownSocketError || socket->error() == QAbstractSocket::RemoteHostClosedError)
            dv_socket_event(id, DV_SOCKET_CLOSED, code, socket->closeReason().toUtf8().constData());
        else
            dv_socket_event(id, DV_SOCKET_FAILED, 0, QMetaEnum::fromType<QAbstractSocket::SocketError>().valueToKey(socket->error()));
        finish(id);
    });
    connect(socket, &QWebSocket::errorOccurred, this, [this, id, socket](QAbstractSocket::SocketError error) {
        if (socket->state() == QAbstractSocket::ConnectedState || socket->state() == QAbstractSocket::ClosingState)
            return; // "disconnected" follows
        dv_socket_event(id, DV_SOCKET_FAILED, 0, QMetaEnum::fromType<QAbstractSocket::SocketError>().valueToKey(error));
        finish(id);
    });
    link.limit.setSingleShot(true);
    connect(&link.limit, &QTimer::timeout, this, [this, id] {
        dv_socket_event(id, DV_SOCKET_FAILED, 0, "Timeout");
        cancel(id);
    });
    connect(&link.ping, &QTimer::timeout, this, [this, id] {
        auto &link = *m_links.at(id);
        if (!link.answered) {
            dv_socket_event(id, DV_SOCKET_FAILED, 0, "NoAnswer");
            return cancel(id);
        }
        link.answered = false;
        link.socket.ping();
    });
    link.limit.start(connectTimeoutMs);
    socket->open(QUrl(url));
}

bool ServerSockets::send(qint64 id, const QString &text)
{
    const auto link = m_links.find(id);
    return link != m_links.end() && !link->second->closing && link->second->socket.isValid()
        && link->second->socket.sendTextMessage(text) >= 0;
}

void ServerSockets::close(qint64 id, int code, const QString &reason)
{
    const auto found = m_links.find(id);
    if (found == m_links.end() || found->second->closing)
        return;
    Link &link = *found->second;
    link.closing = true;
    link.ping.stop();
    link.limit.start(closeTimeoutMs);
    link.socket.close(QWebSocketProtocol::CloseCode(code), reason);
}

void ServerSockets::cancel(qint64 id)
{
    if (const auto link = m_links.find(id); link != m_links.end()) {
        link->second->socket.disconnect(this);
        link->second->socket.abort();
        finish(id);
    }
}

/** The socket may still be running its own code, so it is deleted a moment later. */
void ServerSockets::finish(qint64 id)
{
    const auto found = m_links.find(id);
    if (found == m_links.end())
        return;
    Link *link = found->second.release();
    m_links.erase(found);
    link->socket.disconnect(this);
    link->limit.stop();
    link->ping.stop();
    QTimer::singleShot(0, [link] { delete link; });
}
