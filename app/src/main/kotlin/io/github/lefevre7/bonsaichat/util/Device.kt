package io.github.lefevre7.bonsaichat.util

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.storage.StorageManager
import java.io.File

/**
 * The phone's "big" cores: those whose top speed is at least 75% of the fastest core's
 * (Snapdragon 888: the X1 and three A78s, not the four A55s). llama.cpp's threads wait for
 * each other, so a small core slows them all; on the S21 FE, 8 threads stalled.
 */
object BigCores {
  val count: Int by lazy {
    val n = Runtime.getRuntime().availableProcessors()
    countFrom((0 until n).map { i ->
      runCatching { File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong() }
        .getOrDefault(-1L)
    })
  }

  /** Cores at 75% or more of the top speed (1 to 8); half the cores when no speed can be read (-1). */
  fun countFrom(maxFreqs: List<Long>): Int {
    val top = maxFreqs.maxOrNull() ?: -1L
    return if (top <= 0) maxOf(1, maxFreqs.size / 2) else maxFreqs.count { it >= top * 3 / 4 }.coerceIn(1, 8)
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

  /** Storage the app can use now, in MB, counting other apps' caches Android would clear for it. */
  fun freeStorageMb(c: Context): Long = runCatching {
    val sm = c.getSystemService(StorageManager::class.java)
    sm.getAllocatableBytes(sm.getUuidForPath(c.filesDir)) / 1_000_000
  }.getOrElse { c.filesDir.usableSpace / 1_000_000 }
}
