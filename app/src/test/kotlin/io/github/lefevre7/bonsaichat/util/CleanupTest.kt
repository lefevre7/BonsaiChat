package io.github.lefevre7.bonsaichat.util

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.data.Message
import io.github.lefevre7.bonsaichat.testutil.TestData
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Files nothing uses are removed as the app starts; anything in use, or new, stays. */
@RunWith(AndroidJUnit4::class)
class CleanupTest {
  private val app = TestData.app
  private val db = app.db
  private val now = 10 * Cleanup.GRACE_MS

  // The app runs the same cleanup as it starts, at the real time: let it finish before the test's files exist.
  @Before
  fun waitForStartupCleanup() = app.startupCleanup.join()

  private fun file(dir: File, name: String, age: Long) =
    File(dir, name).apply { parentFile!!.mkdirs(); writeText("x"); setLastModified(now - age) }

  @Test
  fun `leftover snapshots, unused pictures and copied camera photos go`() {
    val images = File(app.filesDir, "images")
    val camera = File(app.cacheDir, "camera")
    val snap = file(db.memory.dir(), "7.snap", 0)
    val state = file(db.memory.dir(), "7.state", 0)
    val used = file(images, "used.jpg", 2 * Cleanup.GRACE_MS)
    val unused = file(images, "unused.jpg", 2 * Cleanup.GRACE_MS)
    val fresh = file(images, "fresh.jpg", 1000)  // may be a share on its way into a chat
    val oldPhoto = file(camera, "photo-1.jpg", 2 * Cleanup.GRACE_MS)
    val newPhoto = file(camera, "photo-2.jpg", 1000)
    db.addMessage(Message(0, TestData.chat(db), "user", "Look", images = listOf(used.path)))

    assertEquals(3, Cleanup.leftovers(db, app.filesDir, app.cacheDir, now))
    assertFalse(snap.exists() || unused.exists() || oldPhoto.exists())
    assertTrue(state.exists() && used.exists() && fresh.exists() && newPhoto.exists())
  }

  @Test
  fun `nothing to clean is fine`() {
    assertEquals(0, Cleanup.leftovers(db, app.filesDir, app.cacheDir, now))
  }
}
