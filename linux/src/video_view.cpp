#include "video_view.h"
#include <QOpenGLContext>
#include <QOpenGLExtraFunctions>
#include <QQuickOpenGLUtils>
#include <QQuickWindow>
#include <QSGGeometryNode>
#include <QSGMaterial>
#include <QSGTexture>

namespace {
/** One plane of a picture on the graphics card. Used on the drawing thread only. */
class Plane
{
public:
    ~Plane() { clear(); }

    void load(QQuickWindow *window, const QByteArray &data, QSize size, bool twoColors)
    {
        auto *gl = QOpenGLContext::currentContext()->extraFunctions();
        const GLenum kind = twoColors ? GL_RG : GL_RED;
        const bool fresh = !m_id || size != m_size || twoColors != m_twoColors;
        if (fresh) {
            clear();
            gl->glGenTextures(1, &m_id);
        }
        gl->glBindTexture(GL_TEXTURE_2D, m_id);
        gl->glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        if (fresh) {
            gl->glTexImage2D(GL_TEXTURE_2D, 0, twoColors ? GL_RG8 : GL_R8, size.width(), size.height(), 0, kind, GL_UNSIGNED_BYTE, data.constData());
            m_size = size;
            m_twoColors = twoColors;
            texture.reset(QNativeInterface::QSGOpenGLTexture::fromNative(m_id, window, size));
            texture->setFiltering(QSGTexture::Linear);
            texture->setHorizontalWrapMode(QSGTexture::ClampToEdge);
            texture->setVerticalWrapMode(QSGTexture::ClampToEdge);
        } else {
            gl->glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, size.width(), size.height(), kind, GL_UNSIGNED_BYTE, data.constData());
        }
    }

    std::unique_ptr<QSGTexture> texture;

private:
    void clear()
    {
        texture.reset();
        if (m_id && QOpenGLContext::currentContext())
            QOpenGLContext::currentContext()->functions()->glDeleteTextures(1, &m_id);
        m_id = 0;
    }

    GLuint m_id = 0;
    QSize m_size;
    bool m_twoColors = false;
};

class VideoMaterial : public QSGMaterial
{
public:
    VideoMaterial() { setFlag(NoBatching); }
    QSGMaterialType *type() const override { static QSGMaterialType one; return &one; }
    int compare(const QSGMaterial *other) const override { return this < other ? -1 : this > other; }
    QSGMaterialShader *createShader(QSGRendererInterface::RenderMode) const override;

    Plane planes[3];
    bool bt709 = false, fullRange = false, interleaved = false;
};

class VideoShader : public QSGMaterialShader
{
public:
    VideoShader()
    {
        setShaderFileName(VertexStage, QStringLiteral(":/shaders/video.vert.qsb"));
        setShaderFileName(FragmentStage, QStringLiteral(":/shaders/video.frag.qsb"));
    }

    bool updateUniformData(RenderState &state, QSGMaterial *now, QSGMaterial *) override
    {
        const auto *video = static_cast<VideoMaterial *>(now);
        char *out = state.uniformData()->data();
        if (state.isMatrixDirty())
            memcpy(out, state.combinedMatrix().constData(), 64);
        const float rest[4] = {state.opacity(), float(video->bt709), float(video->fullRange), float(video->interleaved)};
        memcpy(out + 64, rest, sizeof rest);
        return true;
    }

    void updateSampledImage(RenderState &state, int binding, QSGTexture **texture, QSGMaterial *now, QSGMaterial *) override
    {
        auto *video = static_cast<VideoMaterial *>(now);
        // Interleaved pictures have no third plane; the shader does not read it then.
        *texture = video->planes[binding == 3 && video->interleaved ? 1 : binding - 1].texture.get();
        (*texture)->commitTextureOperations(state.rhi(), state.resourceUpdateBatch());
    }
};

QSGMaterialShader *VideoMaterial::createShader(QSGRendererInterface::RenderMode) const { return new VideoShader; }

class VideoNode : public QSGGeometryNode
{
public:
    VideoNode() : m_geometry(QSGGeometry::defaultAttributes_TexturedPoint2D(), 4)
    {
        setGeometry(&m_geometry);
        setMaterial(&video);
    }

    void load(QQuickWindow *window, std::shared_ptr<const VideoPicture> picture)
    {
        if (picture == m_picture)
            return;
        const QSize half((picture->size.width() + 1) / 2, (picture->size.height() + 1) / 2);
        video.planes[0].load(window, picture->y, picture->size, false);
        video.planes[1].load(window, picture->u, half, picture->interleaved);
        if (!picture->interleaved)
            video.planes[2].load(window, picture->v, half, false);
        QQuickOpenGLUtils::resetOpenGLState();
        video.bt709 = picture->bt709;
        video.fullRange = picture->fullRange;
        video.interleaved = picture->interleaved;
        m_picture = std::move(picture);
        markDirty(DirtyMaterial);
    }

    void place(const QRectF &area, int rotation, bool mirrored)
    {
        // The corner of the stored picture that is seen at each corner of the area.
        const auto corner = [&](float x, float y) {
            if (mirrored)
                x = 1 - x;
            switch (((rotation % 360) + 360) % 360) {
            case 90: return QPointF(y, 1 - x);
            case 180: return QPointF(1 - x, 1 - y);
            case 270: return QPointF(1 - y, x);
            default: return QPointF(x, y);
            }
        };
        auto *points = m_geometry.vertexDataAsTexturedPoint2D();
        for (int i = 0; i < 4; i++) { // a strip: left top, left bottom, right top, right bottom
            const float x = float(i / 2), y = float(i % 2);
            const QPointF from = corner(x, y);
            points[i].set(float(area.x() + x * area.width()), float(area.y() + y * area.height()), float(from.x()), float(from.y()));
        }
        markDirty(DirtyGeometry);
    }

    VideoMaterial video;

private:
    QSGGeometry m_geometry;
    std::shared_ptr<const VideoPicture> m_picture;
};
}

VideoView::VideoView(QQuickItem *parent) : QQuickItem(parent) { setFlag(ItemHasContents); }

void VideoView::setFeed(VideoFeed *feed)
{
    if (feed == m_feed)
        return;
    if (m_feed)
        m_feed->disconnect(this);
    m_feed = feed;
    m_shown.reset();
    if (feed) // pictures arrive on other threads; the change is noted on this one
        connect(feed, &VideoFeed::arrived, this, &QQuickItem::update);
    update();
    emit feedChanged();
}

void VideoView::setMirrored(bool on)
{
    if (on == m_mirrored)
        return;
    m_mirrored = on;
    update();
    emit mirroredChanged();
}

void VideoView::setFrozen(bool on)
{
    if (on == m_frozen)
        return;
    m_frozen = on;
    update();
    emit frozenChanged();
}

void VideoView::geometryChange(const QRectF &now, const QRectF &before)
{
    QQuickItem::geometryChange(now, before);
    update();
}

QSGNode *VideoView::updatePaintNode(QSGNode *old, UpdatePaintNodeData *)
{
    auto *node = static_cast<VideoNode *>(old);
    if (!m_feed || !m_frozen || !m_shown)
        m_shown = m_feed ? m_feed->picture() : nullptr;
    if (!m_shown || width() <= 0 || height() <= 0 || !QOpenGLContext::currentContext()) {
        delete node;
        return nullptr;
    }
    if (!node)
        node = new VideoNode;
    node->load(window(), m_shown);
    const QSizeF size = QSizeF(m_shown->shownSize()).scaled(this->size(), Qt::KeepAspectRatio);
    node->place({(width() - size.width()) / 2, (height() - size.height()) / 2, size.width(), size.height()}, m_shown->rotation, m_mirrored);
    return node;
}
