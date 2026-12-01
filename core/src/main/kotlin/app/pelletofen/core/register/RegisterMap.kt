package app.pelletofen.core.register

/** The registers of one stove, keyed by lower-case register key. */
class RegisterMap(registers: Collection<RegisterDef>) {
    val registers: Map<String, RegisterDef> = registers.associateBy { it.key }

    private val aliasIndex: Map<String, List<String>> by lazy {
        this.registers.keys.sorted().groupBy { canonicalKey(it) }
    }

    val keys: Set<String> get() = registers.keys

    val size: Int get() = registers.size

    operator fun get(key: String): RegisterDef? = registers[key.lowercase()]

    operator fun contains(key: String): Boolean = registers.containsKey(key.lowercase())

    val languages: Set<String> get() = registers.values.flatMapTo(sortedSetOf()) { it.languages }

    /**
     * Existing registers matching [key] or a naming variant of it (`temp_air2_get` for
     * `temp_air_get`), the key itself first, then the variant-free name, then alphabetical.
     */
    fun aliases(key: String): List<String> {
        val wanted = key.lowercase()
        val canonical = canonicalKey(wanted)
        return aliasIndex[canonical].orEmpty().sortedWith(
            compareBy<String>({ it != wanted }, { it != canonical }, { it }),
        )
    }

    /** The enable register of [key] (`temp_water_set` → `temp_water_enable`), if present. */
    fun enableRegisterFor(key: String): RegisterDef? {
        val enableKey = withRole(key.lowercase(), "enable")
        return registers[enableKey] ?: registers[canonicalKey(enableKey)]
    }

    companion object {
        private val TRAILING_VARIANT = Regex("^([a-z]+)[2-9]$")
        private val LEADING_VARIANT = Regex("^[2-9]([a-z]+)$")

        /** Removes vendor variant digits from all middle segments (see Home Assistant integration). */
        fun canonicalKey(key: String): String {
            val segments = key.lowercase().split("_").toMutableList()
            for (i in 1 until segments.size - 1) {
                val match = TRAILING_VARIANT.matchEntire(segments[i]) ?: LEADING_VARIANT.matchEntire(segments[i])
                if (match != null) segments[i] = match.groupValues[1]
            }
            return segments.joinToString("_")
        }

        /** Replaces the role (last segment) of a key. */
        fun withRole(key: String, role: String): String {
            val idx = key.lastIndexOf('_')
            return (if (idx > 0) key.substring(0, idx) else key) + "_" + role
        }
    }
}
