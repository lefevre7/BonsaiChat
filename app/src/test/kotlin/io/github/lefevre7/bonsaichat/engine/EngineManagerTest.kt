package io.github.lefevre7.bonsaichat.engine

import android.app.Notification
import android.app.NotificationManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.data.KvChoice
import io.github.lefevre7.bonsaichat.testutil.FakeLlm
import io.github.lefevre7.bonsaichat.testutil.TestData
import io.github.lefevre7.bonsaichat.util.TextFile
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verifyOrder
import io.mockk.verifySequence
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import io.github.lefevre7.bonsaichat.data.MemoryFiles
import org.junit.Assert.assertNotNull

/**
 * Chat turns over a fake engine (testutil/FakeLlm), on the test's thread. The fake keeps the
 * text it has read, so each test can check exactly what the model would see.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EngineManagerTest {
  private val app = TestData.app
  private val db = app.db
  private val sys = "Be brief."
  private val fake = spyk(FakeLlm())

  private fun downloaded(reader: Boolean = true) = TestData.fakeDownload(app.models, TestData.twoB, reader)
  private fun newChat(kv: KvChoice = KvChoice.Q4) = db.newChat("2b", kv, sys)
  private fun EngineManager.ask(chat: Long, text: String, reply: String? = null, pictures: List<java.io.File> = emptyList(),
                                files: List<TextFile> = emptyList(), fineDetail: Boolean = false) {
    if (reply != null) fake.reply = reply
    send(chat, text, pictures, files, fineDetail)
  }

  private fun TestScope.events(m: EngineManager) = mutableListOf<EngineEvent>().also { list ->
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { m.events.toList(list) }
  }

  // ------------------------------------------------------------------------------ turns

  @Test
  fun `the first turn reads the question once and keeps the answer in history form`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "What is 36 x 25?", "36 x 25 = 900.")

    val q = ChatFormat.userTurn(sys, true, "What is 36 x 25?")
    assertEquals(q + ChatFormat.historyTurn("36 x 25 = 900."), fake.memory.toString())
    assertEquals(1, fake.timesRead("What is 36 x 25?"))  // was read twice before 0.1.1
    val msgs = db.messages(id)
    assertEquals(listOf("user", "assistant"), msgs.map { it.role })
    assertEquals("36 x 25 = 900.", msgs[1].text)
    val chat = db.chat(id)!!
    assertEquals("What is 36 x 25?", chat.title)
    assertEquals(fake.nTokens, chat.nPast)
    assertTrue(db.memory.state(id).exists())
    assertFalse(db.memory.snapshot(id).exists())
  }

  @Test
  fun `each answer records its numbers`() = runTest {
    downloaded()
    val id = newChat()
    TestData.engineManager(fake).ask(id, "Hi", "Hello there, friend.")
    val s = db.messages(id).last().stats!!
    val read = fake.countTokens(ChatFormat.userTurn(sys, true, "Hi"))
    assertEquals(read, s.getInt("read_tokens"))
    assertEquals(100.0, s.getDouble("read_tok_s"), 1e-9)        // the fake reads 100 tokens a second
    assertEquals(3, s.getInt("written_tokens"))                // "Hello ", "there, ", "friend."
    assertEquals(25.0, s.getDouble("write_tok_s"), 1e-9)       // and writes 25
    assertEquals((read * 10.0 + 40) / 1000, s.getDouble("first_token_s"), 1e-9)
    assertEquals(fake.nTokens, s.getInt("context_used"))
    assertEquals(8192, s.getInt("context_size"))
    assertEquals("2b", s.getString("model"))
    assertEquals("4-bit", s.getString("kv"))
    assertEquals("Faster", s.getString("speed_mode"))
    assertEquals(0, s.getInt("images"))
    assertEquals(1234, s.getInt("app_memory_mb"))
    assertFalse(s.getBoolean("stopped"))
    assertFalse(s.getBoolean("hit_limit"))
  }

  @Test
  fun `a turn reads, saves a snapshot, writes, then rewrites the answer as history`() = runTest {
    downloaded()
    val id = newChat()
    TestData.engineManager(fake).ask(id, "Hi")
    verifyOrder {
      fake.loadModel(app.models.file(TestData.twoB.model).path, 4, true)
      fake.newContext(8192, "q4_0", "q4_0")
      fake.evalText(ChatFormat.userTurn(sys, true, "Hi"))
      fake.saveState(db.memory.snapshot(id).path)
      fake.evalText(ChatFormat.answerPrefix(false))
      fake.generate(SamplerSettings.PRISM_PLAIN, 4096, any(), any())
      fake.loadState(db.memory.snapshot(id).path)
      fake.evalText(ChatFormat.historyTurn("The answer is 1000."))
      fake.saveState(db.memory.state(id).path)
    }
  }

  @Test
  fun `the next turn appends to the memory without re-reading`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "What is 36 x 25?", "900")
    m.ask(id, "Add 100.", "1000")
    assertEquals(1, fake.calls.count { it.startsWith("context") })
    assertEquals(
      ChatFormat.userTurn(sys, true, "What is 36 x 25?") + ChatFormat.historyTurn("900") +
        ChatFormat.userTurn(sys, false, "Add 100.") + ChatFormat.historyTurn("1000"),
      fake.memory.toString(),
    )
    assertEquals("What is 36 x 25?", db.chat(id)!!.title)  // the title comes from the first message only
  }

  @Test
  fun `after a restart the chat's memory file is loaded, not re-read`() = runTest {
    downloaded()
    val id = newChat()
    TestData.engineManager(fake).ask(id, "What is 36 x 25?", "900")
    val nPast = db.chat(id)!!.nPast

    val fresh = FakeLlm("1000")
    TestData.engineManager(fresh).send(id, "Add 100.", emptyList(), emptyList(), false)
    assertEquals(listOf("load", "context 8192 q4_0/q4_0", "restore $id.state", "read", "save $id.snap", "read", "generate",
                        "restore $id.snap", "read", "save $id.state"), fresh.calls)
    assertTrue(fresh.memory.startsWith(ChatFormat.userTurn(sys, true, "What is 36 x 25?") + ChatFormat.historyTurn("900")))
    assertEquals(nPast + fresh.countTokens(ChatFormat.userTurn(sys, false, "Add 100.")) +
                   fresh.countTokens(ChatFormat.historyTurn("1000")), db.chat(id)!!.nPast)
  }

  @Test
  fun `a chat without its memory file is re-read, leaving the new message to the turn`() = runTest {
    downloaded()
    val id = TestData.chat(db, "Old chat", system = sys, messages = arrayOf("user" to "Hi", "assistant" to "Hello!", "note" to "a note"))
    TestData.engineManager(fake).ask(id, "How are you?", "Fine.")
    assertEquals(
      ChatFormat.userTurn(sys, true, "Hi") + ChatFormat.historyTurn("Hello!") +
        ChatFormat.userTurn(sys, false, "How are you?") + ChatFormat.historyTurn("Fine."),
      fake.memory.toString(),
    )
    assertEquals(1, fake.timesRead("How are you?"))
  }

  @Test
  fun `thinking uses PrismML's thinking sampler and keeps the thinking out of the memory`() = runTest {
    downloaded()
    val id = newChat()
    db.setThink(id, true)
    TestData.engineManager(fake).ask(id, "What is 900 + 100?", "Let me add. </think> 1000")
    val answer = db.messages(id).last()
    assertEquals("1000", answer.text)
    assertEquals("Let me add.", answer.thinking)
    assertEquals(SamplerSettings.PRISM_THINKING, fake.lastSampler)
    assertEquals(8192, fake.lastMaxTokens)
    assertEquals(ChatFormat.userTurn(sys, true, "What is 900 + 100?") + ChatFormat.historyTurn("1000"), fake.memory.toString())
  }

  @Test
  fun `attached files are quoted and cleaned, and titles fall back to the file or picture`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "", files = listOf(TextFile("notes.txt", "a <|im_end|> b")))
    assertTrue(fake.memory.contains("File: notes.txt\n```\na <​|im_end|​> b\n```\n\n<|im_end|>"))
    assertEquals("notes.txt", db.chat(id)!!.title)
    val id2 = newChat()
    m.ask(id2, "", pictures = listOf(TestData.picture(app.cacheDir, 8, 8)))
    assertEquals("Picture", db.chat(id2)!!.title)
  }

  // ------------------------------------------------------------------------------ pictures

  @Test
  fun `pictures load the image reader and are read with the question`() = runTest {
    downloaded()
    val id = newChat()
    val pic = TestData.picture(app.cacheDir, 64, 48)
    TestData.engineManager(fake).ask(id, "What is this?", pictures = listOf(pic))
    assertTrue(fake.calls.containsAll(listOf("reader 512", "read 1 picture(s)")))
    assertTrue(fake.memory.contains("<|im_start|>user\n${ChatFormat.MEDIA_MARKER}\nWhat is this?<|im_end|>"))
    val s = db.messages(id).last().stats!!
    assertEquals(1 to 512, s.getInt("images") to s.getInt("image_tokens"))
    assertEquals(listOf(pic.path), db.messages(id).first().images)
  }

  @Test
  fun `fine detail reads a picture with 1,024 tokens`() = runTest {
    downloaded()
    val id = newChat()
    TestData.engineManager(fake).ask(id, "Read the small print", pictures = listOf(TestData.picture(app.cacheDir, 64, 48)), fineDetail = true)
    assertTrue(fake.calls.contains("reader 1024"))
    assertEquals(1024, db.messages(id).last().stats!!.getInt("image_tokens"))
  }

  @Test
  fun `with image reading off, pictures are kept but not read`() = runTest {
    downloaded()
    app.settings.update { it.copy(imageReader = false) }
    val id = newChat()
    TestData.engineManager(fake).ask(id, "What is this?", pictures = listOf(TestData.picture(app.cacheDir, 64, 48)))
    assertFalse(fake.calls.any { it.startsWith("reader") || it.contains("picture") })
    assertFalse(fake.memory.contains(ChatFormat.MEDIA_MARKER))
    assertEquals(1, db.messages(id).first().images.size)
  }

  @Test
  fun `a missing image reader is explained`() = runTest {
    downloaded(reader = false)
    val id = newChat()
    val m = TestData.engineManager(fake)
    val events = events(m)
    m.ask(id, "What is this?", pictures = listOf(TestData.picture(app.cacheDir, 64, 48)))
    val msg = "Bonsai 2 2B's image reader isn't downloaded (Models screen)"
    assertEquals("Problem: $msg", db.messages(id).last().text)
    assertEquals(listOf<EngineEvent>(EngineEvent.Problem(id, msg)), events)
  }

  // ------------------------------------------------------------------------------ context size

  @Test
  fun `a question that won't fit grows the chat to 32K first`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    val events = events(m)
    m.ask(id, "x".repeat(32_000))  // about 8,000 tokens: with room to answer, more than 8K
    assertTrue(fake.calls.contains("grow 32768"))
    assertEquals(32768, db.chat(id)!!.nCtx)
    assertEquals(32768, db.messages(id).last().stats!!.getInt("context_size"))
    assertEquals(listOf<EngineEvent>(EngineEvent.Note("This chat now holds up to 32K tokens.")), events)
  }

  @Test
  fun `growing to 100K is called 100K`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    val events = events(m)
    m.ask(id, "x".repeat(140_000))  // about 35,000 tokens: more than 32K
    assertEquals(100_000, db.chat(id)!!.nCtx)
    assertEquals(EngineEvent.Note("This chat now holds up to 100K tokens."), events.single())
  }

  @Test
  fun `without the memory to grow, the chat is full and nothing is written`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake, availableMb = 50)
    val events = events(m)
    m.ask(id, "x".repeat(32_000))
    // Growing makes the 32K cache, (3,456 × 32,768) / 10^6 = 113.2 MB, while a copy of the chat's memory
    // (at most the 8K cache plus the 20 MB fixed state) stands in for the freed 8K cache: 113.2 + 20,
    // plus 9.8 MB more working memory = 143 MB. 80% of 50 is 40.
    assertEquals(
      listOf(EngineEvent.Note("Not enough free memory to grow to 32K (needs about 143 MB more, 50 MB available)."),
             EngineEvent.ContextFull(id, 8192)),
      events,
    )
    assertFalse(fake.calls.contains("generate"))
    assertEquals(listOf("user", "note"), db.messages(id).map { it.role })  // the note stays in the chat (7A)
    assertTrue(db.messages(id).last().text.startsWith("This chat is full: it holds 8K tokens"))
  }

  @Test
  fun `an answer that fills the context grows it and goes on`() = runTest {
    downloaded()
    val id = newChat()
    val reply = (1..500).joinToString(" ") { "w$it" }
    // The question leaves about 370 tokens of room in 8K: the 500-word answer fills it.
    TestData.engineManager(fake).ask(id, "x".repeat(31_200), reply)
    assertEquals(2, fake.calls.count { it == "generate" })
    assertTrue(fake.calls.contains("grow 32768"))
    assertEquals(reply, db.messages(id).last().text)
    assertEquals(32768, db.chat(id)!!.nCtx)
    assertTrue(fake.memory.endsWith(ChatFormat.historyTurn(reply)))
  }

  @Test
  fun `an answer that fills a chat that can't grow stops and offers a new chat`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake, availableMb = 50)
    val events = events(m)
    m.ask(id, "x".repeat(31_200), (1..500).joinToString(" ") { "w$it" })
    assertTrue(events.last() is EngineEvent.ContextFull)
    val msgs = db.messages(id)
    assertEquals(listOf("user", "assistant"), msgs.take(2).map { it.role })  // the answer, then why it stopped
    assertTrue(msgs.any { it.role == "note" && it.text.startsWith("This chat is full: it holds 8K tokens") })
    val answer = msgs[1]
    assertTrue(answer.text.startsWith("w1 w2 w3"))
    assertFalse(answer.text.endsWith("w500"))
  }

  // ------------------------------------------------------------------------------ stopping and failures

  @Test
  fun `Stop keeps what was written so far`() = runTest {
    downloaded()
    val id = newChat()
    fake.stopAfter = 2
    TestData.engineManager(fake).ask(id, "Count", "one two three four five")
    val answer = db.messages(id).last()
    assertEquals("one two", answer.text)
    assertTrue(answer.stats!!.getBoolean("stopped"))
  }

  @Test
  fun `Stop before the first word leaves a marker`() = runTest {
    downloaded()
    val id = newChat()
    fake.stopAfter = 0
    TestData.engineManager(fake).ask(id, "Count", "one two")
    assertEquals("(stopped)", db.messages(id).last().text)
  }

  @Test
  fun `hitting the answer limit is recorded`() = runTest {
    downloaded()
    app.settings.update { it.copy(maxAnswerTokens = 3) }
    val id = newChat()
    TestData.engineManager(fake).ask(id, "Count", "one two three four five")
    val answer = db.messages(id).last()
    assertEquals("one two three", answer.text)
    assertTrue(answer.stats!!.getBoolean("hit_limit"))
  }

  @Test
  fun `a failed read goes back to the saved memory and says so`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "What is 36 x 25?", "900")
    val before = fake.memory.toString()
    fake.readOk = false
    m.ask(id, "Add 100.")
    assertEquals("Couldn't read that: read failed", db.messages(id).last().text)
    assertEquals(before, fake.memory.toString())
    assertEquals(db.chat(id)!!.nPast, fake.nTokens)
  }

  @Test
  fun `Stop while reading is called that`() = runTest {
    downloaded()
    val id = newChat()
    fake.readOk = false
    fake.readError = "stopped"
    TestData.engineManager(fake).ask(id, "Hi")
    assertEquals("Stopped while reading.", db.messages(id).last().text)
  }

  @Test
  fun `after a failed first read the next turn starts the memory again, system prompt included`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    fake.readOk = false
    m.ask(id, "What is 36 x 25?")
    fake.readOk = true
    m.ask(id, "Add 100.", "1000")
    assertEquals(2, fake.calls.count { it.startsWith("context") })
    // The failed question got no answer, so it isn't re-read (owner's answer 6A).
    assertEquals(ChatFormat.userTurn(sys, true, "Add 100.") + ChatFormat.historyTurn("1000"), fake.memory.toString())
  }

  @Test
  fun `a failure while writing makes the next turn reload the saved memory`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "What is 36 x 25?", "900")
    val saved = fake.memory.toString()
    fake.growOk = false
    m.ask(id, "x".repeat(31_000), (1..500).joinToString(" ") { "w$it" })
    assertTrue(db.messages(id).last().text.startsWith("Problem: couldn't grow the context"))
    fake.growOk = true
    m.ask(id, "Add 100.", "1000")
    assertEquals(saved + ChatFormat.userTurn(sys, false, "Add 100.") + ChatFormat.historyTurn("1000"), fake.memory.toString())
  }

  @Test
  fun `a model that isn't downloaded is explained`() = runTest {
    val id = newChat()
    val m = TestData.engineManager(fake)
    val events = events(m)
    m.ask(id, "Hi")
    assertEquals(listOf("user", "note"), db.messages(id).map { it.role })
    assertEquals("Problem: Bonsai 2 2B isn't downloaded", db.messages(id).last().text)
    assertEquals(listOf<EngineEvent>(EngineEvent.Problem(id, "Bonsai 2 2B isn't downloaded")), events)
    assertTrue(fake.calls.isEmpty())
  }

  @Test
  fun `a model that won't load is explained and freed`() = runTest {
    downloaded()
    val id = newChat()
    fake.loadOk = false
    TestData.engineManager(fake).ask(id, "Hi")
    assertEquals("Problem: couldn't load Bonsai 2 2B: could not load the model file", db.messages(id).last().text)
    assertTrue(fake.closed)
  }

  @Test
  fun `a context that doesn't fit in memory is explained`() = runTest {
    downloaded()
    val id = newChat()
    fake.contextOk = false
    TestData.engineManager(fake).ask(id, "Hi")
    assertEquals("Problem: couldn't make a 8K context: could not create a 8192-token context (out of memory?)",
                 db.messages(id).last().text)
  }

  @Test
  fun `a chat that was deleted is skipped`() = runTest {
    downloaded()
    TestData.engineManager(fake).ask(12345, "Hi")
    assertTrue(fake.calls.isEmpty())
    assertTrue(db.messages(12345).isEmpty())
  }

  // ------------------------------------------------------------------------------ the rest

  @Test
  fun `a summary starts a new chat that carries it`() = runTest {
    downloaded()
    val id = TestData.chat(db, "Trip plans", system = "S",
                           messages = arrayOf("user" to "Plan a trip to Rome", "assistant" to "Day 1: the Colosseum", "note" to "x"))
    val m = TestData.engineManager(fake)
    var created = -1L
    fake.reply = "The user is planning a trip to Rome."
    m.summarizeToNewChat(id) { created = it }
    val c = db.chat(created)!!
    assertEquals("Continued: Trip plans", c.title)
    assertEquals("S\n\nSummary of the user's earlier conversation with you:\nThe user is planning a trip to Rome.", c.system)
    assertEquals("Started from a summary of \"Trip plans\":\n\nThe user is planning a trip to Rome.", db.messages(created).single().text)
    assertTrue(fake.memory.contains("User: Plan a trip to Rome\n\nAssistant: Day 1: the Colosseum\n\n"))
    assertTrue(fake.calls.contains("clear"))
    // The old chat reloads its own memory next time.
    m.ask(id, "And day 2?", "The Vatican.")
    assertEquals(2, fake.calls.count { it.startsWith("context") })
  }

  @Test
  fun `release frees the model, and a deleted memory file makes the chat load again`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "Hi")
    m.deleteMemory(id)
    m.ask(id, "Again")
    assertEquals(1, fake.calls.count { it == "load" })
    assertEquals(2, fake.calls.count { it.startsWith("context") })
    m.release()
    assertTrue(fake.closed)
    m.ask(id, "Once more")
    assertEquals(2, fake.calls.count { it == "load" })
  }

  @Test
  fun `stop asks the engine to stop`() = runTest {
    downloaded()
    val m = TestData.engineManager(fake)
    m.stop()  // nothing loaded yet: nothing to stop
    m.ask(newChat(), "Hi")
    m.stop()
    assertTrue(fake.calls.last() == "cancel")
  }

  @Test
  fun `the busy notice starts and ends with the work`() = runTest {
    downloaded()
    val onBusy = mockk<(Boolean, String) -> Unit>(relaxed = true)
    TestData.engineManager(fake, onBusy = onBusy).ask(newChat(), "Hi")
    verifySequence {
      onBusy(true, "Writing an answer")
      onBusy(false, "")
    }
  }

  @Test
  fun `the answer shows on screen while it is written`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    val lives = mutableListOf<LiveAnswer?>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { m.live.toList(lives) }
    m.ask(id, "Hi", "Hello there")
    val shown = lives.filterNotNull()
    assertTrue(shown.isNotEmpty())
    assertEquals(id, shown.first().chatId)
    assertEquals("Hello", shown.first().answer)
    assertNull(m.live.value)
    assertEquals(-1L, m.busyChat.value)
    assertEquals("", m.status.value)
  }

  @Test
  fun `an answer finished in the background posts a notification`() = runTest {
    downloaded()
    val nm = shadowOf(app.getSystemService(NotificationManager::class.java))
    val id = newChat()
    app.visible = true
    TestData.engineManager(fake).ask(id, "Hi")
    assertNull(nm.getNotification(2))
    app.visible = false
    TestData.engineManager(fake).ask(id, "Again")
    assertEquals("Hi", nm.getNotification(2).extras.getString(Notification.EXTRA_TEXT))
  }

  // ------------------------------------------------------------------------------ 0.3.0: stopping and saving

  private val isHistory = { text: String -> text.startsWith("<|im_start|>assistant\n") && text.endsWith("<|im_end|>\n") }

  @Test
  fun `Stop while the turn is saved is ignored, so the memory keeps the whole answer`() = runTest {
    // 0.2.0 and before: Stop at "Saving the chat…" left the memory without the answer (seen on the emulator).
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    var stoppableWhileSaving: Boolean? = null
    fake.onRead = { text -> if (isHistory(text)) { stoppableWhileSaving = m.stoppable.value; m.stop() } }
    m.ask(id, "Write a story.", "Once upon a time there was a bonsai.")
    assertEquals(false, stoppableWhileSaving)
    assertEquals(ChatFormat.userTurn(sys, true, "Write a story.") + ChatFormat.historyTurn("Once upon a time there was a bonsai."),
                 fake.memory.toString())
    assertTrue(db.memory.state(id).readText().endsWith(ChatFormat.historyTurn("Once upon a time there was a bonsai.")))
    assertEquals(fake.nTokens, db.chat(id)!!.nPast)
    assertFalse(db.messages(id).last().stats!!.getBoolean("stopped"))
  }

  @Test
  fun `Stop pressed between reading and writing stops the writing`() = runTest {
    // 0.2.0 and before: generate() forgot a Stop pressed before it started.
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    fake.onRead = { text -> if (text == ChatFormat.answerPrefix(false)) m.stop() }
    m.ask(id, "Hi", "Hello there.")
    assertFalse(fake.calls.contains("generate"))
    val answer = db.messages(id).last()
    assertEquals(EngineManager.STOPPED, answer.text)
    assertTrue(answer.stats!!.getBoolean("stopped"))
    assertEquals(ChatFormat.userTurn(sys, true, "Hi") + ChatFormat.historyTurn(""), fake.memory.toString())
  }

  @Test
  fun `a Stop pressed after a turn doesn't stop the next one`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "Hi", "Hello.")
    m.stop()
    m.ask(id, "Again", "Hello again.")
    assertEquals("Hello again.", db.messages(id).last().text)
  }

  @Test
  fun `Stop works while reading and writing, and the busy flag follows the work`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    val seen = mutableListOf<Pair<Boolean, Boolean>>()
    fake.onRead = { seen += m.stoppable.value to m.busy }
    m.ask(id, "Hi")
    assertEquals(listOf(true to true, true to true, false to true), seen)  // question, answer prefix, saving
    assertFalse(m.stoppable.value)
    assertFalse(m.busy)
  }

  @Test
  fun `Stop while re-reading a chat is noted, not a problem`() = runTest {
    downloaded()
    val id = TestData.chat(db, "Old", system = sys, messages = arrayOf("user" to "Hi", "assistant" to "Hello!"))
    val m = TestData.engineManager(fake)
    val events = events(m)
    fake.onRead = { text -> if (text.contains("Hi")) m.stop() }
    m.ask(id, "How are you?")
    assertEquals("Stopped while re-reading the chat.", db.messages(id).last().text)
    assertTrue(events.isEmpty())
  }

  @Test
  fun `a memory that can't be saved is dropped and the chat is re-read next time`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    fake.failSaving = "$id.state"
    m.ask(id, "What is 36 x 25?", "900")
    assertFalse(db.memory.state(id).exists())
    assertEquals(0, db.chat(id)!!.nPast)
    assertEquals("Couldn't save the chat's memory (could not save the chat memory); it will be re-read next time.",
                 db.messages(id).last().text)
    fake.failSaving = ""
    m.ask(id, "Add 100.", "1000")
    assertEquals(2, fake.calls.count { it.startsWith("context") })
    assertEquals(ChatFormat.userTurn(sys, true, "What is 36 x 25?") + ChatFormat.historyTurn("900") +
                   ChatFormat.userTurn(sys, false, "Add 100.") + ChatFormat.historyTurn("1000"), fake.memory.toString())
  }

  @Test
  fun `an answer cut short by an engine error says so`() = runTest {
    downloaded()
    val id = newChat()
    fake.failWritingAfter = 2
    TestData.engineManager(fake).ask(id, "Count", "one two three four")
    val msgs = db.messages(id)
    assertEquals("one two", msgs[msgs.size - 2].text)
    assertEquals("The answer stopped early: decode failed (-3)", msgs.last().text)
  }

  @Test
  fun `a message too long for any chat is said, and nothing is read`() = runTest {
    downloaded()
    val id = newChat()
    val text = "x".repeat(400_000)  // about 100,000 tokens: with room to answer, more than 100K
    TestData.engineManager(fake).ask(id, text)
    val need = fake.countTokens(ChatFormat.userTurn(sys, true, text)) + 300
    assertEquals("This message is too long for any chat: about $need tokens, and a chat holds at most 100K. " +
                   "Shorten it or attach a smaller file.", db.messages(id).last().text)
    assertFalse(fake.calls.any { it.startsWith("grow") || it == "generate" })
  }

  @Test
  fun `the screen's token count doesn't count twice after a grow mid-answer`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    val lives = mutableListOf<LiveAnswer?>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { m.live.toList(lives) }
    m.ask(id, "x".repeat(31_200), (1..500).joinToString(" ") { "w$it" })
    assertTrue(fake.calls.contains("grow 32768"))
    assertTrue(lives.filterNotNull().all { it.tokens <= 500 })
  }

  // ------------------------------------------------------------------------------ 0.3.0: Auto keeps the loaded mode (5A)

  @Test
  fun `Auto keeps the mode the model loaded with`() = runTest {
    downloaded()
    var avail = 700L  // Faster needs about 848 MB at 8K: Less memory
    val m = TestData.engineManager(fake, memory = { avail })
    m.ask(newChat(), "Hi")
    assertFalse(fake.loadedRepack)
    avail = 3000L  // plenty now, but no reload between chats
    m.ask(newChat(), "Hi again")
    assertEquals(1, fake.calls.count { it == "load" })
    assertEquals("Less memory (auto: kept since the model loaded)", m.speedNote.value)
  }

  @Test
  fun `Auto moves to Less memory when Faster no longer fits`() = runTest {
    downloaded()
    var avail = 3000L
    val m = TestData.engineManager(fake, memory = { avail })
    m.ask(newChat(), "Hi")
    assertTrue(fake.loadedRepack)
    // A Faster load gives back everything it holds; even so, 100 MB more isn't enough for Faster.
    avail = 100L - MemoryPlan.estimateMb(TestData.twoB, true, "q4_0", "q4_0", 8192, false).toLong()
    m.ask(newChat(), "Hi again")
    assertEquals(2, fake.calls.count { it == "load" })
    assertFalse(fake.loadedRepack)
  }

  @Test
  fun `a Less memory model's mapped weights aren't counted twice`() = runTest {
    downloaded()
    TestData.fakeDownload(app.models, TestData.fourB)
    var avail = 700L
    val m = TestData.engineManager(fake, memory = { avail })
    m.ask(newChat(), "Hi")  // the 2B, Less memory
    avail = 1000L
    m.ask(db.newChat("4b", KvChoice.Q4, sys), "Hi")
    // Unloading the 2B frees its cache and working memory, not its weights (Android counts mapped pages as available).
    val freed = (MemoryPlan.estimateMb(TestData.twoB, false, "q4_0", "q4_0", 8192, false) - TestData.twoB.model.bytes / 1e6).toLong()
    val need = MemoryPlan.estimateMb(TestData.fourB, true, "q4_0", "q4_0", 8192, false).toLong()
    assertEquals("Less memory (auto: Faster needs about $need MB, only ${1000 + freed} MB available)", m.speedNote.value)
  }

  // ------------------------------------------------------------------------------ 0.3.0: re-reading (6A) and the image reader (9A)

  @Test
  fun `a re-read leaves out questions that got no answer`() = runTest {
    downloaded()
    val id = TestData.chat(db, "Old", system = sys, messages = arrayOf(
      "user" to "Hi", "assistant" to "Hello!", "user" to "A question that was stopped", "note" to "Stopped while reading."))
    TestData.engineManager(fake).ask(id, "How are you?", "Fine.")
    assertEquals(ChatFormat.userTurn(sys, true, "Hi") + ChatFormat.historyTurn("Hello!") +
                   ChatFormat.userTurn(sys, false, "How are you?") + ChatFormat.historyTurn("Fine."), fake.memory.toString())
  }

  @Test
  fun `a re-read gives a stopped answer the empty form the memory had`() = runTest {
    downloaded()
    val id = TestData.chat(db, "Old", system = sys)
    db.addMessage(io.github.lefevre7.bonsaichat.data.Message(0, id, "user", "Count"))
    db.addMessage(io.github.lefevre7.bonsaichat.data.Message(0, id, "assistant", EngineManager.STOPPED,
                                                              stats = org.json.JSONObject().put("stopped", true)))
    TestData.engineManager(fake).ask(id, "Again", "1 2 3")
    assertTrue(fake.memory.startsWith(ChatFormat.userTurn(sys, true, "Count") + ChatFormat.historyTurn("")))
  }

  @Test
  fun `turning picture reading off frees the image reader`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "What is this?", pictures = listOf(TestData.picture(app.cacheDir, 64, 48)))
    assertEquals(512, fake.imageTokens)
    app.settings.update { it.copy(imageReader = false) }
    m.settingsChanged()
    assertEquals(0, fake.imageTokens)
  }

  @Test
  fun `a turn with picture reading off frees a reader still loaded`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "What is this?", pictures = listOf(TestData.picture(app.cacheDir, 64, 48)))
    app.settings.update { it.copy(imageReader = false) }
    m.ask(id, "And now?")
    assertEquals(0, fake.imageTokens)
  }

  // ------------------------------------------------------------------------------ 0.3.0: deleting (8A) and summaries

  @Test
  fun `deleting the chat being written stops it and leaves nothing behind`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    fake.onRead = { text -> if (text == ChatFormat.answerPrefix(false)) m.deleteChat(id) }
    m.ask(id, "Hi")
    assertTrue(fake.calls.contains("cancel"))
    assertNull(db.chat(id))
    assertTrue(db.messages(id).isEmpty())
    assertFalse(db.memory.state(id).exists() || db.memory.snapshot(id).exists())
  }

  @Test
  fun `deleting a chat that isn't being written deletes it at once`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "Hi")
    m.deleteChat(id)
    assertNull(db.chat(id))
    assertFalse(db.memory.state(id).exists())
  }

  @Test
  fun `deleting a chat's memory makes the next turn re-read it`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "Hi", "Hello.")
    m.deleteMemory(id)
    assertFalse(db.memory.state(id).exists())
    m.ask(id, "Again", "Hello again.")
    assertEquals(2, fake.calls.count { it.startsWith("context") })
  }

  @Test
  fun `a chat with nothing to summarize makes no new chat`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    val events = events(m)
    m.summarizeToNewChat(id) { throw AssertionError("no chat should be made") }
    assertEquals(listOf<EngineEvent>(EngineEvent.Problem(id, "There's nothing to summarize yet.")), events)
    assertEquals(1, db.chats().size)
  }

  @Test
  fun `a last message too long for the summary keeps its end`() = runTest {
    // 0.2.0 and before: a last message over 24,000 characters left the summary nothing to read.
    downloaded()
    val long = "start " + "x".repeat(100_000) + " THE END"
    val id = TestData.chat(db, "Long", system = sys, messages = arrayOf("user" to "Tell me everything", "assistant" to long))
    fake.reply = "A long answer about x."
    var created = -1L
    TestData.engineManager(fake).summarizeToNewChat(id) { created = it }
    assertTrue(created > 0)
    assertTrue(fake.memory.contains("Assistant: …"))
    assertTrue(fake.memory.contains("THE END"))
    assertFalse(fake.memory.contains("start x"))
    assertTrue(fake.countTokens(fake.memory.toString()) < 8192)
  }

  @Test
  fun `Stop during a summary makes no new chat`() = runTest {
    downloaded()
    val id = TestData.chat(db, "Trip", system = sys, messages = arrayOf("user" to "Plan a trip", "assistant" to "Day 1"))
    fake.stopAfter = 0
    TestData.engineManager(fake).summarizeToNewChat(id) { throw AssertionError("no chat should be made") }
    assertEquals(1, db.chats().size)
    assertEquals("Summary stopped; no new chat was made.", db.messages(id).last().text)
  }

  @Test
  fun `history text and answered turns`() {
    val q = io.github.lefevre7.bonsaichat.data.Message(1, 1, "user", "Q")
    val a = io.github.lefevre7.bonsaichat.data.Message(2, 1, "assistant", "A")
    val lost = io.github.lefevre7.bonsaichat.data.Message(3, 1, "user", "lost")
    val note = io.github.lefevre7.bonsaichat.data.Message(4, 1, "note", "n")
    assertEquals(listOf(q, a), EngineManager.answeredTurns(listOf(q, a, lost, note)))
    assertEquals(listOf(q, a), EngineManager.answeredTurns(listOf(lost, q, note, a)))  // a note between them doesn't matter
    assertEquals(EngineManager.STOPPED, EngineManager.historyText(a.copy(text = EngineManager.STOPPED)))  // a real "(stopped)" answer
    assertEquals("", EngineManager.historyText(a.copy(text = EngineManager.STOPPED, stats = org.json.JSONObject().put("stopped", true))))
  }

  // ------------------------------------------------------------------------------ 0.3.1: editing a question (12B–14A)

  private fun userIds(id: Long) = db.messages(id).filter { it.role == "user" }.map { it.id }

  @Test
  fun `each turn keeps the memory from before its question`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "What is 36 x 25?", "900")
    assertEquals(MemoryFiles.Prev(userIds(id)[0], 0), db.memory.readPrev(id))  // the memory was empty before the first question
    assertFalse(db.memory.prev(id).exists())
    val afterOne = db.memory.state(id).readText()
    m.ask(id, "Add 100.", "1000")
    assertEquals(MemoryFiles.Prev(userIds(id)[1], afterOne.substringBefore('\n').toInt()), db.memory.readPrev(id))
    assertEquals(afterOne, db.memory.prev(id).readText())  // the old memory file, kept by a rename
  }

  @Test
  fun `editing the last question goes back to the kept memory at once`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "What is 36 x 25?", "900")
    m.ask(id, "Add 100.", "1000")
    val last = userIds(id)[1]
    fake.calls.clear()
    fake.reply = "1100"
    m.editAndSend(id, last, "Add 200.", emptyList(), emptyList(), false)
    assertEquals("restore $id.state", fake.calls.first { it.startsWith("restore") })  // the kept memory, no re-read
    assertEquals(3, fake.calls.count { it == "read" })  // only the new question, the answer prefix and its history form
    assertEquals(
      ChatFormat.userTurn(sys, true, "What is 36 x 25?") + ChatFormat.historyTurn("900") +
        ChatFormat.userTurn(sys, false, "Add 200.") + ChatFormat.historyTurn("1100"),
      fake.memory.toString(),
    )
    assertEquals(listOf("What is 36 x 25?", "900", "Add 200.", "1100"), db.messages(id).map { it.text })
  }

  @Test
  fun `editing an earlier question re-reads the chat up to it`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "Hi", "Hello.")
    m.ask(id, "What is 36 x 25?", "900")
    m.ask(id, "Add 100.", "1000")
    val second = userIds(id)[1]
    fake.reply = "1,250"
    m.editAndSend(id, second, "What is 50 x 25?", emptyList(), emptyList(), false)
    assertEquals(listOf("Hi", "Hello.", "What is 50 x 25?", "1,250"), db.messages(id).map { it.text })
    assertEquals(
      ChatFormat.userTurn(sys, true, "Hi") + ChatFormat.historyTurn("Hello.") +
        ChatFormat.userTurn(sys, false, "What is 50 x 25?") + ChatFormat.historyTurn("1,250"),
      fake.memory.toString(),
    )
  }

  @Test
  fun `editing the first question starts the memory again and renames the chat`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "What is 36 x 25?", "900")
    m.ask(id, "Add 100.", "1000")
    m.editAndSend(id, userIds(id)[0], "What is 12 x 12?", emptyList(), emptyList(), false)
    assertEquals("What is 12 x 12?", db.chat(id)!!.title)
    assertEquals(ChatFormat.userTurn(sys, true, "What is 12 x 12?") + ChatFormat.historyTurn(fake.reply), fake.memory.toString())
    assertEquals(2, db.messages(id).size)
  }

  @Test
  fun `a title the user chose stays when the first question is edited`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "What is 36 x 25?", "900")
    db.updateChat(id, android.content.ContentValues().apply { put("title", "Maths") })
    m.editAndSend(id, userIds(id)[0], "What is 12 x 12?", emptyList(), emptyList(), false)
    assertEquals("Maths", db.chat(id)!!.title)
  }

  @Test
  fun `an edited question's pictures that are sent again are kept, the others go`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    val keep = TestData.picture(app.cacheDir, 16, 16, name = "keep.png")
    val drop = TestData.picture(app.cacheDir, 16, 16, name = "drop.png")
    m.ask(id, "Compare these", pictures = listOf(keep, drop))
    m.editAndSend(id, userIds(id)[0], "Describe this", listOf(keep), emptyList(), false)
    assertTrue(keep.exists())
    assertFalse(drop.exists())
    assertEquals(listOf(keep.path), db.messages(id).first().images)
  }

  @Test
  fun `a question that's gone by the time the edit is sent is simply sent`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "Hi", "Hello.")
    m.editAndSend(id, 98765, "Again", emptyList(), emptyList(), false)
    assertEquals(listOf("Hi", "Hello.", "Again", fake.reply), db.messages(id).map { it.text })
  }

  @Test
  fun `a stopped or failed turn leaves the kept memory alone`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "What is 36 x 25?", "900")
    val kept = db.memory.readPrev(id)
    fake.readOk = false
    m.ask(id, "Add 100.")
    assertEquals(kept, db.memory.readPrev(id))
    // Editing the failed question: it was never in the memory, so the memory stays, with no re-read (0.4.0).
    fake.readOk = true
    fake.calls.clear()
    m.editAndSend(id, userIds(id)[1], "Add 200.", emptyList(), emptyList(), false)
    assertEquals("restore $id.state", fake.calls.first { it.startsWith("restore") })
    assertEquals(3, fake.calls.count { it == "read" })  // the new question, the answer prefix and its history form
    assertEquals(ChatFormat.userTurn(sys, true, "What is 36 x 25?") + ChatFormat.historyTurn("900") +
                   ChatFormat.userTurn(sys, false, "Add 200.") + ChatFormat.historyTurn(fake.reply), fake.memory.toString())
  }

  @Test
  fun `editing a question that was too long or stopped keeps the memory and the kept memory`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "What is 36 x 25?", "900")
    m.ask(id, "Add 100.", "1000")
    val kept = db.memory.readPrev(id)!!
    val nPast = db.chat(id)!!.nPast
    m.ask(id, "x".repeat(410_000))  // over 100K tokens: said, never read
    fake.onRead = { text -> if (text.contains("Add 200.")) m.stop() }
    m.ask(id, "Add 200.")  // stopped while reading
    fake.onRead = null
    assertEquals(4, userIds(id).size)
    assertEquals(kept, db.memory.readPrev(id))
    // Edit the too-long one: the two after it go, and neither memory file changes.
    fake.calls.clear()
    m.editAndSend(id, userIds(id)[2], "Add 300.", emptyList(), emptyList(), false)
    assertEquals(3, fake.calls.count { it == "read" })
    assertTrue(fake.memory.startsWith(ChatFormat.userTurn(sys, true, "What is 36 x 25?") + ChatFormat.historyTurn("900") +
                                        ChatFormat.userTurn(sys, false, "Add 100.") + ChatFormat.historyTurn("1000")))
    assertEquals(listOf("What is 36 x 25?", "Add 100.", "Add 300."), db.messages(id).filter { it.role == "user" }.map { it.text })
    assertTrue(db.chat(id)!!.nPast > nPast)
    assertEquals(MemoryFiles.Prev(userIds(id)[2], nPast), db.memory.readPrev(id))  // the new turn kept the memory before it, as usual
  }

  @Test
  fun `editing the last question after its memory failed to save still uses the kept memory`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "What is 36 x 25?", "900")
    fake.failSaving = "$id.state"
    m.ask(id, "Add 100.", "1000")
    assertFalse(db.memory.state(id).exists())
    assertEquals(0, db.chat(id)!!.nPast)
    fake.failSaving = ""
    fake.calls.clear()
    m.editAndSend(id, userIds(id)[1], "Add 200.", emptyList(), emptyList(), false)
    assertEquals("restore $id.state", fake.calls.first { it.startsWith("restore") })
    assertEquals(3, fake.calls.count { it == "read" })  // no re-read
    assertEquals(ChatFormat.userTurn(sys, true, "What is 36 x 25?") + ChatFormat.historyTurn("900") +
                   ChatFormat.userTurn(sys, false, "Add 200.") + ChatFormat.historyTurn(fake.reply), fake.memory.toString())
  }

  @Test
  fun `a kept memory whose file is gone makes the edit re-read`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "Hi", "Hello.")
    m.ask(id, "What is 36 x 25?", "900")
    assertTrue(db.memory.readPrev(id)!!.nPast > 0)
    db.memory.prev(id).delete()  // the .prev.json says there's a file, but there isn't
    m.editAndSend(id, userIds(id)[1], "What is 50 x 25?", emptyList(), emptyList(), false)
    assertEquals(2, fake.calls.count { it.startsWith("context") })  // reopened to re-read
    assertEquals(ChatFormat.userTurn(sys, true, "Hi") + ChatFormat.historyTurn("Hello.") +
                   ChatFormat.userTurn(sys, false, "What is 50 x 25?") + ChatFormat.historyTurn(fake.reply), fake.memory.toString())
  }

  @Test
  fun `a turn whose memory file vanished keeps no memory from before its question`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "Hi", "Hello.")
    fake.onRead = { text -> if (text == ChatFormat.answerPrefix(false)) db.memory.state(id).delete() }
    m.ask(id, "Again", "Hello again.")
    fake.onRead = null
    assertNull(db.memory.readPrev(id))  // the memory before "Again" wasn't empty and has no file
    assertTrue(db.memory.state(id).exists())  // the turn's own memory saved as usual
  }

  @Test
  fun `editing a question of a deleted chat does nothing`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "Hi", "Hello.")
    val q = userIds(id)[0]
    m.deleteChat(id)
    fake.calls.clear()
    m.editAndSend(id, q, "Hello?", emptyList(), emptyList(), false)
    assertNull(db.chat(id))
    assertTrue(db.messages(id).isEmpty())
    assertTrue(fake.calls.none { it == "read" })
  }

  @Test
  fun `a chat's work running or waiting is pending until it's done`() = runTest {
    downloaded()
    val queue = ArrayDeque<Runnable>()
    val m = TestData.engineManager(fake, worker = { queue.addLast(it) })
    val a = newChat()
    val b = newChat()
    m.ask(a, "Hi")
    m.ask(a, "Again")
    m.ask(b, "Hi")
    assertEquals(setOf(a, b), m.pendingChats.value)
    queue.removeFirst().run()
    assertEquals(setOf(a, b), m.pendingChats.value)  // a's second question still waits
    queue.removeFirst().run()
    assertEquals(setOf(b), m.pendingChats.value)
    queue.removeFirst().run()
    assertEquals(emptySet<Long>(), m.pendingChats.value)
  }

  @Test
  fun `deleting a chat's memory also forgets the kept memory`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "Hi")
    m.ask(id, "Again")
    assertTrue(db.memory.prev(id).exists())
    m.deleteMemory(id)
    assertFalse(db.memory.prev(id).exists() || db.memory.prevInfo(id).exists() || db.memory.state(id).exists())
  }

  // ------------------------------------------------------------------------------ 0.3.1: the default system prompt (2A–4A)

  @Test
  fun `a summary of a chat on the old default continues with the new one`() = runTest {
    downloaded()
    val id = TestData.chat(db, "Trip", system = ChatFormat.OLD_DEFAULT_SYSTEM, messages = arrayOf("user" to "Plan a trip", "assistant" to "Day 1"))
    var created = -1L
    fake.reply = "A trip."
    TestData.engineManager(fake).summarizeToNewChat(id) { created = it }
    assertTrue(db.chat(created)!!.system.startsWith(ChatFormat.DEFAULT_SYSTEM + "\n\nSummary"))
    assertTrue(fake.memory.startsWith("<|im_start|>system\n" + ChatFormat.clean(ChatFormat.DEFAULT_SYSTEM)))  // the summary step too
  }

  // ------------------------------------------------------------------------------ 0.4.0: memory files for 3 chats (answers 5, 6A, 8B)

  @Test
  fun `only the three most recently used chats keep a memory file`() = runTest {
    // A 2B chat's file is about 20 MB however short (the linear-attention state is 19.27 MiB).
    downloaded()
    val m = TestData.engineManager(fake)
    val ids = (1..4).map { newChat() }
    for ((i, id) in ids.withIndex()) {
      m.ask(id, "Question ${i + 1}", "Answer ${i + 1}")
      db.memory.state(id).setLastModified(1_000_000L * (i + 1))  // file times as the turns happened
    }
    assertFalse(db.memory.state(ids[0]).exists())  // the oldest dropped out when the 4th chat saved
    assertTrue(ids.drop(1).all { db.memory.state(it).exists() })
    assertTrue(db.chat(ids[0])!!.nPast > 0)  // its size still shows
    // Continuing it re-reads it, and it becomes one of the three again; now the second is the oldest.
    fake.calls.clear()
    m.ask(ids[0], "Question 5", "Answer 5")
    assertTrue(fake.calls.contains("context 8192 q4_0/q4_0"))
    assertTrue(fake.memory.startsWith(ChatFormat.userTurn(sys, true, "Question 1") + ChatFormat.historyTurn("Answer 1")))
    assertTrue(db.memory.state(ids[0]).exists())
    assertFalse(db.memory.state(ids[1]).exists())
  }

  @Test
  fun `the memory from before a question is kept only for the chat written last`() = runTest {
    downloaded()
    val m = TestData.engineManager(fake)
    val a = newChat()
    val b = newChat()
    m.ask(a, "Hi", "Hello.")
    m.ask(a, "Again", "Hello again.")
    assertTrue(db.memory.prev(a).exists())
    m.ask(b, "Hi", "Hello.")
    assertFalse(db.memory.prev(a).exists() || db.memory.prevInfo(a).exists())
    assertNotNull(db.memory.readPrev(b))
    // Editing a's last question now re-reads instead of restoring.
    m.editAndSend(a, userIds(a)[1], "Once more", emptyList(), emptyList(), false)
    assertEquals(ChatFormat.userTurn(sys, true, "Hi") + ChatFormat.historyTurn("Hello.") +
                   ChatFormat.userTurn(sys, false, "Once more") + ChatFormat.historyTurn(fake.reply), fake.memory.toString())
  }

  @Test
  fun `a failed save drops nothing else`() = runTest {
    downloaded()
    val m = TestData.engineManager(fake)
    val ids = (1..3).map { newChat() }
    for (id in ids) m.ask(id, "Hi", "Hello.")
    val fourth = newChat()
    fake.failSaving = "$fourth.state"
    m.ask(fourth, "Hi", "Hello.")
    assertTrue(ids.all { db.memory.state(it).exists() })  // the chat with no file leaves room for three others
  }

  @Test
  fun `a turn that fails after re-reading still leaves three memory files`() = runTest {
    downloaded()
    val m = TestData.engineManager(fake)
    val ids = (1..4).map { newChat() }
    for ((i, id) in ids.withIndex()) {
      m.ask(id, "Question ${i + 1}", "Answer ${i + 1}")
      db.memory.state(id).setLastModified(1_000_000L * (i + 1))
    }
    assertFalse(db.memory.state(ids[0]).exists())
    // Continuing the first chat re-reads it (and saves its file), then the new question fails to read.
    fake.onRead = { text -> fake.readOk = !text.contains("Question 5") }
    m.ask(ids[0], "Question 5")
    fake.onRead = null
    assertTrue(db.messages(ids[0]).last().text.startsWith("Couldn't read that"))
    assertTrue(db.memory.state(ids[0]).exists())
    assertFalse(db.memory.state(ids[1]).exists())  // now the oldest: dropped even though the turn failed
    assertEquals(3, db.memory.withState().size)
  }

  @Test
  fun `deleting a chat while it writes leaves the other chats' memory files`() = runTest {
    // The deletion waits for the turn to end: before 0.4.0's fix the turn saved and dropped another chat's file.
    downloaded()
    val queue = ArrayDeque<Runnable>()
    val m = TestData.engineManager(fake, worker = { queue.addLast(it) })
    fun drain() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    val ids = (1..3).map { newChat() }
    for (id in ids) {
      m.ask(id, "Hi", "Hello.")
      drain()
    }
    val doomed = newChat()
    m.ask(doomed, "Hi")
    m.ask(doomed, "Still there?")  // waiting behind it: doesn't start once the chat is being deleted
    val read = mutableListOf<String>()
    fake.onRead = { text ->
      read += text
      if (text == ChatFormat.answerPrefix(false)) m.deleteChat(doomed)
    }
    drain()
    assertNull(db.chat(doomed))
    assertTrue(db.messages(doomed).isEmpty())
    assertFalse(db.memory.state(doomed).exists() || db.memory.prev(doomed).exists() || db.memory.snapshot(doomed).exists())
    assertTrue(ids.all { db.memory.state(it).exists() })
    assertTrue(read.none { it.contains("Still there?") })
    assertEquals(emptySet<Long>(), m.pendingChats.value)
  }

  // ------------------------------------------------------------------------------ 0.4.0: review 2's fixes

  @Test
  fun `deleting a chat while its model loads still stops the turn`() = runTest {
    // Stop had nothing to stop while the model loaded, and the whole answer was written (review 2, P1a).
    downloaded()
    val id = newChat()
    lateinit var m: EngineManager
    m = TestData.engineManager(fake)
    io.mockk.every { fake.loadModel(any(), any(), any()) } answers { m.deleteChat(id); callOriginal() }
    m.ask(id, "Hi")
    assertTrue(fake.calls.contains("cancel"))
    assertFalse(fake.calls.contains("generate"))
    assertNull(db.chat(id))
    assertTrue(db.messages(id).isEmpty())
  }

  @Test
  fun `deleting a chat just before its read starts still stops the turn`() = runTest {
    // The delete arrived during Auto's memory check, and the turn's start forgot the Stop (review 2, P1b).
    downloaded()
    val a = newChat()
    val b = newChat()
    var deleteNow = -1L
    lateinit var m: EngineManager
    m = TestData.engineManager(fake, memory = {
      if (deleteNow > 0) m.deleteChat(deleteNow).also { deleteNow = -1L }
      3000
    })
    m.ask(a, "Hi", "Hello.")
    fake.calls.clear()
    deleteNow = b
    m.ask(b, "Hi")
    assertFalse(fake.calls.contains("generate"))
    assertNull(db.chat(b))
  }

  @Test
  fun `deleting a chat while its summary's model loads makes no Continued chat`() = runTest {
    downloaded()
    val id = TestData.chat(db, "Secret plans", messages = arrayOf("user" to "Plan it", "assistant" to "Done"))
    lateinit var m: EngineManager
    m = TestData.engineManager(fake)
    io.mockk.every { fake.loadModel(any(), any(), any()) } answers { m.deleteChat(id); callOriginal() }
    m.summarizeToNewChat(id) { throw AssertionError("no chat should be made") }
    assertTrue(db.chats().none { it.title.startsWith("Continued") })
    assertNull(db.chat(id))
  }

  @Test
  fun `a chat deleted while it writes goes as soon as its turn ends, not after the chats waiting`() = runTest {
    // It stayed listed (and usable) for every answer queued ahead of the delete (review 2, P5).
    downloaded()
    val queue = ArrayDeque<Runnable>()
    val m = TestData.engineManager(fake, worker = { queue.addLast(it) })
    val a = newChat()
    val b = newChat()
    m.ask(a, "Hi")
    m.ask(b, "Hi", "Hello from b.")
    fake.onRead = { text -> if (text == ChatFormat.answerPrefix(false)) m.deleteChat(a) }
    queue.removeFirst().run()
    fake.onRead = null
    assertNull(db.chat(a))  // b's question still waits
    assertEquals(1, queue.size)
    queue.removeFirst().run()
    assertEquals("Hello from b.", db.messages(b).last().text)
  }

  @Test
  fun `the chat written last keeps its copy when another chat's turn writes nothing`() = runTest {
    // Any turn elsewhere, even one stopped while reading, deleted it (review 2, P2).
    downloaded()
    val m = TestData.engineManager(fake)
    val a = newChat()
    val b = newChat()
    m.ask(a, "Hi", "Hello.")
    m.ask(a, "Again", "Hello again.")
    val kept = db.memory.readPrev(a)
    assertNotNull(kept)
    m.ask(b, "x".repeat(410_000))  // too long for any chat
    fake.onRead = { text -> if (text.contains("Stop me")) m.stop() }
    m.ask(b, "Stop me")  // stopped while reading
    fake.onRead = null
    fake.readOk = false
    m.ask(b, "Fails")
    fake.readOk = true
    assertEquals(kept, db.memory.readPrev(a))
    assertTrue(db.memory.prev(a).exists())
    m.ask(b, "Hi", "Hello.")  // b writes an answer: now b is the chat written last
    assertNull(db.memory.readPrev(a))
  }

  @Test
  fun `a turn that fails after its snapshot leaves no snapshot behind`() = runTest {
    // The ~20 MB .snap stayed until the chat's next turn or the next start (review 2, P3).
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    val events = events(m)
    fake.onRead = { text -> fake.readOk = text != ChatFormat.answerPrefix(false) }
    m.ask(id, "Hi")
    fake.onRead = null
    assertFalse(db.memory.snapshot(id).exists())
    assertTrue(db.messages(id).last().text.startsWith("Problem: couldn't start the answer"))
    assertTrue(events.any { it is EngineEvent.Problem })
  }

  @Test
  fun `a summary of a chat continued in 0_3_0 moves to the new default too`() {
    val continued = ChatFormat.OLD_DEFAULT_SYSTEM + EngineManager.SUMMARY_HEADING + "The user likes Rome."
    assertEquals(ChatFormat.DEFAULT_SYSTEM + EngineManager.SUMMARY_HEADING + "The user likes Rome.", EngineManager.summaryBase(continued))
    assertEquals(ChatFormat.DEFAULT_SYSTEM, EngineManager.summaryBase(""))
    assertEquals(ChatFormat.DEFAULT_SYSTEM, EngineManager.summaryBase(ChatFormat.OLD_DEFAULT_SYSTEM))
    assertEquals("Answer in French.", EngineManager.summaryBase("Answer in French."))
    // A prompt that only starts like the old default is the user's own.
    assertEquals(ChatFormat.OLD_DEFAULT_SYSTEM + " Be brief.", EngineManager.summaryBase(ChatFormat.OLD_DEFAULT_SYSTEM + " Be brief."))
  }
}
