package com.android.messaging.data.appsettings.repository

import android.content.Context
import com.android.messaging.R
import com.android.messaging.data.appsettings.model.AppBooleanPref
import com.android.messaging.data.appsettings.model.AppSettings
import com.android.messaging.data.debug.DebugFeaturesProvider
import com.android.messaging.di.core.IoDispatcher
import com.android.messaging.util.BuglePrefs
import com.android.messaging.util.PhoneUtils
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

internal interface AppSettingsRepository {
    suspend fun getAppSettings(): AppSettings
    suspend fun isYouTubeLinkPreviewsEnabled(): Boolean
    suspend fun isWebLinkPreviewsEnabled(): Boolean

    /** Whether Twill chats show Nostr custom emoji pictures (NIP-30), which visit their servers. */
    suspend fun isCustomEmojiEnabled(): Boolean
    suspend fun setBooleanPref(pref: AppBooleanPref, enabled: Boolean)
}

internal class AppSettingsRepositoryImpl @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val debugFeaturesProvider: DebugFeaturesProvider,
) : AppSettingsRepository {

    override suspend fun getAppSettings(): AppSettings {
        return withContext(ioDispatcher) {
            val appPrefs = BuglePrefs.getApplicationPrefs()
            val phoneUtils = PhoneUtils.getDefault()
            val resources = context.resources

            AppSettings(
                isDefaultSmsApp = phoneUtils.isDefaultSmsApp,
                defaultSmsAppLabel = phoneUtils.defaultSmsAppLabel,
                sendSoundEnabled = appPrefs.getBoolean(
                    context.getString(R.string.send_sound_pref_key),
                    resources.getBoolean(R.bool.send_sound_pref_default),
                ),
                inConversationSoundEnabled = appPrefs.getBoolean(
                    context.getString(R.string.in_conversation_sound_pref_key),
                    resources.getBoolean(R.bool.in_conversation_sound_pref_default),
                ),
                youTubeLinkPreviewsEnabled = readYouTubeLinkPreviewsEnabled(),
                isDebugEnabled = debugFeaturesProvider.isEnabled(),
                dumpSmsEnabled = appPrefs.getBoolean(
                    context.getString(R.string.dump_sms_pref_key),
                    resources.getBoolean(R.bool.dump_sms_pref_default),
                ),
                dumpMmsEnabled = appPrefs.getBoolean(
                    context.getString(R.string.dump_mms_pref_key),
                    resources.getBoolean(R.bool.dump_mms_pref_default),
                ),
                webLinkPreviewsEnabled = readWebLinkPreviewsEnabled(),
                sendDelayEnabled = appPrefs.getBoolean(
                    context.getString(R.string.send_delay_pref_key),
                    resources.getBoolean(R.bool.send_delay_pref_default),
                ),
                unreadOnTopEnabled = appPrefs.getBoolean(
                    context.getString(R.string.unread_on_top_pref_key),
                    resources.getBoolean(R.bool.unread_on_top_pref_default),
                ),
                longSmsAsMmsEnabled = appPrefs.getBoolean(
                    context.getString(R.string.long_sms_as_mms_pref_key),
                    resources.getBoolean(R.bool.long_sms_as_mms_pref_default),
                ),
                customEmojiEnabled = readCustomEmojiEnabled(),
            )
        }
    }

    override suspend fun isYouTubeLinkPreviewsEnabled(): Boolean {
        return withContext(ioDispatcher) {
            readYouTubeLinkPreviewsEnabled()
        }
    }

    override suspend fun isWebLinkPreviewsEnabled(): Boolean {
        return withContext(ioDispatcher) {
            readWebLinkPreviewsEnabled()
        }
    }

    override suspend fun isCustomEmojiEnabled(): Boolean {
        return withContext(ioDispatcher) {
            readCustomEmojiEnabled()
        }
    }

    override suspend fun setBooleanPref(
        pref: AppBooleanPref,
        enabled: Boolean,
    ) {
        withContext(ioDispatcher) {
            BuglePrefs.getApplicationPrefs().putBoolean(
                context.getString(pref.keyResId),
                enabled,
            )
        }
    }

    private fun readYouTubeLinkPreviewsEnabled(): Boolean {
        return BuglePrefs.getApplicationPrefs().getBoolean(
            context.getString(R.string.youtube_link_previews_pref_key),
            context.resources.getBoolean(R.bool.youtube_link_previews_pref_default),
        )
    }

    private fun readWebLinkPreviewsEnabled(): Boolean {
        return BuglePrefs.getApplicationPrefs().getBoolean(
            context.getString(R.string.web_link_previews_pref_key),
            context.resources.getBoolean(R.bool.web_link_previews_pref_default),
        )
    }

    private fun readCustomEmojiEnabled(): Boolean {
        return BuglePrefs.getApplicationPrefs().getBoolean(
            context.getString(R.string.custom_emoji_pref_key),
            context.resources.getBoolean(R.bool.custom_emoji_pref_default),
        )
    }
}
