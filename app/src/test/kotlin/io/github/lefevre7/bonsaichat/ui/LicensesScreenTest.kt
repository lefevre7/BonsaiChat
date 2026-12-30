package io.github.lefevre7.bonsaichat.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.testutil.TestData
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LicensesScreenTest {
  @get:Rule
  val compose = createComposeRule()
  private val app = TestData.app
  private var backs = 0

  private fun show() = compose.setContent { LicensesScreen { backs++ } }
  private fun scrollTo(text: String) = compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))

  @Test
  fun `every notice is listed, with the app's version on top`() {
    show()
    val version = appVersion(app)
    assertTrue(version.startsWith("0."))
    compose.onNodeWithText("Bonsai Chat $version is built from this software", substring = true).assertIsDisplayed()
    for (n in OpenSourceNotices.all) {
      scrollTo(n.name)
      compose.onNodeWithText(n.name).assertIsDisplayed()
    }
  }

  @Test
  fun `llama_cpp's MIT notice shows when asked and folds away again`() {
    show()
    compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("license:llama.cpp"))
    compose.onNodeWithTag("license:llama.cpp").performClick()
    // The text opens below the button, past the bottom of a short screen: scroll to it first.
    compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Permission is hereby granted, free of charge", substring = true))
    compose.onNodeWithText("Permission is hereby granted, free of charge", substring = true).assertIsDisplayed()
    compose.onNodeWithText("Hide the license").performClick()
    compose.onNodeWithText("Permission is hereby granted, free of charge", substring = true).assertDoesNotExist()
  }

  @Test
  fun `only one license is open at a time`() {
    show()
    compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("license:stb_image"))
    compose.onNodeWithTag("license:stb_image").performClick()
    compose.onNodeWithText("ALTERNATIVE A - MIT License", substring = true).assertIsDisplayed()
    compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("license:miniaudio"))
    compose.onNodeWithTag("license:miniaudio").performClick()
    compose.onNodeWithText("ALTERNATIVE 2 - MIT No Attribution", substring = true).assertExists()
    compose.onNodeWithText("ALTERNATIVE A - MIT License", substring = true).assertDoesNotExist()
  }

  @Test
  fun `the models point to PrismML's pages instead of a license text`() {
    show()
    scrollTo("Ternary Bonsai 2 models")
    compose.onNodeWithText("huggingface.co/prism-ml/Ternary-Bonsai-2-2B-gguf", substring = true).assertIsDisplayed()
    compose.onNodeWithTag("license:Ternary Bonsai 2 models").assertDoesNotExist()
  }

  @Test
  fun `Back goes back`() {
    show()
    compose.onNodeWithContentDescription("Back").performClick()
    assertEquals(1, backs)
  }
}

@RunWith(AndroidJUnit4::class)
class OpenSourceNoticesTest {
  private val app = TestData.app

  @Test
  fun `every license text is in the app`() {
    for (n in OpenSourceNotices.all) {
      val file = n.text ?: continue
      val text = readAsset(app, file)
      assertTrue("${n.name}: $file", text.length > 30 && !text.startsWith("(missing"))
    }
    assertEquals("(missing: licenses/none.txt)", readAsset(app, "licenses/none.txt"))
  }

  @Test
  fun `the Apache text is apache_org's, word for word`() {
    // The same file as the repository's LICENSE: sha256 of https://www.apache.org/licenses/LICENSE-2.0.txt.
    val bytes = app.assets.open("licenses/apache-2.0.txt").use { it.readBytes() }
    val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    assertEquals("cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30", sha)
  }

  @Test
  fun `the notices name each license's holders`() {
    val byName = OpenSourceNotices.all.associateBy { it.name }
    assertTrue(readAsset(app, byName.getValue("llama.cpp").text!!).contains("Copyright (c) 2023-2026 The ggml authors"))
    assertTrue(readAsset(app, byName.getValue("stb_image").text!!).contains("Copyright (c) 2017 Sean Barrett"))
    assertTrue(readAsset(app, byName.getValue("miniaudio").text!!).contains("Copyright 2026 David Reid"))
    assertTrue(readAsset(app, byName.getValue("rotate-bits").text!!).contains("Copyright (c) 2021 William Casarin"))
    assertTrue(readAsset(app, byName.getValue("SHA-256").text!!).contains("Igor Pavlov : Public domain"))
    assertNull(byName.getValue("Ternary Bonsai 2 models").text)
    assertEquals(OpenSourceNotices.all.size, byName.size)  // names are unique (the screen keys on them)
  }
}
