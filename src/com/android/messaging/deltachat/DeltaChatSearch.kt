package com.android.messaging.deltachat

import com.android.messaging.twill.TwillMessageHit
import com.android.messaging.twill.TwillSearchHit
import com.android.messaging.twill.catchingFailures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Message search for [DeltaChatProtocol], done by the core (`search_messages`). */
internal class DeltaChatSearch(
    private val rpc: DeltaChatRpc,
    /** The profile to search; throws when there is none, which counts as no hits. */
    private val account: () -> Int,
) {
    /** [query]'s hits in [chatId], newest first, each with how far back it is. */
    suspend fun inChat(chatId: String, query: String): List<TwillSearchHit> =
        withContext(Dispatchers.IO) {
            catchingFailures {
                val account = account()
                val chat = chatId.toInt()
                val found = rpc.callArray("search_messages", account, query, chat).ints().toSet()
                if (found.isEmpty()) return@withContext emptyList()
                val ids = rpc.callArray("get_message_ids", account, chat, false, false).ints()
                ids.withIndex()
                    .filter { it.value in found }
                    .asReversed()
                    .map { TwillSearchHit(it.value.toString(), ids.size - it.index) }
            }.getOrElse {
                emptyList()
            }
        }

    /** The core's search across all chats: newest first, at most [MAX_GLOBAL_HITS]. */
    suspend fun everywhere(query: String): List<TwillMessageHit> =
        withContext(Dispatchers.IO) {
            catchingFailures {
                val account = account()
                val ids = rpc.callArray("search_messages", account, query, null).ints()
                if (ids.isEmpty()) return@withContext emptyList()
                // Across all chats the core returns the newest first.
                val newest = ids.take(MAX_GLOBAL_HITS)
                val loaded = rpc.callObject("get_messages", account, newest)
                newest.mapNotNull { msgId ->
                    loaded.optJSONObject(msgId.toString())
                        ?.takeIf { it.optString("kind").equals("message", ignoreCase = true) }
                        ?.takeIf { !it.optBoolean("isInfo") }
                        ?.let { message ->
                            TwillMessageHit(
                                chatId = message.optInt("chatId").toString(),
                                messageId = msgId.toString(),
                                text = message.optString("text"),
                                timeMillis = message.optLong("timestamp") * 1000,
                                isOutgoing = message.optInt("fromId") == DC_CONTACT_ID_SELF,
                            )
                        }
                }.sortedByDescending { it.timeMillis }
            }.getOrElse {
                emptyList()
            }
        }

    private companion object {
        const val DC_CONTACT_ID_SELF = 1
        const val MAX_GLOBAL_HITS = 100
    }
}
