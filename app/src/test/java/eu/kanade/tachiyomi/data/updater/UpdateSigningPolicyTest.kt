package eu.kanade.tachiyomi.data.updater

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateSigningPolicyTest {
    @Test fun sameSigner() {
        assertTrue(UpdateSigningPolicy.accepts(setOf("current"), setOf("current"), emptySet()))
    }
    @Test fun unsignedAndWrongSignerRejected() {
        assertFalse(UpdateSigningPolicy.accepts(emptySet(), setOf("candidate"), emptySet()))
        assertFalse(UpdateSigningPolicy.accepts(setOf("current"), emptySet(), emptySet()))
        assertFalse(UpdateSigningPolicy.accepts(setOf("current"), setOf("different"), emptySet()))
    }
    @Test fun singleSignerRotationRequiresVerifiedLineage() {
        assertTrue(UpdateSigningPolicy.accepts(setOf("old"), setOf("new"), setOf("old", "new")))
        assertFalse(UpdateSigningPolicy.accepts(setOf("old"), setOf("new"), setOf("old")))
    }
    @Test fun multiSignerMustMatchExactly() {
        assertTrue(UpdateSigningPolicy.accepts(setOf("a", "b"), setOf("b", "a"), emptySet()))
        assertFalse(UpdateSigningPolicy.accepts(setOf("a", "b"), setOf("a"), setOf("a", "b")))
    }
}
