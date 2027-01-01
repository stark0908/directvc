#pragma once
#include "video_feed.h"
#include <QQuickItem>
#include <QPointer>

/** Draws a [VideoFeed]: always the whole picture, never stretched, turned as the other side turns. */
class VideoView : public QQuickItem
{
    Q_OBJECT
    QML_ELEMENT
    Q_PROPERTY(VideoFeed *feed READ feed WRITE setFeed NOTIFY feedChanged)
    Q_PROPERTY(bool mirrored MEMBER m_mirrored WRITE setMirrored NOTIFY mirroredChanged)
    /** Keeps the last picture. */
    Q_PROPERTY(bool frozen MEMBER m_frozen WRITE setFrozen NOTIFY frozenChanged)
public:
    explicit VideoView(QQuickItem *parent = nullptr);

    VideoFeed *feed() const { return m_feed; }
    void setFeed(VideoFeed *feed);
    void setMirrored(bool on);
    void setFrozen(bool on);

signals:
    void feedChanged();
    void mirroredChanged();
    void frozenChanged();

protected:
    QSGNode *updatePaintNode(QSGNode *old, UpdatePaintNodeData *) override;
    void geometryChange(const QRectF &now, const QRectF &before) override;

private:
    QPointer<VideoFeed> m_feed;
    std::shared_ptr<const VideoPicture> m_shown;
    bool m_mirrored = false, m_frozen = false;
};
