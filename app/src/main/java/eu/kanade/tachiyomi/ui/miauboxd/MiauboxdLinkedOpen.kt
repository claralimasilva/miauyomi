package eu.kanade.tachiyomi.ui.miauboxd

import android.os.SystemClock
import eu.kanade.tachiyomi.data.miau.MiauAccount
import eu.kanade.tachiyomi.data.miau.MiauboxdMonitorGate
import eu.kanade.tachiyomi.data.miau.canonicalMiauboxdUuid
import tachiyomi.data.DatabaseHandler
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.UUID

/** The ticket is process-local, single-use, bounded, and reveals no local identity. */
internal data class MiauboxdLinkedTarget(val mangaId: Long, val editionKey: String, val consentEpoch: Long)

internal data class MiauboxdLinkedTicket(
    val ownerId: String,
    val sessionEpoch: Long,
    val linkId: String,
    val target: MiauboxdLinkedTarget,
)

internal class MiauboxdLinkedTickets(
    private val now: () -> Long,
    private val random: () -> String,
) {
    private data class Entry(val expires: Long, val ticket: MiauboxdLinkedTicket)
    private val pending = LinkedHashMap<String, Entry>()

    @Synchronized
    fun issue(ticket: MiauboxdLinkedTicket): String {
        val currentTime = now()
        pending.entries.removeAll { it.value.expires <= currentTime }
        while (pending.size >= MAX_PENDING_TICKETS) {
            val eldest = pending.entries.iterator().next().key
            pending.remove(eldest)
        }
        val token = random()
        pending[token] = Entry(currentTime + 15_000, ticket)
        return token
    }

    @Synchronized
    fun consume(token: String): MiauboxdLinkedTicket? {
        val entry = pending.remove(token) ?: return null
        if (entry.expires <= now()) return null
        return entry.ticket
    }

    companion object {
        private const val MAX_PENDING_TICKETS = 8
    }
}

internal object MiauboxdLinkedOpen {
    private val tickets = MiauboxdLinkedTickets(SystemClock::elapsedRealtime) { UUID.randomUUID().toString() }

    private suspend fun target(owner: String, linkId: String): MiauboxdLinkedTarget? =
        Injekt.get<DatabaseHandler>().awaitList {
            miauboxd_chapter_outboxQueries.confirmedForLinkedOpen(owner, linkId, ::MiauboxdLinkedTarget)
        }.singleOrNull()?.takeIf { it.mangaId > 0 && it.consentEpoch > 0 }

    data class Prepared(val state: String, val token: String? = null)

    suspend fun prepare(account: MiauAccount, linkId: String): Prepared {
        if (!MiauboxdMonitorGate.enabled || !canonicalMiauboxdUuid(linkId)) return Prepared("unavailable")
        var result = Prepared("unavailable")
        account.withMonitorCapture { owner ->
            if (owner != null) {
                val epoch = account.miauboxdSessionChanges.value
                val match = target(owner, linkId)
                if (account.miauboxdSessionChanges.value == epoch) {
                    result = if (match != null) {
                        Prepared("ready", tickets.issue(MiauboxdLinkedTicket(owner, epoch, linkId, match)))
                    } else {
                        Prepared("absent_or_ambiguous")
                    }
                }
            }
        }
        return result
    }

    suspend fun consume(account: MiauAccount, token: String): MiauboxdLinkedTicket? {
        if (!MiauboxdMonitorGate.enabled || !canonicalMiauboxdUuid(token)) return null
        val ticket = tickets.consume(token) ?: return null
        var valid = false
        account.withMonitorCapture { owner ->
            if (owner == ticket.ownerId && account.miauboxdSessionChanges.value == ticket.sessionEpoch) {
                val match = target(owner, ticket.linkId)
                valid = match == ticket.target && account.miauboxdSessionChanges.value == ticket.sessionEpoch
            }
        }
        return ticket.takeIf { valid }
    }
}
