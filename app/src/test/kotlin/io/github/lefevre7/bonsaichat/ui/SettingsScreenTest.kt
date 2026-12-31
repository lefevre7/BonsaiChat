package io.github.lefevre7.bonsaichat.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.data.KvChoice
import io.github.lefevre7.bonsaichat.data.SpeedMode
import io.github.lefevre7.bonsaichat.engine.ChatFormat
import io.github.lefevre7.bonsaichat.engine.SamplerSettings
import io.github.lefevre7.bonsaichat.testutil.TestData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowToast

/**
 * Settings (a lazy list since 0.3.1: only the part on screen is built, so tests scroll to an item
 * before using it; the storage and phone numbers arrive from a background thread).
 */
@RunWith(AndroidJUnit4::class)
class SettingsScreenTest {
  @get:Rule
  val compose = createComposeRule()
  private val app = TestData.app
  private var backs = 0

  private fun show() = compose.setContent { SettingsScreen(app) { backs++ } }

  /** Scrolls the list until a node matching [m] is built and on screen. */
  private fun scrollTo(m: SemanticsMatcher): SemanticsNodeInteraction {
    compose.onNode(hasScrollToNodeAction()).performScrollToNode(m)
    return compose.onNode(m)
  }

  private fun scrollTo(text: String, substring: Boolean = false) = scrollTo(hasText(text, substring = substring))

  /** Waits for the storage and phone numbers (read off the main thread) to replace the "…". */
  private fun waitForNumbers() {
    scrollTo("Chat memory files:", substring = true)
    compose.waitUntil(5_000) { compose.onAllNodes(hasText("MB in all.", substring = true)).fetchSemanticsNodes().isNotEmpty() }
  }

  private fun box(name: String) = scrollTo(hasTestTag("number $name"))

  @Test
  fun `Delete chat asks first, then deletes the whole chat`() {
    val id = TestData.chat(app.db, "Trip plans", messages = arrayOf("user" to "Hi"))
    app.db.memory.state(id).writeBytes(ByteArray(2_000_000))  // a 2 MB memory file
    show()
    waitForNumbers()
    scrollTo("Trip plans: 2 MB").assertIsDisplayed()
    scrollTo("Delete chat").performClick()
    compose.onNodeWithText("Delete this chat?").assertIsDisplayed()
    compose.onNodeWithText("Cancel").performClick()
    assertNotNull(app.db.chat(id))
    scrollTo("Delete chat").performClick()
    compose.onNodeWithText("Delete").performClick()
    assertNull(app.db.chat(id))
    assertFalse(app.db.memory.state(id).exists())
    compose.waitUntil(5_000) { compose.onAllNodes(hasText("Trip plans: 2 MB")).fetchSemanticsNodes().isEmpty() }
  }

  @Test
  fun `no button says Delete memory any more, and storage counts the kept memory too`() {
    val id = TestData.chat(app.db, "Trip plans")
    app.db.memory.state(id).writeBytes(ByteArray(1_000_000))
    app.db.memory.prev(id).writeBytes(ByteArray(1_000_000))  // the memory from before its last question (0.3.1)
    show()
    waitForNumbers()
    compose.onNodeWithText("Delete memory", substring = true).assertDoesNotExist()
    compose.onNodeWithText("Chat memory files: 2 MB in all", substring = true).assertExists()
    scrollTo("Trip plans: 2 MB").assertIsDisplayed()
  }

  @Test
  fun `the numbers come from a background read, with a placeholder until then`() {
    val id = TestData.chat(app.db, "Trip plans")
    app.db.memory.state(id).writeBytes(ByteArray(3_000_000))
    val f = settingsFacts(app)
    assertEquals(listOf(id to 3_000_000L), f.chats.map { it.first.id to it.second })
    assertEquals(3_000_000L, f.memoryBytes)
    assertTrue(f.cores in 1..8)
    show()
    waitForNumbers()
    scrollTo("fast CPU cores used", substring = true).assertIsDisplayed()
  }

  @Test
  fun `the first frame's time goes to logcat`() {
    show()
    compose.waitForIdle()
    assertTrue(ShadowLog.getLogsForTag("BonsaiChat").any { it.msg.startsWith("Settings: first frame after ") })
  }

  @Test
  fun `speed, cache and picture choices are saved, each saying so`() {
    show()
    scrollTo("Less memory").performClick()
    assertEquals("Speed or memory saved", ShadowToast.getTextOfLatestToast())
    scrollTo("8-bit").performClick()
    assertEquals("KV cache for new chats saved", ShadowToast.getTextOfLatestToast())
    scrollTo("1,024 (fine detail, about 4× slower)").performClick()
    assertEquals("Picture detail saved", ShadowToast.getTextOfLatestToast())
    val s = app.settings.state.value
    assertEquals(SpeedMode.LESS_MEMORY, s.speedMode)
    assertEquals(KvChoice.Q8, s.kv)
    assertEquals(1024, s.imageTokens)
  }

  @Test
  fun `the system prompt and sampler numbers can be typed`() {
    show()
    scrollTo(hasTestTag("system prompt")).assertTextEquals(ChatFormat.DEFAULT_SYSTEM).performTextReplacement("Answer in French.")
    assertEquals("Answer in French.", app.settings.state.value.systemPrompt)
    box("Temperature (thinking off)").performTextReplacement("0.3")
    assertEquals(0.3f, app.settings.state.value.plain.temperature)
    box("Top-p (thinking off)").performTextReplacement("5")  // above 1: kept at 1
    assertEquals(1f, app.settings.state.value.plain.topP)
  }

  @Test
  fun `typing says saved once, after the typing pauses`() {
    show()
    val box = box("Temperature (thinking off)")
    box.performTextClearance()
    box.performTextInput("0")
    box.performTextInput(".")
    box.performTextInput("3")
    assertEquals(0, ShadowToast.shownToastCount())  // not one per key
    compose.mainClock.advanceTimeBy(SavedToast.TYPING_PAUSE_MS + 100)
    assertEquals(1, ShadowToast.shownToastCount())
    assertEquals("Temperature (thinking off) saved", ShadowToast.getTextOfLatestToast())
  }

  @Test
  fun `a box that holds no number yet saves nothing and says nothing`() {
    show()
    val box = box("Temperature (thinking on)")
    box.performTextReplacement("1.2")
    box.performTextReplacement("-")  // not a number: the pending toast is dropped, 1.2 stays saved
    compose.mainClock.advanceTimeBy(SavedToast.TYPING_PAUSE_MS + 100)
    assertEquals(0, ShadowToast.shownToastCount())
    assertEquals(1.2f, app.settings.state.value.thinking.temperature)
  }

  @Test
  fun `the system prompt says saved after typing, and leaving at once still says it`() {
    var shown by mutableStateOf(true)
    compose.setContent { if (shown) SettingsScreen(app) { backs++ } }
    scrollTo(hasTestTag("system prompt")).performTextReplacement("Be brief.")
    assertEquals(0, ShadowToast.shownToastCount())
    shown = false  // Back before the pause
    compose.waitForIdle()
    assertEquals("System prompt saved", ShadowToast.getTextOfLatestToast())
  }

  @Test
  fun `a slider says saved when let go`() {
    show()
    scrollTo("Longest answer, thinking off", substring = true)
    compose.onAllNodes(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(4096f, 256f..8192f)))
      .onFirst().performSemanticsAction(SemanticsActions.SetProgress) { it(2048f) }
    assertEquals(2048, app.settings.state.value.maxAnswerTokens)
    assertEquals("Longest answer (thinking off) saved", ShadowToast.getTextOfLatestToast())
  }

  @Test
  fun `Reset puts back PrismML's values and says so`() {
    app.settings.update { it.copy(plain = it.plain.copy(temperature = 1.9f, topK = 3)) }
    show()
    scrollTo(hasText("Reset to PrismML's values"))
    compose.onAllNodesWithText("Reset to PrismML's values").onFirst().performClick()
    assertEquals(SamplerSettings.PRISM_PLAIN, app.settings.state.value.plain)
    assertEquals("Sampling (thinking off) is back to PrismML's values", ShadowToast.getTextOfLatestToast())
  }

  @Test
  fun `Reset shows PrismML's value in a box that still has focus`() {
    // 0.3.1 kept showing the typed number until the box lost focus (the 0.4.0 live test).
    show()
    val box = box("Temperature (thinking off)")
    box.performTextReplacement("1.5")
    assertEquals(1.5f, app.settings.state.value.plain.temperature)
    scrollTo(hasText("Reset to PrismML's values"))
    compose.onAllNodesWithText("Reset to PrismML's values").onFirst().performClick()
    box("Temperature (thinking off)").assertTextEquals(numberText(SamplerSettings.PRISM_PLAIN.temperature, false))
  }

  @Test
  fun `a box keeps what's typed while it's typed`() {
    show()
    box("Temperature (thinking off)").performTextReplacement("0.")
    box("Temperature (thinking off)").assertTextEquals("0.")  // not "0.00"
    box("Top-p (thinking off)").performTextReplacement("5")
    box("Top-p (thinking off)").assertTextEquals("5")  // saved as 1, the most it can be
    assertEquals(1f, app.settings.state.value.plain.topP)
  }

  @Test
  fun `picture reading can be turned off`() {
    show()
    scrollTo(isToggleable()).assertIsOn().performClick()  // the screen's only switch
    assertFalse(app.settings.state.value.imageReader)
    compose.onNode(isToggleable()).assertIsOff()
    assertEquals("Read pictures saved", ShadowToast.getTextOfLatestToast())
  }

  @Test
  fun `About shows the version and opens the licenses`() {
    var licenses = 0
    compose.setContent { SettingsScreen(app, openLicenses = { licenses++ }) { backs++ } }
    scrollTo("Bonsai Chat ${appVersion(app)}, free and open source under the Apache License 2.0", substring = true).assertIsDisplayed()
    scrollTo("Open-source licenses").performClick()
    assertEquals(1, licenses)
  }

  @Test
  fun `this phone's numbers and Back`() {
    show()
    waitForNumbers()
    scrollTo("fast CPU cores used", substring = true).assertIsDisplayed()
    scrollTo("The GPU (Vulkan) is off", substring = true).assertExists()
    compose.onNodeWithContentDescription("Back").performClick()
    assertEquals(1, backs)
  }

  @Test
  fun `a number box keeps what is typed, key by key`() {
    // 0.2.0 and before: typing 0 . 3 showed 000, 0.00, 0.30 as the box rewrote itself (seen on the emulator).
    show()
    val box = box("Temperature (thinking off)")
    box.assertTextEquals("0.70").performTextClearance()
    box.performTextInput("0")
    box.performTextInput(".")
    box.performTextInput("3")
    box.assertTextEquals("0.3")
    assertEquals(0.3f, app.settings.state.value.plain.temperature)
  }

  @Test
  fun `numbers show with a dot and take a dot or a comma, in any language`() {
    val was = java.util.Locale.getDefault()
    try {
      java.util.Locale.setDefault(java.util.Locale.GERMANY)
      assertEquals("0.70", numberText(0.7f, whole = false))
      assertEquals("20", numberText(20f, whole = true))
      assertEquals(0.4f, parseNumber("0,4"))
      assertEquals(0.4f, parseNumber(" 0.4 "))
      assertNull(parseNumber(""))
      assertNull(parseNumber("-"))
    } finally {
      java.util.Locale.setDefault(was)
    }
  }

  @Test
  fun `turning picture reading off tells the engine`() {
    app.engine = io.mockk.mockk(relaxed = true) {
      io.mockk.every { busyChat } returns kotlinx.coroutines.flow.MutableStateFlow(-1L)
    }
    show()
    scrollTo(isToggleable()).performClick()
    io.mockk.verify { app.engine.settingsChanged() }
  }

  @Test
  fun `storage says which chats keep a memory file`() {
    show()
    waitForNumbers()
    scrollTo("Only the 3 most recently used chats keep a memory file", substring = true).assertIsDisplayed()
  }
}
