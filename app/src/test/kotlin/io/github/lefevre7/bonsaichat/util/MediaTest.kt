package io.github.lefevre7.bonsaichat.util

import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.testutil.TestData
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MediaTest {
  private val app = TestData.app

  @Test
  fun `a picture becomes RGB bytes for the engine`() {
    val f = TestData.picture(app.cacheDir, 2, 1, Color.rgb(10, 20, 30))
    val img = Media.rgb(f)!!
    assertEquals(2 to 1, img.width to img.height)
    assertArrayEquals(byteArrayOf(10, 20, 30, 10, 20, 30), img.rgb)
  }

  @Test
  fun `a file that isn't a picture gives no RGB`() {
    val f = File(app.cacheDir, "notes.png").apply { writeText("not a picture") }
    assertNull(Media.rgb(f))
  }

  @Test
  fun `imported pictures are stored at most 1536 pixels on their longest side`() {
    val big = TestData.picture(app.cacheDir, 3200, 1600, Color.BLUE, "big.png")
    val stored = Media.importImage(app, Uri.fromFile(big))!!
    assertTrue(stored.path.startsWith(Media.imagesDir(app).path))
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(stored.path, o)
    assertEquals(1536 to 768, o.outWidth to o.outHeight)
  }

  @Test
  fun `small pictures keep their size`() {
    val small = TestData.picture(app.cacheDir, 640, 480, Color.GREEN, "small.png")
    val stored = Media.importImage(app, Uri.fromFile(small))!!
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(stored.path, o)
    assertEquals(640 to 480, o.outWidth to o.outHeight)
  }

  @Test
  fun `a picture that can't be read is skipped`() {
    assertNull(Media.importImage(app, Uri.fromFile(File(app.cacheDir, "missing.jpg"))))
  }

  @Test
  fun `thumbnails are shrunk by powers of two`() {
    val f = TestData.picture(app.cacheDir, 1024, 512, Color.BLACK, "t.png")
    val t = Media.thumbnail(f, 256)!!
    assertEquals(256 to 128, t.width to t.height)  // 1024 / 4
    assertNull(Media.thumbnail(File(app.cacheDir, "none.png")))
  }

  @Test
  fun `a text file is read with its name`() {
    val f = File(app.cacheDir, "shopping.txt").apply { writeText("milk\neggs") }
    val t = Media.readTextFile(app, Uri.fromFile(f))
    assertNotNull(t)
    assertEquals("shopping.txt", t!!.name)
    assertEquals("milk\neggs", t.text)
  }

  @Test
  fun `text files are capped at 2 MB`() {
    val f = File(app.cacheDir, "big.txt").apply { writeText("a".repeat(2_500_000)) }
    assertEquals(2_000_000, Media.readTextFile(app, Uri.fromFile(f))!!.text.length)
  }

  @Test
  fun `a file that can't be read gives nothing instead of crashing`() {
    assertNull(Media.readTextFile(app, Uri.fromFile(File(app.cacheDir, "gone.txt"))))
    val damaged = File(app.cacheDir, "damaged.pdf").apply { writeText("not a pdf") }
    assertNull(Media.readTextFile(app, Uri.fromFile(damaged)))
  }
}
