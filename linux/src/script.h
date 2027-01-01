#pragma once
class Core;
class QQuickWindow;

/** Lets a test use the app: one action per line in, one state per line out. Lines with # are for the window. */
void runByScript(Core &core, QQuickWindow *window);
