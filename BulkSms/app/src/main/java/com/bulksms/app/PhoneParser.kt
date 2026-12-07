package com.bulksms.app

/** تنظيف الأرقام المكتوبة وتحويلها إلى صيغة دولية موحّدة. */
object PhoneParser {

    const val MAX_PER_CAMPAIGN = 100

    data class Result(
        val valid: List<String>,
        val invalidCount: Int,
        val duplicateCount: Int
    )

    fun parse(raw: String, countryCode: String): Result {
        val cc = normalizeCountry(countryCode)
        val ccDigits = cc.removePrefix("+")
        val seen = LinkedHashSet<String>()
        var invalid = 0
        var duplicates = 0

        raw.split('\n', '\r', ',', ';', '،', '؛').forEach { token ->
            val t = toAsciiDigits(token)
            val hasPlus = t.trim().startsWith("+")
            val digits = t.filter { it in '0'..'9' }
            if (digits.isEmpty()) return@forEach

            val number = normalize(hasPlus, digits, cc, ccDigits)
            val length = number.count { it in '0'..'9' }
            when {
                length !in 8..15 -> invalid++
                !seen.add(number) -> duplicates++
            }
        }
        return Result(seen.toList(), invalid, duplicates)
    }

    private fun normalize(hasPlus: Boolean, digits: String, cc: String, ccDigits: String): String =
        when {
            hasPlus -> "+$digits"
            digits.startsWith("00") -> "+" + digits.drop(2)
            digits.startsWith("0") -> if (cc.isNotEmpty()) cc + digits.drop(1) else digits
            ccDigits.isNotEmpty() && digits.startsWith(ccDigits) && digits.length > ccDigits.length + 6 ->
                "+$digits"
            cc.isNotEmpty() -> cc + digits
            else -> digits
        }

    private fun normalizeCountry(input: String): String {
        val d = toAsciiDigits(input).filter { it in '0'..'9' }.trimStart('0')
        return if (d.isEmpty()) "" else "+$d"
    }

    /** يحوّل الأرقام العربية (٠-٩) والفارسية (۰-۹) إلى أرقام إنجليزية. */
    private fun toAsciiDigits(s: String): String = buildString(s.length) {
        for (c in s) {
            when (c) {
                in '٠'..'٩' -> append('0' + (c - '٠'))
                in '۰'..'۹' -> append('0' + (c - '۰'))
                else -> append(c)
            }
        }
    }
}
