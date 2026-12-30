package io.github.lefevre7.bonsaichat.ui

import android.content.ClipboardManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.testutil.TestData
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarkdownViewTest {
  @get:Rule
  val compose = createComposeRule()

  @Test
  fun `answers are drawn with headings, lists and code that can be copied`() {
    compose.setContent {
      Markdown("# Plan\n## Day 1\n### Morning\n- **Colosseum**\n  - tickets\n1. `pizza`\n\nThen *rest*.\n```kotlin\nval x = 1\n```")
    }
    for (t in listOf("Plan", "Day 1", "Morning", "Colosseum", "tickets", "pizza", "Then rest.", "kotlin", "val x = 1")) {
      compose.onNodeWithText(t).assertIsDisplayed()
    }
    compose.onNodeWithText("Copy").performClick()
    val clip = TestData.app.getSystemService(ClipboardManager::class.java).primaryClip!!
    assertEquals("val x = 1", clip.getItemAt(0).text.toString())
  }
}
