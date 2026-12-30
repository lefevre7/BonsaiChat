package io.github.lefevre7.bonsaichat.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.data.KvChoice
import io.github.lefevre7.bonsaichat.data.SpeedMode
import io.github.lefevre7.bonsaichat.engine.SamplerSettings
import io.github.lefevre7.bonsaichat.testutil.TestData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.performTextInput

@RunWith(AndroidJUnit4::class)
class SettingsScreenTest {
  @get:Rule
  val compose = createComposeRule()
  private val app = TestData.app
  private var backs = 0

  private fun show() = compose.setContent { SettingsScreen(app) { backs++ } }

  @Test
  fun `Delete chat asks first, then deletes the whole chat`() {
    val id = TestData.chat(app.db, "Trip plans", messages = arrayOf("user" to "Hi"))
    app.db.stateFile(id).writeBytes(ByteArray(2_000_000))  // a 2 MB memory file
    show()
    compose.onNodeWithText("Trip plans: 2 MB").performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("Delete chat").performScrollTo().performClick()
    compose.onNodeWithText("Delete this chat?").assertIsDisplayed()
    compose.onNodeWithText("Cancel").performClick()
    assertNotNull(app.db.chat(id))
    compose.onNodeWithText("Delete chat").performScrollTo().performClick()
    compose.onNodeWithText("Delete").performClick()
    assertNull(app.db.chat(id))
    assertFalse(app.db.stateFile(id).exists())
    compose.onNodeWithText("Trip plans: 2 MB").assertDoesNotExist()
  }

  @Test
  fun `no button says Delete memory any more`() {
    val id = TestData.chat(app.db, "Trip plans")
    app.db.stateFile(id).writeBytes(ByteArray(1_000_000))
    show()
    compose.onNodeWithText("Delete memory", substring = true).assertDoesNotExist()
    compose.onNodeWithText("Chat memory files: 1 MB in all", substring = true).assertExists()
  }

  @Test
  fun `speed, cache and picture choices are saved`() {
    show()
    compose.onNodeWithText("Less memory").performScrollTo().performClick()
    compose.onNodeWithText("8-bit").performScrollTo().performClick()
    compose.onNodeWithText("1,024 (fine detail, about 4× slower)").performScrollTo().performClick()
    val s = app.settings.state.value
    assertEquals(SpeedMode.LESS_MEMORY, s.speedMode)
    assertEquals(KvChoice.Q8, s.kv)
    assertEquals(1024, s.imageTokens)
  }

  @Test
  fun `the system prompt and sampler numbers can be typed`() {
    show()
    compose.onNodeWithText("You are a helpful assistant.").performScrollTo().performTextReplacement("Answer in French.")
    assertEquals("Answer in French.", app.settings.state.value.systemPrompt)
    compose.onAllNodesWithText("0.70").onFirst().performScrollTo().performTextReplacement("0.3")
    assertEquals(0.3f, app.settings.state.value.plain.temperature)
    compose.onAllNodesWithText("0.80").onFirst().performScrollTo().performTextReplacement("5")  // above 1: kept at 1
    assertEquals(1f, app.settings.state.value.plain.topP)
  }

  @Test
  fun `Reset puts back PrismML's values`() {
    app.settings.update { it.copy(plain = it.plain.copy(temperature = 1.9f, topK = 3)) }
    show()
    compose.onAllNodesWithText("Reset to PrismML's values").onFirst().performScrollTo().performClick()
    assertEquals(SamplerSettings.PRISM_PLAIN, app.settings.state.value.plain)
  }

  @Test
  fun `picture reading can be turned off`() {
    show()
    compose.onNode(isToggleable()).performScrollTo().assertIsOn().performClick()  // the screen's only switch
    assertFalse(app.settings.state.value.imageReader)
    compose.onNode(isToggleable()).assertIsOff()
  }

  @Test
  fun `About shows the version and opens the licenses`() {
    var licenses = 0
    compose.setContent { SettingsScreen(app, openLicenses = { licenses++ }) { backs++ } }
    compose.onNodeWithText("Bonsai Chat ${appVersion(app)}, free and open source under the Apache License 2.0", substring = true)
      .performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("Open-source licenses").performScrollTo().performClick()
    assertEquals(1, licenses)
  }

  @Test
  fun `this phone's numbers and Back`() {
    show()
    compose.onNodeWithText("fast CPU cores used", substring = true).performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("The GPU (Vulkan) is off", substring = true).assertExists()
    compose.onNodeWithContentDescription("Back").performClick()
    assertEquals(1, backs)
  }

  @Test
  fun `a number box keeps what is typed, key by key`() {
    // 0.2.0 and before: typing 0 . 3 showed 000, 0.00, 0.30 as the box rewrote itself (seen on the emulator).
    show()
    // The first sampler box after the system prompt: picked by place, since its text changes as it's typed in.
    val box = compose.onAllNodes(hasSetTextAction())[1]
    box.performScrollTo().assertTextEquals("0.70").performTextClearance()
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
    compose.onNode(isToggleable()).performScrollTo().performClick()
    io.mockk.verify { app.engine.settingsChanged() }
  }
}
