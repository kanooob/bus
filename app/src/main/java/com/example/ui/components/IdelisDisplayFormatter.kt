package com.example.ui.components

import com.example.data.model.DepartureComparison
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/**
 * Utilitaire centralisé pour harmoniser le formatage des noms d'arrêts,
 * des destinations, des quais, des libellés de lignes et des horaires/écarts.
 */
object IdelisDisplayFormatter {

    data class FormattedDestination(
        val destination: String,
        val quai: String?
    ) {
        val fullDisplay: String
            get() = if (quai != null) "$destination ($quai)" else destination
    }

    data class FormattedDepartureTiming(
        val waitTimeText: String,
        val arrivalLabelText: String,
        val punctualityText: String,
        val effectiveDelayMinutes: Int
    )

    private val QUAI_SUFFIX_REGEX = Regex("""\s*\((Quai\s+[^)]+)\)\s*$""", RegexOption.IGNORE_CASE)
    private val PERIOD_NO_SPACE_REGEX = Regex("""([A-Za-zÀ-ÖØ-öø-ÿ]+)\.(?=[A-Za-zÀ-ÖØ-öø-ÿ]{2,})""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    private val KNOWN_ACRONYMS = setOf(
        "CST", "SNCF", "UPPA", "LP", "CH", "ZAC", "ZI", "IUT", "BTP",
        "CFA", "ESAT", "EHPAD", "MJC", "TER", "PR", "P+R", "RER",
        "COXI", "T1", "T2", "T3", "T4", "L1", "L2",
        "I", "II", "III", "IV", "V", "VI"
    )

    private val LOWERCASE_CONNECTORS = setOf(
        "de", "du", "des", "la", "le", "les", "au", "aux", "en", "et", "sur", "sous", "à"
    )

    private val ACCENT_CORRECTIONS: Map<String, String> = mapOf(
        "cite" to "cité",
        "cites" to "cités",
        "multimedia" to "multimédia",
        "hopital" to "hôpital",
        "hopitaux" to "hôpitaux",
        "universite" to "université",
        "pole" to "pôle",
        "poles" to "pôles",
        "febus" to "fébus",
        "mazeres" to "mazères",
        "billere" to "billère",
        "morlaas" to "morlaàs",
        "jurancon" to "jurançon",
        "francois" to "françois",
        "pyrenees" to "pyrénées",
        "chateau" to "château",
        "etats" to "états",
        "eglise" to "église",
        "lycee" to "lycée",
        "college" to "collège",
        "allee" to "allée",
        "allees" to "allées",
        "therese" to "thérèse",
        "helene" to "hélène",
        "andre" to "andré",
        "rene" to "rené",
        "pere" to "père",
        "leon" to "léon",
        "marechal" to "maréchal",
        "general" to "général",
        "aeroport" to "aéroport",
        "chene" to "chêne",
        "chenes" to "chênes",
        "pres" to "prés",
        "theatre" to "théâtre",
        "mediatheque" to "médiathèque",
        "republique" to "république",
        "resistance" to "résistance",
        "liberation" to "libération",
        "etudiants" to "étudiants",
        "ecole" to "école",
        "ecoles" to "écoles",
        "stade" to "stade",
        "bearn" to "béarn",
        "sevignacq" to "sévignacq"
    )

    fun formatLineLabel(lineRef: String): String {
        val clean = lineRef.trim()
        return when {
            clean.equals("F", ignoreCase = true) ||
                clean.equals("FEBUS", ignoreCase = true) ||
                clean.equals("FÉBUS", ignoreCase = true) -> "Fébus"
            clean.equals("COXI", ignoreCase = true) ||
                clean.equals("COX", ignoreCase = true) ||
                clean.equals("COXITIS", ignoreCase = true) -> "Coxitis"
            com.example.data.remote.GtfsScheduleIndex.isOvaligneLineCode(clean) ->
                com.example.data.remote.GtfsScheduleIndex.OVALIGNE_DISPLAY_NAME
            clean.startsWith("Ligne ", ignoreCase = true) -> {
                val suffix = clean.substring(6).trim()
                "Ligne ${suffix.uppercase(Locale.FRANCE)}"
            }
            clean.startsWith("Ligne", ignoreCase = true) && clean.length > 5 -> {
                val suffix = clean.substring(5).trim()
                "Ligne ${suffix.uppercase(Locale.FRANCE)}"
            }
            else -> "Ligne ${clean.uppercase(Locale.FRANCE)}"
        }
    }

    fun formatDestinationParts(rawDestination: String): FormattedDestination {
        val trimmed = rawDestination.trim()
        if (trimmed.isEmpty()) return FormattedDestination("", null)

        val quaiMatch = QUAI_SUFFIX_REGEX.find(trimmed)
        val rawQuai = quaiMatch?.groupValues?.getOrNull(1)?.trim()
        val normalizedQuai = rawQuai?.let { q ->
            val rest = q.removePrefix("Quai").removePrefix("quai").removePrefix("QUAI").trim()
            if (rest.isNotEmpty()) "Quai ${rest.uppercase(Locale.FRANCE)}" else "Quai"
        }

        val rawMain = if (quaiMatch != null) {
            trimmed.substring(0, quaiMatch.range.first).trim()
        } else {
            trimmed
        }

        return FormattedDestination(
            destination = formatLocationName(rawMain),
            quai = normalizedQuai
        )
    }

    fun formatDestinationFull(rawDestination: String): String {
        return formatDestinationParts(rawDestination).fullDisplay
    }

    fun formatLocationName(rawName: String): String {
        val cleaned = rawName.trim()
            .replace(MULTI_SPACE_REGEX, " ")
            .replace(PERIOD_NO_SPACE_REGEX, "$1. ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        if (cleaned.isEmpty()) return ""

        val tokens = cleaned.split(" ")
        return tokens.mapIndexed { index, token ->
            formatSpaceToken(token, isFirstToken = index == 0)
        }.joinToString(" ")
    }

    private fun formatSpaceToken(token: String, isFirstToken: Boolean): String {
        if (token.isEmpty()) return token
        if (token == "-" || token == "–" || token == "/" || token == "•") return token

        // Séparer les segments reliés par tiret (ex: MAZERES-LEZONS -> Mazères-Lezons)
        val hyphenParts = token.split("-")
        if (hyphenParts.size > 1) {
            return hyphenParts.mapIndexed { partIdx, part ->
                formatWordWithApostrophe(part, isFirstToken = isFirstToken && partIdx == 0, allowLowerConnector = partIdx > 0)
            }.joinToString("-")
        }
        return formatWordWithApostrophe(token, isFirstToken = isFirstToken, allowLowerConnector = !isFirstToken)
    }

    private fun formatWordWithApostrophe(
        word: String,
        isFirstToken: Boolean,
        allowLowerConnector: Boolean
    ): String {
        val aposIndex = word.indexOf('\'').takeIf { it >= 0 } ?: word.indexOf('’')
        if (aposIndex in 1 until word.length - 1) {
            val prefix = word.substring(0, aposIndex)
            val aposChar = word[aposIndex]
            val stem = word.substring(aposIndex + 1)
            val formattedPrefix = if (prefix.length == 1 && prefix.equals("d", ignoreCase = true) && !isFirstToken) {
                "d"
            } else if (prefix.length == 1 && prefix.equals("l", ignoreCase = true)) {
                if (prefix[0].isLowerCase() && !isFirstToken) "l" else "L"
            } else {
                formatSimpleWord(prefix, isFirstToken = isFirstToken, allowLowerConnector = allowLowerConnector)
            }
            val formattedStem = formatSimpleWord(stem, isFirstToken = true, allowLowerConnector = false)
            return "$formattedPrefix$aposChar$formattedStem"
        }
        return formatSimpleWord(word, isFirstToken = isFirstToken, allowLowerConnector = allowLowerConnector)
    }

    private fun formatSimpleWord(
        word: String,
        isFirstToken: Boolean,
        allowLowerConnector: Boolean
    ): String {
        if (word.isEmpty()) return word
        // Préserver une ponctuation finale éventuelle (ex: "F." ou "St.")
        val trailingDot = word.endsWith(".")
        val core = if (trailingDot) word.dropLast(1) else word
        if (core.isEmpty()) return word

        val upperCore = core.uppercase(Locale.ROOT)
        if (core.length == 1 && core[0].isLetter()) {
            val ch = if (!isFirstToken && allowLowerConnector && core.equals("à", ignoreCase = true)) "à" else upperCore
            return if (trailingDot) "$ch." else ch
        }
        if (upperCore in KNOWN_ACRONYMS || core.contains('.')) {
            return word
        }

        val lowerCore = core.lowercase(Locale.FRANCE)
        if (!isFirstToken && allowLowerConnector && lowerCore in LOWERCASE_CONNECTORS) {
            return if (trailingDot) "$lowerCore." else lowerCore
        }

        val accentedLower = ACCENT_CORRECTIONS[lowerCore]
        val lettersOnly = core.filter { it.isLetter() }
        val isAllUpper = lettersOnly.length >= 2 && lettersOnly.all { it.isUpperCase() }

        val resolvedCore = when {
            accentedLower != null -> {
                if (isAllUpper || core.firstOrNull()?.isUpperCase() == true) {
                    accentedLower.replaceFirstChar { it.titlecase(Locale.FRANCE) }
                } else {
                    accentedLower
                }
            }
            isAllUpper -> {
                lowerCore.replaceFirstChar { it.titlecase(Locale.FRANCE) }
            }
            else -> core
        }

        return if (trailingDot) "$resolvedCore." else resolvedCore
    }

    fun parseClockMinutesOfDay(rawTime: String?): Int? {
        if (rawTime.isNullOrBlank()) return null
        val match = Regex("""(\d{1,2})\s*[:hH]\s*(\d{2})""").find(rawTime.trim()) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        if (hour < 0 || hour > 29 || minute < 0 || minute > 59) return null
        return ((hour * 60 + minute) % 1440 + 1440) % 1440
    }

    fun formatMinutesOfDay(minutesOfDay: Int): String {
        val wrapped = ((minutesOfDay % 1440) + 1440) % 1440
        return String.format(Locale.FRANCE, "%02d:%02d", wrapped / 60, wrapped % 60)
    }

    fun computeClockDiffMinutes(expectedMinutesOfDay: Int, aimedMinutesOfDay: Int): Int {
        var diff = expectedMinutesOfDay - aimedMinutesOfDay
        if (diff > 720) diff -= 1440
        if (diff < -720) diff += 1440
        return diff
    }

    fun resolveDepartureTiming(
        departure: DepartureComparison,
        showSimulatedDelays: Boolean = false,
        nowCalProvider: () -> Calendar = { Calendar.getInstance(TimeZone.getTimeZone("Europe/Paris")) }
    ): FormattedDepartureTiming {
        val hasLiveStatus = departure.isRealTime || showSimulatedDelays
        val aimedMinutesOfDay = parseClockMinutesOfDay(departure.aimedDepartureTimeFormatted)
        val expectedMinutesOfDay = parseClockMinutesOfDay(departure.expectedDepartureTimeFormatted)

        val effectiveDelay = when {
            !hasLiveStatus -> 0
            departure.delayMinutes != 0 -> departure.delayMinutes
            departure.hasRealGtfsMatch &&
                !departure.isDelayIndeterminate &&
                aimedMinutesOfDay != null &&
                expectedMinutesOfDay != null -> {
                val computed = computeClockDiffMinutes(expectedMinutesOfDay, aimedMinutesOfDay)
                if (abs(computed) <= 180) computed else 0
            }
            else -> 0
        }

        val arrivalClockTime = when {
            departure.isRealTime && expectedMinutesOfDay != null -> formatMinutesOfDay(expectedMinutesOfDay)
            departure.isRealTime && aimedMinutesOfDay != null -> formatMinutesOfDay(aimedMinutesOfDay + effectiveDelay)
            !departure.isRealTime && aimedMinutesOfDay != null -> formatMinutesOfDay(aimedMinutesOfDay)
            !departure.isRealTime && expectedMinutesOfDay != null -> formatMinutesOfDay(expectedMinutesOfDay)
            else -> {
                val cal = (nowCalProvider().clone() as Calendar).apply {
                    add(Calendar.MINUTE, departure.minutesUntilDeparture.toInt())
                }
                String.format(
                    Locale.FRANCE,
                    "%02d:%02d",
                    cal.get(Calendar.HOUR_OF_DAY),
                    cal.get(Calendar.MINUTE)
                )
            }
        }

        val mins = departure.minutesUntilDeparture.coerceAtLeast(0L)
        val waitTimeText = when {
            mins <= 0L -> if (departure.isRealTime) "Imminent" else "Maintenant"
            mins == 1L -> "Dans 1min"
            mins >= 60L -> {
                val h = mins / 60L
                val m = mins % 60L
                if (m == 0L) "Dans ${h}h" else String.format(Locale.FRANCE, "Dans %dh%02d", h, m)
            }
            else -> "Dans ${mins}min"
        }

        val arrivalLabelText = if (departure.isRealTime) {
            "Arrivée $arrivalClockTime"
        } else {
            "Prévu $arrivalClockTime"
        }

        val punctualityText = when {
            !hasLiveStatus -> "Théorique"
            effectiveDelay > 0 -> "+${effectiveDelay}min"
            effectiveDelay < 0 -> "${effectiveDelay}min"
            else -> "À l'heure"
        }

        return FormattedDepartureTiming(
            waitTimeText = waitTimeText,
            arrivalLabelText = arrivalLabelText,
            punctualityText = punctualityText,
            effectiveDelayMinutes = effectiveDelay
        )
    }
}
