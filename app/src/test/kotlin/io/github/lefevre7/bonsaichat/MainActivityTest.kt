package io.github.lefevre7.bonsaichat

import android.content.Intent
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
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
      compose.onNodeWithText("Open-source licenses").performScrollTo().performClick()
      compose.onNodeWithText("llama.cpp").assertIsDisplayed()
      scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
      compose.onNodeWithText("Speed or memory").assertIsDisplayed()
      compose.onNodeWithText("Open-source licenses").performScrollTo().performClick()
      compose.onNodeWithContentDescription("Back").performClick()
      compose.onNodeWithText("Speed or memory").assertIsDisplayed()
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
      compose.onNodeWithText("shared text (0K chars) ✕").assertIsDisplayed()
      val chat = app.db.chats().single()
      assertEquals("2b", chat.modelId)
      compose.onNodeWithContentDescription("Back").performClick()
      compose.onAllNodesWithText("New chat", useUnmergedTree = true).assertCountEquals(2)  // the new chat's card and the button
    }
  }
}
