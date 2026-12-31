package io.github.lefevre7.bonsaichat.data

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.engine.ChatFormat
import io.github.lefevre7.bonsaichat.engine.SamplerSettings
import io.github.lefevre7.bonsaichat.testutil.TestData
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsStoreTest {
  private val app = TestData.app

  @Test
  fun `defaults follow the owner's answers and PrismML's samplers`() {
    val s = SettingsStore(app).state.value
    assertEquals(SpeedMode.AUTO, s.speedMode)            // 32A
    assertEquals(KvChoice.Q4, s.kv)                      // 4-bit whenever possible (25)
    assertEquals(true, s.imageReader)
    assertEquals(512, s.imageTokens)
    assertEquals(ChatFormat.DEFAULT_SYSTEM, s.systemPrompt)
    assertEquals(4096, s.maxAnswerTokens)
    assertEquals(8192, s.maxThinkingTokens)
    // PrismML: thinking off 0.7 / 0.8 / 20 / 0 / presence 1.5; thinking on 1.0 / 0.95 / 20 / 0 / presence 1.0.
    assertEquals(SamplerSettings(0.7f, 0.8f, 20, 0f, 1.5f, 1f, 64), s.plain)
    assertEquals(SamplerSettings(1.0f, 0.95f, 20, 0f, 1.0f, 1f, 64), s.thinking)
  }

  @Test
  fun `changes are kept for the next start`() {
    val store = SettingsStore(app)
    store.update {
      it.copy(speedMode = SpeedMode.LESS_MEMORY, kv = KvChoice.Q8, imageReader = false, imageTokens = 1024,
              systemPrompt = "Answer in French.", plain = it.plain.copy(temperature = 0.2f, topK = 40),
              thinking = it.thinking.copy(penaltyLastN = 128), maxAnswerTokens = 1000, maxThinkingTokens = 2000,
              wifiServer = "http://192.168.1.10:8765", lastModel = "4b")
    }
    val again = SettingsStore(app).state.value
    assertEquals(store.state.value, again)
    assertEquals(SpeedMode.LESS_MEMORY, again.speedMode)
    assertEquals(0.2f, again.plain.temperature)
    assertEquals(40, again.plain.topK)
    assertEquals(128, again.thinking.penaltyLastN)
    assertEquals("4b", again.lastModel)
  }

  @Test
  fun `unknown saved choices fall back to the defaults`() {
    app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
      .putString("speed_mode", "WARP").putString("kv", "Q2").commit()
    val s = SettingsStore(app).state.value
    assertEquals(SpeedMode.AUTO, s.speedMode)
    assertEquals(KvChoice.Q4, s.kv)
  }

  @Test
  fun `the new default system prompt, and the old saved default moving to it once`() {
    // 0.3.1 (owner's answers 1A, 2A): the old default saved by any earlier settings change becomes the new one.
    assertEquals("You are Bonsai, a 1 bit derivative of Qwen3.5, developed by PrismML, and a helpful assistant.", ChatFormat.DEFAULT_SYSTEM)
    val prefs = app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
    // As 0.3.0 left it (the app's own start has already moved it here, so start again).
    prefs.edit().clear().putString("system_prompt", ChatFormat.OLD_DEFAULT_SYSTEM).commit()
    assertEquals(ChatFormat.DEFAULT_SYSTEM, SettingsStore(app).state.value.systemPrompt)
    assertEquals(ChatFormat.DEFAULT_SYSTEM, prefs.getString("system_prompt", null))  // written back
    // Only once (0.4.0): someone who types the old default in later keeps it.
    prefs.edit().putString("system_prompt", ChatFormat.OLD_DEFAULT_SYSTEM).commit()
    assertEquals(ChatFormat.OLD_DEFAULT_SYSTEM, SettingsStore(app).state.value.systemPrompt)
  }

  @Test
  fun `a fresh install gets the new default, and a prompt someone wrote stays`() {
    assertEquals(ChatFormat.DEFAULT_SYSTEM, SettingsStore(app).state.value.systemPrompt)
    val prefs = app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
    for (written in listOf("Answer in French.", "")) {  // a blank prompt is one too
      prefs.edit().clear().putString("system_prompt", written).commit()
      assertEquals(written, SettingsStore(app).state.value.systemPrompt)
      assertEquals(written, prefs.getString("system_prompt", null))
    }
  }
}
