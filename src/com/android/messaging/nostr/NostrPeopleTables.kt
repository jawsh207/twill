package com.android.messaging.nostr

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.android.messaging.twill.escapeLike

/**
 * The parts of `nostr.db` behind the people directory: who the user knows or has seen, and the
 * profiles fetched for them. Reached through [NostrMessageStore.people]; [onChange] tells the
 * store, whose flows then read again.
 */
internal class NostrPeopleTables(
    private val database: () -> SQLiteDatabase,
    private val onChange: () -> Unit,
) {
    /**
     * Adds [pubKeys] to the directory with the [source] bit, adding [counts] (interactions)
     * to their score. With [replaceSource], everyone else loses that bit (a new follow list).
     */
    fun addPeople(
        pubKeys: Collection<String>,
        source: Int,
        counts: Map<String, Int> = emptyMap(),
        replaceSource: Boolean = false,
    ) {
        val valid = pubKeys.filter { it.length == PUBKEY_HEX_LENGTH }.distinct()
        if (valid.isEmpty() && !replaceSource) return
        val db = database()
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            if (replaceSource) {
                db.execSQL("UPDATE people SET sources = sources & ~$source")
            }
            valid.forEach { pubKey -> insertPerson(db, pubKey, source, counts[pubKey] ?: 0, now) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        onChange()
    }

    private fun insertPerson(
        db: SQLiteDatabase,
        pubKey: String,
        source: Int,
        count: Int,
        now: Long,
    ) {
        val npub = runCatching { NostrSignerProvider.npubOf(pubKey) }.getOrNull() ?: return
        db.execSQL(
            "INSERT OR IGNORE INTO people (pubkey, npub, sources, score, seen_at) " +
                "VALUES (?, ?, 0, 0, ?)",
            arrayOf<Any>(pubKey, npub, now),
        )
        db.execSQL(
            "UPDATE people SET sources = sources | ?, score = score + ?, seen_at = ? " +
                "WHERE pubkey = ?",
            arrayOf<Any>(source, count, now, pubKey),
        )
    }

    /**
     * Directory people with no profile, or one older than [maxAgeMillis]: the people the user
     * knows first. At most [limit].
     */
    fun peopleNeedingProfiles(maxAgeMillis: Long, limit: Int): List<String> {
        val cutoff = System.currentTimeMillis() - maxAgeMillis
        database().rawQuery(
            "SELECT p.pubkey FROM people p LEFT JOIN profiles pr ON pr.pubkey = p.pubkey " +
                "WHERE (p.sources & ${NostrPeopleSource.MUTED}) = 0 " +
                "AND (pr.pubkey IS NULL OR pr.updated_at < ?) " +
                "ORDER BY (p.sources & ${NostrPeopleSource.CLOSE}) = 0, p.score DESC LIMIT ?",
            arrayOf(cutoff.toString(), limit.toString()),
        ).use { cursor ->
            return buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
    }

    /**
     * Saves profiles fetched in bulk. A NIP-05 address that changed is marked unchecked
     * (shown once [markNip05Checked] confirms it); an unchanged one keeps its earlier check.
     */
    fun upsertProfiles(profiles: Collection<NostrProfile>) {
        if (profiles.isEmpty()) return
        val db = database()
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            profiles.forEach { profile ->
                val previous = db.rawQuery(
                    "SELECT nip05, nip05_verified, nip05_checked FROM profiles WHERE pubkey = ?",
                    arrayOf(profile.pubKey),
                ).use { cursor ->
                    if (cursor.moveToFirst()) {
                        Triple(cursor.getString(0), cursor.getInt(1) == 1, cursor.getInt(2) == 1)
                    } else {
                        null
                    }
                }
                val isSameAddress = previous != null &&
                    previous.first.equals(profile.nip05, ignoreCase = true)
                db.insertWithOnConflict(
                    "profiles",
                    null,
                    ContentValues().apply {
                        put("pubkey", profile.pubKey)
                        put("name", profile.name)
                        put("picture", profile.picture)
                        put("nip05", profile.nip05)
                        put("nip05_verified", if (isSameAddress && previous.second) 1 else 0)
                        put(
                            "nip05_checked",
                            if (profile.nip05 == null ||
                                (isSameAddress && previous.third)
                            ) {
                                1
                            } else {
                                0
                            },
                        )
                        put("updated_at", now)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        onChange()
    }

    /**
     * Notes that [pubKeys] were looked for in bulk without finding a profile, so the
     * directory doesn't ask for them again for a few days. The time is set a day back, so
     * opening a chat with one of them still tries again (see NostrMessenger.refreshProfile).
     */
    fun markProfilesFetched(pubKeys: Collection<String>) {
        if (pubKeys.isEmpty()) return
        val db = database()
        val at = System.currentTimeMillis() - BULK_MISS_AGE_MILLIS
        db.beginTransaction()
        try {
            pubKeys.forEach { pubKey ->
                db.execSQL(
                    "INSERT OR IGNORE INTO profiles (pubkey, updated_at, nip05_checked) " +
                        "VALUES (?, ?, 1)",
                    arrayOf<Any>(pubKey, at),
                )
                db.execSQL(
                    "UPDATE profiles SET updated_at = max(updated_at, ?) WHERE pubkey = ?",
                    arrayOf<Any>(at, pubKey),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Records the result of checking [pubKey]'s NIP-05 address. */
    fun markNip05Checked(pubKey: String, isVerified: Boolean) {
        database().update(
            "profiles",
            ContentValues().apply {
                put("nip05_verified", if (isVerified) 1 else 0)
                put("nip05_checked", 1)
            },
            "pubkey = ?",
            arrayOf(pubKey),
        )
        onChange()
    }

    /**
     * People whose name, NIP-05 address, npub or hex key contains [query], best matches first
     * (see [NostrMessageStore.suggestPeople]). Muted people are left out.
     */
    fun search(query: String, limit: Int): List<NostrPerson> {
        if (query.isEmpty()) return emptyList()
        val lowered = query.lowercase().removePrefix("nostr:")
        val contains = "%" + escapeLike(lowered) + "%"
        val prefix = escapeLike(lowered) + "%"
        database().rawQuery(
            "SELECT p.pubkey, p.npub, p.sources, pr.pubkey AS has_profile, pr.name, " +
                "pr.picture, pr.nip05, pr.nip05_verified, pr.nip05_checked " +
                "FROM people p LEFT JOIN profiles pr ON pr.pubkey = p.pubkey " +
                "WHERE (p.sources & ${NostrPeopleSource.MUTED}) = 0 AND (" +
                "lower(pr.name) LIKE ?1 ESCAPE '\\' OR lower(pr.nip05) LIKE ?1 ESCAPE '\\' " +
                "OR p.npub LIKE ?2 ESCAPE '\\' OR p.pubkey LIKE ?2 ESCAPE '\\') " +
                "ORDER BY " +
                "(lower(pr.name) LIKE ?2 ESCAPE '\\' " +
                "OR lower(pr.nip05) LIKE ?2 ESCAPE '\\') DESC, " +
                "(p.sources & ${NostrPeopleSource.CLOSE}) = 0, " +
                "(p.sources & ${NostrPeopleSource.SEARCH}) = p.sources, " +
                "p.score DESC, lower(pr.name) LIMIT ?3",
            arrayOf(contains, prefix, limit.toString()),
        ).use { cursor ->
            return buildList {
                while (cursor.moveToNext()) {
                    val pubKey = cursor.getString(0)
                    val hasProfile = cursor.getStringOrNull("has_profile") != null
                    val nip05 = cursor.getStringOrNull("nip05")
                    add(
                        NostrPerson(
                            pubKey = pubKey,
                            npub = cursor.getString(1),
                            sources = cursor.getInt(2),
                            profile = if (hasProfile) {
                                NostrProfile(
                                    pubKey = pubKey,
                                    name = cursor.getStringOrNull("name"),
                                    picture = cursor.getStringOrNull("picture"),
                                    nip05 = nip05,
                                    isNip05Verified = cursor.getIntOrNull("nip05_verified") == 1,
                                )
                            } else {
                                null
                            },
                            isNip05Unchecked = nip05 != null &&
                                cursor.getIntOrNull("nip05_checked") == 0,
                        ),
                    )
                }
            }
        }
    }

    private companion object {
        const val PUBKEY_HEX_LENGTH = 64

        /** A day and a minute: see [markProfilesFetched]. */
        const val BULK_MISS_AGE_MILLIS = 24 * 60 * 60 * 1000L + 60_000L
    }
}
