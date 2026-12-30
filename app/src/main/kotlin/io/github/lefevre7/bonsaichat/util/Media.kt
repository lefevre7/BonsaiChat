package io.github.lefevre7.bonsaichat.util

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import android.provider.OpenableColumns
import io.github.lefevre7.bonsaichat.engine.RgbImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.UUID

/** A text attachment: a file's name and its text. */
data class TextFile(val name: String, val text: String, val note: String = "")

object Media {
  /** Longest side kept for a stored picture; the image reader shrinks it further to its token budget. */
  private const val MAX_SIDE = 1536

  /**
   * Most text one message can carry, files included: about 90K tokens, what the biggest chat
   * (100K) can read with room to answer (owner's answer 2A). It also keeps each saved message
   * well under the 2 MB Android can read back from one database row.
   */
  const val MAX_MESSAGE_CHARS = 350_000

  /** Most text one file keeps: a message's limit less room for the question asked about it. */
  const val MAX_FILE_CHARS = 340_000
  const val CUT_NOTE = "Cut to the first 340,000 characters (about 85K tokens), so it fits in a message with your question."

  fun imagesDir(c: Context) = File(c.filesDir, "images").apply { mkdirs() }

  /** Copies a picture into the app (rotated upright, at most 1536 px on its longest side) and returns the file. */
  fun importImage(c: Context, uri: Uri): File? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
    val bmp = c.contentResolver.openInputStream(uri)?.use {
      BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: return null
    val rotation = c.contentResolver.openInputStream(uri)?.use {
      when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
      }
    } ?: 0f
    var out = bmp
    val scale = MAX_SIDE.toFloat() / maxOf(bmp.width, bmp.height)
    if (rotation != 0f || scale < 1f) {
      val m = Matrix().apply {
        if (scale < 1f) postScale(scale, scale)
        if (rotation != 0f) postRotate(rotation)
      }
      out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }
    val f = File(imagesDir(c), "${UUID.randomUUID()}.jpg")
    f.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 92, it) }
    f
  }.getOrNull()

  /** A stored picture as RGB bytes for the engine. */
  fun rgb(file: File): RgbImage? {
    val bmp = BitmapFactory.decodeFile(file.path) ?: return null
    val px = IntArray(bmp.width * bmp.height)
    bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
    val rgb = ByteArray(px.size * 3)
    for (i in px.indices) {
      val p = px[i]
      rgb[i * 3] = (p shr 16 and 0xFF).toByte()
      rgb[i * 3 + 1] = (p shr 8 and 0xFF).toByte()
      rgb[i * 3 + 2] = (p and 0xFF).toByte()
    }
    return RgbImage(bmp.width, bmp.height, rgb)
  }

  fun thumbnail(file: File, side: Int = 256): Bitmap? = runCatching {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, o)
    var sample = 1
    while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= side) sample *= 2
    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
  }.getOrNull()

  fun displayName(c: Context, uri: Uri): String =
    c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
      if (it.moveToFirst()) it.getString(0) else null
    } ?: uri.lastPathSegment ?: "file"

  /**
   * Reads a text or PDF attachment (owner's answer 19B), cut to [MAX_FILE_CHARS] with a note.
   * Null when the file can't be read (gone, no permission, a damaged or password-protected PDF).
   */
  fun readTextFile(c: Context, uri: Uri): TextFile? = runCatching { readOrThrow(c, uri) }.getOrNull()

  /** A text attachment, cut to [MAX_FILE_CHARS] with a note when it's longer. */
  fun capped(name: String, text: String, note: String = "", cut: Boolean = false): TextFile =
    if (cut || text.length > MAX_FILE_CHARS) {
      TextFile(name, text.take(MAX_FILE_CHARS), listOf(note, CUT_NOTE).filter { it.isNotEmpty() }.joinToString(" "))
    } else TextFile(name, text, note)

  private fun readOrThrow(c: Context, uri: Uri): TextFile? {
    val name = displayName(c, uri)
    val type = c.contentResolver.getType(uri) ?: ""
    if (type == "application/pdf" || name.endsWith(".pdf", ignoreCase = true)) return readPdf(c, uri, name)
    // At most 4 bytes per character in UTF-8: enough bytes for MAX_FILE_CHARS characters.
    val (bytes, more) = c.contentResolver.openInputStream(uri)?.use { readUpTo(it, MAX_FILE_CHARS * 4) } ?: return null
    return capped(name, String(bytes, Charsets.UTF_8), cut = more)
  }

  /** Up to [max] bytes, and whether the stream had more. (InputStream.readNBytes needs Android 13.) */
  internal fun readUpTo(input: InputStream, max: Int): Pair<ByteArray, Boolean> {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (out.size() < max) {
      val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
      if (n < 0) return out.toByteArray() to false
      out.write(buf, 0, n)
    }
    return out.toByteArray() to (input.read() >= 0)
  }

  /**
   * PDF text through Android's own PDF reader: built in from Android 15, and on Android 12–14
   * when Google's system updates bring "S extension" 13. Pages without text (scans) are noted.
   */
  @SuppressLint("NewApi")
  private fun readPdf(c: Context, uri: Uri, name: String): TextFile? {
    val pfd: ParcelFileDescriptor = c.contentResolver.openFileDescriptor(uri, "r") ?: return null
    return pfd.use {
      val pages = mutableListOf<String>()
      var empty = 0
      when {
        Build.VERSION.SDK_INT >= 35 -> PdfRenderer(pfd).use { r ->
          for (i in 0 until r.pageCount) r.openPage(i).use { p ->
            val t = p.textContents.joinToString("\n") { it.text }.trim()
            if (t.isEmpty()) empty++ else pages += t
          }
        }
        SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13 -> PdfRendererPreV(pfd).use { r ->
          for (i in 0 until r.pageCount) r.openPage(i).use { p ->
            val t = p.textContents.joinToString("\n") { it.text }.trim()
            if (t.isEmpty()) empty++ else pages += t
          }
        }
        else -> return TextFile(name, "", "This phone's Android can't read PDF text (it needs Android 15 or a newer system update).")
      }
      val note = if (empty > 0) "$empty page(s) had no text (scanned pages); attach them as pictures to read them." else ""
      capped(name, pages.joinToString("\n\n"), note)
    }
  }
}
