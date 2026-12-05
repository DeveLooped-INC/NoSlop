// FILE: app/src/main/java/com/noslop/app/data/HubInboxPlan.kt
package com.noslop.app.data

import com.noslop.app.mesh.NetworkPacket

/**
 * NOSLOP_HUB_INBOX_FAST_V1: which items of one page of the Home HUB's inbox are processed, and in what order.
 *
 * Announcements and DM sync requests only matter in their newest form. A contact asks for a DM sync
 * on announcements, and while the phone is away the Hub keeps every one of them: a page of 200 was ~100
 * of each from a single contact, every DM sync request re-sent messages (seconds each), and a new
 * contact's request and messages waited ~24 minutes behind them. Now only the newest of these per
 * sender and type is processed; the older ones are acknowledged with the page. Everything else
 * (connection requests, messages, ACKs, posts, Hub-accepted followers) is processed first, in inbox
 * order, then the kept announcements and requests, also in inbox order.
 */
internal object HubInboxPlan {
    /** Inbox item kind for a follower the Hub accepted for the creator identity. */
    const val KIND_FOLLOWER_ACCEPTED = "creator_follower_accepted"

    /** Packet types where only the newest per sender counts. */
    val LATEST_ONLY: Set<String> = setOf("ANNOUNCE_PEER", "ANNOUNCE_DISCOVERABLE", "DM_SYNC_REQUEST", "TYPING")

    data class Entry(val seq: Long, val kind: String?, val packet: NetworkPacket)

    /** [toProcess] in the order to process them; [skipped] older repeats left out. */
    data class Plan(val toProcess: List<Entry>, val skipped: Int)

    fun plan(entries: List<Entry>): Plan {
        val newest = LinkedHashMap<Pair<String?, String?>, Entry>()
        val first = ArrayList<Entry>()
        for (entry in entries.sortedBy { it.seq }) {
            // Read as nullable: Gson can leave these null on a malformed packet.
            val type: String? = entry.packet.type
            val sender: String? = entry.packet.senderId
            if (entry.kind != KIND_FOLLOWER_ACCEPTED && type != null && sender != null && type in LATEST_ONLY) {
                newest[type to sender] = entry
            } else {
                first.add(entry)
            }
        }
        val latest = newest.values.sortedBy { it.seq }
        return Plan(first + latest, entries.size - first.size - latest.size)
    }
}
