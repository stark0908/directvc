package com.directvc.common

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow

/** Always a point as separator, whatever the language: for logs and the call details page. */
internal fun Double.fixed(decimals: Int): String {
    if (!isFinite()) return toString()
    val scale = 10.0.pow(decimals).toLong()
    val units = floor(abs(this) * scale + 0.5).toLong()
    val sign = if (this < 0 && units > 0) "-" else ""
    val whole = "$sign${units / scale}"
    return if (decimals == 0) whole else whole + "." + (units % scale).toString().padStart(decimals, '0')
}
