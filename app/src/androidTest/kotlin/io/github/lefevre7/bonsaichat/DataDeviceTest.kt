package io.github.lefevre7.bonsaichat

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.util.Media
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Storage on a real phone: the chat database's shape, and reading PDFs with Android's own reader. */
@RunWith(AndroidJUnit4::class)
class DataDeviceTest {
  private val app: BonsaiApp get() = ApplicationProvider.getApplicationContext()

  /**
   * The database as version 1 created it. Like StockSignal's migration test: a change to the
   * tables must raise the version and add an onUpgrade step, and then this test changes too.
   */
  @Test
  fun chatDatabaseVersion1Schema() {
    val db = app.db.readableDatabase
    assertEquals(1, db.version)
    fun columns(table: String) = db.rawQuery("PRAGMA table_info($table)", null).use { c ->
      buildList { while (c.moveToNext()) add(c.getString(1)) }
    }
    assertEquals(listOf("id", "title", "model", "kv_k", "kv_v", "n_ctx", "think", "system", "created", "updated", "n_past"),
                 columns("chats"))
    assertEquals(listOf("id", "chat_id", "role", "text", "thinking", "images", "files", "stats", "created"), columns("messages"))
    val indexes = db.rawQuery("PRAGMA index_list(messages)", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(1)) } }
    assertTrue(indexes.toString(), "messages_chat" in indexes)
  }

  @Test
  fun pdfTextIsReadWithAndroidsReader() {
    val f = File(app.cacheDir, "check.pdf")
    PdfDocument().apply {
      for (n in 1..2) {
        val page = startPage(PdfDocument.PageInfo.Builder(300, 200, n).create())
        page.canvas.drawText("Bonsai PDF check page $n", 20f, 100f, Paint().apply { textSize = 16f })
        finishPage(page)
      }
      f.outputStream().use { writeTo(it) }
      close()
    }
    val t = Media.readTextFile(app, Uri.fromFile(f))!!
    assertEquals("check.pdf", t.name)
    assertTrue(t.text, t.text.contains("Bonsai PDF check page 1"))
    assertTrue(t.text, t.text.contains("Bonsai PDF check page 2"))
    assertEquals("", t.note)
  }

  @Test
  fun aDamagedPdfGivesNothingInsteadOfCrashing() {
    val f = File(app.cacheDir, "damaged.pdf").apply { writeText("%PDF-1.7 not really") }
    assertNull(Media.readTextFile(app, Uri.fromFile(f)))
  }
}
