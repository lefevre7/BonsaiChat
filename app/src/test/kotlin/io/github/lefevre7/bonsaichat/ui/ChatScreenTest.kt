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
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performTextReplacement
import org.junit.Assert.assertNull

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
    compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("📄 sums.txt"))  // the list opens at the bottom
    compose.onNodeWithText("📄 sums.txt").assertIsDisplayed()
    compose.onNodeWithText("What is 900 + 100?").assertExists()
    compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("1000"))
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

  // ------------------------------------------------------------------------------ 0.3.1: copy and edit your messages

  private fun clipboard() = app.getSystemService(android.content.ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()

  private fun list() = compose.onNode(hasScrollToNodeAction())

  @Test
  fun `a question can be copied`() {
    val id = TestData.chat(app.db, "Trip", messages = arrayOf("user" to "Plan a trip to Rome", "assistant" to "Day 1: the Colosseum"))
    show(id)
    list().performScrollToNode(hasText("Plan a trip to Rome"))
    compose.onAllNodesWithText("Copy")[0].performClick()  // the question's Copy comes first
    assertEquals("Plan a trip to Rome", clipboard())
  }

  @Test
  fun `editing the last question puts it in the composer, with no question to ask`() {
    val id = TestData.chat(app.db, "Trip", messages = arrayOf("user" to "Plan a trip", "assistant" to "Day 1", "user" to "And day 2?"))
    val msgs = app.db.messages(id)
    app.db.addMessage(Message(0, id, "assistant", "Day 2"))
    app.db.addMessage(msgs.last().copy(id = 0, text = "And day 3?", files = listOf(TextFile("notes.txt", "museums"))))
    show(id)
    list().performScrollToNode(hasText("And day 3?"))
    compose.onAllNodesWithText("Edit").onLast().performClick()
    compose.onNodeWithText("Edit this message?").assertDoesNotExist()  // nothing comes after it
    compose.onNodeWithText("Editing your message").assertIsDisplayed()
    assertEquals("And day 3?", app.draft(id).text)
    assertEquals(listOf("notes.txt"), app.draft(id).files.map { it.name })
  }

  @Test
  fun `editing an earlier question says how many messages go, and Cancel keeps them`() {
    val id = TestData.chat(app.db, "Trip", messages = arrayOf("user" to "Plan a trip", "assistant" to "Day 1", "user" to "And day 2?", "assistant" to "Day 2"))
    show(id)
    list().performScrollToNode(hasText("Plan a trip"))
    compose.onAllNodesWithText("Edit")[0].performClick()
    compose.onNodeWithText("Sending the edited message deletes the 3 messages after it.").assertIsDisplayed()
    compose.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
    assertNull(app.draft(id).editing)
    assertEquals(4, app.db.messages(id).size)
    compose.onAllNodesWithText("Edit")[0].performClick()
    compose.onNode(hasText("Edit") and hasAnyAncestor(isDialog())).performClick()
    assertEquals("Plan a trip", app.draft(id).text)
    assertEquals(4, app.db.messages(id).size)  // nothing goes until the edit is sent
  }

  @Test
  fun `sending an edit replaces the question and what followed, and the model answers again`() {
    TestData.fakeDownload(app.models, TestData.twoB)
    val fake = FakeLlm("Day 1: the Vatican")
    app.engine = TestData.engineManager(fake)
    val id = TestData.chat(app.db, "Trip", messages = arrayOf("user" to "Plan a trip to Rome", "assistant" to "Day 1: the Colosseum"))
    show(id)
    list().performScrollToNode(hasText("Plan a trip to Rome"))
    compose.onAllNodesWithText("Edit")[0].performClick()
    compose.onNode(hasText("Edit") and hasAnyAncestor(isDialog())).performClick()
    compose.onNode(hasSetTextAction()).performTextReplacement("Plan a trip to the Vatican")  // the composer
    compose.onNodeWithContentDescription("Send").performClick()
    compose.waitForIdle()
    assertEquals(listOf("Plan a trip to the Vatican", "Day 1: the Vatican"), app.db.messages(id).map { it.text })
    compose.onNodeWithText("Editing your message").assertDoesNotExist()
  }

  @Test
  fun `cancelling an edit brings back what was being typed`() {
    val id = TestData.chat(app.db, "Trip", messages = arrayOf("user" to "Plan a trip"))
    app.draft(id).text = "half a new question"
    show(id)
    list().performScrollToNode(hasText("Plan a trip"))
    compose.onAllNodesWithText("Edit")[0].performClick()
    assertEquals("Plan a trip", app.draft(id).text)
    compose.onNodeWithText("Cancel editing").performClick()
    assertEquals("half a new question", app.draft(id).text)
    assertNull(app.draft(id).editing)
  }

  @Test
  fun `Edit waits while this chat writes, Copy doesn't`() {
    val id = TestData.chat(app.db, "Trip", messages = arrayOf("user" to "Plan a trip"))
    app.engine = busyEngine(id, stoppable = true, status = "Writing…")
    show(id)
    list().performScrollToNode(hasText("Plan a trip"))
    compose.onNodeWithText("Edit").assertIsNotEnabled()
    compose.onNodeWithText("Copy").assertIsEnabled()
  }

  @Test
  fun `an edited question's picture taken out stays until the edit is sent`() {
    val id = TestData.chat(app.db, "Look")
    val pic = TestData.picture(app.cacheDir, 16, 16)
    app.db.addMessage(Message(0, id, "user", "What is this?", images = listOf(pic.path)))
    show(id)
    list().performScrollToNode(hasText("What is this?"))
    compose.onNodeWithText("Edit").performClick()
    compose.onNodeWithContentDescription("Remove").performClick()
    assertTrue(app.draft(id).images.isEmpty())
    assertTrue(pic.exists())  // the question still shows it
    compose.onNodeWithText("Cancel editing").performClick()
  }
}
