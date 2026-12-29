package io.github.lefevre7.bonsaichat

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.lefevre7.bonsaichat.data.Catalog
import io.github.lefevre7.bonsaichat.engine.ChatFormat
import io.github.lefevre7.bonsaichat.engine.NativeEngine
import io.github.lefevre7.bonsaichat.engine.SamplerSettings
import io.github.lefevre7.bonsaichat.util.BigCores
import io.github.lefevre7.bonsaichat.util.MemoryInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opt-in, on a phone or emulator: the real engine (llama.cpp over JNI) with the 2B, measured.
 * Left out unless asked for (@OnDeviceEngine), because it needs the 517 MB model and a minute or two:
 *   adb push models/Ternary-Bonsai-2-2B-gguf/Ternary-Bonsai-2-2B-PQ2_0.gguf /data/local/tmp/bonsai-chat/
 *   ./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.engine=true
 * The test copies the model into the debug app (the app can't read /data/local/tmp itself).
 * Numbers go to logcat under the tag BonsaiEngineTest.
 */
@RunWith(AndroidJUnit4::class)
@OnDeviceEngine
class EngineOnDeviceTest {
  private val app: BonsaiApp get() = ApplicationProvider.getApplicationContext()
  private val model = Catalog.byId("2b")!!.model

  @Before
  fun copyTheModel() {
    if (!app.models.has(model)) {
      // The shell user can read /data/local/tmp; stream the file into the app's own storage.
      val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
      val pfd = ui.executeShellCommand("cat /data/local/tmp/bonsai-chat/${model.name}")
      ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
        app.models.file(model).outputStream().use { input.copyTo(it, 1 shl 20) }
      }
    }
    assertTrue("put ${model.name} in /data/local/tmp/bonsai-chat/ first (adb push)", app.models.has(model))
  }

  @Test
  fun answersGrowsWhileWritingAndReportsItsSpeed() {
    val e = NativeEngine.open(app.applicationInfo.nativeLibraryDir)
    try {
      assertEquals(ChatFormat.MEDIA_MARKER, NativeEngine.marker)
      val t0 = SystemClock.elapsedRealtime()
      assertTrue(e.error, e.loadModel(app.models.file(model).path, BigCores.count, true))
      val loadS = (SystemClock.elapsedRealtime() - t0) / 1000.0
      assertTrue(e.error, e.newContext(1024, "q4_0", "q4_0"))

      // One turn in the app's format.
      assertTrue(e.error, e.evalText(ChatFormat.userTurn(ChatFormat.DEFAULT_SYSTEM, true, "What is 36 x 25? Answer with the number only.")))
      val read = e.stats()
      assertTrue(e.error, e.evalText(ChatFormat.answerPrefix(false)))
      val answer = StringBuilder()
      assertTrue(e.error, e.generate(SamplerSettings.PRISM_PLAIN, 24, 1) { answer.append(it); true })
      val wrote = e.stats()
      assertTrue(answer.toString(), answer.contains("900"))

      // Growing in the middle of an answer (fixed in 0.1.1; 0.1.0's engine aborted here).
      e.clear()
      assertTrue(e.error, e.evalText(ChatFormat.userTurn(ChatFormat.DEFAULT_SYSTEM, true,
        "Count from 1 to 500, one number per line, with nothing else.") + ChatFormat.answerPrefix(false)))
      val counting = SamplerSettings.PRISM_PLAIN.copy(presencePenalty = 0f)  // counting repeats digits
      val before = StringBuilder()
      assertFalse(e.generate(counting, 3000, 1) { before.append(it); true })
      assertEquals("the context is full", e.error)
      val stoppedAt = Regex("(\\d+)\\n").findAll(before).lastOrNull()?.groupValues?.get(1)?.toInt() ?: -1
      assertTrue(e.error, e.growContext(4096))
      val after = StringBuilder()
      assertTrue(e.error, e.generate(counting, 60, 1) { after.append(it); true })
      assertTrue("stopped at $stoppedAt, then: $after", stoppedAt > 0 && after.contains((stoppedAt + 2).toString()))

      Log.i("BonsaiEngineTest", "load %.1f s; read %d tokens at %.1f tok/s; wrote %d at %.1f tok/s; app memory %d MB; %d cores"
        .format(loadS, read.promptTokens, read.readTokS, wrote.genTokens, wrote.writeTokS, MemoryInfo.appPssMb(), BigCores.count))
    } finally {
      e.close()
    }
  }
}
