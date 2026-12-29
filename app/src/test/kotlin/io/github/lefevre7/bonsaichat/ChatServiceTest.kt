package io.github.lefevre7.bonsaichat

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.data.ModelStore
import io.github.lefevre7.bonsaichat.engine.EngineManager
import io.github.lefevre7.bonsaichat.testutil.TestData
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowPowerManager

/** The foreground service that keeps answers and downloads going in the background (owner's answer 20). */
@RunWith(AndroidJUnit4::class)
class ChatServiceTest {
  private val app = TestData.app

  private fun start(title: String) =
    Robolectric.buildService(ChatService::class.java, Intent(app, ChatService::class.java).putExtra("title", title))
      .create().startCommand(0, 1)

  @Test
  fun `working shows an ongoing notification with a Stop button and holds a wake lock`() {
    val service = start("Writing an answer").get()
    val n = shadowOf(service).lastForegroundNotification
    assertEquals("Writing an answer", n.extras.getString(Notification.EXTRA_TEXT))
    assertEquals("Bonsai Chat", n.extras.getString(Notification.EXTRA_TITLE))
    assertEquals("Stop", n.actions.single().title)
    assertNotEquals(0, n.flags and Notification.FLAG_ONGOING_EVENT)
    assertTrue(ShadowPowerManager.getLatestWakeLock().isHeld)
  }

  @Test
  fun `the engine going idle ends the service when nothing is downloading`() {
    val controller = start("Writing an answer")
    controller.withIntent(Intent(app, ChatService::class.java).setAction("idle").putExtra("who", "engine")).startCommand(0, 2)
    assertTrue(shadowOf(controller.get()).isStoppedBySelf)
    assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
  }

  @Test
  fun `the engine going idle keeps the service while a model downloads`() {
    app.models = mockk<ModelStore>(relaxed = true) { every { busy } returns true }
    val controller = start("Downloading Bonsai 2 2B")
    controller.withIntent(Intent(app, ChatService::class.java).setAction("idle").putExtra("who", "engine")).startCommand(0, 2)
    assertFalse(shadowOf(controller.get()).isStoppedBySelf)
  }

  @Test
  fun `downloads going idle keep the service while the engine writes`() {
    app.engine = mockk<EngineManager>(relaxed = true) { every { busyChat } returns MutableStateFlow(7L) }
    val controller = start("Writing an answer")
    controller.withIntent(Intent(app, ChatService::class.java).setAction("idle").putExtra("who", "downloads")).startCommand(0, 2)
    assertFalse(shadowOf(controller.get()).isStoppedBySelf)
  }

  @Test
  fun `Stop in the notification stops the engine`() {
    app.engine = mockk(relaxed = true)
    val controller = start("Writing an answer")
    controller.withIntent(Intent(app, ChatService::class.java).setAction("stop")).startCommand(0, 2)
    verify { app.engine.stop() }
  }

  @Test
  fun `destroying the service lets go of the wake lock`() {
    val controller = start("Writing an answer")
    controller.destroy()
    assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
  }

  @Test
  fun `start and idle send the right intents`() {
    ChatService.start(app, "Downloading")
    val started = shadowOf(app).nextStartedService
    assertEquals("Downloading", started.getStringExtra("title"))
    ChatService.idle(app, "downloads")
    val idle = shadowOf(app).nextStartedService
    assertEquals("idle" to "downloads", idle.action to idle.getStringExtra("who"))
  }

  @Test
  fun `an answer finished in the background says so`() {
    ChatService.answerReady(app, "Trip plans")
    val nm = shadowOf(app.getSystemService(NotificationManager::class.java))
    val n = nm.getNotification(2)
    assertEquals("Answer ready", n.extras.getString(Notification.EXTRA_TITLE))
    assertEquals("Trip plans", n.extras.getString(Notification.EXTRA_TEXT))
    ChatService.answerReady(app, "")
    assertEquals("Bonsai Chat", nm.getNotification(2).extras.getString(Notification.EXTRA_TEXT))
  }
}
