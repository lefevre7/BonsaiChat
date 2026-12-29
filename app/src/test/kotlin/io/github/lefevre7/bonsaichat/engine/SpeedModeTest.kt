package io.github.lefevre7.bonsaichat.engine

import io.github.lefevre7.bonsaichat.data.KvChoice
import io.github.lefevre7.bonsaichat.data.SpeedMode
import io.github.lefevre7.bonsaichat.testutil.FakeLlm
import io.github.lefevre7.bonsaichat.testutil.TestData
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner

/**
 * "Faster" or "Less memory" (owner's answer 32A): Auto picks Faster when it fits in 90% of the
 * memory Android says is available, and says why. The 2B at 8K with Faster needs about 848 MB.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class SpeedModeTest(
  private val name: String,
  private val mode: SpeedMode,
  private val availableMb: Long,
  private val faster: Boolean,
  private val note: String,
) {
  companion object {
    @JvmStatic
    @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
    fun cases() = listOf(
      arrayOf<Any>("Auto with room", SpeedMode.AUTO, 3000L, true, "Faster (auto: needs about 848 MB, 3000 MB available)"),
      // 90% of 943 MB is 848.7 MB: just enough.
      arrayOf<Any>("Auto just fits", SpeedMode.AUTO, 943L, true, "Faster (auto: needs about 848 MB, 943 MB available)"),
      // 90% of 900 MB is 810 MB: not enough.
      arrayOf<Any>("Auto without room", SpeedMode.AUTO, 900L, false, "Less memory (auto: Faster needs about 848 MB, only 900 MB available)"),
      arrayOf<Any>("Faster chosen", SpeedMode.FASTER, 100L, true, "Faster (your setting)"),
      arrayOf<Any>("Less memory chosen", SpeedMode.LESS_MEMORY, 9000L, false, "Less memory (your setting)"),
    )
  }

  @Test
  fun choice() {
    val app = TestData.app
    TestData.fakeDownload(app.models, TestData.twoB)
    app.settings.update { it.copy(speedMode = mode) }
    val fake = FakeLlm()
    val m = TestData.engineManager(fake, availableMb = availableMb)
    m.send(app.db.newChat("2b", KvChoice.Q4, ""), "Hi", emptyList(), emptyList(), false)
    assertEquals(name, faster, fake.loadedRepack)
    assertEquals(name, note, m.speedNote.value)
    val stats = app.db.messages(app.db.chats().first().id).last().stats!!
    assertEquals(if (faster) "Faster" else "Less memory", stats.getString("speed_mode"))
  }
}
