package com.example.utils

import android.database.sqlite.SQLiteException
import java.io.IOException
import kotlinx.coroutines.CancellationException

sealed interface AppResult<out T> {
  data class Success<T>(val data: T) : AppResult<T>

  data class Error(val error: AppError) : AppResult<Nothing>
}

inline fun <T, R> AppResult<T>.map(transform: (T) -> R): AppResult<R> =
  when (this) {
    is AppResult.Success -> AppResult.Success(transform(data))
    is AppResult.Error -> this
  }

suspend inline fun <T> safeCall(
  crossinline mapper: (Throwable) -> AppError = ::defaultThrowableToAppError,
  crossinline block: suspend () -> T,
): AppResult<T> {
  return try {
    AppResult.Success(block())
  } catch (ce: CancellationException) {
    throw ce
  } catch (t: Throwable) {
    AppResult.Error(mapper(t))
  }
}

fun defaultThrowableToAppError(throwable: Throwable): AppError {
  val msg = throwable.localizedMessage?.takeIf { it.isNotBlank() } ?: "An unexpected error occurred."
  return when (throwable) {
    is SecurityException -> AppError.MediaAccess("Permission to access this video expired.", throwable)
    is SQLiteException -> AppError.Database("Local database operation failed: $msg", throwable)
    is IOException -> AppError.Network("I/O or network failure: $msg", throwable)
    is IllegalArgumentException -> AppError.Validation(msg, throwable)
    else -> AppError.Unexpected(msg, throwable)
  }
}
