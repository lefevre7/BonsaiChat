package io.github.lefevre7.bonsaichat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogTest {
  private val all = Catalog.models.flatMap { listOf(it.model, it.reader) }

  @Test
  fun `two models, each with its image reader`() {
    assertEquals(listOf("2b", "4b"), Catalog.models.map { it.id })
    assertEquals("Bonsai 2 2B", Catalog.byId("2b")!!.title)
    assertNull(Catalog.byId("7b"))
  }

  @Test
  fun `downloads are pinned to a commit of PrismML's repositories`() {
    assertEquals(
      "https://huggingface.co/prism-ml/Ternary-Bonsai-2-2B-gguf/resolve/a6032a5089ac27e96be3a80c7b42d1ad0bd89887/Ternary-Bonsai-2-2B-PQ2_0.gguf",
      Catalog.byId("2b")!!.model.url,
    )
    for (f in all) {
      assertTrue(f.url, f.url.startsWith("https://huggingface.co/prism-ml/Ternary-Bonsai-2-"))
      assertEquals(f.name, 40, f.revision.length)  // a full git commit id, not a branch
      assertTrue(f.url, f.url.endsWith("/resolve/${f.revision}/${f.name}"))
    }
  }

  @Test
  fun `every file has a sha256 and its exact size`() {
    for (f in all) {
      assertTrue(f.name, Regex("[0-9a-f]{64}").matches(f.sha256))
      assertTrue(f.name, f.bytes > 300_000_000)
    }
    assertEquals(all.size, all.map { it.sha256 }.toSet().size)
    assertEquals(517_312_992L, Catalog.byId("2b")!!.model.bytes)
    assertEquals(1_274_642_176L, Catalog.byId("4b")!!.model.bytes)
  }

  @Test
  fun `cache numbers per token match the models' shapes`() {
    assertEquals(6 * 2 * 256 * 2, Catalog.byId("2b")!!.kvNumbersPerToken)
    assertEquals(8 * 4 * 256 * 2, Catalog.byId("4b")!!.kvNumbersPerToken)
    assertEquals(20, Catalog.byId("2b")!!.fixedMb)
    assertEquals(53, Catalog.byId("4b")!!.fixedMb)
  }

  @Test
  fun `KV choices map back from their types, with 4-bit as the fallback`() {
    assertEquals(KvChoice.Q8K_Q4V, KvChoice.of("q8_0", "q4_0"))
    assertEquals(KvChoice.Q8, KvChoice.of("q8_0", "q8_0"))
    assertEquals(KvChoice.Q4, KvChoice.of("f16", "f16"))
  }
}
