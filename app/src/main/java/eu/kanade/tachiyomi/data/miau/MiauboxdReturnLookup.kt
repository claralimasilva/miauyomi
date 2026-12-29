package eu.kanade.tachiyomi.data.miau

/** One explicit outbound dispatch can cause one private lookup after a genuine pause/resume. */
internal class MiauboxdReturnLookup {
    private var pending: String? = null
    private var paused = false

    fun arm(lookup: String) {
        pending = lookup.takeIf { MiauboxdLookupQuery.parse(it) != null }
        paused = false
    }

    fun cancel() {
        pending = null
        paused = false
    }

    fun onPause() {
        if (pending != null) paused = true
    }

    fun onResume(): String? {
        if (!paused) return null
        val lookup = pending
        cancel()
        return lookup
    }
}
