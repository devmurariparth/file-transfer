package com.filetransfer.app

import java.security.SecureRandom

/**
 * Generates unique 6-digit numeric connection codes ("100000" to "999999")
 * while preventing duplicate codes during an active session.
 */
class ConnectionCodeGenerator(
    private val random: SecureRandom = SecureRandom()
) {
    private val issuedCodes = HashSet<String>()

    @Synchronized
    fun nextUniqueCode(): String {
        if (issuedCodes.size >= MAX_POOL_CACHE) {
            issuedCodes.clear()
        }
        var candidate: String
        var attempts = 0
        do {
            val number = 100_000 + random.nextInt(900_000)
            candidate = number.toString()
            attempts++
        } while (!issuedCodes.add(candidate) && attempts < MAX_ATTEMPTS)

        return candidate
    }

    companion object {
        private const val MAX_POOL_CACHE = 50_000
        private const val MAX_ATTEMPTS = 64
    }
}

fun formatConnectionCode(code: String): String {
    val digits = code.filter { it.isDigit() }.take(6)
    return if (digits.length == 6) {
        "${digits.substring(0, 3)} ${digits.substring(3, 6)}"
    } else {
        digits
    }
}
