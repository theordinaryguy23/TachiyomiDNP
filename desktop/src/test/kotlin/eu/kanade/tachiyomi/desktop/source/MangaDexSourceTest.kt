package eu.kanade.tachiyomi.desktop.source

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MangaDexSourceTest {
    @Test
    fun `user agent matches desktop package version`() {
        assertEquals("TachiyomiDNP-Desktop/1.9.6", MangaDexSource.USER_AGENT)
    }

    @Test
    fun `isUuid accepts valid UUIDs and rejects invalid values`() {
        assertTrue(MangaDexSource.isUuid("a1b2c3d4-e5f6-4789-abcd-0123456789ef"))
        assertTrue(MangaDexSource.isUuid("A1B2C3D4-E5F6-4789-ABCD-0123456789EF"))
        assertFalse(MangaDexSource.isUuid("not-a-uuid"))
        assertFalse(MangaDexSource.isUuid("a1b2c3d4-e5f6-4789-abcd-0123456789ef/extra"))
        assertFalse(MangaDexSource.isUuid(""))
    }

    @Test
    fun `localizedValue prefers en then ja-ro then first available`() {
        val withEn = Json.parseToJsonElement("""{"ja":"日本語","ja-ro":"Nihongo","en":"English"}""").jsonObject
        assertEquals("English", MangaDexSource.localizedValue(withEn))

        val withJaRo = Json.parseToJsonElement("""{"ja":"日本語","ja-ro":"Nihongo"}""").jsonObject
        assertEquals("Nihongo", MangaDexSource.localizedValue(withJaRo))

        val withOther = Json.parseToJsonElement("""{"fr":"Titre"}""").jsonObject
        assertEquals("Titre", MangaDexSource.localizedValue(withOther))

        assertNull(MangaDexSource.localizedValue(null))
    }

    @Test
    fun `parseSearchResults maps manga fields and cover art`() {
        val payload = Json.parseToJsonElement(
            """
            {
              "data": [
                {
                  "id": "12345678-1234-1234-1234-1234567890ab",
                  "attributes": {
                    "title": {"en": "Sample Manga"},
                    "description": {"en": "Sample description"}
                  },
                  "relationships": [
                    {
                      "type": "cover_art",
                      "attributes": {"fileName": "cover.jpg"}
                    }
                  ]
                }
              ]
            }
            """.trimIndent(),
        ).jsonObject

        val results = MangaDexSource.parseSearchResults(payload, sourceId = -1_000_001L)
        assertEquals(1, results.size)
        val manga = results.first()
        assertEquals("Sample Manga", manga.title)
        assertEquals("https://mangadex.org/title/12345678-1234-1234-1234-1234567890ab", manga.url)
        assertEquals(
            "https://uploads.mangadex.org/covers/12345678-1234-1234-1234-1234567890ab/cover.jpg.256.jpg",
            manga.thumbnailUrl,
        )
        assertEquals("Sample description", manga.description)
    }

    @Test
    fun `parseDetails and parseChapters extract metadata`() {
        val detailsPayload = Json.parseToJsonElement(
            """
            {
              "data": {
                "attributes": {
                  "title": {"ja-ro": "Test Title"},
                  "description": {"en": "Desc"},
                  "status": "ongoing"
                },
                "relationships": [
                  {"type": "author", "attributes": {"name": "Alice"}},
                  {"type": "artist", "attributes": {"name": "Bob"}},
                  {"type": "cover_art", "attributes": {"fileName": "c.png"}}
                ]
              }
            }
            """.trimIndent(),
        ).jsonObject

        val details = MangaDexSource.parseDetails("12345678-1234-1234-1234-1234567890ab", detailsPayload)
        assertEquals("Test Title", details.title)
        assertEquals("ongoing", details.status)
        assertEquals(listOf("Alice"), details.authors)
        assertEquals(listOf("Bob"), details.artists)
        assertEquals(
            "https://uploads.mangadex.org/covers/12345678-1234-1234-1234-1234567890ab/c.png.512.jpg",
            details.coverUrl,
        )

        val chaptersPayload = Json.parseToJsonElement(
            """
            {
              "data": [
                {
                  "id": "ch-1",
                  "attributes": {
                    "title": "Opening",
                    "chapter": "1",
                    "volume": "1",
                    "translatedLanguage": "en"
                  }
                }
              ]
            }
            """.trimIndent(),
        ).jsonObject

        val chapters = MangaDexSource.parseChapters(chaptersPayload)
        assertEquals(1, chapters.size)
        assertEquals("ch-1", chapters.first().id)
        assertEquals("1", chapters.first().chapter)
        assertEquals("Opening", chapters.first().title)
        assertEquals("en", chapters.first().language)
    }
}
