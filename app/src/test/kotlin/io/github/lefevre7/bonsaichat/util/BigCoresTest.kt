package io.github.lefevre7.bonsaichat.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Which cores llama.cpp runs on: those at 75% or more of the fastest core's top speed (kHz below). */
@RunWith(Parameterized::class)
class BigCoresTest(private val name: String, private val freqs: List<Long>, private val expected: Int) {
  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases() = listOf(
      // Galaxy S21 FE (Snapdragon 888): 4 × A55 1.80 GHz, 3 × A78 2.42 GHz, 1 × X1 2.84 GHz. 75% of 2.84 is 2.13.
      arrayOf<Any>("Snapdragon 888: the X1 and three A78s", listOf(1_804_800L, 1_804_800, 1_804_800, 1_804_800, 2_419_200, 2_419_200, 2_419_200, 2_841_600), 4),
      arrayOf<Any>("6 small and 2 big cores", listOf(2_000_000L, 2_000_000, 2_000_000, 2_000_000, 2_000_000, 2_000_000, 2_800_000, 2_800_000), 2),
      arrayOf<Any>("8 equal cores", List(8) { 2_000_000L }, 8),
      arrayOf<Any>("12 equal cores are capped at 8", List(12) { 2_000_000L }, 8),
      arrayOf<Any>("speeds unreadable: half the cores", List(8) { -1L }, 4),
      arrayOf<Any>("one core, speed unreadable", listOf(-1L), 1),
      arrayOf<Any>("no cores listed", emptyList<Long>(), 1),
      arrayOf<Any>("one unreadable core is left out", listOf(-1L, 2_000_000, 2_000_000), 2),
    )
  }

  @Test
  fun count() {
    assertEquals(name, expected, BigCores.countFrom(freqs))
  }
}

class BigCoresOnThisMachineTest {
  @Test
  fun `the live count is between 1 and 8`() {
    // On the JVM there is no /sys/devices/system/cpu/…/cpuinfo_max_freq, so this is half the cores.
    assertTrue(BigCores.count in 1..8)
  }
}
