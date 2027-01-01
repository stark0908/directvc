#include "look.h"
#include <QColor>
#include <QDir>
#include <QFile>
#include <QXmlStreamReader>

static const QString folder = QStringLiteral(":/phone/");

/** All <[element] name="…">text</…> of a file. */
static QVariantMap values(const QString &file, QLatin1StringView element)
{
    QVariantMap out;
    QFile source(folder + file);
    if (!source.open(QIODevice::ReadOnly))
        return out;
    QXmlStreamReader xml(&source);
    while (!xml.atEnd()) {
        if (xml.readNext() != QXmlStreamReader::StartElement || xml.name() != element)
            continue;
        const QString name = xml.attributes().value(QLatin1StringView("name")).toString();
        out.insert(name, xml.readElementText().replace(QStringLiteral("\\'"), QStringLiteral("'")));
    }
    return out;
}

Look::Look(QObject *parent) : QObject(parent)
{
    m_words = values(QStringLiteral("strings.xml"), QLatin1StringView("string"));
    const QVariantMap colors = values(QStringLiteral("colors.xml"), QLatin1StringView("color"));
    for (const auto &[name, value] : colors.asKeyValueRange())
        m_colors.insert(name, QColor(value.toString())); // both write #AARRGGBB
    const QStringList files = QDir(folder).entryList({QStringLiteral("ic_*.xml")});
    for (const QString &name : files) {
        QFile source(folder + name);
        if (!source.open(QIODevice::ReadOnly))
            continue;
        QXmlStreamReader xml(&source);
        while (!xml.atEnd())
            if (xml.readNext() == QXmlStreamReader::StartElement && xml.name() == QLatin1StringView("path"))
                m_icons.insert(name.sliced(3, name.size() - 7), xml.attributes().value(QLatin1StringView("http://schemas.android.com/apk/res/android"), QLatin1StringView("pathData")).toString());
    }
}

QString Look::say(const QString &name, const QString &detail) const
{
    return m_words.value(name, name).toString().replace(QStringLiteral("%1$s"), detail);
}
