package com.android.messaging.nostr

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** The SQLite file behind [NostrMessageStore]: its tables, and the steps from older versions. */
internal class NostrMessageDatabase(
    context: Context,
) : SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE messages (" +
                "id TEXT PRIMARY KEY, peer TEXT NOT NULL, sender TEXT NOT NULL, " +
                "content TEXT NOT NULL, created_at INTEGER NOT NULL, " +
                "outgoing INTEGER NOT NULL, is_read INTEGER NOT NULL, status INTEGER NOT NULL)",
        )
        db.execSQL("CREATE INDEX messages_peer ON messages(peer, created_at)")
        db.execSQL("CREATE TABLE seen_wraps (id TEXT PRIMARY KEY)")
        db.execSQL(
            "CREATE TABLE profiles (pubkey TEXT PRIMARY KEY, name TEXT, picture TEXT, " +
                "nip05 TEXT, updated_at INTEGER)",
        )
        db.execSQL("CREATE TABLE pinned (peer TEXT PRIMARY KEY)")
        db.execSQL("CREATE TABLE state (key TEXT PRIMARY KEY, value TEXT)")
        upgradeToVersion2(db)
        upgradeToVersion3(db)
        upgradeToVersion4(db)
        upgradeToVersion5(db)
        upgradeToVersion6(db)
        upgradeToVersion7(db)
        upgradeToVersion8(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Each step brings the database up one version, from 2 on.
        val steps = listOf(
            ::upgradeToVersion2,
            ::upgradeToVersion3,
            ::upgradeToVersion4,
            ::upgradeToVersion5,
            ::upgradeToVersion6,
            ::upgradeToVersion7,
            ::upgradeToVersion8,
        )
        steps.drop(oldVersion - 1).forEach { it(db) }
    }

    /**
     * Version 8: custom emoji pictures (NIP-30) for messages ("name url" per line, see
     * CustomEmoji.encode) and reactions. Earlier ones keep showing the names.
     */
    private fun upgradeToVersion8(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN emoji TEXT")
        db.execSQL("ALTER TABLE reactions ADD COLUMN emoji_url TEXT")
    }

    /** Version 7: what was deleted, so it can't come back or arrive late. */
    private fun upgradeToVersion7(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE deleted (id TEXT NOT NULL, peer TEXT NOT NULL, " +
                "sender TEXT NOT NULL, PRIMARY KEY (id, peer, sender))",
        )
    }

    /**
     * Version 6: nothing is lost on the way in or out (see [NostrDeliveryTables]), and failed
     * messages are sent again exactly as they were. The time of the last sync, shared by all
     * relays until now, gives way to one per relay, so each is read from the start once:
     * messages missed before turn up. They're shown as unread but don't raise notifications.
     */
    private fun upgradeToVersion6(db: SQLiteDatabase) {
        NostrDeliveryTables.create(db)
        db.execSQL("ALTER TABLE messages ADD COLUMN rumor TEXT")
        // Notifications used to start at the sign-in, so that's when it was.
        db.execSQL(
            "INSERT OR REPLACE INTO state (key, value) " +
                "SELECT '$STATE_SIGNED_IN_AT', value FROM state " +
                "WHERE key = '$STATE_NOTIFY_SINCE'",
        )
        db.execSQL(
            "INSERT OR REPLACE INTO state (key, value) " +
                "SELECT '$STATE_NOTIFY_SINCE', MAX(CAST(value AS INTEGER)) FROM state " +
                "WHERE key IN ('last_sync', '$STATE_NOTIFY_SINCE') HAVING COUNT(*) > 0",
        )
        db.execSQL("DELETE FROM state WHERE key = 'last_sync'")
    }

    /** Version 5: disappearing messages (NIP-17 with NIP-40 expiration), per-chat timers. */
    private fun upgradeToVersion5(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN expires_at INTEGER")
        db.execSQL("CREATE TABLE timers (peer TEXT PRIMARY KEY, seconds INTEGER NOT NULL)")
    }

    /** Version 4: replies and reactions (NIP-17 carrying NIP-25), as in Zino. */
    private fun upgradeToVersion4(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN reply_to TEXT")
        db.execSQL(
            "CREATE TABLE reactions (id TEXT PRIMARY KEY, peer TEXT NOT NULL, " +
                "target TEXT NOT NULL, sender TEXT NOT NULL, content TEXT NOT NULL, " +
                "created_at INTEGER NOT NULL, outgoing INTEGER NOT NULL)",
        )
        db.execSQL("CREATE INDEX reactions_peer ON reactions(peer)")
    }

    /**
     * Version 3: the people directory behind new-chat suggestions (filled from chats,
     * follows and other clients' activity; see NostrDirectory).
     */
    private fun upgradeToVersion3(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE people (pubkey TEXT PRIMARY KEY, npub TEXT NOT NULL, " +
                "sources INTEGER NOT NULL DEFAULT 0, score INTEGER NOT NULL DEFAULT 0, " +
                "seen_at INTEGER NOT NULL DEFAULT 0)",
        )
        // Profiles saved so far had their NIP-05 address checked when fetched.
        db.execSQL("ALTER TABLE profiles ADD COLUMN nip05_checked INTEGER NOT NULL DEFAULT 1")
    }

    /** Version 2: attachments, group names and NIP-05 verification. */
    private fun upgradeToVersion2(db: SQLiteDatabase) {
        listOf(
            "kind INTEGER NOT NULL DEFAULT $KIND_TEXT",
            "file_url TEXT",
            "file_mime TEXT",
            "file_key TEXT",
            "file_nonce TEXT",
            "file_algo TEXT",
            "file_hash TEXT",
            "file_size INTEGER",
            "file_width INTEGER",
            "file_height INTEGER",
            "file_name TEXT",
            "local_path TEXT",
        ).forEach { column -> db.execSQL("ALTER TABLE messages ADD COLUMN $column") }
        db.execSQL("ALTER TABLE profiles ADD COLUMN nip05_verified INTEGER NOT NULL DEFAULT 0")
        db.execSQL(
            "CREATE TABLE groups (chat_key TEXT PRIMARY KEY, name TEXT, " +
                "name_at INTEGER NOT NULL DEFAULT 0, " +
                "subject_pending INTEGER NOT NULL DEFAULT 0)",
        )
        // Profiles were cached without pictures or NIP-05 checks; refetch them.
        db.execSQL("UPDATE profiles SET updated_at = 0")
        // Version 1 skipped group and file messages; forget what was seen so they're fetched.
        db.execSQL("DELETE FROM seen_wraps")
        db.execSQL("DELETE FROM state WHERE key = 'last_sync'")
    }

    private companion object {
        const val DATABASE_NAME = "nostr.db"
        const val DATABASE_VERSION = 8
        const val STATE_SIGNED_IN_AT = NostrMessageStore.STATE_SIGNED_IN_AT
        const val STATE_NOTIFY_SINCE = NostrMessageStore.STATE_NOTIFY_SINCE
    }
}
