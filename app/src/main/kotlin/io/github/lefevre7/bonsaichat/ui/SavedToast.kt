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
 *  - a box that holds no number yet ("", "-"): [cancel] with its name, since nothing new was
 *    saved; another setting's toast still waiting stays.
 * A change made while another's toast still waits names both, so none goes unannounced:
 * "Temperature (thinking off) and Top-p (thinking off) saved" (owner, 2026-12-31). A new toast
 * replaces the one showing, so quick changes don't queue up a line of toasts.
 */
class SavedToast(private val c: Context, private val scope: CoroutineScope) {
  private var pending: Job? = null
  /** Settings changed in boxes whose toast is still waiting for typing to pause, in order. */
  private val waiting = LinkedHashSet<String>()
  private var shown: Toast? = null

  fun now(name: String, text: String = "$name saved") {
    val others = waiting.filter { it != name }
    stopPending()
    show(when {
      others.isEmpty() -> text
      text == "$name saved" -> "${names(others + name)} saved"
      else -> "${names(others)} saved. $text"  // a Reset's own words
    })
  }

  fun afterTyping(name: String) {
    pending?.cancel()
    waiting -= name
    waiting += name
    pending = scope.launch {
      delay(TYPING_PAUSE_MS)
      showWaiting()
    }
  }

  /** [name]'s box holds no number yet: its toast still waiting doesn't show; others' still do. */
  fun cancel(name: String) {
    waiting -= name
    if (waiting.isEmpty()) stopPending()
  }

  private fun stopPending() {
    pending?.cancel()
    pending = null
    waiting.clear()
  }

  private fun showWaiting() {
    val text = "${names(waiting.toList())} saved"
    stopPending()
    show(text)
  }

  /** The screen is closing: a toast still waiting for typing to pause shows now. */
  fun flush() {
    if (waiting.isNotEmpty()) showWaiting()  // the screen's coroutines may be cancelled already
  }

  private fun show(text: String) {
    shown?.cancel()
    shown = Toast.makeText(c, text, Toast.LENGTH_SHORT).also { it.show() }
  }

  companion object {
    const val TYPING_PAUSE_MS = 1000L

    /** "A", "A and B", "A, B and C". */
    internal fun names(list: List<String>): String =
      if (list.size <= 1) list.joinToString() else list.dropLast(1).joinToString(", ") + " and " + list.last()
  }
}

@Composable
fun rememberSavedToast(): SavedToast {
  val c = LocalContext.current
  val scope = rememberCoroutineScope()
  return remember { SavedToast(c, scope) }
}
