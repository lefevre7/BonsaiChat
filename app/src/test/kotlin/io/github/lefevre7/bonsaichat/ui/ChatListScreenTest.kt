package io.github.lefevre7.bonsaichat.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.data.KvChoice
import io.github.lefevre7.bonsaichat.testutil.TestData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

@RunWith(AndroidJUnit4::class)
class ChatListScreenTest {
  @get:Rule
  val compose = createComposeRule()
  private val app = TestData.app
  private var opened = mutableListOf<String>()

  private fun show() = compose.setContent {
    ChatListScreen(app, openChat = { opened += "chat $it" }, openModels = { opened += "models" }, openSettings = { opened += "settings" })
  }

  @Test
  fun `with no model, Download a model opens the Models screen`() {
    // 0.1.0 drew the (empty) chat list over this button, so the tap never reached it.
    show()
    compose.onNodeWithText("Download a model").assertIsDisplayed().performClick()
    assertEquals(listOf("models"), opened)
  }

  @Test
  fun `with no model, New chat also opens the Models screen`() {
    show()
    compose.onNodeWithText("New chat", useUnmergedTree = true).performClick()  // the button keeps its label unmerged
    assertEquals(listOf("models"), opened)
  }

  @Test
  fun `with a model and no chats, it says to tap New chat`() {
    TestData.fakeDownload(app.models, TestData.twoB)
    show()
    compose.onNodeWithText("Tap New chat to start.").assertIsDisplayed()
    compose.onNodeWithText("Download a model").assertDoesNotExist()
  }

  @Test
  fun `the top bar opens Models and Settings`() {
    show()
    compose.onNodeWithText("Models").performClick()
    compose.onNodeWithContentDescription("Settings").performClick()
    assertEquals(listOf("models", "settings"), opened)
  }

  @Test
  fun `chats are listed and open when tapped`() {
    val id = TestData.chat(app.db, "Trip plans")
    show()
    compose.onNodeWithText("Trip plans").assertIsDisplayed().performClick()
    compose.onNodeWithText("Bonsai 2 2B · 0 of 8K tokens", substring = true).assertIsDisplayed()
    assertEquals(listOf("chat $id"), opened)
  }

  @Test
  fun `deleting a chat asks first`() {
    val id = TestData.chat(app.db, "Trip plans")
    show()
    compose.onNodeWithContentDescription("Delete chat").performClick()
    compose.onNodeWithText("Delete this chat?").assertIsDisplayed()
    compose.onNodeWithText("Cancel").performClick()
    assertNotNull(app.db.chat(id))
    compose.onNodeWithContentDescription("Delete chat").performClick()
    compose.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()
    assertNull(app.db.chat(id))
    compose.onNodeWithText("Trip plans").assertDoesNotExist()
  }

  @Test
  fun `with two models, a new chat asks only for the model, and the cache comes from Settings`() {
    // 0.4.0 (owner's answer 10A): the KV cache choice left the New chat dialog; Settings sets it.
    TestData.fakeDownload(app.models, TestData.twoB)
    TestData.fakeDownload(app.models, TestData.fourB)
    app.settings.update { it.copy(lastModel = "2b", kv = KvChoice.Q8K_Q4V) }
    show()
    compose.onNodeWithText("New chat", useUnmergedTree = true).performClick()  // the button keeps its label unmerged
    compose.onNodeWithText("8-bit keys, 4-bit values").assertDoesNotExist()
    compose.onNodeWithText("4-bit").assertDoesNotExist()
    compose.onNodeWithText("Bonsai 2 4B").performClick()
    compose.onNodeWithText("Start").performClick()
    val chat = app.db.chats().single()
    assertEquals("4b", chat.modelId)
    assertEquals(KvChoice.Q8K_Q4V, KvChoice.of(chat.kvK, chat.kvV))
    assertEquals("4b", app.settings.state.value.lastModel)
    assertEquals(listOf("chat ${chat.id}"), opened)
  }

  @Test
  fun `with one model, New chat starts the chat at once`() {
    TestData.fakeDownload(app.models, TestData.fourB)
    app.settings.update { it.copy(systemPrompt = "Be brief.") }
    show()
    compose.onNodeWithText("New chat", useUnmergedTree = true).performClick()
    compose.onNodeWithText("Start").assertDoesNotExist()  // no dialog
    val chat = app.db.chats().single()
    assertEquals("4b" to "Be brief.", chat.modelId to chat.system)
    assertEquals(KvChoice.Q4, KvChoice.of(chat.kvK, chat.kvV))
    assertEquals("4b", app.settings.state.value.lastModel)
    assertEquals(listOf("chat ${chat.id}"), opened)
  }

  @Test
  fun `the new chat dialog can be closed`() {
    TestData.fakeDownload(app.models, TestData.twoB)
    TestData.fakeDownload(app.models, TestData.fourB)
    show()
    compose.onNodeWithText("New chat", useUnmergedTree = true).performClick()  // the button keeps its label unmerged
    compose.onNodeWithText("Cancel").performClick()
    compose.onNodeWithText("Start").assertDoesNotExist()
    assertEquals(0, app.db.chats().size)
  }

  @Test
  fun `context labels`() {
    assertEquals("8K", ctxLabel(8192))
    assertEquals("32K", ctxLabel(32768))
    assertEquals("100K", ctxLabel(100_000))
  }

  @Test
  fun `deleting a chat also drops its draft and the draft's pictures`() {
    val id = TestData.chat(app.db, "Trip")
    val pic = java.io.File(app.cacheDir, "draft.jpg").apply { writeText("a picture") }
    app.draft(id).images += pic
    show()
    compose.onNodeWithContentDescription("Delete chat").performClick()
    compose.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()
    assertNull(app.db.chat(id))
    assertFalse(pic.exists())
    assertTrue(app.draft(id).images.isEmpty())
  }

}
