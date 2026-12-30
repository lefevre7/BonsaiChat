package io.github.lefevre7.bonsaichat.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * "<setting> saved" toasts (owner's answers 8A, 9B, 2026-12-30): one per finished change.
 *  - a button, switch, Reset or a slider let go: [now];
 *  - a text box: [afterTyping], once typing pauses for [TYPING_PAUSE_MS] (not one per key);
 *  - a box that holds no number yet ("0.", "-"): [cancel], since nothing new was saved.
 * A new toast replaces the one showing, so quick changes don't queue up a line of toasts.
 */
class SavedToast(private val c: Context, private val scope: CoroutineScope) {
  private var pending: Job? = null
  private var pendingText = ""
  private var shown: Toast? = null

  fun now(name: String, text: String = "$name saved") {
    cancel()
    show(text)
  }

  fun afterTyping(name: String) {
    cancel()
    pendingText = "$name saved"
    pending = scope.launch {
      delay(TYPING_PAUSE_MS)
      pending = null
      show(pendingText)
    }
  }

  fun cancel() {
    pending?.cancel()
    pending = null
  }

  /** The screen is closing: a toast still waiting for typing to pause shows now. */
  fun flush() {
    if (pending != null) {  // the screen's coroutines may be cancelled already: only the job's presence counts
      cancel()
      show(pendingText)
    }
  }

  private fun show(text: String) {
    shown?.cancel()
    shown = Toast.makeText(c, text, Toast.LENGTH_SHORT).also { it.show() }
  }

  companion object {
    const val TYPING_PAUSE_MS = 1000L
  }
}

@Composable
fun rememberSavedToast(): SavedToast {
  val c = LocalContext.current
  val scope = rememberCoroutineScope()
  return remember { SavedToast(c, scope) }
}
