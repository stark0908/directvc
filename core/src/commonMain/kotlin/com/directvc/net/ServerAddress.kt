package com.directvc.net

object ServerAddress {
    private val HOST = Regex("[^\\s/\\\\?#@:\\[\\]<>^`{|}%\"]+|\\[[0-9A-Fa-f:.]+]")

    fun isValid(raw: String?): Boolean {
        val value = raw?.trim().orEmpty()
        if (!value.startsWith("wss://", ignoreCase = true)) return false
        val authority = value.substring(6).takeWhile { it !in "/\\?#" }.substringAfterLast('@')
        val port = Regex(":([0-9]*)$").find(authority)
        if (port != null && port.groupValues[1].isNotEmpty() && port.groupValues[1].toIntOrNull() !in 1..65535) return false
        return HOST.matches(authority.removeSuffix(port?.value.orEmpty()))
    }
}
