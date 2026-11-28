package dev.bullskanr.domain

import kotlinx.coroutines.CancellationException

/**
 * Runs [block] and returns its result as a [Result], rethrowing [CancellationException] so
 * coroutine cancellation is never swallowed.
 */
inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }
