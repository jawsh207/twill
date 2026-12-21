package com.android.messaging.nostr

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.android.messaging.nostr.core.Event
import com.android.messaging.nostr.core.nowSeconds

/**
 * The parts of `nostr.db` that messages pass through on their way in and out: gift wraps not
 * opened yet, how far each relay has been read, and sealed copies no relay has taken yet.
 * Reached through [NostrMessageStore.delivery].
 */
internal class NostrDeliveryTables(
    private val database: () -> SQLiteDatabase,
) : InboxStore,
    OutboxStore {

    override fun keepWrap(wrap: Event) {
        val db = database()
        val isSeen = db.rawQuery("SELECT 1 FROM seen_wraps WHERE id = ?", arrayOf(wrap.id))
            .use { it.moveToFirst() }
        if (isSeen) return
        db.insertWithOnConflict(
            "kept_wraps",
            null,
            ContentValues().apply {
                put("id", wrap.id)
                put("event", wrap.toJson())
                put("created_at", wrap.createdAt)
                put("kept_at", nowSeconds())
            },
            SQLiteDatabase.CONFLICT_IGNORE,
        )
    }

    /** Ids of the gift wraps still to be opened, oldest first. */
    fun keptWrapIds(): List<String> =
        database().rawQuery("SELECT id FROM kept_wraps ORDER BY created_at", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }

    fun keptWrap(id: String): Event? =
        database().rawQuery("SELECT event FROM kept_wraps WHERE id = ?", arrayOf(id))
            .use { cursor -> if (cursor.moveToFirst()) Event.parse(cursor.getString(0)) else null }

    /** The gift wrap [id] has been dealt with: it's forgotten, and never opened again. */
    fun finishWrap(id: String) = inTransaction { db ->
        val values = ContentValues().apply { put("id", id) }
        db.insertWithOnConflict("seen_wraps", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        db.delete("kept_wraps", "id = ?", arrayOf(id))
    }

    /** Gives up on gift wraps the signer app never opened in [seconds]. */
    fun dropWrapsKeptFor(seconds: Long) {
        val before = nowSeconds() - seconds
        database().delete("kept_wraps", "kept_at < ?", arrayOf(before.toString()))
    }

    override fun relaySync(url: String): RelaySync? = database().rawQuery(
        "SELECT synced_to, older_until, deep_check_at FROM relay_sync WHERE relay = ?",
        arrayOf(url),
    ).use { cursor ->
        if (cursor.moveToFirst()) {
            RelaySync(
                syncedTo = cursor.getLong(0),
                olderUntil = if (cursor.isNull(1)) null else cursor.getLong(1),
                deepCheckAt = cursor.getLong(2),
            )
        } else {
            null
        }
    }

    override fun saveRelaySync(url: String, sync: RelaySync) {
        database().insertWithOnConflict(
            "relay_sync",
            null,
            ContentValues().apply {
                put("relay", url)
                put("synced_to", sync.syncedTo)
                put("older_until", sync.olderUntil)
                put("deep_check_at", sync.deepCheckAt)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    override fun addOutgoing(wraps: List<OutgoingWrap>) = inTransaction { db ->
        wraps.forEach { wrap ->
            db.insertWithOnConflict(
                "outbox",
                null,
                ContentValues().apply {
                    put("id", wrap.event.id)
                    put("rumor_id", wrap.rumorId)
                    put("recipient", wrap.recipient)
                    put("own_copy", if (wrap.isOwnCopy) 1 else 0)
                    put("released", if (wrap.isReleased) 1 else 0)
                    put("event", wrap.event.toJson())
                    put("queued_at", wrap.queuedAt)
                },
                SQLiteDatabase.CONFLICT_IGNORE,
            )
        }
    }

    override fun outgoing(rumorId: String?): List<OutgoingWrap> = database().rawQuery(
        "SELECT event, rumor_id, recipient, own_copy, released, queued_at FROM outbox " +
            (if (rumorId != null) "WHERE rumor_id = ? " else "") + "ORDER BY queued_at, rowid",
        rumorId?.let { arrayOf(it) },
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                fun column(name: String) = cursor.getColumnIndexOrThrow(name)
                val event = Event.parse(cursor.getString(column("event"))) ?: continue
                add(
                    OutgoingWrap(
                        event = event,
                        rumorId = cursor.getString(column("rumor_id")),
                        recipient = cursor.getString(column("recipient")),
                        isOwnCopy = cursor.getInt(column("own_copy")) == 1,
                        isReleased = cursor.getInt(column("released")) == 1,
                        queuedAt = cursor.getLong(column("queued_at")),
                    ),
                )
            }
        }
    }

    override fun releaseOutgoing(wrapId: String) {
        database().execSQL("UPDATE outbox SET released = 1 WHERE id = ?", arrayOf(wrapId))
    }

    override fun removeOutgoing(wrapId: String) {
        database().delete("outbox", "id = ?", arrayOf(wrapId))
    }

    /** Stops sending the message [rumorId] to anyone who doesn't have it yet. */
    fun cancelOutgoing(rumorId: String) {
        database().delete("outbox", "rumor_id = ?", arrayOf(rumorId))
    }

    private fun inTransaction(block: (SQLiteDatabase) -> Unit) {
        val db = database()
        db.beginTransaction()
        try {
            block(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        val TABLES = listOf("kept_wraps", "relay_sync", "outbox")

        fun create(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE kept_wraps (id TEXT PRIMARY KEY, event TEXT NOT NULL, " +
                    "created_at INTEGER NOT NULL, kept_at INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE TABLE relay_sync (relay TEXT PRIMARY KEY, synced_to INTEGER NOT NULL, " +
                    "older_until INTEGER, deep_check_at INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE TABLE outbox (id TEXT PRIMARY KEY, rumor_id TEXT NOT NULL, " +
                    "recipient TEXT NOT NULL, own_copy INTEGER NOT NULL, " +
                    "released INTEGER NOT NULL, event TEXT NOT NULL, queued_at INTEGER NOT NULL)",
            )
            db.execSQL("CREATE INDEX outbox_rumor ON outbox(rumor_id)")
        }
    }
}
