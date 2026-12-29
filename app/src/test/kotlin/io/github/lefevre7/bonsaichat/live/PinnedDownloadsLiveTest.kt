package io.github.lefevre7.bonsaichat.live

import io.github.lefevre7.bonsaichat.data.Catalog
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Opt-in, real network: checks that the pinned Hugging Face links still serve PrismML's files,
 * by asking each for its first 1,024 bytes only (no model is downloaded). Skipped unless run as
 *   ./gradlew testDebugUnitTest -Pbonsai.live=true --tests '*LiveTest'
 */
class PinnedDownloadsLiveTest {
  @Before
  fun optIn() = assumeTrue("live tests are opt-in (-Pbonsai.live=true)", System.getProperty("bonsai.live") == "true")

  @Test
  fun `each pinned file answers with its exact size and starts like a GGUF`() {
    for (f in Catalog.models.flatMap { listOf(it.model, it.reader) }) {
      val conn = URL(f.url).openConnection() as HttpURLConnection
      conn.setRequestProperty("Range", "bytes=0-1023")
      conn.setRequestProperty("User-Agent", "size-check")
      conn.connectTimeout = 15_000
      conn.readTimeout = 30_000
      assertEquals(f.name, 206, conn.responseCode)
      // "bytes 0-1023/517312992": the part after the slash is the whole file's size.
      val total = conn.getHeaderField("Content-Range")!!.substringAfter('/').toLong()
      assertEquals(f.name, f.bytes, total)
      val head = conn.inputStream.use { it.readNBytes(4) }
      assertEquals(f.name, "GGUF", String(head, Charsets.US_ASCII))
      conn.disconnect()
    }
  }
}
