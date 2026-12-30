package eu.kanade.tachiyomi.ui.source

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceListFilterTest {
    @Test fun blankFilterKeepsTheFullList() {
        assertTrue(SourceListFilter.matches(" ", "Local source", ""))
    }

    @Test fun matchesAcrossNameAndLanguageIgnoringCase() {
        assertTrue(SourceListFilter.matches("mAnGa   ID", "Sample manga", "id"))
        assertTrue(SourceListFilter.matches("EN", "Sample catalogue", "en"))
    }

    @Test fun allTokensMustMatchWithoutSpecialRegexSemantics() {
        assertFalse(SourceListFilter.matches("manga jp", "Sample manga", "id"))
        assertFalse(SourceListFilter.matches(".*", "Sample catalogue", "en"))
        assertTrue(SourceListFilter.matches("site.example", "site.example", ""))
    }
}
