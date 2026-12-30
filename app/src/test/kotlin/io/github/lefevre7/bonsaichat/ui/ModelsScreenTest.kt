package io.github.lefevre7.bonsaichat.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.data.Download
import io.github.lefevre7.bonsaichat.data.ModelStore
import io.github.lefevre7.bonsaichat.testutil.TestData
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowToast

@RunWith(AndroidJUnit4::class)
class ModelsScreenTest {
  @get:Rule
  val compose = createComposeRule()
  private val app = TestData.app
  private var backs = 0

  private fun show() = compose.setContent { ModelsScreen(app) { backs++ } }

  @Test
  fun `both models are offered with their files`() {
    show()
    compose.onNodeWithText("Bonsai 2 2B").assertIsDisplayed()
    compose.onNodeWithText("Model: Ternary-Bonsai-2-2B-PQ2_0.gguf · 517 MB · not downloaded").assertExists()
    compose.onNodeWithText("Image reader: Ternary-Bonsai-2-2B-mmproj-Q8_0.gguf · 364 MB · not downloaded").assertExists()
    compose.onNodeWithText("Bonsai 2 4B").performScrollTo().assertIsDisplayed()
    compose.onAllNodesWithText("Download from Hugging Face").assertCountEquals(2)
    compose.onNodeWithText("From the computer on Wi-Fi").assertDoesNotExist()
  }

  @Test
  fun `a downloaded model can be deleted after a confirmation`() {
    TestData.fakeDownload(app.models, TestData.twoB)
    show()
    compose.onNodeWithText("Model: Ternary-Bonsai-2-2B-PQ2_0.gguf · 517 MB · on the phone").assertExists()
    compose.onAllNodesWithText("Download from Hugging Face").assertCountEquals(1)  // only the 4B's
    compose.onNodeWithText("Delete").performScrollTo().performClick()
    compose.onNodeWithText("Delete Bonsai 2 2B?").assertIsDisplayed()
    compose.onNodeWithText("Frees about 881 MB", substring = true).assertExists()
    compose.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()
    assertFalse(app.models.hasModel(TestData.twoB))
    compose.onNodeWithText("Model: Ternary-Bonsai-2-2B-PQ2_0.gguf · 517 MB · not downloaded").assertExists()
  }

  @Test
  fun `a Wi-Fi address adds a download button for the computer`() {
    show()
    compose.onNodeWithText("Address, e.g. http://192.168.1.10:8765").performScrollTo().performTextInput("http://10.0.0.2:8765 ")
    assertEquals("http://10.0.0.2:8765", app.settings.state.value.wifiServer)
    compose.onAllNodesWithText("From the computer on Wi-Fi").assertCountEquals(2)
  }

  @Test
  fun `download progress shows a Stop button, and errors show why`() {
    val m = TestData.twoB
    val store = mockk<ModelStore>(relaxed = true) {
      every { downloads } returns MutableStateFlow(mapOf(
        m.model.name to Download(m.model.name, done = m.model.bytes / 4, total = m.model.bytes),
        m.reader.name to Download(m.reader.name, done = 0, total = m.reader.bytes, error = "the server answered HTTP 503"),
      ))
      every { version } returns MutableStateFlow(0)
      every { has(any()) } returns false
      every { hasModel(any()) } returns false
    }
    app.models = store
    show()
    compose.onNodeWithText("Model: Ternary-Bonsai-2-2B-PQ2_0.gguf · 517 MB · downloading 25%").assertExists()
    compose.onNodeWithText("Image reader: Ternary-Bonsai-2-2B-mmproj-Q8_0.gguf · 364 MB · stopped: the server answered HTTP 503").assertExists()
    compose.onNodeWithText("Stop").performClick()
    verify { store.cancel(m.model) }
  }

  @Test
  fun `Download asks the store for the model and its image reader`() {
    val store = mockk<ModelStore>(relaxed = true) {
      every { downloads } returns MutableStateFlow(emptyMap())
      every { version } returns MutableStateFlow(0)
      every { has(any()) } returns false
      every { hasModel(any()) } returns false
    }
    app.models = store
    show()
    compose.onAllNodesWithText("Download from Hugging Face")[0].performClick()
    verify { store.download(TestData.twoB, true, "", any(), any()) }
  }

  @Test
  fun `Back goes back`() {
    show()
    compose.onNodeWithContentDescription("Back").performClick()
    assertEquals(1, backs)
  }

  @Test
  fun `the Wi-Fi address says saved once typing pauses`() {
    show()
    compose.onNodeWithText("Address, e.g. http://192.168.1.10:8765").performScrollTo().performTextInput("http://192.168.1.5:8765")
    assertEquals(0, ShadowToast.shownToastCount())
    compose.mainClock.advanceTimeBy(SavedToast.TYPING_PAUSE_MS + 100)
    assertEquals("Wi-Fi computer address saved", ShadowToast.getTextOfLatestToast())
    assertEquals("http://192.168.1.5:8765", app.settings.state.value.wifiServer)
  }
}
