#include "core.h"
#include <QDir>
#include <QGuiApplication>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLockFile>
#include <QSocketNotifier>
#include <QStandardPaths>
#include <QTimer>
#include <cstdio>
#include <unistd.h>

#ifdef DIRECTVC_TEST
/** Lets a test script use the app without a window: one action per line in, one state per line out. */
static void runByScript(Core &core)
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
    QObject::connect(input, &QSocketNotifier::activated, &core, [&core, input, waiting = QByteArray()]() mutable {
        char part[4096];
        const auto count = read(STDIN_FILENO, part, sizeof part);
        if (count <= 0) {
            input->setEnabled(false);
            return QCoreApplication::quit();
        }
        waiting.append(part, count);
        for (qsizetype end; (end = waiting.indexOf('\n')) >= 0; waiting.remove(0, end + 1))
            dv_action(waiting.left(end).constData());
    });
}
#endif

int main(int argc, char **argv)
{
    QGuiApplication app(argc, argv);
    QGuiApplication::setApplicationName(QStringLiteral("reminder"));
    QGuiApplication::setApplicationDisplayName(QStringLiteral("Reminder"));

    QString folder = QStandardPaths::writableLocation(QStandardPaths::GenericDataLocation) + QStringLiteral("/reminder");
    QString testFolder;
#ifdef DIRECTVC_TEST
    testFolder = qEnvironmentVariable("DIRECTVC_TEST_FOLDER");
    if (!testFolder.isEmpty())
        folder = testFolder;
#endif
    QDir().mkpath(folder);
    // Two copies with one identity would keep throwing each other off the server.
    QLockFile lock(folder + QStringLiteral("/running"));
    lock.setStaleLockTime(0);
    if (!lock.tryLock()) {
        qWarning("Reminder is already running, or %s cannot be written.", qPrintable(folder));
        return 1;
    }

    Core core(testFolder);
#ifdef DIRECTVC_TEST
    if (app.arguments().contains(QStringLiteral("--script")))
        runByScript(core);
#endif
    if (!core.start(folder)) {
        qWarning("Cannot use %s.", qPrintable(folder));
        return 1;
    }
    const int result = app.exec();
    core.stop();
    return result;
}
