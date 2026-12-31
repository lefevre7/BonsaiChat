package io.github.lefevre7.bonsaichat

import android.Manifest
import android.app.NotificationManager
import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.github.lefevre7.bonsaichat.data.Catalog
import io.github.lefevre7.bonsaichat.data.KvChoice
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import io.github.lefevre7.bonsaichat.data.Message
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * The real app on a phone or emulator (the debug build, io.github.lefevre7.bonsaichat.debug,
 * which starts with no models and no chats).
 */
@RunWith(AndroidJUnit4::class)
class AppDeviceTest {
  private val compose = createAndroidComposeRule<MainActivity>()

  @get:Rule
  val rules: RuleChain = RuleChain.outerRule(GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)).around(compose)

  private val app: BonsaiApp get() = ApplicationProvider.getApplicationContext()

  // Each test starts and ends with no models and no chats, whatever the debug app held before
  // (owner's answer 18A: an earlier run's model made the Download test fail).
  @Before
  fun startEmpty() {
    cleanUp()
    compose.waitForIdle()
  }

  @After
  fun cleanUp() {
    for (m in Catalog.models) app.models.delete(m)
    for (c in app.db.chats()) app.db.deleteChat(c.id)
  }

  @Test
  fun downloadAModelOpensTheModelsScreen() {
    // The bug in 0.1.0: the empty chat list lay over this button and took the tap.
    compose.onNodeWithText("Download a model").assertIsDisplayed().performClick()
    compose.onNodeWithText("Import a file from the phone").performScrollTo().assertIsDisplayed()
    compose.onNodeWithContentDescription("Back").performClick()
    compose.onNodeWithText("Download a model").assertIsDisplayed()
  }

  @Test
  fun deleteChatInSettingsAsksThenDeletesTheChat() {
    val id = app.db.newChat("2b", KvChoice.Q4, "")
    app.db.updateChat(id, android.content.ContentValues().apply { put("title", "Device chat") })
    app.db.memory.state(id).writeBytes(ByteArray(3_000_000))  // a 3 MB memory file
    compose.onNodeWithContentDescription("Settings").performClick()
    // Settings is a lazy list, and its storage numbers arrive from a background thread (0.3.1).
    val list = compose.onNode(hasScrollToNodeAction())
    list.performScrollToNode(hasText("Chat memory files:", substring = true))
    compose.waitUntil(10_000) { compose.onAllNodes(hasText("Device chat: 3 MB")).fetchSemanticsNodes().isNotEmpty() }
    list.performScrollToNode(hasText("Delete chat"))
    compose.onNodeWithText("Device chat: 3 MB").assertIsDisplayed()
    compose.onNodeWithText("Delete chat").performClick()
    compose.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
    assertNotNull(app.db.chat(id))
    compose.onNodeWithText("Delete chat").performClick()
    compose.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()
    assertNull(app.db.chat(id))
  }

  @Test
  fun settingsShowsTheOpenSourceLicenses() {
    compose.onNodeWithContentDescription("Settings").performClick()
    compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Open-source licenses"))  // Settings is a lazy list
    compose.onNodeWithText("Open-source licenses").performClick()
    compose.onNodeWithText("llama.cpp").assertIsDisplayed()
    compose.onNodeWithTag("license:llama.cpp").performClick()
    compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Permission is hereby granted, free of charge", substring = true))
    compose.onNodeWithText("Permission is hereby granted, free of charge", substring = true).assertIsDisplayed()
  }

  @Test
  fun backgroundWorkShowsANotificationThatGoesAwayWhenIdle() {
    val nm = app.getSystemService(NotificationManager::class.java)
    ChatService.start(app, "Writing an answer")
    waitFor { nm.activeNotifications.any { it.id == 1 } }
    val n = nm.activeNotifications.first { it.id == 1 }.notification
    assertTrue(n.extras.getCharSequence("android.text").toString() == "Writing an answer")
    ChatService.idle(app)
    waitFor { nm.activeNotifications.none { it.id == 1 } }
  }

  @Test
  fun anAnswerReadyNotificationIsPosted() {
    val nm = app.getSystemService(NotificationManager::class.java)
    ChatService.answerReady(app, "Device chat")
    waitFor { nm.activeNotifications.any { it.id == 2 } }
    nm.cancel(2)
  }

  @Test
  fun editingAQuestionAsksFirstThenPutsItInTheComposer() {
    val id = app.db.newChat("2b", KvChoice.Q4, "")
    app.db.updateChat(id, android.content.ContentValues().apply { put("title", "Rome") })
    app.db.addMessage(Message(0, id, "user", "Plan a trip to Rome"))
    app.db.addMessage(Message(0, id, "assistant", "Day 1: the Colosseum"))
    compose.onNodeWithText("Rome").performClick()
    compose.onNodeWithText("Edit").performClick()
    compose.onNodeWithText("Sending the edited message deletes the message after it.").assertIsDisplayed()
    compose.onNode(hasText("Edit") and hasAnyAncestor(isDialog())).performClick()
    compose.onNodeWithText("Editing your message").assertIsDisplayed()
    compose.onNode(hasSetTextAction() and hasText("Plan a trip to Rome")).assertIsDisplayed()
    compose.onNodeWithText("Cancel editing").performClick()
    compose.onNodeWithText("Editing your message").assertDoesNotExist()
  }

  @Test
  fun aLongChatOpensAtItsBottomAndTheButtonGoesBackDown() {
    // 0.3.1 jumped to the top of the last message, and a long answer couldn't be scrolled down (decision 39.5).
    val id = app.db.newChat("2b", KvChoice.Q4, "")
    app.db.updateChat(id, android.content.ContentValues().apply { put("title", "Long chat") })
    for (i in 1..8) {
      app.db.addMessage(Message(0, id, "user", "Question $i"))
      app.db.addMessage(Message(0, id, "assistant", (1..40).joinToString("\n") { "Answer $i line $it" }))
    }
    compose.onNodeWithText("Long chat").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Answer 8 line 40", substring = true).assertIsDisplayed()
    compose.onNodeWithContentDescription("Scroll to the bottom").assertDoesNotExist()
    compose.onNode(hasScrollToNodeAction()).performTouchInput { swipeDown(startY = top + 50f, endY = bottom - 50f) }
    compose.waitForIdle()
    compose.onNodeWithContentDescription("Scroll to the bottom").assertIsDisplayed().performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Answer 8 line 40", substring = true).assertIsDisplayed()
  }

  private fun waitFor(what: () -> Boolean) {
    val end = SystemClock.elapsedRealtime() + 10_000
    while (!what()) {
      check(SystemClock.elapsedRealtime() < end) { "timed out" }
      SystemClock.sleep(50)
    }
  }
}
