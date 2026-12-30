package io.github.lefevre7.bonsaichat

import android.content.Intent
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.testutil.TestData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.compose.ui.test.performTextInput
import org.robolectric.shadows.ShadowToast

/** The app as a whole: screens, Back, and "Share to Bonsai Chat". */
@RunWith(AndroidJUnit4::class)
class MainActivityTest {
  @get:Rule
  val compose = createEmptyComposeRule()
  private val app = TestData.app

  @Test
  fun `opens on the chat list and moves between screens`() {
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      compose.onNodeWithText("Bonsai Chat").assertIsDisplayed()
      compose.onNodeWithText("Download a model").performClick()
      compose.onNodeWithText("Import a file from the phone").assertExists()
      compose.onNodeWithContentDescription("Back").performClick()
      compose.onNodeWithContentDescription("Settings").performClick()
      compose.onNodeWithText("Speed or memory").assertIsDisplayed()
      scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
      compose.onNodeWithText("Download a model").assertIsDisplayed()
    }
  }

  @Test
  fun `Settings opens the open-source licenses, and Back returns`() {
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      compose.onNodeWithContentDescription("Settings").performClick()
      compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Open-source licenses"))  // Settings is a lazy list
      compose.onNodeWithText("Open-source licenses").performClick()
      compose.onNodeWithText("llama.cpp").assertIsDisplayed()
      scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
      compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Open-source licenses"))
      compose.onNodeWithText("Open-source licenses").performClick()
      compose.onNodeWithContentDescription("Back").performClick()
      compose.onNodeWithText("Speed or memory").assertIsDisplayed()  // back on Settings, at its top
    }
  }

  @Test
  fun `the app knows when it is on screen`() {
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      assertTrue(app.visible)
      scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
      assertFalse(app.visible)
    }
  }

  @Test
  fun `sharing without a model opens the Models screen`() {
    val share = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
      .putExtra(Intent.EXTRA_TEXT, "Please summarize this.")
    ActivityScenario.launch<MainActivity>(share).use {
      compose.onNodeWithText("Import a file from the phone").assertExists()
      assertEquals(0, app.db.chats().size)
    }
  }

  @Test
  fun `shared text starts a new chat with it attached`() {
    TestData.fakeDownload(app.models, TestData.twoB)
    val share = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
      .putExtra(Intent.EXTRA_TEXT, "Please summarize this.")
    ActivityScenario.launch<MainActivity>(share).use {
      compose.waitForIdle()
      compose.onNodeWithText("shared text (22 chars) ✕").assertIsDisplayed()
      val chat = app.db.chats().single()
      assertEquals("2b", chat.modelId)
      compose.onNodeWithContentDescription("Back").performClick()
      compose.onAllNodesWithText("New chat", useUnmergedTree = true).assertCountEquals(2)  // the new chat's card and the button
    }
  }

  @Test
  fun `turning the phone keeps the open chat and what was being typed`() {
    // 0.2.0 and before: a turn of the phone went back to the chat list and lost the draft (seen on the emulator).
    TestData.fakeDownload(app.models, TestData.twoB)
    val id = TestData.chat(app.db, "Trip")
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      compose.onNodeWithText("Trip").performClick()
      compose.onNodeWithText("Message").performTextInput("Half-typed question")
      scenario.recreate()
      compose.onNodeWithText("Half-typed question").assertIsDisplayed()
      compose.onNodeWithText("Trip").assertIsDisplayed()
      assertEquals("Half-typed question", app.draft(id).text)
    }
  }

  @Test
  fun `every screen comes back after Android rebuilds the activity`() {
    for (s in listOf(Screen.Chats, Screen.Chat(42), Screen.Models, Screen.Settings, Screen.Licenses)) {
      val b = android.os.Bundle()
      Screen.save(s, b)
      assertEquals(s, Screen.restore(b))
    }
    assertEquals(Screen.Chats, Screen.restore(null))
  }

  @Test
  fun `a share is handled once, not again when the phone turns`() {
    TestData.fakeDownload(app.models, TestData.twoB)
    val share = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
      .putExtra(Intent.EXTRA_TEXT, "Please summarize this.")
    ActivityScenario.launch<MainActivity>(share).use { scenario ->
      compose.waitForIdle()
      scenario.recreate()
      compose.waitForIdle()
      assertEquals(1, app.db.chats().size)
    }
  }

  @Test
  fun `a shared file address is refused, and saying so makes no empty chat`() {
    // Only content:// addresses (owner's answer 13A): a file:// one could point into the app's own files.
    TestData.fakeDownload(app.models, TestData.twoB)
    val f = java.io.File(app.filesDir, "chats.txt").apply { writeText("private") }
    val share = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
      .putExtra(Intent.EXTRA_STREAM, android.net.Uri.fromFile(f))
    ActivityScenario.launch<MainActivity>(share).use {
      compose.waitForIdle()
      assertEquals(0, app.db.chats().size)
      assertEquals("Couldn't read what was shared.", ShadowToast.getTextOfLatestToast())
    }
  }
}
