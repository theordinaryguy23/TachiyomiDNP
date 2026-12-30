package eu.kanade.tachiyomi.util.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThemeChoicePolicyTest {
    private val current = setOf(
        "PAPER_INK", "DEFAULT", "MONET", "SPRING_AND_DUSK", "STRAWBERRIES",
        "TEAL_AND_SAPPHIRE", "LAVENDER", "TAKO", "YIN_AND_YANG", "LIME", "YOTSUBA",
    )
    private val legacy = mapOf(
        "SPRING" to "SPRING_AND_DUSK",
        "DUSK" to "SPRING_AND_DUSK",
        "STRAWBERRY_DAIQUIRI" to "STRAWBERRIES",
        "CHOCOLATE_STRAWBERRIES" to "STRAWBERRIES",
    )

    @Test
    fun `every explicit theme remains intact`() {
        for (name in current) {
            assertEquals(name, ThemeChoicePolicy.normalize(name, current, legacy))
        }
    }

    @Test
    fun `legacy spellings map to their intended theme`() {
        for ((name, destination) in legacy) {
            assertEquals(destination, ThemeChoicePolicy.normalize(name, current, legacy))
        }
    }

    @Test
    fun `unknown and unset choices fall back without inventing a preference`() {
        assertNull(ThemeChoicePolicy.normalize(null, current, legacy))
        assertNull(ThemeChoicePolicy.normalize("INVALID", current, legacy))
        assertNull(ThemeChoicePolicy.normalize("removed_alias", current, mapOf("removed_alias" to "removed")))
    }
}
