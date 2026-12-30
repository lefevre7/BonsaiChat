package io.github.lefevre7.bonsaichat.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.data.Message
import io.github.lefevre7.bonsaichat.testutil.FakeLlm
import io.github.lefevre7.bonsaichat.testutil.TestData
import io.github.lefevre7.bonsaichat.util.TextFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.lefevre7.bonsaichat.engine.EngineManager
import io.github.lefevre7.bonsaichat.engine.LiveAnswer
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertFalse

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatScreenTest {
  @get:Rule
  val compose = createComposeRule()
  private val app = TestData.app
  private val opened = mutableListOf<String>()

  private fun show(id: Long) = compose.setContent {
    ChatScreen(app, id, back = { opened += "back" }, openChat = { opened += "chat $it" })
  }

  @Test
  fun `a new chat explains what to do`() {
    show(TestData.chat(app.db))
    compose.onNodeWithText("New chat").assertIsDisplayed()
    compose.onNodeWithText("Bonsai 2 2B · 4-bit cache · 0 of 8K tokens").assertIsDisplayed()
    compose.onNodeWithText("Ask anything, or attach pictures or files with +", substring = true).assertIsDisplayed()
  }

  @Test
  fun `messages, thinking on request, and an answer's numbers`() {
    val id = TestData.chat(app.db, "Sums")
    app.db.addMessage(Message(0, id, "user", "What is 900 + 100?", files = listOf(TextFile("sums.txt", "900 + 100"))))
    app.db.addMessage(Message(0, id, "assistant", "**1000**", thinking = "Add them up.", stats = TestData.stats()))
    app.db.addMessage(Message(0, id, "note", "This chat now holds up to 32K tokens."))
    show(id)
    compose.onNodeWithText("What is 900 + 100?").assertIsDisplayed()
    compose.onNodeWithText("📄 sums.txt").assertIsDisplayed()
    compose.onNodeWithText("1000").assertIsDisplayed()
    compose.onNodeWithText("12 tokens · read 77/s · wrote 29.5/s · first token 0.6 s · 150/8K").assertIsDisplayed()
    compose.onNodeWithText("This chat now holds up to 32K tokens.").assertIsDisplayed()
    compose.onNodeWithText("Add them up.").assertDoesNotExist()
    compose.onNodeWithText("Show thinking (3 tokens or so)").performClick()
    compose.onNodeWithText("Add them up.").assertIsDisplayed()
    compose.onNodeWithText("Hide thinking").performClick()
    compose.onNodeWithText("Add them up.").assertDoesNotExist()
    // Tapping an answer shows its numbers.
    compose.onNodeWithText("12 tokens · read 77/s · wrote 29.5/s · first token 0.6 s · 150/8K").performClick()
    compose.onNodeWithText("About this answer").assertIsDisplayed()
    compose.onNodeWithText("Read 40 tokens at 77.3 tokens/s", substring = true).assertIsDisplayed()
    compose.onNodeWithText("Close").performClick()
    compose.onNodeWithText("About this answer").assertDoesNotExist()
  }

  @Test
  fun `Send waits for text and a downloaded model`() {
    val id = TestData.chat(app.db)
    show(id)
    compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
    compose.onNodeWithText("Message").performTextInput("Hi")
    compose.onNodeWithContentDescription("Send").assertIsNotEnabled()  // the 2B isn't on the phone
  }

  @Test
  fun `a whole turn through the screen`() {
    TestData.fakeDownload(app.models, TestData.twoB)
    val fake = FakeLlm("900 + 100 = **1000**")
    app.engine = TestData.engineManager(fake)
    val id = TestData.chat(app.db)
    show(id)
    compose.onNodeWithText("Message").performTextInput("What is 900 + 100?")
    compose.onNodeWithContentDescription("Send").assertIsEnabled().performClick()
    compose.waitForIdle()
    compose.onAllNodesWithText("What is 900 + 100?").assertCountEquals(2)  // the chat's new title and the message
    compose.onNodeWithText("900 + 100 = 1000").assertIsDisplayed()
    assertEquals("What is 900 + 100?", app.db.chat(id)!!.title)
    assertTrue(fake.memory.contains("What is 900 + 100?"))
  }

  @Test
  fun `Think turns thinking on for the chat`() {
    val id = TestData.chat(app.db)
    show(id)
    compose.onNodeWithText("Think").performClick()
    assertTrue(app.db.chat(id)!!.think)
  }

  @Test
  fun `shared files wait in the composer and can be removed`() {
    val id = TestData.chat(app.db)
    app.draft(id).files += TextFile("shared text", "x".repeat(3000))
    show(id)
    compose.onNodeWithText("shared text (3K chars) ✕").assertIsDisplayed().performClick()
    compose.onNodeWithText("shared text (3K chars) ✕").assertDoesNotExist()
  }

  @Test
  fun `a full chat offers a new chat with a summary`() {
    TestData.fakeDownload(app.models, TestData.twoB)
    val fake = FakeLlm()
    app.engine = TestData.engineManager(fake, availableMb = 50)
    val id = TestData.chat(app.db, "Long chat")
    show(id)
    compose.onNodeWithText("Message").performTextInput("x".repeat(32_000))
    compose.onNodeWithContentDescription("Send").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("This chat is full").assertIsDisplayed()
    compose.onNodeWithText("Not now").performClick()
    compose.onNodeWithText("This chat is full").assertDoesNotExist()
  }

  @Test
  fun `the menu deletes the memory file but keeps the chat`() {
    app.engine = TestData.engineManager(FakeLlm())
    val id = TestData.chat(app.db, "Trip", messages = arrayOf("user" to "Hi"))
    app.db.stateFile(id).writeText("memory")
    show(id)
    compose.onNodeWithContentDescription("More").performClick()
    compose.onNodeWithText("Delete this chat's memory file (keeps the text)").performClick()
    assertTrue(!app.db.stateFile(id).exists())
    compose.onNodeWithText("Hi").assertIsDisplayed()
  }

  @Test
  fun `the menu starts a summary that opens the new chat`() {
    TestData.fakeDownload(app.models, TestData.twoB)
    app.engine = TestData.engineManager(FakeLlm("A short summary."))
    val id = TestData.chat(app.db, "Trip", messages = arrayOf("user" to "Hi", "assistant" to "Hello"))
    show(id)
    compose.onNodeWithContentDescription("More").performClick()
    compose.onNodeWithText("Continue in a new chat with a summary").performClick()
    compose.waitForIdle()
    val created = app.db.chats().first { it.id != id }
    assertEquals(listOf("chat ${created.id}"), opened)
  }

  @Test
  fun `a deleted chat goes back to the list`() {
    show(98765)
    compose.waitForIdle()
    assertTrue(opened.contains("back"))
  }

  /** An engine busy with [id]: [stoppable] while it reads or writes, not while it loads or saves. */
  private fun busyEngine(id: Long, stoppable: Boolean, status: String, live: LiveAnswer? = null) = mockk<EngineManager>(relaxed = true) {
    every { busyChat } returns MutableStateFlow(id)
    every { this@mockk.stoppable } returns MutableStateFlow(stoppable)
    every { this@mockk.status } returns MutableStateFlow(status)
    every { this@mockk.live } returns MutableStateFlow(live)
    every { speedNote } returns MutableStateFlow("")
    every { events } returns MutableSharedFlow()
  }

  @Test
  fun `Stop shows while the engine reads or writes, not while it saves`() {
    val id = TestData.chat(app.db)
    app.engine = busyEngine(id, stoppable = true, status = "Writing…")
    show(id)
    compose.onNodeWithText("Stop").assertIsDisplayed().performClick()
    verify { app.engine.stop() }
  }

  @Test
  fun `while the turn is saved there's no Stop and no stale speed`() {
    val id = TestData.chat(app.db)
    app.engine = busyEngine(id, stoppable = false, status = "Saving the chat…", live = LiveAnswer(id, "", "Hi", 3, 16.2))
    show(id)
    compose.onNodeWithText("Stop").assertDoesNotExist()
    compose.onNodeWithText("Saving the chat…").assertIsDisplayed()  // exactly that: no "16.2 tokens/s"
  }

  @Test
  fun `a message longer than one message can carry isn't sent`() {
    TestData.fakeDownload(app.models, TestData.twoB)
    val fake = FakeLlm()
    app.engine = TestData.engineManager(fake)
    val id = TestData.chat(app.db)
    app.draft(id).files += TextFile("a.txt", "x".repeat(200_000))
    app.draft(id).files += TextFile("b.txt", "y".repeat(200_000))
    show(id)
    compose.onNodeWithContentDescription("Send").performClick()
    compose.onNodeWithText("This message is too long: 400,000 characters", substring = true).assertIsDisplayed()
    assertTrue(fake.calls.isEmpty())
    assertEquals(2, app.draft(id).files.size)  // still there, to remove one
  }

  @Test
  fun `the draft waits when the chat is left and opened again`() {
    val id = TestData.chat(app.db)
    var open by mutableStateOf(true)
    compose.setContent { if (open) ChatScreen(app, id, back = {}, openChat = {}) }
    compose.onNodeWithText("Message").performTextInput("Not sent yet")
    open = false
    compose.waitForIdle()
    open = true
    compose.onNodeWithText("Not sent yet").assertIsDisplayed()
  }

  @Test
  fun `picture detail offers fine detail only below 1,024, and a removed picture is deleted`() {
    val id = TestData.chat(app.db)
    val pic = TestData.picture(app.cacheDir, 32, 32)
    app.draft(id).images += pic
    show(id)
    compose.onNodeWithText("Detail 512").assertIsDisplayed().performClick()
    compose.onNodeWithText("Fine detail (1,024)").assertIsDisplayed()
    app.settings.update { it.copy(imageTokens = 1024) }
    compose.waitForIdle()
    compose.onNodeWithText("Fine detail (1,024)").assertDoesNotExist()
    compose.onNodeWithContentDescription("Remove").performClick()
    assertFalse(pic.exists())
  }

  @Test
  fun `an empty chat can't be summarized, and notes show their Markdown`() {
    val id = TestData.chat(app.db, "Empty")
    app.db.addMessage(Message(0, id, "note", "**Summary:** nothing yet"))
    show(id)
    compose.onNodeWithText("Summary: nothing yet").assertIsDisplayed()
    compose.onNodeWithContentDescription("More").performClick()
    compose.onNodeWithText("Continue in a new chat with a summary").assertIsNotEnabled()
  }
}
