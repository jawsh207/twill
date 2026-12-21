package com.android.messaging.twill

import android.content.Context
import androidx.compose.runtime.Immutable
import com.android.messaging.R
import java.util.Locale

/** What a Bitcoin mainnet BOLT-11 invoice asks for. The amount is null when the payer chooses. */
@Immutable
internal data class TwillInvoice(
    /** The invoice, lowercase, without a "lightning:" prefix. */
    val text: String,
    val msats: Long?,
    val memo: String?,
    /** Unix seconds. */
    val expiresAt: Long,
)

/**
 * Lightning invoices in message text, shown as cards in chats and summed up in one line in
 * notifications and previews, the way Struthio does (same parsing and wording).
 */
internal object TwillInvoices {
    private val INVOICE = Regex("""(?<![\p{L}\p{N}])(?i:(?:lightning:)?lnbc[a-z0-9]{50,})""")
    private val HRP = Regex("lnbc(\\d+[munp]?)?")
    private val AMOUNT = Regex("^lnbc(\\d+)?([munp])?1")
    private const val SIGNATURE_WORDS = 104
    private const val TIMESTAMP_WORDS = 7
    private const val DEFAULT_EXPIRY = 3600L
    private const val TAG_DESCRIPTION = 13
    private const val TAG_EXPIRY = 6
    private const val MAX_EXPIRY_WORDS = 8

    /** A field is its tag, two words of length, then the data. */
    private const val FIELD_LENGTH_WORDS = 2
    private const val FIELD_HEADER_WORDS = 1 + FIELD_LENGTH_WORDS
    private const val MSATS_PER_BTC = 100_000_000_000L
    private const val MSATS_PER_SAT = 1_000L
    private const val MILLI = 1_000L
    private const val MICRO = 1_000_000L
    private const val NANO = 1_000_000_000L
    private const val PICO_PER_MSAT = 10L
    private const val MINUTE_SECONDS = 60L
    private const val HOUR_SECONDS = 3_600L
    private const val DAY_SECONDS = 86_400L

    /** Quick check before the (costlier) parsing. */
    fun mayContain(text: String): Boolean = text.contains("lnbc", ignoreCase = true)

    fun invoicesIn(text: String): List<TwillInvoice> = if (!mayContain(text)) {
        emptyList()
    } else {
        INVOICE.findAll(text).mapNotNull { parse(it.value) }.toList()
    }

    /** [text] with each invoice swapped for [with], leaving anything that only looks like one. */
    fun replace(text: String, with: (TwillInvoice) -> String): String = if (!mayContain(text)) {
        text
    } else {
        INVOICE.replace(text) { match -> parse(match.value)?.let(with) ?: match.value }
    }

    /** For one line: notifications, previews ("Lightning invoice for 100 sats"). */
    fun summarize(context: Context, text: String): String = replace(text) { invoice ->
        invoice.msats?.let { context.getString(R.string.twill_invoice_summary, formatSats(it)) }
            ?: context.getString(R.string.twill_invoice_title)
    }

    fun formatSats(msats: Long): String = if (msats % MSATS_PER_SAT == 0L) {
        "%,d sats".format(Locale.US, msats / MSATS_PER_SAT)
    } else {
        "%,.3f sats".format(Locale.US, msats / MSATS_PER_SAT.toDouble())
    }

    /** "2d", "3h", "5m". */
    fun timeLeft(seconds: Long): String = when {
        seconds >= DAY_SECONDS -> "${seconds / DAY_SECONDS}d"
        seconds >= HOUR_SECONDS -> "${seconds / HOUR_SECONDS}h"
        else -> "${maxOf(1, seconds / MINUTE_SECONDS)}m"
    }

    /** Null unless [raw] is a whole mainnet invoice with a valid checksum. */
    fun parse(raw: String): TwillInvoice? {
        val text = raw.trim().lowercase().removePrefix("lightning:")
        val (hrp, words) = InvoiceWords.decode(text) ?: return null
        val msats = if (hrp == "lnbc") null else amountMsats(text)
        val isValid = HRP.matches(hrp) && words.size >= TIMESTAMP_WORDS + SIGNATURE_WORDS &&
            (hrp == "lnbc" || msats != null)
        return if (isValid) readFields(text, msats, words) else null
    }

    /** The tagged fields after the timestamp: a field running past the end voids the invoice. */
    private fun readFields(text: String, msats: Long?, words: IntArray): TwillInvoice? {
        val created = InvoiceWords.number(words, 0, TIMESTAMP_WORDS)
        val end = words.size - SIGNATURE_WORDS
        var memo: String? = null
        var expiry = DEFAULT_EXPIRY
        var at = TIMESTAMP_WORDS
        var isWhole = true
        while (isWhole && at + FIELD_HEADER_WORDS <= end) {
            val tag = words[at]
            val length = InvoiceWords.number(words, at + 1, FIELD_LENGTH_WORDS).toInt()
            val start = at + FIELD_HEADER_WORDS
            isWhole = start + length <= end
            if (isWhole) {
                when (tag) {
                    TAG_DESCRIPTION ->
                        memo = String(InvoiceWords.toBytes(words, start, length), Charsets.UTF_8)

                    TAG_EXPIRY ->
                        if (length <= MAX_EXPIRY_WORDS) {
                            expiry = InvoiceWords.number(words, start, length)
                        }
                }
            }
            at = start + length
        }
        val note = memo?.trim()?.takeIf { it.isNotEmpty() }
        return if (isWhole) TwillInvoice(text, msats, note, created + expiry) else null
    }

    /** The amount in millisatoshis, from the human-readable part (BOLT 11 multipliers). */
    private fun amountMsats(invoice: String): Long? {
        val match = AMOUNT.find(invoice)
        val amount = match?.groupValues?.get(1)?.toLongOrNull()
        return when (match?.groupValues?.get(2)) {
            null -> null
            "" -> amount?.times(MSATS_PER_BTC)
            "m" -> amount?.times(MSATS_PER_BTC / MILLI)
            "u" -> amount?.times(MSATS_PER_BTC / MICRO)
            "n" -> amount?.times(MSATS_PER_BTC / NANO)
            // A pico-bitcoin is a tenth of a millisatoshi: only whole millisatoshis are valid.
            "p" -> amount?.takeIf { it % PICO_PER_MSAT == 0L }?.div(PICO_PER_MSAT)
            else -> null
        }
    }
}

/** An invoice's 5-bit words: Bech32 without the length limit, since invoices are long. */
private object InvoiceWords {
    private const val CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private val GEN = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)
    private const val CHECKSUM_LENGTH = 6
    private const val WORD_BITS = 5
    private const val BYTE_MASK = 0xff
    private const val CHECK_TOP_SHIFT = 25
    private const val CHECK_LOW_MASK = 0x1ffffff

    /** The human-readable part and the data words, or null if the checksum is wrong. */
    fun decode(text: String): Pair<String, IntArray>? {
        val separator = text.lastIndexOf('1')
            .takeIf { it >= 1 && it + CHECKSUM_LENGTH + 1 <= text.length }
            ?: return null
        val hrp = text.substring(0, separator)
        val values = IntArray(text.length - separator - 1) {
            CHARSET.indexOf(text[separator + 1 + it])
        }
        val expanded = IntArray(hrp.length * 2 + 1).also { out ->
            hrp.forEachIndexed { i, c ->
                out[i] = c.code ushr 5
                out[hrp.length + 1 + i] = c.code and 31
            }
        }
        val isValid = values.none { it < 0 } && polymod(expanded + values) == 1
        return if (isValid) hrp to values.copyOf(values.size - CHECKSUM_LENGTH) else null
    }

    /** [count] words from [from] read as one big-endian number. */
    fun number(words: IntArray, from: Int, count: Int): Long {
        var value = 0L
        for (i in from until from + count) value = (value shl WORD_BITS) + words[i]
        return value
    }

    /** [length] words from [start] regrouped into bytes; leftover bits are dropped. */
    fun toBytes(words: IntArray, start: Int, length: Int): ByteArray {
        var accumulator = 0
        var bits = 0
        val out = java.io.ByteArrayOutputStream()
        for (i in start until start + length) {
            accumulator = (accumulator shl WORD_BITS) or words[i]
            bits += WORD_BITS
            if (bits >= Byte.SIZE_BITS) {
                bits -= Byte.SIZE_BITS
                out.write((accumulator ushr bits) and BYTE_MASK)
            }
            accumulator = accumulator and ((1 shl bits) - 1)
        }
        return out.toByteArray()
    }

    private fun polymod(values: IntArray): Int {
        var check = 1
        for (value in values) {
            val top = check ushr CHECK_TOP_SHIFT
            check = ((check and CHECK_LOW_MASK) shl WORD_BITS) xor value
            for (i in GEN.indices) if ((top ushr i) and 1 == 1) check = check xor GEN[i]
        }
        return check
    }
}
