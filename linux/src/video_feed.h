#pragma once
#include "hw_codecs.h"
#include <QByteArray>
#include <QMutex>
#include <QObject>
#include <QtQml/qqmlregistration.h>
#include <QSize>
#include <memory>

/** One picture of a call, in the form the graphics card draws: full-size brightness, half-size colours. */
struct VideoPicture {
    QSize size;         // as it is stored
    int rotation = 0;   // clockwise degrees needed to show it upright
    bool bt709 = false;
    bool fullRange = false;
    bool interleaved = false; // u holds both colours
    QByteArray y, u, v;       // rows without gaps
    QSize shownSize() const { return rotation % 180 ? size.transposed() : size; }
};

/** The newest picture of one side of the call. Pictures come from the engine's threads. */
class VideoFeed : public QObject
{
    Q_OBJECT
    QML_ANONYMOUS
    /** The upright size, or 0x0 while there is no picture. */
    Q_PROPERTY(QSize size READ size NOTIFY sizeChanged)
public:
    void put(const picture_view &picture);
    void clear();

    std::shared_ptr<const VideoPicture> picture() const;
    QSize size() const;
    int count() const;

signals:
    void arrived();
    void sizeChanged();

private:
    void set(std::shared_ptr<const VideoPicture> picture);

    mutable QMutex m_lock;
    std::shared_ptr<const VideoPicture> m_picture;
    int m_count = 0;
};
