package io.github.lefevre7.bonsaichat.testutil

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import io.github.lefevre7.bonsaichat.BonsaiApp
import io.github.lefevre7.bonsaichat.ChatService
import io.github.lefevre7.bonsaichat.data.Catalog
import io.github.lefevre7.bonsaichat.data.Db
import io.github.lefevre7.bonsaichat.data.KvChoice
import io.github.lefevre7.bonsaichat.data.Message
import io.github.lefevre7.bonsaichat.data.ModelFile
import io.github.lefevre7.bonsaichat.data.ModelInfo
import io.github.lefevre7.bonsaichat.data.ModelStore
import io.github.lefevre7.bonsaichat.engine.EngineManager
import io.github.lefevre7.bonsaichat.engine.Llm
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.Executor
import org.json.JSONObject

/** Builders for test data (like StockSignal's TestDataBuilders). */
object TestData {
  val app: BonsaiApp get() = ApplicationProvider.getApplicationContext()

  val twoB: ModelInfo get() = Catalog.byId("2b")!!
  val fourB: ModelInfo get() = Catalog.byId("4b")!!

  /**
   * Makes a catalog model look downloaded: files of the exact published sizes that take no real
   * disk space. Only one byte, the last, is written; the rest is a hole in a sparse file.
   * Don't use RandomAccessFile.setLength here: on macOS it writes every byte, and 2026-12-29 a
   * test run wrote about 880 MB per test this way and filled the Mac's disk.
   */
  fun fakeDownload(store: ModelStore, m: ModelInfo, reader: Boolean = true) {
    for (f in listOfNotNull(m.model, m.reader.takeIf { reader })) {
      val path = store.file(f).toPath()
      FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.SPARSE).use {
        it.write(ByteBuffer.wrap(byteArrayOf(0)), f.bytes - 1)
      }
      check(diskKb(path.toFile()) < 1024) { "${f.name} took real disk space: the test would fill the disk" }
    }
  }

  /** Disk space a file really uses, in KB (du); 0 where du can't run. */
  private fun diskKb(file: File): Long = runCatching {
    val p = ProcessBuilder("du", "-k", file.path).redirectErrorStream(true).start()
    p.inputStream.bufferedReader().readText().trim().split(Regex("\\s+")).first().toLong().also { p.waitFor() }
  }.getOrDefault(0L)

  fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

  /** A small "model file" with a real checksum, for download and import tests. */
  fun tinyFile(name: String, content: ByteArray) = ModelFile(name, content.size.toLong(), sha256(content), "test/repo", "rev1")

  fun tinyModel(model: ModelFile, reader: ModelFile) =
    ModelInfo("tiny", "Tiny", model, reader, kvNumbersPerToken = 1024, fixedMb = 1, note = "for tests")

  /** A chat with a title and optional messages (role to text). */
  fun chat(db: Db, title: String = "", model: String = "2b", kv: KvChoice = KvChoice.Q4, system: String = "You are a helpful assistant.",
           vararg messages: Pair<String, String>): Long {
    val id = db.newChat(model, kv, system)
    if (title.isNotEmpty()) db.updateChat(id, ContentValues().apply { put("title", title) })
    for ((role, text) in messages) db.addMessage(Message(0, id, role, text))
    return id
  }

  fun stats(written: Int = 12, contextUsed: Int = 150, contextSize: Int = 8192) = JSONObject()
    .put("read_tokens", 40).put("read_tok_s", 77.3)
    .put("written_tokens", written).put("write_tok_s", 29.5)
    .put("first_token_s", 0.6)
    .put("context_used", contextUsed).put("context_size", contextSize)
    .put("model", "2b").put("kv", "4-bit").put("speed_mode", "Faster")
    .put("images", 0).put("image_tokens", 0)
    .put("app_memory_mb", 1234).put("stopped", false).put("hit_limit", false)

  /** A picture file (needs Robolectric's native graphics). */
  fun picture(dir: File, width: Int, height: Int, color: Int = Color.RED, name: String = "picture.png"): File {
    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    bmp.eraseColor(color)
    val f = File(dir, name)
    f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    return f
  }

  /** Runs work on the calling thread, so a test sees each turn finish before it goes on. */
  val sameThread = Executor { it.run() }

  /** An engine manager over a fake engine, on the test's thread, with fixed memory numbers. */
  fun engineManager(
    engine: Llm,
    app: BonsaiApp = this.app,
    models: ModelStore = app.models,
    availableMb: Long = 3000,
    onBusy: (Boolean, String) -> Unit = { _, _ -> },
    /** Memory Android reports, asked at each decision (a test can change it between turns). */
    memory: () -> Long = { availableMb },
    /** Runs the work at once by default; a test can queue it to see what waits. */
    worker: Executor = sameThread,
  ) = EngineManager(app, app.db, models, app.settings, onBusy = onBusy, isAppVisible = { app.visible },
                    onAnswerReady = { ChatService.answerReady(app, it) }, newEngine = { engine }, worker = worker,
                    availableMb = memory, appMemoryMb = { 1234 }, threads = 4)
}
