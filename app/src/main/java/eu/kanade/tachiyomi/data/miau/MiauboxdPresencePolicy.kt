package eu.kanade.tachiyomi.data.miau

// KMK -->
/** The local presence contract conveys one bit of library membership, never an identity. */
internal object MiauboxdPresencePolicy {
    const val PACKAGE = "com.clara.miauboxd"
    const val CERTIFICATE_SHA256 = "5910f07a5054535ec7e2142fe73b3e3304842e4e7c96d5f3051937a03b7007b5"
    const val METHOD = "presence"
    const val RESULT = "result"
    const val UNIQUE = "unique"
    const val ABSENT_OR_AMBIGUOUS = "absent_or_ambiguous"
    const val UNAVAILABLE = "unavailable"

    fun authorized(
        uid: Int,
        callingPackage: String?,
        uidPackages: List<String>?,
        packageUid: Int?,
        currentSignerDigests: List<String>?,
    ): Boolean =
        uid >= 0 && callingPackage == PACKAGE &&
            uidPackages == listOf(PACKAGE) && packageUid == uid &&
            currentSignerDigests == listOf(CERTIFICATE_SHA256)

    fun request(method: String, arg: String?, keys: Set<String>?, kind: String?, value: String?): MiauboxdSearchRequest? {
        if (method != METHOD || arg != null || keys != setOf("kind", "value")) return null
        if (value == null || value.isEmpty() || value != value.trim() || value.length > 200) return null
        return MiauboxdSearchRequest.restore(kind, value)
    }

    fun result(uniqueFavoriteId: Long?): String =
        if (uniqueFavoriteId != null && uniqueFavoriteId > 0) UNIQUE else ABSENT_OR_AMBIGUOUS
}
// KMK <--
