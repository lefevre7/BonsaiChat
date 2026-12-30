package io.github.lefevre7.bonsaichat.data

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.testutil.TestData
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Downloads against a local HTTP server (MockWebServer), on a test dispatcher the test advances. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ModelStoreTest {
  private val app = TestData.app
  private val server = MockWebServer()
  private val modelBytes = ByteArray(300_000) { (it * 31 % 251).toByte() }
  private val readerBytes = "reader".repeat(1000).toByteArray()
  private val model = TestData.tinyFile("tiny-model.gguf", modelBytes)
  private val reader = TestData.tinyFile("tiny-mmproj.gguf", readerBytes)
  private val info = TestData.tinyModel(model, reader)
  private var started = 0
  private var idle = 0

  @Before
  fun start() = server.start()

  @After
  fun stop() = server.shutdown()

  private fun TestScope.store() = ModelStore(app, StandardTestDispatcher(testScheduler), known = listOf(model, reader))

  private fun ModelStore.fetch(withReader: Boolean = false) =
    download(info, withReader, server.url("/files/").toString(), onStart = { started++ }, onIdle = { idle++ })

  private fun body(b: ByteArray) = Buffer().write(b)

  @Test
  fun `a download is checked against its sha256 and kept`() = runTest {
    val store = store()
    server.enqueue(MockResponse().setBody(body(modelBytes)))
    val v0 = store.version.value
    store.fetch()
    assertTrue(store.busy)
    testScheduler.advanceUntilIdle()
    assertEquals("/files/tiny-model.gguf", server.takeRequest().path)
    assertTrue(store.has(model))
    assertArrayEquals(modelBytes, store.file(model).readBytes())
    assertFalse(File(store.dir, "tiny-model.gguf.part").exists())
    val d = store.downloads.value.getValue(model.name)
    assertTrue(d.finished)
    assertEquals(model.bytes, d.done)
    assertEquals(1 to 1, started to idle)
    assertEquals(v0 + 1, store.version.value)
    assertFalse(store.busy)
  }

  @Test
  fun `the image reader comes along when asked, and files already there are skipped`() = runTest {
    val store = store()
    server.enqueue(MockResponse().setBody(body(modelBytes)))
    server.enqueue(MockResponse().setBody(body(readerBytes)))
    store.fetch(withReader = true)
    testScheduler.advanceUntilIdle()
    assertTrue(store.has(model) && store.has(reader))
    assertTrue(store.hasModel(info))
    store.fetch(withReader = true)  // nothing left to fetch
    testScheduler.advanceUntilIdle()
    assertEquals(2, server.requestCount)
  }

  @Test
  fun `a file that doesn't match the checksum is deleted`() = runTest {
    val store = store()
    val bad = modelBytes.copyOf().also { it[1000] = (it[1000] + 1).toByte() }
    server.enqueue(MockResponse().setBody(body(bad)))
    store.fetch()
    testScheduler.advanceUntilIdle()
    assertFalse(store.file(model).exists())
    assertFalse(File(store.dir, "tiny-model.gguf.part").exists())
    assertTrue(store.downloads.value.getValue(model.name).error.contains("checksum"))
  }

  @Test
  fun `a stopped download resumes from where it got to`() = runTest {
    val store = store()
    val half = modelBytes.size / 2
    File(store.dir, "tiny-model.gguf.part").writeBytes(modelBytes.copyOfRange(0, half))
    server.enqueue(MockResponse().setResponseCode(206).setBody(body(modelBytes.copyOfRange(half, modelBytes.size))))
    store.fetch()
    testScheduler.advanceUntilIdle()
    assertEquals("bytes=$half-", server.takeRequest().getHeader("Range"))
    assertArrayEquals(modelBytes, store.file(model).readBytes())
  }

  @Test
  fun `a server that ignores the range sends the whole file, and that works too`() = runTest {
    val store = store()
    File(store.dir, "tiny-model.gguf.part").writeBytes(modelBytes.copyOfRange(0, 1000))
    server.enqueue(MockResponse().setResponseCode(200).setBody(body(modelBytes)))
    store.fetch()
    testScheduler.advanceUntilIdle()
    assertArrayEquals(modelBytes, store.file(model).readBytes())
  }

  @Test
  fun `a leftover part bigger than the file starts over`() = runTest {
    val store = store()
    File(store.dir, "tiny-model.gguf.part").writeBytes(ByteArray(modelBytes.size + 10))
    server.enqueue(MockResponse().setBody(body(modelBytes)))
    store.fetch()
    testScheduler.advanceUntilIdle()
    assertNull(server.takeRequest().getHeader("Range"))
    assertTrue(store.has(model))
  }

  @Test
  fun `an HTTP error is shown, not a crash`() = runTest {
    val store = store()
    server.enqueue(MockResponse().setResponseCode(404))
    store.fetch()
    testScheduler.advanceUntilIdle()
    assertEquals("the server answered HTTP 404", store.downloads.value.getValue(model.name).error)
    assertFalse(store.has(model))
  }

  @Test
  fun `a server that can't be reached is shown as an error`() = runTest {
    val store = store()
    val url = server.url("/files/").toString()
    server.shutdown()
    store.download(info, false, url, onStart = {}, onIdle = {})
    testScheduler.advanceUntilIdle()
    assertTrue(store.downloads.value.getValue(model.name).error.isNotEmpty())
  }

  @Test
  fun `Stop really stops a download and keeps the part for a resume`() {
    // Real threads here: the download runs on Dispatchers.IO while the test presses Stop.
    val store = ModelStore(app, Dispatchers.IO, known = listOf(model, reader))
    server.enqueue(MockResponse().setBody(body(modelBytes)).throttleBody(16 * 1024, 100, TimeUnit.MILLISECONDS))
    var idleCalls = 0
    store.download(info, false, server.url("/files/").toString(), onStart = {}, onIdle = { idleCalls++ })
    val part = File(store.dir, "tiny-model.gguf.part")
    waitFor { part.length() > 0 }
    store.cancel(model)
    waitFor { !store.busy }
    Thread.sleep(300)  // long enough for two more throttled chunks, had it gone on
    assertFalse(store.has(model))
    assertTrue(part.length() in 1 until model.bytes)
    assertEquals("stopped", store.downloads.value.getValue(model.name).error)
    assertEquals(1, idleCalls)
  }

  private fun waitFor(what: () -> Boolean) {
    val end = System.currentTimeMillis() + 10_000
    while (!what()) {
      check(System.currentTimeMillis() < end) { "timed out" }
      Thread.sleep(10)
    }
  }

  @Test
  fun `stop marks the download stopped`() = runTest {
    val store = store()
    store.cancel(model)
    assertEquals("stopped", store.downloads.value.getValue(model.name).error)
  }

  @Test
  fun `delete removes the files and their progress`() = runTest {
    val store = store()
    store.file(model).writeBytes(modelBytes)
    File(store.dir, "tiny-mmproj.gguf.part").writeBytes(ByteArray(10))
    store.cancel(reader)
    store.delete(info)
    assertFalse(store.file(model).exists())
    assertFalse(File(store.dir, "tiny-mmproj.gguf.part").exists())
    assertTrue(store.downloads.value.isEmpty())
  }

  @Test
  fun `import keeps PrismML's files only`() = runTest {
    val store = store()
    val good = File(app.cacheDir, "from-browser.gguf").apply { writeBytes(readerBytes) }
    assertEquals("imported tiny-mmproj.gguf", store.import(Uri.fromFile(good)))
    assertTrue(store.has(reader))
    val other = File(app.cacheDir, "something-else.gguf").apply { writeBytes(ByteArray(100)) }
    assertEquals("not one of PrismML's Bonsai 2 files this app knows (checked by sha256)", store.import(Uri.fromFile(other)))
    assertFalse(File(store.dir, "import.part").exists())
  }

  @Test
  fun `a file that can't be read is a message, not a crash`() = runTest {
    val store = store()
    val missing = Uri.fromFile(File(app.cacheDir, "gone.gguf"))
    assertTrue(store.import(missing).startsWith("couldn't import the file"))
    assertFalse(File(store.dir, "import.part").exists())
  }

  @Test
  fun `the real catalog, nothing downloaded on a new phone`() {
    assertTrue(app.models.downloaded().isEmpty())
    TestData.fakeDownload(app.models, TestData.twoB)
    assertEquals(listOf("2b"), app.models.downloaded().map { it.id })
  }

  @Test
  fun `a whole part from an earlier try is checked and kept without asking the server`() {
    // 0.2.0 and before asked for the bytes after the end, and servers answer that with HTTP 416, forever.
    runTest {
      val store = store()
      File(store.dir, "tiny-model.gguf.part").writeBytes(modelBytes)
      store.fetch()
      testScheduler.advanceUntilIdle()
      assertEquals(0, server.requestCount)
      assertTrue(store.has(model))
      assertTrue(store.downloads.value.getValue(model.name).finished)
    }
  }

  @Test
  fun `a whole part that doesn't match is deleted`() = runTest {
    val store = store()
    File(store.dir, "tiny-model.gguf.part").writeBytes(ByteArray(modelBytes.size))
    store.fetch()
    testScheduler.advanceUntilIdle()
    assertEquals(0, server.requestCount)
    assertFalse(File(store.dir, "tiny-model.gguf.part").exists())
    assertTrue(store.downloads.value.getValue(model.name).error.contains("checksum"))
  }

  @Test
  fun `cancelAll stops every download (the notification's Stop)`() {
    val store = ModelStore(app, Dispatchers.IO, known = listOf(model, reader))
    server.enqueue(MockResponse().setBody(body(modelBytes)).throttleBody(16 * 1024, 100, TimeUnit.MILLISECONDS))
    server.enqueue(MockResponse().setBody(body(readerBytes)).throttleBody(1024, 100, TimeUnit.MILLISECONDS))
    store.download(info, true, server.url("/files/").toString(), onStart = {}, onIdle = {})
    waitFor { File(store.dir, "tiny-model.gguf.part").length() > 0 }
    store.cancelAll()
    waitFor { !store.busy }
    assertFalse(store.has(model) || store.has(reader))
    assertEquals("stopped", store.downloads.value.getValue(model.name).error)
  }
}
