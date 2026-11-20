package com.example.utils

import androidx.annotation.StringRes
import com.example.R

sealed class AppError(
  open val message: String,
  @param:StringRes open val messageResId: Int = R.string.error_generic,
  open val cause: Throwable? = null,
  open val isRetryable: Boolean = false,
) {
  data class Playback(
    override val message: String,
    val errorCode: Int? = null,
    override val cause: Throwable? = null,
    override val isRetryable: Boolean = true,
  ) : AppError(message, R.string.error_playback_source, cause, isRetryable)

  data class MediaAccess(
    override val message: String,
    override val cause: Throwable? = null,
    override val isRetryable: Boolean = false,
  ) : AppError(message, R.string.error_playback_source, cause, isRetryable)

  data class Database(
    override val message: String,
    override val cause: Throwable? = null,
    override val isRetryable: Boolean = true,
  ) : AppError(message, R.string.error_database, cause, isRetryable)

  data class Network(
    override val message: String,
    override val cause: Throwable? = null,
    override val isRetryable: Boolean = true,
  ) : AppError(message, R.string.error_network_stream, cause, isRetryable)

  data class Validation(
    override val message: String,
    override val cause: Throwable? = null,
  ) : AppError(message, R.string.error_generic, cause, isRetryable = false)

  data class Unexpected(
    override val message: String,
    override val cause: Throwable? = null,
  ) : AppError(message, R.string.error_generic, cause, isRetryable = false)
}
