#undef signals // libsecret's headers use this word
#include <libsecret/secret.h>
#define signals Q_SIGNALS
#include "keyring.h"
#include <QFile>

static const SecretSchema *schema()
{
    static const SecretSchema it = {"com.directvc.Identity", SECRET_SCHEMA_NONE,
        {{"purpose", SECRET_SCHEMA_ATTRIBUTE_STRING}, {nullptr, SECRET_SCHEMA_ATTRIBUTE_STRING}}, 0, {}, {}, {}, {}, {}, {}, {}};
    return &it;
}

static bool failed(GError *error)
{
    if (!error)
        return false;
    qWarning("Keyring: %s", error->message);
    g_error_free(error);
    return true;
}

Keyring::Keyring(const QString &testFolder)
    : m_testFile(testFolder.isEmpty() ? QString() : testFolder + QStringLiteral("/test-identity"))
{
}

Keyring::Read Keyring::load(QByteArray &out) const
{
    if (!m_testFile.isEmpty()) {
        QFile file(m_testFile);
        if (!file.exists())
            return Read::None;
        if (!file.open(QIODevice::ReadOnly))
            return Read::Failed;
        out = file.readAll();
        return Read::Found;
    }
    GError *error = nullptr;
    gchar *text = secret_password_lookup_sync(schema(), nullptr, &error, "purpose", "identity", nullptr);
    if (failed(error))
        return Read::Failed;
    if (text) {
        out = text;
        secret_password_free(text);
        return Read::Found;
    }
    // A keyring the user did not unlock also answers "nothing". That must not lead to a new key.
    GList *items = secret_password_search_sync(schema(), SECRET_SEARCH_ALL, nullptr, &error, "purpose", "identity", nullptr);
    if (failed(error))
        return Read::Failed;
    const bool locked = items != nullptr;
    g_list_free_full(items, g_object_unref);
    return locked ? Read::Failed : Read::None;
}

bool Keyring::save(const QByteArray &text) const
{
    if (!m_testFile.isEmpty()) {
        QFile file(m_testFile);
        return file.open(QIODevice::WriteOnly) && file.setPermissions(QFile::ReadOwner | QFile::WriteOwner)
            && file.write(text) == text.size() && file.flush();
    }
    GError *error = nullptr;
    const bool done = secret_password_store_sync(schema(), SECRET_COLLECTION_DEFAULT, "Reminder", text.constData(),
        nullptr, &error, "purpose", "identity", nullptr);
    return !failed(error) && done;
}

bool Keyring::remove() const
{
    if (!m_testFile.isEmpty())
        return !QFile::exists(m_testFile) || QFile::remove(m_testFile);
    GError *error = nullptr;
    secret_password_clear_sync(schema(), nullptr, &error, "purpose", "identity", nullptr);
    if (failed(error))
        return false;
    QByteArray left;
    return load(left) == Read::None;
}
