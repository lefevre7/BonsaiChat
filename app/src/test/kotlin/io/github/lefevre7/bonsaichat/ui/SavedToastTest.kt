package io.github.lefevre7.bonsaichat.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.testutil.TestData
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowToast

/** "<setting> saved" toasts: one per finished change (owner's answers 8A, 9B). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class SavedToastTest {
  private val scope = TestScope(StandardTestDispatcher())
  private val toast = SavedToast(TestData.app, scope)

  private fun pass(ms: Long) {
    scope.advanceTimeBy(ms)
    scope.runCurrent()
  }

  @Test
  fun `a button or switch says it at once, and a new toast replaces the last`() {
    toast.now("Speed or memory")
    assertEquals("Speed or memory saved", ShadowToast.getTextOfLatestToast())
    toast.now("Sampling (thinking on)", "Sampling (thinking on) is back to PrismML's values")
    assertEquals("Sampling (thinking on) is back to PrismML's values", ShadowToast.getTextOfLatestToast())
    assertEquals(2, ShadowToast.shownToastCount())
  }

  @Test
  fun `typing says it once, after a pause`() {
    repeat(5) {
      toast.afterTyping("System prompt")
      pass(SavedToast.TYPING_PAUSE_MS / 2)  // still typing
    }
    assertEquals(0, ShadowToast.shownToastCount())
    pass(SavedToast.TYPING_PAUSE_MS)
    assertEquals(1, ShadowToast.shownToastCount())
    assertEquals("System prompt saved", ShadowToast.getTextOfLatestToast())
  }

  @Test
  fun `cancel drops a waiting toast`() {
    toast.afterTyping("Top-k (thinking off)")
    toast.cancel("Top-k (thinking off)")
    pass(2 * SavedToast.TYPING_PAUSE_MS)
    assertEquals(0, ShadowToast.shownToastCount())
    toast.now("Read pictures")
    assertEquals("Read pictures saved", ShadowToast.getTextOfLatestToast())
  }

  @Test
  fun `a change made while another's toast waits names both, once`() {
    // Review 2: typing in Temperature, then Top-p within a second, announced only Top-p (owner: name both).
    toast.afterTyping("Temperature (thinking off)")
    pass(300)
    toast.afterTyping("Top-p (thinking off)")
    pass(300)
    toast.afterTyping("Temperature (thinking off)")  // back to the first box: still one name each, in order of the last change
    pass(2 * SavedToast.TYPING_PAUSE_MS)
    assertEquals(1, ShadowToast.shownToastCount())
    assertEquals("Top-p (thinking off) and Temperature (thinking off) saved", ShadowToast.getTextOfLatestToast())
  }

  @Test
  fun `a button pressed while a typed change waits names both at once`() {
    toast.afterTyping("Top-k (thinking off)")
    toast.now("Read pictures")
    assertEquals("Top-k (thinking off) and Read pictures saved", ShadowToast.getTextOfLatestToast())
    pass(2 * SavedToast.TYPING_PAUSE_MS)
    assertEquals(1, ShadowToast.shownToastCount())  // the waiting one isn't said again
    toast.afterTyping("Min-p (thinking on)")
    toast.now("Sampling (thinking on)", "Sampling (thinking on) is back to PrismML's values")
    assertEquals("Min-p (thinking on) saved. Sampling (thinking on) is back to PrismML's values", ShadowToast.getTextOfLatestToast())
    toast.afterTyping("Top-k (thinking off)")
    toast.now("Top-k (thinking off)")  // the same setting: named once
    assertEquals("Top-k (thinking off) saved", ShadowToast.getTextOfLatestToast())
  }

  @Test
  fun `names read like a sentence`() {
    assertEquals("", SavedToast.names(emptyList()))
    assertEquals("A", SavedToast.names(listOf("A")))
    assertEquals("A and B", SavedToast.names(listOf("A", "B")))
    assertEquals("A, B and C", SavedToast.names(listOf("A", "B", "C")))
  }

  @Test
  fun `cancel for another box keeps the waiting toast`() {
    // Typed a number in Top-k, then cleared Top-p before the pause: Top-k was saved, so it still says so.
    toast.afterTyping("Top-k (thinking off)")
    toast.cancel("Top-p (thinking off)")
    pass(2 * SavedToast.TYPING_PAUSE_MS)
    assertEquals(1, ShadowToast.shownToastCount())
    assertEquals("Top-k (thinking off) saved", ShadowToast.getTextOfLatestToast())
  }

  @Test
  fun `leaving the screen says a waiting toast at once, and only then`() {
    toast.flush()
    assertEquals(0, ShadowToast.shownToastCount())
    toast.afterTyping("Wi-Fi computer address")
    toast.flush()
    assertEquals("Wi-Fi computer address saved", ShadowToast.getTextOfLatestToast())
    pass(2 * SavedToast.TYPING_PAUSE_MS)
    assertEquals(1, ShadowToast.shownToastCount())  // not twice
  }
}
