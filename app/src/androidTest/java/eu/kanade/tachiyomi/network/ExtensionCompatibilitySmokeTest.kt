package eu.kanade.tachiyomi.network

import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.shared.AndroidCatalogueSourceAdapter
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Offline fixtures run in the actual Android app process against its normal AppModule,
 * not a mocked registry, external provider, or real manga request.
 */
@OptIn(ExperimentalSerializationApi::class)
class ExtensionCompatibilitySmokeTest {
    @Serializable
    private data class Payload(val chapter: Int)

    // Like an extension's Kotlin object, this first resolves Injekt in a class initializer.
    private object CodecProvider {
        val codec: ProtoBuf = Injekt.get()
    }

    private object BrokenProvider {
        val value: Int = error("synthetic initializer failure")
    }

    private class FixtureSource(
        override val id: Long,
        private val load: () -> Unit,
    ) : CatalogueSource {
        override val name = "Offline extension fixture"
        override val lang = "en"
        override val supportsLatest = false
        var requests = 0
        override fun getFilterList() = FilterList()
        override suspend fun getPopularManga(page: Int): MangasPage {
            assertEquals(1, page)
            requests++
            load()
            return MangasPage(emptyList(), false)
        }
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
            getPopularManga(page)
    }

    @Test
    fun realRegistryProvidesPublicProtoBufAndManualHealthCheckSucceeds() = runBlocking {
        val ledger = SourceHealthSession.ledger
        ledger.clear()
        try {
            val source = FixtureSource(801L) {
                val codec = CodecProvider.codec
                assertSame(codec, Injekt.get<ProtoBuf>())
                val value = Payload(17)
                val encoded = codec.encodeToByteArray(Payload.serializer(), value)
                assertTrue(encoded.contentEquals(byteArrayOf(0x08, 0x11)))
                assertEquals(value, codec.decodeFromByteArray(Payload.serializer(), encoded))
            }
            val result = SourceHealthSession.checkCatalogue(source) { true }
            assertTrue(result.mangas.isEmpty())
            assertEquals(1, source.requests)
            assertTrue(ledger.observations.value.containsKey(source.id))
            assertNull(ledger.observations.value[source.id]?.failure)
        } finally {
            ledger.clear()
        }
    }

    @Test
    fun initializerAndSubsequentLinkageFailureDoNotKillHealthOrOtherSources() = runBlocking {
        val ledger = SourceHealthSession.ledger
        ledger.clear()
        try {
            val broken = FixtureSource(802L) { BrokenProvider.value }
            repeat(2) {
                try {
                    SourceHealthSession.checkCatalogue(broken) { true }
                    fail("Expected compatibility category")
                } catch (actual: ExtensionCompatibilityException) {
                    assertEquals("EXTENSION_INCOMPATIBLE", actual.message)
                    assertNull(actual.cause)
                }
                assertEquals(SourceSearchFailure.EXTENSION_INCOMPATIBLE, ledger.observations.value[broken.id]?.failure)
            }
            assertEquals(2, broken.requests)
            val healthy = FixtureSource(803L) { }
            SourceHealthSession.checkCatalogue(healthy) { true }
            assertTrue(ledger.observations.value.containsKey(healthy.id))
            assertNull(ledger.observations.value[healthy.id]?.failure)
        } finally {
            ledger.clear()
        }
    }

    @Test
    fun globalSearchAdapterReturnsStableErrorEvenWhenHealthRecordingDisabled() = runBlocking {
        val ledger = SourceHealthSession.ledger
        ledger.clear()
        try {
            val failed = FixtureSource(804L) { throw NoSuchMethodError("synthetic") }
            val adapter = AndroidCatalogueSourceAdapter(failed) { false }
            try {
                adapter.search("offline fixture")
                fail("Expected redacted failure")
            } catch (actual: java.io.IOException) {
                assertEquals("EXTENSION_INCOMPATIBLE", actual.message)
            }
            assertEquals(1, failed.requests)
            assertTrue(ledger.observations.value.isEmpty())
            val healthy = FixtureSource(805L) { }
            assertTrue(AndroidCatalogueSourceAdapter(healthy) { false }.search("offline fixture").isEmpty())
        } finally {
            ledger.clear()
        }
    }
}
