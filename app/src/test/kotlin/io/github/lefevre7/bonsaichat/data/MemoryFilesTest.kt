package io.github.lefevre7.bonsaichat.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The memory-file rules on their own (plain JVM, no Android): what's kept for editing, what an
 * edit restores, and which chats keep a file (decisions 38.12, 38.13, 39.2, 39.3; review 2).
 */
class MemoryFilesTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private var changes = 0
  private val files by lazy { MemoryFiles(File(tmp.root, "chats"), onChange = { changes++ }) }

  /** A memory file for [chat] that holds [text], written at [time] (ms). */
  private fun memory(chat: Long, text: String = "memory $chat", time: Long = 1_000_000L * chat) =
    files.state(chat).apply { writeText(text); setLastModified(time) }

  @Test
  fun `keeping the memory before a question renames the file and records the question`() {
    memory(1, "after question 10")
    files.keepBefore(1, messageId = 11, nPast = 87)
    assertFalse(files.state(1).exists())
    assertEquals("after question 10", files.prev(1).readText())
    assertEquals(MemoryFiles.Prev(11, 87), files.readPrev(1))
  }

  @Test
  fun `an empty memory before the first question is recorded without a file`() {
    files.prev(1).writeText("an older kept memory")
    files.keepBefore(1, messageId = 5, nPast = 0)
    assertFalse(files.prev(1).exists())
    assertEquals(MemoryFiles.Prev(5, 0), files.readPrev(1))
  }

  @Test
  fun `no memory file but cells in use, so nothing is kept`() {
    files.writePrev(1, MemoryFiles.Prev(3, 40))
    files.prev(1).writeText("old")
    files.keepBefore(1, messageId = 7, nPast = 120)
    assertNull(files.readPrev(1))
    assertFalse(files.prev(1).exists())
  }

  @Test
  fun `editing the question the kept memory is from restores it`() {
    memory(1, "after question 11")
    files.prev(1).writeText("before question 11")
    files.writePrev(1, MemoryFiles.Prev(11, 87))
    assertEquals(87, files.rollBack(1, editId = 11, answered = true, nPast = 150))
    assertEquals("before question 11", files.state(1).readText())
    assertNull(files.readPrev(1))
    assertFalse(files.prev(1).exists())
  }

  @Test
  fun `editing the first question leaves no memory and 0 cells`() {
    memory(1)
    files.writePrev(1, MemoryFiles.Prev(5, 0))
    assertEquals(0, files.rollBack(1, editId = 5, answered = true, nPast = 60))
    assertFalse(files.state(1).exists())
  }

  @Test
  fun `editing an earlier question deletes the memory so the chat is re-read`() {
    memory(1)
    files.prev(1).writeText("before question 11")
    files.writePrev(1, MemoryFiles.Prev(11, 87))
    assertEquals(0, files.rollBack(1, editId = 9, answered = true, nPast = 150))
    assertFalse(files.state(1).exists() || files.prev(1).exists())
    assertNull(files.readPrev(1))
  }

  @Test
  fun `editing a question that was never answered changes nothing`() {
    memory(1, "after question 11")
    files.prev(1).writeText("before question 11")
    files.writePrev(1, MemoryFiles.Prev(11, 87))
    assertEquals(150, files.rollBack(1, editId = 13, answered = false, nPast = 150))
    assertEquals("after question 11", files.state(1).readText())
    assertEquals(MemoryFiles.Prev(11, 87), files.readPrev(1))
    assertTrue(files.prev(1).exists())
  }

  @Test
  fun `a kept memory whose file is gone, or won't move, means a re-read`() {
    memory(1)
    files.writePrev(1, MemoryFiles.Prev(11, 87))  // the .prev.json, but no .prev
    assertEquals(0, files.rollBack(1, editId = 11, answered = true, nPast = 150))
    assertFalse(files.state(1).exists())
    // The rename fails: a folder that can't be deleted sits where the memory file goes.
    files.prev(2).writeText("before question 21")
    files.writePrev(2, MemoryFiles.Prev(21, 30))
    File(files.state(2), "blocker").apply { parentFile!!.mkdirs(); writeText("x") }
    assertEquals(0, files.rollBack(2, editId = 21, answered = true, nPast = 50))
  }

  @Test
  fun `only the three most recently used chats keep a memory file, the current one first`() {
    for (chat in 1L..4L) memory(chat)
    memory(1, time = 500_000)  // chat 1 is the oldest, but it's the chat just written
    files.tidy(current = 1, wrote = true)
    assertEquals(listOf(4L, 3L, 1L), files.withState())  // chat 2 dropped
    assertTrue(changes > 0)
  }

  @Test
  fun `a chat whose save failed leaves room for three others`() {
    for (chat in 1L..4L) memory(chat)
    files.tidy(current = 5, wrote = true)
    assertEquals(listOf(4L, 3L, 2L), files.withState())
  }

  @Test
  fun `the chat written last keeps its kept memory until another chat writes an answer`() {
    files.prev(1).writeText("before")
    files.writePrev(1, MemoryFiles.Prev(11, 87))
    files.tidy(current = 2, wrote = false)  // chat 2 stopped while reading, too long or failed
    assertEquals(MemoryFiles.Prev(11, 87), files.readPrev(1))
    files.tidy(current = 2, wrote = true)
    assertNull(files.readPrev(1))
    assertFalse(files.prev(1).exists())
  }

  @Test
  fun `0_3_1's kept-memory records still read, whatever the key order or spacing`() {
    files.prevInfo(1).writeText("{\"message\":12,\"n_past\":345}")
    assertEquals(MemoryFiles.Prev(12, 345), files.readPrev(1))
    files.prevInfo(1).writeText("{ \"n_past\" : 345, \"message\" : 12 }")
    assertEquals(MemoryFiles.Prev(12, 345), files.readPrev(1))
    files.prevInfo(1).writeText("{\"message\":12}")
    assertNull(files.readPrev(1))  // incomplete: treated as none
  }

  @Test
  fun `sizes count memory and kept memory, not snapshots, and deleting a chat removes them all`() {
    memory(1, "12345")
    files.prev(1).writeText("123")
    files.snapshot(1).writeText("1234567")
    memory(2, "12")
    assertEquals(8, files.bytes(1))
    assertEquals(10, files.totalBytes())
    assertEquals(setOf(1L), files.withPrev())
    files.deleteAll(1)
    assertFalse(files.state(1).exists() || files.prev(1).exists() || files.snapshot(1).exists())
    assertEquals(2, files.totalBytes())
  }

  @Test
  fun `the screens hear when a file goes, and not when nothing did`() {
    files.forgetPrev(1)
    files.drop(1)
    assertEquals(0, changes)
    memory(1)
    files.drop(1)
    assertEquals(1, changes)
  }

  @Test
  fun `a missing folder lists nothing`() {
    val none = MemoryFiles(File(tmp.root, "absent"))
    assertEquals(emptyList<Long>(), none.withState())
    assertEquals(emptySet<Long>(), none.withPrev())
    assertEquals(0, none.totalBytes())
  }
}
