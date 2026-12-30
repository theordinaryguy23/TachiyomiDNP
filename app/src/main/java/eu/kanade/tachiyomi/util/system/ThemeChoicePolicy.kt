package eu.kanade.tachiyomi.util.system

/** Preference values are enum names, not ordinals. Keep every existing valid name. */
internal object ThemeChoicePolicy {
    fun normalize(
        stored: String?,
        validNames: Set<String>,
        aliases: Map<String, String>,
    ): String? {
        if (stored == null) return null
        if (stored in validNames) return stored
        return aliases[stored]?.takeIf { it in validNames }
    }
}
