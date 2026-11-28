package com.example.utilities

object PersianTextUtils {
    private val persianDigits = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')

    fun toPersianDigits(input: String, enabled: Boolean = true): String {
        if (!enabled) return input
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when {
                ch in '0'..'9' -> sb.append(persianDigits[ch - '0'])
                ch in '٠'..'٩' -> sb.append(persianDigits[ch - '٠'])
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun toEnglishDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when {
                ch in '۰'..'۹' -> sb.append(('0'.code + (ch - '۰')).toChar())
                ch in '٠'..'٩' -> sb.append(('0'.code + (ch - '٠')).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun formatInt(value: Int, usePersianDigits: Boolean = true): String =
        toPersianDigits(value.toString(), usePersianDigits)

    fun formatTime(hour: Int, minute: Int, usePersianDigits: Boolean = true): String {
        val raw = "%02d:%02d".format(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
        return toPersianDigits(raw, usePersianDigits)
    }

    fun formatTimeFromMinutes(totalMinutes: Int, usePersianDigits: Boolean = true): String {
        val h = (totalMinutes / 60).coerceIn(0, 23)
        val m = (totalMinutes % 60).coerceIn(0, 59)
        return formatTime(h, m, usePersianDigits)
    }
}
