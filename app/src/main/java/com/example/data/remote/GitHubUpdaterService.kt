package com.example.data.remote

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.example.data.remote.NetworkErrorHelper.rethrowIfCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

data class GitHubReleaseInfo(
    val tagName: String,
    val versionName: String,
    val releaseName: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?,
    val apkFileName: String?,
    val apkSizeBytes: Long = 0L,
    val isNewerThanCurrent: Boolean,
    val apkSha256: String? = null
)

sealed class AppUpdateState {
    data object Idle : AppUpdateState()
    data object Checking : AppUpdateState()
    data class UpToDate(val currentVersion: String) : AppUpdateState()
    data class UpdateAvailableWaitingWifi(val release: GitHubReleaseInfo) : AppUpdateState()
    data class Downloading(
        val release: GitHubReleaseInfo,
        val progressPercent: Int,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : AppUpdateState()
    data class ReadyToInstall(
        val release: GitHubReleaseInfo,
        val apkFilePath: String
    ) : AppUpdateState()
    data class Error(
        val message: String,
        val release: GitHubReleaseInfo? = null
    ) : AppUpdateState()
}

/**
 * Nettoie le Markdown d'une description de release GitHub pour un affichage lisible dans l'UI et les notifications.
 */
fun formatReleaseNotesForDisplay(rawNotes: String?): String {
    if (rawNotes.isNullOrBlank()) return ""
    return rawNotes
        .replace("\r\n", "\n")
        .replace("\r", "\n")
        .lineSequence()
        .map { line ->
            val trimmed = line.trimEnd()
            val withoutHeaders = trimmed.replace(Regex("^#{1,6}\\s*"), "")
            val withoutBold = withoutHeaders
                .replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
                .replace(Regex("__(.+?)__"), "$1")
                .replace(Regex("`([^`]+)`"), "$1")
            if (withoutBold.startsWith("- ") || withoutBold.startsWith("* ")) {
                "• " + withoutBold.substring(2).trimStart()
            } else {
                withoutBold
            }
        }
        .joinToString("\n")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()
}

/**
 * Service de vérification, téléchargement (sous Wi-Fi) et installation d'APK depuis GitHub Releases
 * (par défaut https://github.com/kanooob/bus).
 */
class GitHubUpdaterService(
    private val client: OkHttpClient = defaultClient()
) {
    companion object {
        private const val TAG = "GitHubUpdaterService"
        const val DEFAULT_REPO_URL = "https://github.com/kanooob/bus"
        const val MAX_APK_SIZE_BYTES = 150L * 1024L * 1024L // 150 Mo max
        private const val MAX_JSON_SIZE_BYTES = 2L * 1024L * 1024L // 2 Mo max
        private const val MAX_CHECKSUM_SIZE_BYTES = 64L * 1024L // 64 Ko max
        private val SHA256_REGEX = Regex("^[a-fA-F0-9]{64}$")

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                val location = response.header("Location")
                if (response.isRedirect && !location.isNullOrBlank()) {
                    val fromHttps = response.request.url.isHttps
                    val resolved = response.request.url.resolve(location)
                    if (fromHttps && (resolved == null || !resolved.isHttps)) {
                        response.close()
                        throw SecurityException("Redirection HTTPS vers HTTP refusée pour des raisons de sécurité.")
                    }
                }
                response
            }
            .build()

        fun isOfficialReleaseAssetUrl(
            url: String?,
            owner: String,
            repo: String,
            expectedSuffix: String? = null
        ): Boolean {
            if (url.isNullOrBlank()) return false
            val trimmed = url.trim()
            if (!trimmed.startsWith("https://", ignoreCase = true)) return false
            val uri = try {
                java.net.URI(trimmed)
            } catch (_: Exception) {
                return false
            }
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            if (!uri.host.equals("github.com", ignoreCase = true)) return false
            val expectedPrefix = "/$owner/$repo/releases/download/"
            val path = uri.rawPath ?: return false
            if (!path.startsWith(expectedPrefix, ignoreCase = true)) return false
            if (expectedSuffix != null && !path.endsWith(expectedSuffix, ignoreCase = true)) return false
            return true
        }

        fun normalizeSha256(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val cleaned = raw.trim()
                .removePrefix("sha256:")
                .removePrefix("SHA256:")
                .trim()
                .lowercase(Locale.ROOT)
            return cleaned.takeIf { SHA256_REGEX.matches(it) }
        }

        fun extractSha256FromText(text: String?, apkFileName: String?): String? {
            if (text.isNullOrBlank()) return null
            val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            val filePattern = apkFileName?.let { Regex.escape(it) }
            if (filePattern != null) {
                val matchedLine = lines.firstOrNull { Regex(filePattern, RegexOption.IGNORE_CASE).containsMatchIn(it) }
                if (matchedLine != null) {
                    val hash = Regex("""\b([a-fA-F0-9]{64})\b""").find(matchedLine)?.groupValues?.get(1)
                    normalizeSha256(hash)?.let { return it }
                }
            }
            val labeledHash = Regex("""sha-?256\s*[:=]\s*([a-fA-F0-9]{64})""", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.get(1)
            return normalizeSha256(labeledHash)
        }

        fun computeFileSha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }

    private fun readBoundedString(body: okhttp3.ResponseBody?, maxBytes: Long): String {
        if (body == null) return ""
        val declared = body.contentLength()
        if (declared > maxBytes) {
            throw InvalidServerResponseException("Réponse GitHub trop volumineuse ($declared octets).")
        }
        val out = ByteArrayOutputStream()
        body.byteStream().use { input ->
            val buffer = ByteArray(8 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    throw InvalidServerResponseException("Réponse GitHub dépassant la limite autorisée ($maxBytes octets).")
                }
                out.write(buffer, 0, read)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /**
     * Extrait (owner, repo) depuis une URL GitHub ou un slug "owner/repo".
     */
    fun parseOwnerAndRepo(repoUrl: String): Pair<String, String> {
        val cleaned = repoUrl.trim()
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .removeSuffix(".git")
            .trim('/')
        val parts = cleaned.split("/").filter { it.isNotBlank() }
        val owner = parts.getOrNull(0) ?: "kanooob"
        val repo = parts.getOrNull(1) ?: "bus"
        return owner to repo
    }

    /**
     * Compare deux versions sémantiques (ex: "v1.2.0" vs "1.0").
     */
    fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val remoteParts = normalizeVersionParts(remoteTag)
        val currentParts = normalizeVersionParts(currentVersion)
        if (remoteParts.isEmpty()) return false
        val maxLen = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }

    private fun normalizeVersionParts(version: String): List<Int> {
        val trimmed = version.trim()
        val firstDigitIdx = trimmed.indexOfFirst { it.isDigit() }
        if (firstDigitIdx < 0) return emptyList()
        val cleaned = trimmed.substring(firstDigitIdx)
            .substringBefore("-")
            .substringBefore("+")
        return cleaned.split(".")
            .mapNotNull { part -> part.filter { it.isDigit() }.toIntOrNull() }
    }

    /**
     * Vérifie si l'appareil est actuellement connecté en Wi-Fi.
     */
    fun isWifiConnected(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        } catch (e: Exception) {
            Log.w(TAG, "Impossible de vérifier l'état Wi-Fi: ${e.message}")
            false
        }
    }

    /**
     * Interroge l'API GitHub Releases pour récupérer la dernière version (ou un tag spécifique) et son éventuel APK.
     */
    suspend fun checkLatestRelease(
        repoUrl: String = DEFAULT_REPO_URL,
        currentVersion: String,
        targetTag: String = "latest"
    ): Result<GitHubReleaseInfo> = withContext(Dispatchers.IO) {
        try {
            val (owner, repo) = parseOwnerAndRepo(repoUrl)
            val cleanTag = targetTag.trim()
            val primaryUrl = if (cleanTag.isNotBlank() && !cleanTag.equals("latest", ignoreCase = true)) {
                "https://api.github.com/repos/$owner/$repo/releases/tags/$cleanTag"
            } else {
                "https://api.github.com/repos/$owner/$repo/releases/latest"
            }

            val latestReq = Request.Builder()
                .url(primaryUrl)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "MonFebus-Android/$currentVersion")
                .build()

            val releaseJson: JSONObject? = client.newCall(latestReq).execute().use { response ->
                when {
                    response.isSuccessful -> {
                        val body = readBoundedString(response.body, MAX_JSON_SIZE_BYTES)
                        if (body.isNotBlank()) JSONObject(body) else null
                    }
                    response.code == 404 && (cleanTag.isBlank() || cleanTag.equals("latest", ignoreCase = true)) -> {
                        // Repli vers la liste complète des releases (si seule une pre-release existe)
                        val listReq = Request.Builder()
                            .url("https://api.github.com/repos/$owner/$repo/releases?per_page=1")
                            .header("Accept", "application/vnd.github+json")
                            .header("User-Agent", "MonFebus-Android/$currentVersion")
                            .build()
                        client.newCall(listReq).execute().use { listResp ->
                            if (!listResp.isSuccessful) {
                                return@withContext Result.failure(
                                    HttpStatusException(listResp.code, listResp.message)
                                )
                            }
                            val arrStr = readBoundedString(listResp.body, MAX_JSON_SIZE_BYTES)
                            val arr = JSONArray(arrStr)
                            if (arr.length() > 0) arr.getJSONObject(0) else null
                        }
                    }
                    else -> {
                        return@withContext Result.failure(
                            HttpStatusException(response.code, response.message)
                        )
                    }
                }
            }

            if (releaseJson == null) {
                return@withContext Result.failure(
                    Exception("Aucune release disponible sur $owner/$repo")
                )
            }

            Result.success(parseReleaseJson(releaseJson, owner, repo, currentVersion))
        } catch (e: Exception) {
            e.rethrowIfCancellation()
            Log.e(TAG, "Erreur vérification mise à jour GitHub: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Récupère les informations et notes de release GitHub correspondant à la version actuellement installée.
     */
    suspend fun fetchReleaseForVersion(
        repoUrl: String = DEFAULT_REPO_URL,
        currentVersion: String
    ): Result<GitHubReleaseInfo> = withContext(Dispatchers.IO) {
        try {
            val (owner, repo) = parseOwnerAndRepo(repoUrl)
            val cleanVersion = currentVersion.trim().removePrefix("v").removePrefix("V")
            if (cleanVersion.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Numéro de version vide"))
            }

            val candidateTags = listOf("v$cleanVersion", cleanVersion)
            var foundJson: JSONObject? = null
            var lastErrorCode: Int? = null

            for (tag in candidateTags) {
                val req = Request.Builder()
                    .url("https://api.github.com/repos/$owner/$repo/releases/tags/$tag")
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "MonFebus-Android/$cleanVersion")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = readBoundedString(resp.body, MAX_JSON_SIZE_BYTES)
                        if (body.isNotBlank()) {
                            foundJson = JSONObject(body)
                        }
                    } else {
                        lastErrorCode = resp.code
                    }
                }
                if (foundJson != null) break
            }

            if (foundJson == null) {
                val listReq = Request.Builder()
                    .url("https://api.github.com/repos/$owner/$repo/releases?per_page=15")
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "MonFebus-Android/$cleanVersion")
                    .build()
                client.newCall(listReq).execute().use { listResp ->
                    if (listResp.isSuccessful) {
                        val arr = JSONArray(readBoundedString(listResp.body, MAX_JSON_SIZE_BYTES))
                        for (i in 0 until arr.length()) {
                            val obj = arr.getJSONObject(i)
                            val tag = obj.optString("tag_name", "").trim()
                            val normalizedTag = tag.removePrefix("v").removePrefix("V")
                            if (normalizedTag.equals(cleanVersion, ignoreCase = true) ||
                                tag.equals(cleanVersion, ignoreCase = true)
                            ) {
                                foundJson = obj
                                break
                            }
                        }
                    }
                }
            }

            val resolvedJson = foundJson ?: return@withContext Result.failure(
                Exception("Notes de version v$cleanVersion introuvables sur GitHub (HTTP ${lastErrorCode ?: 404})")
            )
            Result.success(parseReleaseJson(resolvedJson, owner, repo, cleanVersion))
        } catch (e: Exception) {
            e.rethrowIfCancellation()
            Log.w(TAG, "Impossible de récupérer le contenu de la version v$currentVersion: ${e.message}")
            Result.failure(e)
        }
    }

    private fun parseReleaseJson(
        releaseJson: JSONObject,
        owner: String,
        repo: String,
        currentVersion: String
    ): GitHubReleaseInfo {
        val tagName = releaseJson.optString("tag_name", "").trim()
        val versionName = tagName.removePrefix("v").removePrefix("V").ifBlank { tagName }
        val releaseName = releaseJson.optString("name", tagName).ifBlank { tagName }
        val releaseNotes = releaseJson.optString("body", "").let {
            if (it == "null") "" else it.trim()
        }
        val htmlUrl = releaseJson.optString("html_url", "https://github.com/$owner/$repo/releases")

        var apkDownloadUrl: String? = null
        var apkFileName: String? = null
        var apkSizeBytes = 0L
        var apkSha256: String? = null
        var checksumAssetUrl: String? = null

        val assets = releaseJson.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name", "").trim()
                val downloadUrl = asset.optString("browser_download_url", "").takeIf { it.isNotBlank() && it != "null" }
                if (apkDownloadUrl == null &&
                    name.endsWith(".apk", ignoreCase = true) &&
                    isOfficialReleaseAssetUrl(downloadUrl, owner, repo, expectedSuffix = ".apk")
                ) {
                    apkDownloadUrl = downloadUrl
                    apkFileName = name
                    apkSizeBytes = asset.optLong("size", 0L)
                    apkSha256 = normalizeSha256(asset.optString("digest", ""))
                } else if (checksumAssetUrl == null &&
                    (name.endsWith(".sha256", ignoreCase = true) ||
                        name.equals("SHA256SUMS", ignoreCase = true) ||
                        name.equals("SHA256SUMS.txt", ignoreCase = true)) &&
                    isOfficialReleaseAssetUrl(downloadUrl, owner, repo)
                ) {
                    checksumAssetUrl = downloadUrl
                }
            }
        }

        if (apkSha256 == null && apkDownloadUrl != null) {
            apkSha256 = extractSha256FromText(releaseNotes, apkFileName)
        }
        if (apkSha256 == null && checksumAssetUrl != null && apkDownloadUrl != null) {
            apkSha256 = fetchCompanionChecksumSha256(checksumAssetUrl, apkFileName)
        }

        val isNewer = isNewerVersion(tagName, currentVersion)
        return GitHubReleaseInfo(
            tagName = tagName,
            versionName = versionName,
            releaseName = releaseName,
            releaseNotes = releaseNotes,
            htmlUrl = htmlUrl,
            apkDownloadUrl = apkDownloadUrl,
            apkFileName = apkFileName,
            apkSizeBytes = apkSizeBytes,
            isNewerThanCurrent = isNewer,
            apkSha256 = apkSha256
        )
    }

    private fun fetchCompanionChecksumSha256(checksumUrl: String, apkFileName: String?): String? {
        return try {
            val req = Request.Builder()
                .url(checksumUrl)
                .header("Accept", "text/plain, application/octet-stream")
                .header("User-Agent", "MonFebus-Android")
                .build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return null
                val content = readBoundedString(res.body, MAX_CHECKSUM_SIZE_BYTES)
                extractSha256FromText(content, apkFileName)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Impossible de récupérer le fichier SHA-256 : ${e.message}")
            null
        }
    }

    private fun verifyDownloadedApk(
        context: Context,
        apkFile: File,
        release: GitHubReleaseInfo
    ): Result<Unit> {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return Result.failure(SecurityException("Fichier APK manquant ou vide."))
        }
        if (apkFile.length() > MAX_APK_SIZE_BYTES) {
            apkFile.delete()
            return Result.failure(SecurityException("L'APK dépasse la taille maximale autorisée."))
        }
        if (release.apkSizeBytes > 0L && apkFile.length() != release.apkSizeBytes) {
            apkFile.delete()
            return Result.failure(
                SecurityException("Taille APK invalide (attendue : ${release.apkSizeBytes} octets, reçue : ${apkFile.length()} octets).")
            )
        }

        val expectedSha256 = normalizeSha256(release.apkSha256)
            ?: run {
                apkFile.delete()
                return Result.failure(
                    SecurityException("Empreinte SHA-256 absente de la release ${release.tagName} : installation refusée.")
                )
            }
        val actualSha256 = computeFileSha256(apkFile)
        if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
            apkFile.delete()
            return Result.failure(
                SecurityException("Empreinte SHA-256 de l'APK invalide : le fichier téléchargé est corrompu ou altéré.")
            )
        }

        val pm = context.packageManager
        val archiveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
        } ?: run {
            apkFile.delete()
            return Result.failure(SecurityException("Impossible de lire les métadonnées de l'APK téléchargé."))
        }

        if (archiveInfo.packageName != context.packageName) {
            apkFile.delete()
            return Result.failure(
                SecurityException("Identifiant de package APK inattendu (${archiveInfo.packageName}).")
            )
        }

        val installedInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, 0)
        }
        val archiveVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archiveInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            archiveInfo.versionCode.toLong()
        }
        val installedVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            installedInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            installedInfo.versionCode.toLong()
        }
        if (archiveVersionCode <= installedVersionCode) {
            apkFile.delete()
            return Result.failure(
                SecurityException("Version APK refusée (versionCode $archiveVersionCode <= $installedVersionCode installé).")
            )
        }

        return Result.success(Unit)
    }

    /**
     * Télécharge l'APK depuis GitHub vers le dossier cache/updates avec suivi de progression.
     */
    suspend fun downloadApk(
        context: Context,
        release: GitHubReleaseInfo,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val url = release.apkDownloadUrl
            ?: return@withContext Result.failure(IllegalStateException("Aucun fichier APK attaché à la release ${release.tagName}"))

        val (defaultOwner, defaultRepo) = parseOwnerAndRepo(DEFAULT_REPO_URL)
        if (!isOfficialReleaseAssetUrl(url, defaultOwner, defaultRepo, expectedSuffix = ".apk")) {
            return@withContext Result.failure(
                SecurityException("URL d'APK refusée : seul l'asset officiel HTTPS du dépôt $defaultOwner/$defaultRepo est autorisé.")
            )
        }
        if (release.apkSizeBytes <= 0L || release.apkSizeBytes > MAX_APK_SIZE_BYTES) {
            return@withContext Result.failure(
                SecurityException("Taille attendue de l'APK invalide (${release.apkSizeBytes} octets).")
            )
        }
        if (normalizeSha256(release.apkSha256) == null) {
            return@withContext Result.failure(
                SecurityException("Empreinte SHA-256 manquante pour la release ${release.tagName} : téléchargement annulé.")
            )
        }

        val updatesDir = File(context.cacheDir, "updates").apply {
            if (!exists()) mkdirs()
        }
        val safeName = (release.apkFileName ?: "mon-febus-${release.versionName}.apk")
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val finalFile = File(updatesDir, safeName)
        val tempFile = File(updatesDir, "$safeName.part")

        try {
            // Si déjà téléchargé, vérifier systématiquement taille + SHA-256 + package + versionCode
            if (finalFile.exists()) {
                val reuseCheck = verifyDownloadedApk(context, finalFile, release)
                if (reuseCheck.isSuccess) {
                    onProgress(100, finalFile.length(), finalFile.length())
                    return@withContext Result.success(finalFile)
                }
            }

            // Nettoyer les anciens APK
            updatesDir.listFiles()?.forEach { file ->
                if (file.name != finalFile.name) {
                    file.delete()
                }
            }

            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/octet-stream")
                .header("User-Agent", "MonFebus-Android")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(HttpStatusException(response.code, response.message))
                }
                if (!response.request.url.isHttps) {
                    return@withContext Result.failure(
                        SecurityException("Redirection non sécurisée (HTTP) refusée lors du téléchargement de l'APK.")
                    )
                }

                val body = response.body ?: return@withContext Result.failure(InvalidServerResponseException("Corps APK vide"))
                val declaredLength = body.contentLength()
                if (declaredLength > MAX_APK_SIZE_BYTES) {
                    return@withContext Result.failure(SecurityException("L'APK dépasse la taille maximale autorisée."))
                }
                val totalBytes = if (declaredLength > 0L) declaredLength else release.apkSizeBytes

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var downloaded = 0L
                        var lastReportedPercent = -1
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            downloaded += read
                            if (downloaded > MAX_APK_SIZE_BYTES || downloaded > release.apkSizeBytes) {
                                throw SecurityException("Le flux APK dépasse la taille attendue (${release.apkSizeBytes} octets).")
                            }
                            output.write(buffer, 0, read)
                            val percent = if (totalBytes > 0) {
                                ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            } else {
                                0
                            }
                            if (percent != lastReportedPercent) {
                                lastReportedPercent = percent
                                onProgress(percent, downloaded, totalBytes)
                            }
                        }
                        output.flush()
                    }
                }
            }

            val verification = verifyDownloadedApk(context, tempFile, release)
            if (verification.isFailure) {
                return@withContext Result.failure(
                    verification.exceptionOrNull() ?: SecurityException("Vérification de sécurité APK échouée.")
                )
            }

            if (finalFile.exists()) finalFile.delete()
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }

            onProgress(100, finalFile.length(), finalFile.length())
            Result.success(finalFile)
        } catch (e: Exception) {
            e.rethrowIfCancellation()
            tempFile.delete()
            Log.e(TAG, "Erreur téléchargement APK: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Vérifie si l'application a l'autorisation d'installer des applications inconnues (Android 8+).
     */
    fun canInstallUnknownApps(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    /**
     * Crée l'Intent vers les paramètres Android pour autoriser l'installation d'applications inconnues.
     */
    fun buildInstallUnknownAppsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }
    }

    /**
     * Crée l'Intent système pour lancer l'installation de l'APK via FileProvider.
     */
    fun buildInstallApkIntent(context: Context, apkFile: File): Intent {
        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
