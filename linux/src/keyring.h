#pragma once
#include <QByteArray>
#include <QString>

/** The desktop's keyring (KWallet, GNOME Keyring). It holds one text: this laptop's identity key. */
class Keyring {
public:
    /** In test builds a file in [folder] is used instead, so two copies can run on one laptop. */
    explicit Keyring(const QString &testFolder = {});

    enum class Read { Found, None, Failed };
    Read load(QByteArray &out) const;
    bool save(const QByteArray &text) const;
    bool remove() const;

private:
    QString m_testFile;
};
