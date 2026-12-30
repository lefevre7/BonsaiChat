package io.github.lefevre7.bonsaichat.data

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** One file PrismML publishes, pinned to a commit and checked by sha256. */
data class ModelFile(val name: String, val bytes: Long, val sha256: String, val repo: String, val revision: String) {
  val url: String get() = "https://huggingface.co/$repo/resolve/$revision/$name"
}

/** A Bonsai 2 model: its language-model file and its image reader. */
data class ModelInfo(
  val id: String,
  val title: String,
  val model: ModelFile,
  val reader: ModelFile,
  val kvNumbersPerToken: Int,  // full-attention layers × KV heads × head size × (keys + values)
  val fixedMb: Int,            // the linear-attention layers' fixed state
  val note: String,
)

object Catalog {
  private const val R2 = "prism-ml/Ternary-Bonsai-2-2B-gguf"
  private const val REV2 = "a6032a5089ac27e96be3a80c7b42d1ad0bd89887"
  private const val R4 = "prism-ml/Ternary-Bonsai-2-4B-gguf"
  private const val REV4 = "50ebba61be85e5be07e8083db468ace0fc1bac43"

  val models = listOf(
    ModelInfo(
      "2b", "Bonsai 2 2B",
      ModelFile("Ternary-Bonsai-2-2B-PQ2_0.gguf", 517_312_992,
                "d5f01a4ecaf49239653308ee732ad1a0c5f802c0ddb997549fc7b694c8b45928", R2, REV2),
      ModelFile("Ternary-Bonsai-2-2B-mmproj-Q8_0.gguf", 364_664_352,
                "ac9934e8d7966d0d62442c202ec8fdad99a045dea79366c1a4a246a46f5c0533", R2, REV2),
      kvNumbersPerToken = 6 * 2 * 256 * 2, fixedMb = 20,
      note = "Faster and smaller. On a Galaxy S21 FE: reads about 75 and writes about 25–30 tokens per second (a token is about ¾ of a word).",
    ),
    ModelInfo(
      "4b", "Bonsai 2 4B",
      ModelFile("Ternary-Bonsai-2-4B-PQ2_0-MTP-Q8_0.gguf", 1_274_642_176,
                "0acf517de1dc3d85c403a60df6b8b07a4878ac174f368d4390be98406a4d6c0d", R4, REV4),
      ModelFile("Ternary-Bonsai-2-4B-mmproj-Q8_0.gguf", 366_894_624,
                "db939d5f9b7014137810205e91d05e5f54afd72b0b3af9d33bd7d82f7906a55d", R4, REV4),
      kvNumbersPerToken = 8 * 4 * 256 * 2, fixedMb = 53,
      note = "Smarter: 103 of 114 checks on our test prompts, against the 2B's 95. Needs about twice the memory and is slower.",
    ),
  )

  fun byId(id: String) = models.firstOrNull { it.id == id }
}

/** Download progress of one file. */
data class Download(val file: String, val done: Long, val total: Long, val error: String = "", val finished: Boolean = false)

/**
 * Model files on the phone: downloads from Hugging Face (or a computer on the same Wi-Fi),
 * imports from the phone's storage, deletion. Every file is checked against PrismML's sha256.
 */
class ModelStore(
  private val c: Context,
  dispatcher: CoroutineDispatcher = Dispatchers.IO,
  /** The files import() accepts (tests pass small ones). */
  private val known: List<ModelFile> = Catalog.models.flatMap { listOf(it.model, it.reader) },
) {
  val dir = File(c.filesDir, "models").apply { mkdirs() }
  private val scope = CoroutineScope(SupervisorJob() + dispatcher)
  private val jobs = ConcurrentHashMap<String, Job>()  // touched from the screen and from download threads
  private val _downloads = MutableStateFlow<Map<String, Download>>(emptyMap())
  val downloads: StateFlow<Map<String, Download>> = _downloads
  private val _version = MutableStateFlow(0)
  /** Changes whenever files appear or disappear, so screens can refresh. */
  val version: StateFlow<Int> = _version

  fun file(f: ModelFile) = File(dir, f.name)
  fun has(f: ModelFile) = file(f).length() == f.bytes
  fun hasModel(m: ModelInfo) = has(m.model)
  fun downloaded(): List<ModelInfo> = Catalog.models.filter { hasModel(it) }
  val busy: Boolean get() = jobs.values.any { it.isActive }

  /** Downloads a model and (if asked) its image reader. source = "" for Hugging Face, else a Wi-Fi server URL. */
  fun download(m: ModelInfo, withReader: Boolean, source: String, onStart: () -> Unit, onIdle: () -> Unit) {
    val files = listOfNotNull(m.model, m.reader.takeIf { withReader }).filter { !has(it) }
    for (f in files) {
      if (jobs[f.name]?.isActive == true) continue
      onStart()
      val job = scope.launch(start = CoroutineStart.LAZY) {
        try {
          fetch(f, if (source.isBlank()) f.url else source.trimEnd('/') + "/" + f.name)
        } finally {
          // Leave the list first: a download still in it counts as busy, and then onIdle never came.
          jobs.remove(f.name)
          if (!busy) onIdle()
        }
      }
      jobs[f.name] = job
      job.start()
    }
  }

  fun cancel(f: ModelFile) {
    jobs[f.name]?.cancel()
    set(f.name) { it.copy(error = "stopped") }
  }

  /** Stops every download (the notification's Stop, owner's answer 4A). */
  fun cancelAll() {
    for (f in Catalog.models.flatMap { listOf(it.model, it.reader) } + known) if (jobs[f.name]?.isActive == true) cancel(f)
  }

  fun delete(m: ModelInfo) {
    for (f in listOf(m.model, m.reader)) {
      cancel(f)
      file(f).delete()
      File(dir, f.name + ".part").delete()
    }
    _downloads.update { it - m.model.name - m.reader.name }
    _version.update { it + 1 }
  }

  // The model and its image reader download side by side: every change is an atomic update.
  private fun set(name: String, change: (Download) -> Download) {
    _downloads.update { all -> all + (name to change(all[name] ?: Download(name, 0, 0))) }
  }

  /** Keeps [part] as [f] when it's whole and matches PrismML's sha256; otherwise deletes it. */
  private fun finish(f: ModelFile, part: File, got: String) {
    if (part.length() != f.bytes || got != f.sha256) {
      part.delete()
      set(f.name) { it.copy(error = "the file didn't match PrismML's checksum; deleted it, try again") }
      return
    }
    part.renameTo(file(f))
    set(f.name) { it.copy(done = f.bytes, finished = true) }
    _version.update { it + 1 }
  }

  private fun hex(d: MessageDigest) = d.digest().joinToString("") { "%02x".format(it) }

  private suspend fun fetch(f: ModelFile, url: String) {
    val part = File(dir, f.name + ".part")
    val digest = MessageDigest.getInstance("SHA-256")
    set(f.name) { Download(f.name, part.length(), f.bytes) }
    try {
      // Resume: hash what's already there, then ask for the rest.
      if (part.length() > f.bytes) part.delete()
      if (part.exists()) part.inputStream().use { input ->
        val buf = ByteArray(1 shl 20)
        while (true) {
          val n = input.read(buf)
          if (n < 0) break
          digest.update(buf, 0, n)
        }
      }
      // A whole part from an earlier try (stopped or closed just before it was kept): there's
      // nothing left to ask for, and a server answers such a range with HTTP 416.
      if (part.length() == f.bytes) {
        finish(f, part, hex(digest))
        return
      }
      val conn = URL(url).openConnection() as HttpURLConnection
      try {
        conn.connectTimeout = 15_000
        conn.readTimeout = 60_000
        conn.instanceFollowRedirects = true
        if (part.length() > 0) conn.setRequestProperty("Range", "bytes=${part.length()}-")
        val code = conn.responseCode
        if (code == 200 && part.length() > 0) {
          // The server ignored the range: start over.
          part.delete()
          digest.reset()
        } else if (code != 200 && code != 206) {
          set(f.name) { it.copy(error = "the server answered HTTP $code") }
          return
        }
        receive(f, part, conn, digest)
      } finally {
        conn.disconnect()
      }
      if (!currentCoroutineContext().isActive) return  // stopped: the part stays for a resume
      finish(f, part, hex(digest))
    } catch (t: Throwable) {
      set(f.name) { it.copy(error = t.message ?: t.toString()) }
    }
  }

  private suspend fun receive(f: ModelFile, part: File, conn: HttpURLConnection, digest: MessageDigest) {
    RandomAccessFile(part, "rw").use { out ->
      out.seek(part.length())
      conn.inputStream.use { input ->
        val buf = ByteArray(1 shl 20)
        var done = part.length()
        var shown = 0L
        while (true) {
          // This download's own job (Stop cancels it); the store's scope is never cancelled.
          if (!currentCoroutineContext().isActive) return  // stopped: the part stays for a resume
          val n = input.read(buf)
          if (n < 0) break
          out.write(buf, 0, n)
          digest.update(buf, 0, n)
          done += n
          if (done - shown >= (4 shl 20)) {
            shown = done
            set(f.name) { it.copy(done = done) }
          }
        }
      }
    }
  }

  /**
   * Copies a file from the phone's storage; keeps it only if it is one of PrismML's files.
   * Returns what happened, in words: a file that can't be read or a full phone is a message, not a crash.
   */
  fun import(uri: Uri): String {
    val tmp = File(dir, "import.part")
    return try {
      val digest = MessageDigest.getInstance("SHA-256")
      val input = c.contentResolver.openInputStream(uri) ?: return "couldn't open the file"
      input.use {
        tmp.outputStream().use { out ->
          val buf = ByteArray(1 shl 20)
          while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            digest.update(buf, 0, n)
          }
        }
      }
      val sha = hex(digest)
      val match = known.firstOrNull { it.sha256 == sha && it.bytes == tmp.length() }
      if (match == null) {
        tmp.delete()
        return "not one of PrismML's Bonsai 2 files this app knows (checked by sha256)"
      }
      tmp.renameTo(file(match))
      _version.update { it + 1 }
      "imported ${match.name}"
    } catch (e: Exception) {
      tmp.delete()
      "couldn't import the file: ${e.message ?: e.toString()}"
    }
  }
}
