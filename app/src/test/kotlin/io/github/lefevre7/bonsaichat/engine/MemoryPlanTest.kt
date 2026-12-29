package io.github.lefevre7.bonsaichat.engine

import io.github.lefevre7.bonsaichat.data.Catalog
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The memory estimates, worked out by hand (MB = 1,000,000 bytes):
 *   weights (×1.25 for Faster) + KV cache + fixed state + 30 + 0.4 per 1,000 tokens
 *   + image reader (file + 150) + 120.
 * 2B: 517.312992 MB of weights, 6 layers × 2 KV heads × 256 × 2 = 6,144 cache numbers per token, 20 MB fixed.
 * 4B: 1,274.642176 MB, 8 × 4 × 256 × 2 = 16,384 numbers per token, 53 MB fixed.
 * A q4_0 number takes 18/32 bytes, q8_0 34/32, f16 2.
 */
@RunWith(Parameterized::class)
class MemoryPlanTest(
  private val name: String,
  private val model: String,
  private val faster: Boolean,
  private val kvK: String,
  private val kvV: String,
  private val nCtx: Int,
  private val reader: Boolean,
  private val expectedMb: Double,
) {
  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases() = listOf(
      // 646.64124 + 28.311552 + 20 + 30 + 3.2768 + 120
      arrayOf<Any>("2B Faster 4-bit 8K", "2b", true, "q4_0", "q4_0", 8192, false, 848.229592),
      // 517.312992 + 28.311552 + 20 + 30 + 3.2768 + 120
      arrayOf<Any>("2B Less memory 4-bit 8K", "2b", false, "q4_0", "q4_0", 8192, false, 718.901344),
      // 646.64124 + 345.6 + 20 + 30 + 40 + (364.664352 + 150) + 120
      arrayOf<Any>("2B Faster 4-bit 100K with pictures", "2b", true, "q4_0", "q4_0", 100_000, true, 1716.905592),
      // 646.64124 + 213.909504 + 20 + 30 + 13.1072 + 120
      arrayOf<Any>("2B Faster 8-bit 32K", "2b", true, "q8_0", "q8_0", 32768, false, 1043.657944),
      // 1593.30272 + 75.497472 + 53 + 30 + 3.2768 + 120
      arrayOf<Any>("4B Faster 4-bit 8K", "4b", true, "q4_0", "q4_0", 8192, false, 1875.076992),
      // 1274.642176 + 1331.2 + 53 + 30 + 40 + (366.894624 + 150) + 120
      arrayOf<Any>("4B Less memory 8-bit keys 100K with pictures", "4b", false, "q8_0", "q4_0", 100_000, true, 3365.7368),
    )
  }

  @Test
  fun estimate() {
    val m = Catalog.byId(model)!!
    assertEquals(name, expectedMb, MemoryPlan.estimateMb(m, faster, kvK, kvV, nCtx, reader), 1e-6)
  }
}

class KvCacheSizeTest {
  @Test
  fun `cache sizes per chat`() {
    val twoB = Catalog.byId("2b")!!
    val fourB = Catalog.byId("4b")!!
    // 3,072 keys + 3,072 values per token at 18/32 bytes: 3,456 bytes a token.
    assertEquals(345.6, MemoryPlan.kvMb(twoB, "q4_0", "q4_0", 100_000), 1e-9)
    assertEquals(28.311552, MemoryPlan.kvMb(twoB, "q4_0", "q4_0", 8192), 1e-9)
    assertEquals(921.6, MemoryPlan.kvMb(fourB, "q4_0", "q4_0", 100_000), 1e-9)
    assertEquals(53.477376, MemoryPlan.kvMb(twoB, "q8_0", "q8_0", 8192), 1e-9)
    assertEquals(100.663296, MemoryPlan.kvMb(twoB, "f16", "f16", 8192), 1e-9)
  }

  @Test
  fun `chats grow through three sizes`() {
    assertEquals(listOf(8192, 32768, 100_000), MemoryPlan.sizes)
  }
}
