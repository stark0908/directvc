#include "script.h"
#include "core.h"
#include <QGuiApplication>
#include <QJsonDocument>
#include <QElapsedTimer>
#include <QJsonObject>
#include <QKeyEvent>
#include <QMouseEvent>
#include <QQuickItem>
#include <QQuickWindow>
#include <QSocketNotifier>
#include <QTimer>
#include <cstdio>
#include <unistd.h>

static void mouse(QQuickWindow *window, QEvent::Type type, QPointF at, Qt::MouseButtons held = Qt::NoButton)
{
    static const QElapsedTimer clock = [] { QElapsedTimer started; started.start(); return started; }();
    QMouseEvent event(type, at, window->mapToGlobal(at), type == QEvent::MouseMove ? Qt::NoButton : Qt::LeftButton,
                      type == QEvent::MouseButtonPress ? Qt::LeftButton : held, Qt::NoModifier);
    event.setTimestamp(1000 + clock.elapsed());
    QCoreApplication::sendEvent(window, &event);
}

static void click(QQuickWindow *window, QPointF at)
{
    mouse(window, QEvent::MouseMove, at);
    mouse(window, QEvent::MouseButtonPress, at);
    mouse(window, QEvent::MouseButtonRelease, at);
}

/** The button the user reads as [name], if it can be seen and used. */
static QQuickItem *button(QQuickItem *in, const QString &name)
{
    if (!in->isVisible() || !in->isEnabled() || in->opacity() == 0)
        return nullptr;
    const auto children = in->childItems();
    for (auto it = children.crbegin(); it != children.crend(); ++it)
        if (auto *found = button(*it, name))
            return found;
    const bool named = in->property("text").toString() == name || in->property("name").toString() == name;
    return named && in->metaObject()->indexOfSignal("clicked()") >= 0 ? in : nullptr;
}

/** press NAME: click the middle of that button. at X Y and double X Y: click there. drag X Y X Y. key NUMBER: a key of Qt::Key.
 *  state JSON: show this state. set NAME VALUE: change the window. shot FILE: save what it shows. */
static void command(Core &core, QQuickWindow *window, const QString &line)
{
    const QString name = line.section(u' ', 0, 0), rest = line.section(u' ', 1);
    if (name == QLatin1StringView("state"))
        core.pretend(QJsonDocument::fromJson(rest.toUtf8()).object().toVariantMap());
    else if (name == QLatin1StringView("set") && window)
        window->setProperty(rest.section(u' ', 0, 0).toUtf8().constData(), rest.section(u' ', 1));
    else if (name == QLatin1StringView("call") && window)
        QMetaObject::invokeMethod(window, rest.toUtf8().constData());
    else if (name == QLatin1StringView("press") && window) {
        auto *found = button(window->contentItem(), rest);
        const QPointF middle = found ? found->mapToScene({found->width() / 2, found->height() / 2}) : QPointF(-1, -1);
        const bool seen = QRectF({}, QSizeF(window->size())).contains(middle);
        if (seen)
            click(window, middle);
        printf("PRESS %s\n", seen ? "ok" : "failed"), fflush(stdout);
    } else if (name == QLatin1StringView("at") && window)
        click(window, {rest.section(u' ', 0, 0).toDouble(), rest.section(u' ', 1).toDouble()});
    else if (name == QLatin1StringView("double") && window) {
        const QPointF at(rest.section(u' ', 0, 0).toDouble(), rest.section(u' ', 1).toDouble());
        click(window, at);
        click(window, at);
    } else if (name == QLatin1StringView("key") && window)
        for (const auto type : {QEvent::KeyPress, QEvent::KeyRelease}) {
            QKeyEvent event(type, rest.toInt(nullptr, 0), Qt::NoModifier);
            QCoreApplication::sendEvent(window, &event);
        }
    else if (name == QLatin1StringView("drag") && window) {
        const QPointF from(rest.section(u' ', 0, 0).toDouble(), rest.section(u' ', 1, 1).toDouble());
        const QPointF to(rest.section(u' ', 2, 2).toDouble(), rest.section(u' ', 3).toDouble());
        mouse(window, QEvent::MouseButtonPress, from);
        for (int step = 1; step <= 10; ++step)
            mouse(window, QEvent::MouseMove, from + (to - from) * step / 10, Qt::LeftButton);
        mouse(window, QEvent::MouseButtonRelease, to);
    } else if (name == QLatin1StringView("ask") && window)
        printf("VALUE %s\n", qPrintable(window->property(rest.toUtf8().constData()).toString())), fflush(stdout);
    else if (name == QLatin1StringView("shot") && window)
        printf("SHOT %s\n", window->grabWindow().save(rest) ? "ok" : "failed"), fflush(stdout);
}

void runByScript(Core &core, QQuickWindow *window)
{
    const auto print = [](const char *name, const QJsonObject &value) {
        printf("%s %s\n", name, QJsonDocument(value).toJson(QJsonDocument::Compact).constData());
        fflush(stdout);
    };
    QObject::connect(&core, &Core::stateChanged, &core, [&core, print] { print("STATE", QJsonObject::fromVariantMap(core.state())); });
    QObject::connect(&core, &Core::notice, &core, [print](const QString &text) { print("NOTICE", {{QStringLiteral("text"), text}}); });
    QObject::connect(&core, &Core::asked, &core, [print](const QString &what) { print("ASK", {{QStringLiteral("what"), what}}); });
    // Once a second: how many pictures came, and the number drawn on top of the newest one.
    auto *video = new QTimer(&core);
    QObject::connect(video, &QTimer::timeout, &core, [&core, print] {
        const auto about = [](const VideoFeed *feed) {
            const auto picture = feed->picture();
            if (!picture)
                return QJsonObject{{QStringLiteral("count"), feed->count()}};
            const int square = picture->size.width() / 16;
            int number = 0;
            for (int bit = 0; bit < 16; bit++)
                number |= (uchar(picture->y[(square / 2) * picture->size.width() + bit * square + square / 2]) > 125) << bit;
            return QJsonObject{{QStringLiteral("count"), feed->count()}, {QStringLiteral("number"), number}, {QStringLiteral("width"), picture->shownSize().width()},
                {QStringLiteral("height"), picture->shownSize().height()}};
        };
        if (core.remoteVideo()->picture() || core.localVideo()->picture())
            print("VIDEO", {{QStringLiteral("remote"), about(core.remoteVideo())}, {QStringLiteral("local"), about(core.localVideo())}});
    });
    video->start(1000);
    auto *input = new QSocketNotifier(STDIN_FILENO, QSocketNotifier::Read, &core);
    QObject::connect(input, &QSocketNotifier::activated, &core, [&core, window, input, waiting = QByteArray()]() mutable {
        char part[4096];
        const auto count = read(STDIN_FILENO, part, sizeof part);
        if (count <= 0) {
            input->setEnabled(false);
            return QCoreApplication::quit();
        }
        waiting.append(part, count);
        for (qsizetype end; (end = waiting.indexOf('\n')) >= 0; waiting.remove(0, end + 1))
            waiting.startsWith('#') ? command(core, window, QString::fromUtf8(waiting.mid(1, end - 1))) : dv_action(waiting.left(end).constData());
    });
}
