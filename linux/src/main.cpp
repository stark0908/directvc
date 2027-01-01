#include "core.h"
#include "desktop.h"
#include <QDir>
#include <QGuiApplication>
#include <QLockFile>
#include <QQmlApplicationEngine>
#include <QQuickWindow>
#include <QStandardPaths>
#ifdef DIRECTVC_TEST
#include "script.h"
#endif

int main(int argc, char **argv)
{
    QGuiApplication app(argc, argv);
    QGuiApplication::setApplicationName(QStringLiteral("reminder"));
    QGuiApplication::setApplicationDisplayName(QStringLiteral("Reminder"));

    QGuiApplication::setDesktopFileName(QStringLiteral("reminder"));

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
        if (testFolder.isEmpty() && Desktop::showOther())
            return 0;
        qWarning("Reminder is already running, or %s cannot be written.", qPrintable(folder));
        return 1;
    }

    Core core(testFolder);
    Desktop desktop(core);
    core.setDesktop(&desktop);
    if (testFolder.isEmpty())
        desktop.offerWindow();
    QQuickWindow::setGraphicsApi(QSGRendererInterface::OpenGL); // VideoView draws with it
    QQmlApplicationEngine window;
    bool windowWanted = true;
#ifdef DIRECTVC_TEST
    const QStringList arguments = app.arguments();
    windowWanted = !arguments.contains(QStringLiteral("--script")) || arguments.contains(QStringLiteral("--window"));
#endif
    if (windowWanted)
        window.loadFromModule("Reminder", "Main");
    if (windowWanted && window.rootObjects().isEmpty())
        return 1;
    if (windowWanted)
        desktop.setWindow(qobject_cast<QWindow *>(window.rootObjects().first()));
#ifdef DIRECTVC_TEST
    if (arguments.contains(QStringLiteral("--script")))
        runByScript(core, windowWanted ? qobject_cast<QQuickWindow *>(window.rootObjects().first()) : nullptr);
#endif
    if (!core.start(folder)) {
        qWarning("Cannot use %s.", qPrintable(folder));
        return 1;
    }
    const int result = app.exec();
    core.stop();
    return result;
}
