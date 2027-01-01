#include "video_feed.h"
#include <cstring>

static QByteArray plane(const uint8_t *from, int stride, int width, int height)
{
    QByteArray out(qsizetype(width) * height, Qt::Uninitialized);
    for (int row = 0; row < height; row++)
        memcpy(out.data() + qsizetype(row) * width, from + qsizetype(row) * stride, size_t(width));
    return out;
}

void VideoFeed::put(const picture_view &in)
{
    auto out = std::make_shared<VideoPicture>();
    out->size = {in.width, in.height};
    out->rotation = in.rotation;
    out->bt709 = in.bt709;
    out->fullRange = in.full_range;
    out->interleaved = !in.v;
    const int width = (in.width + 1) / 2, height = (in.height + 1) / 2;
    out->y = plane(in.y, in.y_stride, in.width, in.height);
    out->u = plane(in.u, in.u_stride, in.v ? width : width * 2, height);
    if (in.v)
        out->v = plane(in.v, in.v_stride, width, height);
    set(std::move(out));
}

void VideoFeed::clear() { set(nullptr); }

void VideoFeed::set(std::shared_ptr<const VideoPicture> picture)
{
    bool resized;
    {
        const QMutexLocker lock(&m_lock);
        resized = (m_picture ? m_picture->shownSize() : QSize()) != (picture ? picture->shownSize() : QSize());
        m_count += picture != nullptr;
        m_picture = std::move(picture);
    }
    if (resized)
        emit sizeChanged();
    emit arrived();
}

std::shared_ptr<const VideoPicture> VideoFeed::picture() const
{
    const QMutexLocker lock(&m_lock);
    return m_picture;
}

QSize VideoFeed::size() const
{
    const auto now = picture();
    return now ? now->shownSize() : QSize(0, 0);
}

int VideoFeed::count() const
{
    const QMutexLocker lock(&m_lock);
    return m_count;
}
