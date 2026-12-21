package com.android.messaging.nostr.core

/**
 * NIP-30 custom emoji: a `:name:` in a message or reaction stands for a picture that the same
 * event names in an `["emoji", name, url]` tag. Pure protocol, no Android; whether the picture
 * is ever loaded is up to the screen (it's off unless the user turns it on).
 */
internal object CustomEmoji {
    /** NIP-30: names are letters, digits, hyphens and underscores. */
    private val NAME = Regex("[A-Za-z0-9_-]+")

    /** A name between colons, as it appears in text. */
    private val IN_TEXT = Regex(":([A-Za-z0-9_-]+):")

    /** A message can't make Twill keep more than this many pictures' addresses. */
    private const val MAX_PER_EVENT = 50

    /** Whether [text] is one custom emoji's `:name:` and nothing else. */
    fun isOne(text: String): Boolean = text.length > 2 && text.startsWith(':') &&
        text.endsWith(':') && NAME.matches(text.substring(1, text.length - 1))

    /**
     * The pictures [tags] define, by name. Only `https` addresses count, so a picture never
     * goes over a connection anyone on the way can read or change; the first tag for a name wins.
     */
    fun fromTags(tags: Tags): Map<String, String> = tags.asSequence()
        .filter { it.firstOrNull() == "emoji" }
        .mapNotNull { tag -> picture(name = tag.getOrNull(1), url = tag.getOrNull(2)?.trim()) }
        .distinctBy { (name, _) -> name }
        .take(MAX_PER_EVENT)
        .toMap()

    /** Of [pictures], the ones [text] uses. */
    fun usedIn(text: String, pictures: Map<String, String>): Map<String, String> {
        if (pictures.isEmpty()) return emptyMap()
        val names = IN_TEXT.findAll(text).map { it.groupValues[1] }.toSet()
        return pictures.filterKeys { it in names }
    }

    /** The tag that defines [name] as the picture at [url]. */
    fun tag(name: String, url: String): List<String> = listOf("emoji", name, url)

    /**
     * [pictures] as one line per name ("name url") for the database, or null when there are
     * none. Neither part can hold a space or a line break: names are checked and addresses
     * are trimmed `https` URLs.
     */
    fun encode(pictures: Map<String, String>): String? =
        pictures.takeIf { it.isNotEmpty() }
            ?.entries?.joinToString("\n") { (name, url) -> "$name $url" }

    /** What [encode] wrote; anything that doesn't read back is left out. */
    fun decode(text: String?): Map<String, String> {
        if (text.isNullOrEmpty()) return emptyMap()
        return text.lineSequence()
            .mapNotNull { line ->
                val name = line.substringBefore(' ')
                val url = line.substringAfter(' ', missingDelimiterValue = "")
                (name to url).takeIf { NAME.matches(name) && isHttps(url) }
            }
            .toMap()
    }

    /** [name] and [url] as a picture, if both are well formed. */
    private fun picture(name: String?, url: String?): Pair<String, String>? =
        url?.takeIf(::isHttps)?.let { picture -> name?.takeIf { NAME.matches(it) }?.to(picture) }

    private fun isHttps(url: String) = url.startsWith("https://", ignoreCase = true) &&
        url.length > "https://".length && url.none { it.isWhitespace() }
}
