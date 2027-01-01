package com.directvc.linux

import com.directvc.common.Lock
import com.directvc.common.currentTimeMillis
import com.directvc.common.hold
import com.directvc.log.LogSink
import kotlin.time.Duration.Companion.milliseconds

/** Two log files of at most 1 MB in [folder], the older one replaced when the newer is full. Never fails a caller. */
class FileLog(folder: String, private val debug: Boolean, private val limit: Int = 1024 * 1024) : LogSink {
    private val current = "$folder/directvc.log"
    private val previous = "$folder/directvc.log.1"
    private val lock = Lock()
    private var size = try { Files.read(current)?.length ?: 0 } catch (_: Exception) { 0 }

    override fun write(event: String, safeDetails: String, showDebugStatus: Boolean) = lock.hold {
        val line = "${utc(currentTimeMillis())} [$event] $safeDetails\n"
        if (debug) print(line)
        if (size + line.length > limit) {
            platform.posix.rename(current, previous)
            size = 0
        }
        if (Files.append(current, line)) size += line.length
    }

    fun clear() = lock.hold {
        Files.delete(current)
        Files.delete(previous)
        size = 0
    }

    internal companion object {
        /** ISO 8601 in UTC, by the usual days-to-date rule for the Gregorian calendar. */
        fun utc(ms: Long): String {
            val days = ms.floorDiv(86_400_000L)
            val shifted = days + 719_468 // days since 1 March of year 0
            val era = shifted.floorDiv(146_097L)
            val dayOfEra = shifted.mod(146_097L)
            val yearOfEra = (dayOfEra - dayOfEra / 1460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365
            val dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100)
            val shiftedMonth = (5 * dayOfYear + 2) / 153
            val day = dayOfYear - (153 * shiftedMonth + 2) / 5 + 1
            val month = if (shiftedMonth < 10) shiftedMonth + 3 else shiftedMonth - 9
            val year = yearOfEra + era * 400 + if (month <= 2) 1 else 0
            fun Number.pad(width: Int) = toString().padStart(width, '0')
            return ms.mod(86_400_000L).milliseconds.toComponents { hours, minutes, seconds, nanos ->
                "${year.pad(4)}-${month.pad(2)}-${day.pad(2)}T${hours.pad(2)}:${minutes.pad(2)}:${seconds.pad(2)}.${(nanos / 1_000_000).pad(3)}Z"
            }
        }
    }
}
