package eu.kanade.tachiyomi.data.backup

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Uses a dedicated authenticated API client, never the manga source cookie jar. */
internal class DriveBackupClient(
    private val client: OkHttpClient,
    private val tokenProvider: suspend (rejectedToken: String?) -> String,
    private val checkAccount: () -> Unit = {},
) {
    private val json = Json { ignoreUnknownKeys = true }
    private var token: String? = null

    @Serializable
    internal data class DriveFile(
        val id: String,
        val name: String? = null,
        val size: String? = null,
        val md5Checksum: String? = null,
    )

    @Serializable
    private data class DriveFileList(val files: List<DriveFile> = emptyList(), val nextPageToken: String? = null)

    /**
     * Upload metadata and actual bytes in one multipart operation. Never create
     * an empty 'latest' file or PATCH an older backup. Keep prior snapshots intact.
     */
    suspend fun createCompleteSnapshot(file: File): DriveFile {
        val expectedSize = file.length()
        check(expectedSize > 0) { "Backup file is empty" }
        val expectedMd5 = md5(file)
        // Do not publish an uploaded-but-unverified file as the latest snapshot.
        // Pending files are never eligible for restore via the canonical name.
        val pendingName = "$FILE_NAME.pending-${UUID.randomUUID()}"
        val metadata = """{"name":"$pendingName","parents":["appDataFolder"],"appProperties":{"tachiyomidnpBackup":"v197-full"}}"""
        val remote = if (expectedSize > 5L * 1024L * 1024L) {
            // Large snapshots use a resumable upload session; no file is
            // committed until the media PUT is completed successfully.
            val session = authorized({ auth ->
                Request.Builder()
                    .url("$UPLOAD_ENDPOINT?uploadType=resumable&fields=id,name,size,md5Checksum")
                    .header("Authorization", "Bearer $auth")
                    .header("X-Upload-Content-Type", "application/octet-stream")
                    .header("X-Upload-Content-Length", expectedSize.toString())
                    .post(metadata.toRequestBody("application/json; charset=UTF-8".toMediaType()))
                    .build()
            }) { response ->
                response.header("Location")?.toHttpUrl() ?: throw IOException("Missing Drive upload session")
            }
            check(session.isHttps && session.host == "www.googleapis.com" && session.port == 443 &&
                session.encodedPath.startsWith("/upload/drive/v3/files")) { "Invalid Drive upload session URL" }
            authorized({ auth ->
                Request.Builder()
                    .url(session)
                    .header("Authorization", "Bearer $auth")
                    .put(file.asRequestBody("application/octet-stream".toMediaType()))
                    .build()
            }, ::decodeFile)
        } else {
            val multipart = MultipartBody.Builder()
                .setType("multipart/related".toMediaType())
                .addPart(metadata.toRequestBody("application/json; charset=UTF-8".toMediaType()))
                .addPart(file.asRequestBody("application/octet-stream".toMediaType()))
                .build()
            authorized({ auth ->
                Request.Builder()
                    .url("$UPLOAD_ENDPOINT?uploadType=multipart&fields=id,name,size,md5Checksum")
                    .header("Authorization", "Bearer $auth")
                    .post(multipart)
                    .build()
            }, ::decodeFile)
        }
        check(remote.id.isNotBlank() && remote.size?.toLongOrNull() == expectedSize &&
            remote.md5Checksum.equals(expectedMd5, ignoreCase = true)) {
            "Drive backup upload could not be verified"
        }
        val publishedUrl = API_ENDPOINT.toHttpUrl().newBuilder()
            .addPathSegment(remote.id)
            .addQueryParameter("fields", "id,name,size,md5Checksum")
            .build()
        val published = authorized({ auth ->
            Request.Builder()
                .url(publishedUrl)
                .header("Authorization", "Bearer $auth")
                .patch("""{"name":"$FILE_NAME"}""".toRequestBody("application/json; charset=UTF-8".toMediaType()))
                .build()
        }, ::decodeFile)
        check(published.id == remote.id && published.name == FILE_NAME &&
            published.size?.toLongOrNull() == expectedSize &&
            published.md5Checksum.equals(expectedMd5, ignoreCase = true)) {
            "Drive backup publication could not be verified"
        }
        return published
    }

    private fun decodeFile(response: Response): DriveFile =
        json.decodeFromString<DriveFile>(response.body?.string() ?: throw IOException("Empty upload response"))

    suspend fun findLatest(): DriveFile? {
        var pageToken: String? = null
        val seenTokens = mutableSetOf<String>()
        do {
            val url = API_ENDPOINT.toHttpUrl().newBuilder()
                .addQueryParameter("q", "name='$FILE_NAME' and 'appDataFolder' in parents and trashed=false")
                .addQueryParameter("spaces", "appDataFolder")
                .addQueryParameter("orderBy", "modifiedTime desc")
                .addQueryParameter("pageSize", "100")
                .addQueryParameter("fields", "nextPageToken,files(id,name,size,md5Checksum)")
                .apply { pageToken?.let { addQueryParameter("pageToken", it) } }
                .build()
            val page = authorized({ auth ->
                Request.Builder().url(url).header("Authorization", "Bearer $auth").build()
            }) { response ->
                json.decodeFromString<DriveFileList>(response.body?.string() ?: throw IOException("Empty Drive list"))
            }
            // Older builds could create empty metadata-only files. Skip those.
            page.files.firstOrNull { it.size?.toLongOrNull() != 0L }?.let { return it }
            pageToken = page.nextPageToken
            pageToken?.let { if (!seenTokens.add(it)) throw IOException("Repeated Drive page token") }
        } while (pageToken != null)
        return null
    }

    suspend fun download(file: DriveFile, destination: File) {
        val url = API_ENDPOINT.toHttpUrl().newBuilder()
            .addPathSegment(file.id)
            .addQueryParameter("alt", "media")
            .build()
        authorized({ auth ->
            Request.Builder().url(url).header("Authorization", "Bearer $auth").build()
        }) { response ->
            val body = response.body ?: throw IOException("Empty cloud backup")
            destination.outputStream().use { output -> body.byteStream().use { it.copyTo(output) } }
        }
        require(destination.length() > 0) { "Cloud backup is empty" }
        file.size?.toLongOrNull()?.let { expected ->
            check(destination.length() == expected) { "Cloud backup size mismatch" }
        }
        file.md5Checksum?.let { expected ->
            check(md5(destination).equals(expected, ignoreCase = true)) { "Cloud backup checksum mismatch" }
        }
    }

    private suspend fun <T> authorized(build: (String) -> Request, read: (Response) -> T): T {
        repeat(2) { attempt ->
            currentCoroutineContext().ensureActive()
            checkAccount()
            val auth = token ?: tokenProvider(null).also { token = it }
            checkAccount()
            try {
                return execute(build(auth), read)
            } catch (e: DriveHttpException) {
                if (e.status != 401 || attempt == 1) throw e
                currentCoroutineContext().ensureActive()
                checkAccount()
                token = tokenProvider(auth)
            }
        }
        error("Unreachable authorization state")
    }

    /** Keep the Call cancellable for the entire body transfer, not just response headers. */
    private suspend fun <T> execute(request: Request, read: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!continuation.isCancelled) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use {
                            if (!it.isSuccessful) throw DriveHttpException(it.code)
                            read(it)
                        }
                        if (!continuation.isCancelled) continuation.resume(result)
                    } catch (e: Exception) {
                        if (!continuation.isCancelled) continuation.resumeWithException(e)
                    }
                }
            })
        }

    internal companion object {
        private const val FILE_NAME = "tachiyomi_sync_backup.tachibk"
        private const val API_ENDPOINT = "https://www.googleapis.com/drive/v3/files"
        private const val UPLOAD_ENDPOINT = "https://www.googleapis.com/upload/drive/v3/files"

        fun md5(file: File): String {
            val digest = MessageDigest.getInstance("MD5")
            file.inputStream().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
    }
}

internal class DriveHttpException(val status: Int) : IOException("Google Drive request failed (HTTP $status)")
