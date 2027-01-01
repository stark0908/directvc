#pragma once
#include <QObject>
#include <QVariantMap>
#include <QtQml/qqmlregistration.h>

/** The words, colours and icons of the phone app, read from its own resource files. */
class Look : public QObject
{
    Q_OBJECT
    QML_ELEMENT
    QML_SINGLETON
    Q_PROPERTY(QVariantMap words MEMBER m_words CONSTANT)
    Q_PROPERTY(QVariantMap colors MEMBER m_colors CONSTANT)
    /** The outline of each icon, drawn on 24 x 24. */
    Q_PROPERTY(QVariantMap icons MEMBER m_icons CONSTANT)
public:
    explicit Look(QObject *parent = nullptr);

    /** The text with this name. A text the phone app has no name for is shown as it is. */
    Q_INVOKABLE QString say(const QString &name, const QString &detail = {}) const;

private:
    QVariantMap m_words, m_colors, m_icons;
};
