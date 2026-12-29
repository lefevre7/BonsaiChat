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
    assertTrue(db.stateFile(id).exists())
    assertFalse(db.snapFile(id).exists())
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
      fake.saveState(db.snapFile(id).path)
      fake.evalText(ChatFormat.answerPrefix(false))
      fake.generate(SamplerSettings.PRISM_PLAIN, 4096, any(), any())
      fake.loadState(db.snapFile(id).path)
      fake.evalText(ChatFormat.historyTurn("The answer is 1000."))
      fake.saveState(db.stateFile(id).path)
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
    // 32K needs (3,456 × 24,576) / 10^6 = 84.9 MB more cache and 9.8 MB more working memory: 94 MB; 80% of 50 is 40.
    assertEquals(
      listOf(EngineEvent.Note("Not enough free memory to grow to 32K (needs about 94 MB more, 50 MB available)."),
             EngineEvent.ContextFull(id, 8192)),
      events,
    )
    assertFalse(fake.calls.contains("generate"))
    assertEquals(listOf("user"), db.messages(id).map { it.role })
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
    val answer = db.messages(id).last()
    assertEquals("assistant", answer.role)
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
  fun `after a failed first read the next turn re-reads the chat, system prompt included`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    fake.readOk = false
    m.ask(id, "What is 36 x 25?")
    fake.readOk = true
    m.ask(id, "Add 100.", "1000")
    assertEquals(2, fake.calls.count { it.startsWith("context") })
    assertEquals(
      ChatFormat.userTurn(sys, true, "What is 36 x 25?") + ChatFormat.userTurn(sys, false, "Add 100.") +
        ChatFormat.historyTurn("1000"),
      fake.memory.toString(),
    )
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
  fun `release frees the model and forgetChat reloads the chat`() = runTest {
    downloaded()
    val id = newChat()
    val m = TestData.engineManager(fake)
    m.ask(id, "Hi")
    m.forgetChat(id)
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
}
