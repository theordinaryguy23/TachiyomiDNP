package eu.kanade.tachiyomi.data.backup

import kotlinx.coroutines.runBlocking
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import okio.Buffer

/** All responses are synthetic interceptor fixtures; no real account or network traffic. */
class DriveBackupClientTest {
    @get:Rule val folder = TemporaryFolder()

    private fun response(request: Request, code: Int, body: String, location: String? = null): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("fixture")
            .body(body.toResponseBody())
            .apply { location?.let { header("Location", it) } }
            .build()

    private fun client(handler: (Request) -> Response): OkHttpClient =
        OkHttpClient.Builder().addInterceptor { chain -> handler(chain.request()) }.build()

    @Test
    fun latestSkipsLegacyEmptyFileAndRefreshes401() = runBlocking {
        val calls = mutableListOf<String>()
        val rejectedTokens = mutableListOf<String?>()
        val http = client { req ->
            calls += req.header("Authorization").orEmpty()
            assertEquals("GET", req.method)
            assertEquals("appDataFolder", req.url.queryParameter("spaces"))
            if (calls.size == 1) response(req, 401, "")
            else response(req, 200, """{"files":[{"id":"empty","size":"0"},{"id":"valid","size":"4"}]}""")
        }
        val drive = DriveBackupClient(http, tokenProvider = { rejected ->
            rejectedTokens += rejected
            if (rejected == null) "old" else "fresh"
        })
        assertEquals("valid", drive.findLatest()?.id)
        assertEquals(listOf("Bearer old", "Bearer fresh"), calls)
        assertEquals(listOf(null, "old"), rejectedTokens)
    }

    @Test
    fun multipartCreatesNewFileAndRefreshes401WithoutPatchingOldSnapshot() = runBlocking {
        val file = folder.newFile().apply { writeText("verified backup") }
        val requests = mutableListOf<Request>()
        val md5 = DriveBackupClient.md5(file)
        val http = client { req ->
            requests += req
            if (requests.size < 3) {
                assertEquals("POST", req.method)
                assertEquals("multipart", req.url.queryParameter("uploadType"))
                assertTrue(req.body!!.contentType().toString().startsWith("multipart/related"))
                val metadata = Buffer().also { (req.body as MultipartBody).parts.first().body.writeTo(it) }.readUtf8()
                assertTrue(metadata.contains("tachiyomi_sync_backup.tachibk.pending-"))
                if (requests.size == 1) response(req, 401, "")
                else response(req, 200, """{"id":"new","size":"${file.length()}","md5Checksum":"$md5"}""")
            } else {
                assertEquals("PATCH", req.method)
                assertEquals("new", req.url.pathSegments.last())
                response(req, 200, """{"id":"new","name":"tachiyomi_sync_backup.tachibk","size":"${file.length()}","md5Checksum":"$md5"}""")
            }
        }
        val drive = DriveBackupClient(http, tokenProvider = { if (it == null) "old" else "renewed" })
        assertEquals("new", drive.createCompleteSnapshot(file).id)
        assertEquals(listOf("Bearer old", "Bearer renewed", "Bearer renewed"), requests.map { it.header("Authorization") })
    }

    @Test
    fun largeSnapshotRefreshesOnSessionAndMediaUpload() = runBlocking {
        val file = folder.newFile()
        RandomAccessFile(file, "rw").use { it.setLength(5L * 1024L * 1024L + 1) }
        val url = "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&upload_id=fixture"
        val md5 = DriveBackupClient.md5(file)
        val requests = mutableListOf<Request>()
        val http = client { req ->
            requests += req
            when (requests.size) {
                1 -> response(req, 401, "")
                2 -> {
                    assertEquals("POST", req.method)
                    assertEquals("resumable", req.url.queryParameter("uploadType"))
                    response(req, 200, "", location = url)
                }
                3 -> response(req, 401, "")
                4 -> {
                    assertEquals("PUT", req.method)
                    assertEquals(file.length(), req.body!!.contentLength())
                    response(req, 200, """{"id":"large","size":"${file.length()}","md5Checksum":"$md5"}""")
                }
                5 -> response(req, 401, "")
                6 -> {
                    assertEquals("PATCH", req.method)
                    assertEquals("large", req.url.pathSegments.last())
                    response(req, 200, """{"id":"large","name":"tachiyomi_sync_backup.tachibk","size":"${file.length()}","md5Checksum":"$md5"}""")
                }
                else -> error("Unexpected request")
            }
        }
        var seq = 0
        val drive = DriveBackupClient(http, tokenProvider = { "token-${++seq}" })
        assertEquals("large", drive.createCompleteSnapshot(file).id)
        assertEquals(listOf("Bearer token-1", "Bearer token-2", "Bearer token-2", "Bearer token-3", "Bearer token-3", "Bearer token-4"), requests.map { it.header("Authorization") })
    }

    @Test
    fun invalidSessionHostNeverReceivesBearerToken() = runBlocking {
        val file = folder.newFile()
        RandomAccessFile(file, "rw").use { it.setLength(5L * 1024L * 1024L + 1) }
        var calls = 0
        val drive = DriveBackupClient(client { req ->
            calls++
            response(req, 200, "", location = "https://untrusted.invalid/upload/drive/v3/files")
        }, tokenProvider = { "token" })
        val result = runCatching { drive.createCompleteSnapshot(file) }
        assertTrue(result.isFailure)
        assertEquals(1, calls)
    }

    @Test
    fun wrongUploadChecksumFailsRatherThanPromisingSuccess() = runBlocking {
        val file = folder.newFile().apply { writeText("full") }
        var calls = 0
        val drive = DriveBackupClient(client { req ->
            calls++
            assertEquals("POST", req.method)
            response(req, 200, """{"id":"new","size":"4","md5Checksum":"incorrect"}""")
        }, tokenProvider = { "token" })
        assertTrue(runCatching { drive.createCompleteSnapshot(file) }.isFailure)
        assertEquals(1, calls)
    }

    @Test
    fun failedPublicationDoesNotPatchAnOldFileOrClaimSuccess() = runBlocking {
        val file = folder.newFile().apply { writeText("full") }
        val md5 = DriveBackupClient.md5(file)
        val methods = mutableListOf<String>()
        val drive = DriveBackupClient(client { req ->
            methods += req.method
            if (methods.size == 1) response(req, 200, """{"id":"pending","size":"4","md5Checksum":"$md5"}""")
            else {
                assertEquals("pending", req.url.pathSegments.last())
                response(req, 503, "")
            }
        }, tokenProvider = { "token" })
        assertTrue(runCatching { drive.createCompleteSnapshot(file) }.isFailure)
        assertEquals(listOf("POST", "PATCH"), methods)
    }

    @Test
    fun downloadRefreshes401AndChecksSizeAndChecksum() = runBlocking {
        val file = folder.newFile()
        val expected = folder.newFile().apply { writeText("cloud bytes") }
        val md5 = DriveBackupClient.md5(expected)
        var calls = 0
        val drive = DriveBackupClient(client { req ->
            calls++
            assertEquals("media", req.url.queryParameter("alt"))
            if (calls == 1) response(req, 401, "")
            else response(req, 200, "cloud bytes")
        }, tokenProvider = { "token" })
        drive.download(DriveBackupClient.DriveFile("file", size = expected.length().toString(), md5Checksum = md5), file)
        assertEquals(expected.readText(), file.readText())
        assertEquals(2, calls)
        assertTrue(runCatching { drive.download(DriveBackupClient.DriveFile("file", md5Checksum = "incorrect"), file) }.isFailure)
    }

    @Test
    fun persistent401StopsAfterSingleRefresh() = runBlocking {
        var calls = 0
        var tokens = 0
        val drive = DriveBackupClient(client { req ->
            calls++
            response(req, 401, "")
        }, tokenProvider = { tokens++; "token-$tokens" })
        val result = runCatching { drive.findLatest() }
        assertTrue(result.isFailure)
        assertEquals(401, (result.exceptionOrNull() as DriveHttpException).status)
        assertEquals(2, calls)
        assertEquals(2, tokens)
    }

    @Test
    fun accountChangePreventsRequestAndRateLimitIsNotReplayed() = runBlocking {
        var calls = 0
        val http = client { req ->
            calls++
            response(req, 429, "")
        }
        val switched = DriveBackupClient(http, { "secret" }, checkAccount = { error("Account changed") })
        assertTrue(runCatching { switched.findLatest() }.isFailure)
        assertEquals(0, calls)
        val drive = DriveBackupClient(http, { "token" })
        val outcome = runCatching { drive.findLatest() }
        assertEquals(429, (outcome.exceptionOrNull() as DriveHttpException).status)
        assertEquals(1, calls)
    }

    @Test
    fun noValidSnapshotReturnsNullAfterPagination() = runBlocking {
        var calls = 0
        val drive = DriveBackupClient(client { req ->
            calls++
            if (calls == 1) response(req, 200, """{"files":[{"id":"empty","size":"0"}],"nextPageToken":"second"}""")
            else {
                assertEquals("second", req.url.queryParameter("pageToken"))
                response(req, 200, """{"files":[]}""")
            }
        }, tokenProvider = { "token" })
        assertNull(drive.findLatest())
        assertEquals(2, calls)
    }
}
