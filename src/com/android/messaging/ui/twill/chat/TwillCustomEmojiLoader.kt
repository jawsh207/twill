package com.android.messaging.ui.twill.chat

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.em

/**
 * Loads custom emoji pictures for a chat. A chat has one only while "Custom emoji pictures" is
 * on in Settings > Privacy (off by default), since each picture comes from a server the sender
 * chose, which learns the reader's address and when they read.
 */
internal class TwillCustomEmojiLoader(
    private val loadPicture: suspend (String) -> Bitmap?,
) {
    /** The picture at [url], or null if it didn't load. */
    suspend fun load(url: String): Bitmap? = loadPicture(url)
}

/** The chat's [TwillCustomEmojiLoader], or null when custom emoji show their names. */
internal val LocalTwillCustomEmoji = staticCompositionLocalOf<TwillCustomEmojiLoader?> { null }

/** A custom emoji's `:name:` in text (NIP-30: letters, digits, hyphens, underscores). */
private val CUSTOM_EMOJI_IN_TEXT = Regex(":([A-Za-z0-9_-]+):")

/** How tall a custom emoji is beside text: a little over the letters, as emoji are. */
private const val EMOJI_SIZE_EM = 1.25f

/**
 * The pictures of [pictures] (name to address) that loaded, by name; empty while they load
 * and when they're turned off, so the names show instead.
 */
@Composable
internal fun rememberCustomEmojiPictures(pictures: Map<String, String>): Map<String, ImageBitmap> {
    val loader = LocalTwillCustomEmoji.current
    val loaded by produceState(emptyMap<String, ImageBitmap>(), loader, pictures) {
        value = if (loader == null) {
            emptyMap()
        } else {
            pictures.mapNotNull { (name, url) ->
                loader.load(url)?.let { name to it.asImageBitmap() }
            }.toMap()
        }
    }
    return loaded
}

/**
 * [text] with each custom emoji in [pictures] (name to address) drawn as its picture, once it
 * has loaded; the `:name:` stays as what's read out and copied. Plain text otherwise.
 */
@Composable
internal fun TextWithCustomEmoji(
    text: AnnotatedString,
    pictures: Map<String, String>,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    val loaded = rememberCustomEmojiPictures(pictures)
    if (loaded.isEmpty()) {
        Text(text = text, modifier = modifier, style = style)
        return
    }
    val withPictures = remember(text, loaded) { withEmojiSlots(text, loaded.keys) }
    val inlineContent = remember(loaded) {
        loaded.mapValues { (name, picture) ->
            InlineTextContent(
                Placeholder(
                    width = EMOJI_SIZE_EM.em,
                    height = EMOJI_SIZE_EM.em,
                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
                ),
            ) { CustomEmojiImage(picture, name, Modifier.fillMaxSize()) }
        }
    }
    Text(text = withPictures, modifier = modifier, style = style, inlineContent = inlineContent)
}

/** A custom emoji's picture, described by its name for screen readers. */
@Composable
internal fun CustomEmojiImage(picture: ImageBitmap, name: String, modifier: Modifier = Modifier) {
    Image(
        bitmap = picture,
        contentDescription = name,
        contentScale = ContentScale.Fit,
        modifier = modifier,
    )
}

/** [text] with a picture slot, keyed by name, in place of each `:name:` in [names]. */
private fun withEmojiSlots(text: AnnotatedString, names: Set<String>) = buildAnnotatedString {
    var copied = 0
    CUSTOM_EMOJI_IN_TEXT.findAll(text).filter { it.groupValues[1] in names }.forEach { match ->
        append(text.subSequence(copied, match.range.first))
        appendInlineContent(match.groupValues[1], match.value)
        copied = match.range.last + 1
    }
    append(text.subSequence(copied, text.length))
}
