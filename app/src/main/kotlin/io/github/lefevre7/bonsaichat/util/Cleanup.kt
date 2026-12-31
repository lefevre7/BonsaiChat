package io.github.lefevre7.bonsaichat.util

import io.github.lefevre7.bonsaichat.data.Db
import java.io.File

/** Removes files that nothing uses any more, as the app starts. */
object Cleanup {
  /** Files younger than this are left alone: a share or a camera photo may be on its way into a chat. */
  const val GRACE_MS = 60 * 60 * 1000L

  /**
   * Deletes:
   *  - snapshots (chats/<id>.snap) a turn left when the app was closed mid-answer, up to the size
   *    of the chat's memory each (no turn runs while the app starts);
   *  - pictures no message uses (removed from a composer, or a draft the app was closed with);
   *  - camera photos already copied into the app.
   * Returns how many files went.
   */
  fun leftovers(db: Db, filesDir: File, cacheDir: File, now: Long = System.currentTimeMillis()): Int {
    var n = 0
    db.memory.dir().listFiles()?.filter { it.name.endsWith(".snap") }?.forEach { if (it.delete()) n++ }
    val used = db.allImagePaths()
    File(filesDir, "images").listFiles()?.forEach {
      if (it.path !in used && now - it.lastModified() > GRACE_MS && it.delete()) n++
    }
    File(cacheDir, "camera").listFiles()?.forEach { if (now - it.lastModified() > GRACE_MS && it.delete()) n++ }
    return n
  }
}
