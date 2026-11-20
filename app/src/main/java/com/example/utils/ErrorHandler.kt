package com.example.utils

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

data class ErrorEvent(
  val id: Long = System.nanoTime(),
  val error: AppError,
  val actionLabel: String? = null,
  val onRetry: (() -> Unit)? = null,
)

@Singleton
class ErrorHandler @Inject constructor() {

  private val _errors = MutableSharedFlow<ErrorEvent>(extraBufferCapacity = 16)
  val errors: SharedFlow<ErrorEvent> = _errors.asSharedFlow()

  fun report(
    error: AppError,
    actionLabel: String? = if (error.isRetryable) "Retry" else null,
    onRetry: (() -> Unit)? = null,
  ) {
    _errors.tryEmit(
      ErrorEvent(
        error = error,
        actionLabel = if (onRetry != null) actionLabel ?: "Retry" else null,
        onRetry = onRetry,
      )
    )
  }

  fun reportThrowable(
    throwable: Throwable,
    fallbackMessage: String? = null,
    onRetry: (() -> Unit)? = null,
  ) {
    val mapped = defaultThrowableToAppError(throwable)
    val finalError =
      if (fallbackMessage != null && mapped is AppError.Unexpected) {
        mapped.copy(message = fallbackMessage)
      } else {
        mapped
      }
    report(finalError, onRetry = onRetry)
  }
}
