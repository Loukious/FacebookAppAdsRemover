package tn.loukious.facebookappadsremover.hooks

/**
 * Stable *shape* of Facebook's reel button factory, not its obfuscated name.
 *
 * 578 had 19 parameters; 580 added a trailing boolean. 587 inserted a second
 * primary-text wrapper before the two labels. 591 also inserted the component
 * context and the factory's own instance after the icon. Clear the optional
 * secondary text so a copied native Like/count handler cannot survive in
 * Download; preserve inserted objects and trailing flags from the real native
 * button used as the template.
 */
internal object ReelFactorySignature {
    private const val SESSION = "com.facebook.auth.usersession.FbUserSession"
    private const val FUNCTION1 = "kotlin.jvm.functions.Function1"
    private const val INSERTED_591 = 2

    data class Layout internal constructor(
        private val extraPrimary: Int,
        private val insertedAfterIcon: Int = 0,
    ) {
        /** Map a known 578 slot around the arguments later versions inserted. */
        fun argumentIndex(knownSlot: Int): Int = knownSlot +
            (if (knownSlot >= 3) extraPrimary else 0) +
            (if (knownSlot >= 6) insertedAfterIcon else 0)

        fun copyTemplate(template: Array<Any?>): Array<Any?> =
            template.copyOf().also { args ->
                // 587's extra C03AU is optional and null-guarded by the native
                // button wrapper. Its native value may contain Like/count
                // text and callbacks; our button needs no secondary count.
                if (extraPrimary == 1) args[3] = null
            }
    }

    private val layouts = listOf(Layout(0), Layout(1), Layout(1, INSERTED_591))

    fun accepts(types: List<String>): Boolean = layout(types) != null

    fun layout(types: List<String>): Layout? =
        if (types.firstOrNull() != SESSION) null else layouts.firstOrNull { it.matches(types) }

    private fun Layout.matches(types: List<String>): Boolean {
        fun slot(index: Int): String? = types.getOrNull(argumentIndex(index))
        // Slot 3 shifts only when there is a second primary wrapper.
        val hasSecondPrimary = argumentIndex(3) == 4
        val inserted = types.subList(
            minOf(argumentIndex(5) + 1, types.size), minOf(argumentIndex(6), types.size))
        return types.size > argumentIndex(18) &&
            (!hasSecondPrimary || types[2] == types[3]) &&
            slot(3) == slot(4) &&
            // Opaque Facebook objects only: a known type here means the
            // arguments were reordered, not extended.
            inserted.none { it == FUNCTION1 || it == SESSION || it.startsWith("java.") || '.' !in it } &&
            slot(6) == "java.lang.Boolean" && slot(7) == "java.lang.Boolean" &&
            // Facebook declares the test-id slot as Object (String values
            // are accepted); the following caption/metadata slots are String.
            slot(8) in setOf("java.lang.Object", "java.lang.String") &&
            (9..10).all { slot(it) == "java.lang.String" } &&
            (11..14).all { slot(it) == FUNCTION1 } &&
            slot(15) == "int" &&
            types.drop(argumentIndex(16)).all { it == "boolean" }
    }
}
