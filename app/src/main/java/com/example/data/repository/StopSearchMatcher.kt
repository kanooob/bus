package com.example.data.repository

import com.example.data.model.IdelisWebStop
import java.text.Normalizer
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Utilitaire de recherche progressive et de classement par similarité pour associer
 * un nom d'arrêt géolocalisé (OpenData/GTFS) à l'arrêt officiel retourné par l'autocomplétion idelis.fr (?type=777).
 */
object StopSearchMatcher {

    const val DEFAULT_MIN_STOP_MATCH_SCORE = 0.78

    private val STOP_WORDS = setOf(
        "de", "du", "des", "la", "le", "les", "l", "d", "et", "en",
        "a", "au", "aux", "sur", "sous", "par", "pour",
        "quai", "quais", "arret", "pole"
    )

    private val GENERIC_PLACE_WORDS = setOf(
        "rue", "av", "ave", "avenue", "bd", "blvd", "boulevard",
        "pl", "place", "imp", "impasse", "all", "allee",
        "ch", "chemin", "rte", "route", "rond", "point",
        "cours", "parc", "centre", "zi", "zac", "mairie",
        "lycee", "lycees", "college", "colleges", "ecole", "ecoles",
        "stade", "stades", "cite", "residence", "lp",
        "square", "esplanade", "galerie", "passage", "lotissement", "lot",
        "batiment", "groupe", "scolaire", "institut", "eglise", "chapelle"
    )

    private val TOKEN_ABBREVIATIONS = mapOf(
        "st" to "saint",
        "ste" to "sainte",
        "av" to "avenue",
        "ave" to "avenue",
        "bd" to "boulevard",
        "blvd" to "boulevard",
        "boul" to "boulevard",
        "pl" to "place",
        "ch" to "chemin",
        "chem" to "chemin",
        "rte" to "route",
        "imp" to "impasse",
        "all" to "allee",
        "res" to "residence",
        "lp" to "lycee",
        "fac" to "faculte",
        "facs" to "faculte",
        "facultes" to "faculte",
        "univ" to "universite",
        "hop" to "hopital",
        "med" to "mediatheque",
        "assoc" to "association",
        "assocs" to "association",
        "associations" to "association",
        "adm" to "administrative",
        "admin" to "administrative",
        "stades" to "stade",
        "halles" to "halle",
        "lycees" to "lycee",
        "colleges" to "college",
        "ecoles" to "ecole",
        "cliniques" to "clinique",
        "mairies" to "mairie"
    )

    fun expandTokenAbbreviation(token: String): String = TOKEN_ABBREVIATIONS[token] ?: token

    val COMMUNE_PREFIX_REGEX = Regex(
        """^(PAU|LESCAR|LONS|BILL[ÈE]RE|BIZANOS|JURAN[ÇC]ON|SERRES[- ]CASTET|ARTIGUELOUTAN|MAZ[ÈE]RES[- ]LEZONS|MAZ[ÈE]RES|MORLA[ÀA]S|IDRON|SENDETS|OUSSE|L[ÉE]E|ARESSY|GELOS|GAN|LAROIN|POEY[- ]DE[- ]LESCAR|SAUVAGNON|MONTARDON|BOUILLON|UZOS|RONTIGNON|NARCASTET|MEILLON|ASSAT|BORDES|NOUSTY|ARTIX|SOUMOULOU|BOSDARROS|SIROS|BEYRIE|DENGUIN|AUSSEVIELLE|SAUVETERRE)\s*[-–]?\s+""",
        RegexOption.IGNORE_CASE
    )

    private val QUAI_SUFFIX_REGEX = Regex(
        """(?i)\s*[-–]?\s*\bquai[s]?\s+[a-z0-9]+\b|\s*[-–]?\s*\bquai[s]?\b"""
    )

    private val COMBINING_MARKS_REGEX = Regex("""\p{InCombiningDiacriticalMarks}+""")
    private val NON_ALNUM_SPACE_REGEX = Regex("""[^a-z0-9]+""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val QUERY_SPLIT_REGEX = Regex("""[\s\-–/'’(),.:;]+""")
    private val QUAI_IN_NORM_REGEX = Regex("""\bquai\s+([a-z0-9]+)\b""")

    private val normalizedCommuneCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun isAllAscii(s: String): Boolean {
        for (i in s.indices) {
            if (s[i].code >= 128) return false
        }
        return true
    }

    fun normalizeForComparison(raw: String): String {
        val withoutAccents = if (isAllAscii(raw)) {
            raw
        } else {
            val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
            COMBINING_MARKS_REGEX.replace(decomposed, "")
        }
        return withoutAccents
            .lowercase(Locale.ROOT)
            .replace(NON_ALNUM_SPACE_REGEX, " ")
            .trim()
    }

    fun stripQuai(raw: String): String {
        return raw.replace(QUAI_SUFFIX_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim(' ', '-', '–', ',', ':')
    }

    fun stripLeadingCommune(raw: String, extraCommunes: Collection<String> = emptyList()): String {
        val rawTrimmed = raw.trim()
        var stripped = rawTrimmed.replace(COMMUNE_PREFIX_REGEX, "").trim(' ', '-', '–', ',', ':')
        if (stripped == rawTrimmed && extraCommunes.isNotEmpty()) {
            val rawNorm = normalizeForComparison(rawTrimmed)
            for (commune in extraCommunes) {
                val cNorm = normalizedCommuneCache.getOrPut(commune) { normalizeForComparison(commune) }
                if (cNorm.length >= 3 && rawNorm.startsWith("$cNorm ")) {
                    val trimmedCandidate = rawTrimmed.drop(commune.trim().length).trim(' ', '-', '–', ',', ':')
                    if (trimmedCandidate.isNotBlank()) {
                        stripped = trimmedCandidate
                        break
                    }
                }
            }
        }
        return stripped.ifBlank { rawTrimmed }
    }

    fun stripCommuneAndQuai(raw: String, extraCommunes: Collection<String> = emptyList()): String {
        return stripLeadingCommune(stripQuai(raw), extraCommunes)
    }

    /**
     * Génère une séquence ordonnée de requêtes de recherche, exactement comme une recherche manuelle :
     * 1. Le nom complet de l'arrêt
     * 2. Le nom nettoyé (sans quai / sans commune)
     * 3. Des sous-requêtes à quelques mots (2 mots puis mots distinctifs) en cas d'absence de résultat
     */
    fun buildProgressiveSearchQueries(
        rawStopName: String,
        fallbackPole: String? = null
    ): List<String> {
        val rawTrimmed = rawStopName.trim()
        if (rawTrimmed.isBlank()) return emptyList()

        val ordered = LinkedHashMap<String, String>()
        fun addQuery(q: String?) {
            val clean = q?.replace(MULTI_SPACE_REGEX, " ")?.trim(' ', '-', '–', ',', ':', '.')
            if (!clean.isNullOrBlank() && clean.length >= 2) {
                val key = normalizeForComparison(clean)
                if (key.isNotBlank() && !ordered.containsKey(key)) {
                    ordered[key] = clean
                }
            }
        }

        val withoutQuai = stripQuai(rawTrimmed)
        val withoutCommuneAndQuai = stripLeadingCommune(withoutQuai)

        // 1. Recherche directe (même logique que la saisie manuelle)
        addQuery(rawTrimmed)
        addQuery(withoutQuai)
        addQuery(withoutCommuneAndQuai)
        addQuery(fallbackPole)

        // 2. Extraction de mots significatifs pour le repli "quelques mots"
        val baseForWords = withoutCommuneAndQuai.ifBlank { withoutQuai }.ifBlank { rawTrimmed }
        val rawWords = baseForWords
            .split(QUERY_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.isNotBlank() }

        val meaningfulWords = rawWords.filter { word ->
            val norm = normalizeForComparison(word)
            norm.length >= 2 && norm !in STOP_WORDS
        }

        val distinctiveWords = meaningfulWords.filter { word ->
            normalizeForComparison(word) !in GENERIC_PLACE_WORDS
        }

        // Combinaisons de 2 mots
        if (distinctiveWords.size >= 2) {
            addQuery("${distinctiveWords[0]} ${distinctiveWords[1]}")
            if (distinctiveWords.size > 2) {
                addQuery("${distinctiveWords[distinctiveWords.size - 2]} ${distinctiveWords.last()}")
            }
        }
        if (meaningfulWords.size >= 2) {
            addQuery("${meaningfulWords[0]} ${meaningfulWords[1]}")
            if (meaningfulWords.size > 2) {
                addQuery("${meaningfulWords[meaningfulWords.size - 2]} ${meaningfulWords.last()}")
            }
        }

        // Repli mot unique le plus distinctif (plus longs mots d'abord)
        val singleCandidates = (distinctiveWords.ifEmpty { meaningfulWords })
            .sortedByDescending { normalizeForComparison(it).length }
        for (word in singleCandidates) {
            if (normalizeForComparison(word).length >= 3) {
                addQuery(word)
            }
        }
        if (ordered.size <= 1) {
            for (word in singleCandidates) {
                addQuery(word)
            }
        }

        return ordered.values.take(8).toList()
    }

    /**
     * Choisit l'arrêt web le plus ressemblant au nom d'arrêt cible.
     */
    fun selectMostSimilarWebStop(
        targetStopName: String,
        candidates: List<IdelisWebStop>
    ): IdelisWebStop? {
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates.first()

        return candidates.maxByOrNull { candidate ->
            computeStopSimilarityScore(targetStopName, candidate)
        }
    }

    fun computeStopSimilarityScore(
        targetRaw: String,
        candidate: IdelisWebStop
    ): Double {
        return max(
            scorePair(targetRaw, candidate.name),
            scorePair(targetRaw, candidate.pole)
        )
    }

    fun scoreStopNamePair(targetRaw: String, candidateRaw: String): Double {
        return scorePair(targetRaw, candidateRaw)
    }

    /**
     * Sélectionne l'élément dont le nom correspond le mieux à [targetStopName] si son score
     * atteint au moins [minScore] (gère les préfixes génériques omis comme "Lycée", les abréviations
     * "St/Av/Bd/Pl/Ch/Imp", les accents, tirets et préfixes de commune).
     */
    fun <T> selectBestMatchingItem(
        targetStopName: String,
        items: Iterable<T>,
        minScore: Double = DEFAULT_MIN_STOP_MATCH_SCORE,
        nameSelector: (T) -> String,
        secondaryNameSelector: ((T) -> String?)? = null
    ): T? {
        if (targetStopName.isBlank()) return null
        var bestItem: T? = null
        var bestScore = -1.0
        for (item in items) {
            val primaryScore = scorePair(targetStopName, nameSelector(item))
            val secondary = secondaryNameSelector?.invoke(item)
            val itemScore = if (!secondary.isNullOrBlank()) {
                max(primaryScore, scorePair(targetStopName, secondary))
            } else {
                primaryScore
            }
            if (itemScore > bestScore) {
                bestScore = itemScore
                bestItem = item
            }
        }
        return if (bestItem != null && bestScore >= minScore) bestItem else null
    }

    private fun scorePair(targetRaw: String, candidateRaw: String): Double {
        val targetFullNorm = normalizeForComparison(targetRaw)
        val candFullNorm = normalizeForComparison(candidateRaw)
        if (targetFullNorm.isBlank() || candFullNorm.isBlank()) return 0.0

        if (targetFullNorm == candFullNorm) return 1.5

        val targetNoQuai = normalizeForComparison(stripQuai(targetRaw))
        val candNoQuai = normalizeForComparison(stripQuai(candidateRaw))
        if (targetNoQuai.isNotBlank() && targetNoQuai == candNoQuai) return 1.4

        val targetNoCity = normalizeForComparison(stripLeadingCommune(stripQuai(targetRaw)))
        val candNoCity = normalizeForComparison(stripLeadingCommune(stripQuai(candidateRaw)))

        // Score par recoupement de mots significatifs (F1), complet et sans commune
        val targetTokens = tokenizeMeaningful(targetNoQuai)
        val candTokens = tokenizeMeaningful(candNoQuai)
        val targetTokensNoCity = if (targetNoCity.isNotBlank()) tokenizeMeaningful(targetNoCity) else targetTokens
        val candTokensNoCity = if (candNoCity.isNotBlank()) tokenizeMeaningful(candNoCity) else candTokens

        val expandedTargetNoCity = targetTokensNoCity.joinToString(" ") { expandTokenAbbreviation(it) }
        val expandedCandNoCity = candTokensNoCity.joinToString(" ") { expandTokenAbbreviation(it) }
        if (expandedTargetNoCity.isNotBlank() && expandedTargetNoCity == expandedCandNoCity) {
            return 1.32
        }

        val tokenF1Full = computeTokenF1(targetTokens, candTokens)
        val tokenF1NoCity = computeTokenF1(targetTokensNoCity, candTokensNoCity)
        val bestTokenF1 = max(tokenF1Full, tokenF1NoCity)

        // Similarité de Levenshtein normalisée (comparaison complète et sans commune)
        val charSimFull = normalizedLevenshtein(targetNoQuai, candNoQuai)
        val charSimNoCity = if (targetNoCity.isNotBlank() && candNoCity.isNotBlank()) {
            max(
                normalizedLevenshtein(targetNoCity, candNoCity),
                normalizedLevenshtein(expandedTargetNoCity, expandedCandNoCity)
            )
        } else 0.0
        val bestCharSim = max(charSimFull, charSimNoCity)

        var bonus = 0.0
        if (targetNoCity.isNotBlank() && targetNoCity == candNoCity) {
            bonus += 0.20
        } else if (targetNoCity.isNotBlank() && candNoCity.isNotBlank() &&
            (candNoCity.contains(targetNoCity) || targetNoCity.contains(candNoCity) ||
                expandedCandNoCity.contains(expandedTargetNoCity) || expandedTargetNoCity.contains(expandedCandNoCity))
        ) {
            bonus += 0.08
        }

        // Bonus fort si tous les mots distinctifs (hors qualifiants génériques comme Lycée/Place/Mairie/Rue)
        // correspondent des deux côtés, sans conflit de type générique (ex: "Saint-John Perse" <-> "Lycée Saint John Perse").
        val targetDistinctive = targetTokensNoCity.filter { expandTokenAbbreviation(it) !in GENERIC_PLACE_WORDS }
        val candDistinctive = candTokensNoCity.filter { expandTokenAbbreviation(it) !in GENERIC_PLACE_WORDS }
        if (targetDistinctive.isNotEmpty() && candDistinctive.isNotEmpty()) {
            val allTargetInCand = targetDistinctive.all { t -> candDistinctive.any { c -> tokensMatch(t, c) } }
            val allCandInTarget = candDistinctive.all { c -> targetDistinctive.any { t -> tokensMatch(t, c) } }
            if (allTargetInCand && allCandInTarget) {
                val targetGeneric = targetTokensNoCity
                    .map(::expandTokenAbbreviation)
                    .filter { it in GENERIC_PLACE_WORDS }
                    .toSet()
                val candGeneric = candTokensNoCity
                    .map(::expandTokenAbbreviation)
                    .filter { it in GENERIC_PLACE_WORDS }
                    .toSet()
                val compatibleGenerics = targetGeneric.isEmpty() ||
                    candGeneric.isEmpty() ||
                    targetGeneric.containsAll(candGeneric) ||
                    candGeneric.containsAll(targetGeneric)
                if (compatibleGenerics) {
                    bonus += 0.24
                }
            }
        }

        // Bonus léger si le même quai est mentionné des deux côtés
        val targetQuai = QUAI_IN_NORM_REGEX.find(targetFullNorm)?.groupValues?.getOrNull(1)
        val candQuai = QUAI_IN_NORM_REGEX.find(candFullNorm)?.groupValues?.getOrNull(1)
        if (targetQuai != null && targetQuai == candQuai) {
            bonus += 0.05
        }

        return 0.60 * bestTokenF1 + 0.40 * bestCharSim + bonus
    }

    private fun computeTokenF1(targetTokens: List<String>, candTokens: List<String>): Double {
        if (targetTokens.isEmpty() || candTokens.isEmpty()) return 0.0
        val matchedTarget = targetTokens.count { t -> candTokens.any { c -> tokensMatch(t, c) } }
        val matchedCand = candTokens.count { c -> targetTokens.any { t -> tokensMatch(t, c) } }
        val precision = matchedCand.toDouble() / candTokens.size
        val recall = matchedTarget.toDouble() / targetTokens.size
        return if (precision + recall > 0.0) (2.0 * precision * recall) / (precision + recall) else 0.0
    }

    private fun tokenizeMeaningful(normalizedText: String): List<String> {
        val all = normalizedText.split(" ").filter { it.isNotBlank() }
        val filtered = all.filter { it !in STOP_WORDS }
        return filtered.ifEmpty { all }
    }

    private fun tokensMatch(a: String, b: String): Boolean {
        if (a == b) return true
        val expA = expandTokenAbbreviation(a)
        val expB = expandTokenAbbreviation(b)
        if (expA == expB) return true
        // Abréviations d'une lettre (ex: "f" pour "francois") et préfixes significatifs
        if (expA.length == 1 && expB.startsWith(expA)) return true
        if (expB.length == 1 && expA.startsWith(expB)) return true
        if (expA.length >= 2 && expB.length >= 2 && (expA.startsWith(expB) || expB.startsWith(expA)) &&
            min(expA.length, expB.length).toDouble() / max(expA.length, expB.length) >= 0.45
        ) {
            return true
        }
        val maxLen = max(expA.length, expB.length)
        if (maxLen >= 4) {
            val dist = levenshteinDistance(expA, expB)
            return dist <= 1 || (maxLen >= 7 && dist <= 2)
        }
        return false
    }

    private fun normalizedLevenshtein(a: String, b: String): Double {
        if (a.isBlank() && b.isBlank()) return 1.0
        val maxLen = max(a.length, b.length)
        if (maxLen == 0) return 0.0
        val dist = levenshteinDistance(a, b)
        return (1.0 - dist.toDouble() / maxLen.toDouble()).coerceIn(0.0, 1.0)
    }

    fun levenshteinDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length

        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)

        for (i in 1..a.length) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }
}
