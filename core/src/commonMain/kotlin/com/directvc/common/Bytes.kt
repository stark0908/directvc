package com.directvc.common

internal fun Long.bigEndian(): ByteArray = ByteArray(8) { (this shr (56 - 8 * it)).toByte() }

internal fun Int.bigEndian(): ByteArray = ByteArray(4) { (this shr (24 - 8 * it)).toByte() }
