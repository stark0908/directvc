package com.directvc.net

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object ServerAddress {
    fun isValid(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val value = raw.trim()
        if (!value.startsWith("wss://", ignoreCase = true)) return false
        val url = ("https://" + value.substring(6)).toHttpUrlOrNull() ?: return false
        return url.host.isNotEmpty()
    }
}
