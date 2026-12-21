package com.android.messaging.twill

import kotlinx.coroutines.CancellationException

/**
 * Runs [block] and returns its value, or what went wrong. For work whose failure is expected
 * and handled, such as a relay, another app or Delta Chat's core not answering.
 *
 * Unlike [runCatching], cancellation is passed on, so a coroutine that was stopped really stops,
 * and an [Error] such as running out of memory isn't caught. The one place in Twill that catches
 * every [Exception], so each caller says what to do about a failure rather than which ones.
 */
@Suppress("TooGenericExceptionCaught")
internal inline fun <T> catchingFailures(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (exception: CancellationException) {
    throw exception
} catch (exception: Exception) {
    Result.failure(exception)
}
