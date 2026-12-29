package io.github.lefevre7.bonsaichat.util

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import java.io.File

/**
 * The phone's "big" cores: those whose top speed is at least 75% of the fastest core's
 * (Snapdragon 888: the X1 and three A78s, not the four A55s). llama.cpp's threads wait for
 * each other, so a small core slows them all; on the S21 FE, 8 threads stalled.
 */
object BigCores {
  val count: Int by lazy {
    val n = Runtime.getRuntime().availableProcessors()
    val freqs = (0 until n).map { i ->
      runCatching { File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong() }
        .getOrDefault(-1L)
    }
    val top = freqs.maxOrNull() ?: -1L
    if (top <= 0) maxOf(1, n / 2) else freqs.count { it >= top * 3 / 4 }.coerceIn(1, 8)
  }
}

object MemoryInfo {
  /** Memory Android could give us now, in MB (free plus reclaimable), and the phone's total. */
  fun availableMb(c: Context): Long {
    val mi = ActivityManager.MemoryInfo()
    c.getSystemService(ActivityManager::class.java).getMemoryInfo(mi)
    return mi.availMem / 1_000_000
  }

  fun totalMb(c: Context): Long {
    val mi = ActivityManager.MemoryInfo()
    c.getSystemService(ActivityManager::class.java).getMemoryInfo(mi)
    return mi.totalMem / 1_000_000
  }

  /** This app's own memory (PSS, what Android's low-memory killer weighs), in MB. */
  fun appPssMb(): Long {
    val mi = Debug.MemoryInfo()
    Debug.getMemoryInfo(mi)
    return mi.totalPss / 1000L
  }

  fun freeStorageMb(c: Context): Long = c.filesDir.usableSpace / 1_000_000
}
