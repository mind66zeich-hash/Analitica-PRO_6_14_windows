package it.coscienza.core

import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

sealed class LicenseStatus {
    data class Activated(val expiry: String) : LicenseStatus()
    data class NeedsActivation(val requestCode: String) : LicenseStatus()
    data class Invalid(val reason: String) : LicenseStatus()
    data class Expired(val expiry: String) : LicenseStatus()
}

/**
 * Attivazione con licenza, stesso algoritmo della versione Python (il sale è quello originale):
 *  - hw_hash = SHA-256(hw_raw + sale)[:16] in maiuscolo; codice richiesta "REQ-<hw_hash>"
 *  - chiave per la data D (AAAAMMGG) = SHA-256(hw_hash + D + sale)[:16] in maiuscolo
 *  - alla prima attivazione si prova la chiave inserita su 125 date, da −5 a +119 giorni da oggi, e si scrive "chiave|data"
 *  - ai lanci successivi si ricontrolla la chiave memorizzata e la scadenza
 * Nota: è un deterrente, non una protezione robusta (il sale è nel codice).
 */
object License {
    const val SECRET_SALT = "SimoneAnaliticaPro2026_FirmaInviolabile"
    private val DAY_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd")

    fun hwHash(hwRaw: String): String = Text.sha256Hex(hwRaw + SECRET_SALT).substring(0, 16).uppercase()

    fun keyFor(hwHash: String, yyyymmdd: String): String =
        Text.sha256Hex(hwHash + yyyymmdd + SECRET_SALT).substring(0, 16).uppercase()

    fun check(licenseFile: File, hwRaw: String, enteredKey: String, now: LocalDateTime = LocalDateTime.now()): LicenseStatus {
        val hw = hwHash(hwRaw)
        val entered = enteredKey.trim().uppercase()
        if (!licenseFile.exists()) {
            for (days in -5 until 120) {
                val date = now.toLocalDate().plusDays(days.toLong()).format(DAY_FORMAT)
                val key = keyFor(hw, date)
                if (entered == key) {
                    licenseFile.parentFile?.mkdirs()
                    licenseFile.writeText("$key|$date", Charsets.UTF_8)
                    return LicenseStatus.Activated(pretty(date))
                }
            }
            return LicenseStatus.NeedsActivation("REQ-$hw")
        }
        val parts = licenseFile.readText(Charsets.UTF_8).trim().split("|")
        if (parts.size != 2) return LicenseStatus.Invalid("File di licenza corrotto o manomesso.")
        val (storedKey, expiry) = parts
        if (storedKey != keyFor(hw, expiry)) return LicenseStatus.Invalid("Hardware modificato o licenza non valida.")
        val expDate = try {
            LocalDate.parse(expiry, DAY_FORMAT).atStartOfDay()
        } catch (e: Exception) {
            return LicenseStatus.Invalid("Data di scadenza non valida.")
        }
        if (now.isAfter(expDate)) return LicenseStatus.Expired(pretty(expiry))
        return LicenseStatus.Activated(pretty(expiry))
    }

    private fun pretty(d: String) = "${d.substring(0, 4)}-${d.substring(4, 6)}-${d.substring(6)}"
}
