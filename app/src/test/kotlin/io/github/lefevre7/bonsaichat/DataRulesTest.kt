package io.github.lefevre7.bonsaichat

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.testutil.TestData
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

/** What may leave the phone, and the app's own drafts. */
@RunWith(AndroidJUnit4::class)
class DataRulesTest {
  private val app = TestData.app

  @Test
  fun `no chat, setting or model goes to a cloud backup (owner's answer 11A)`() {
    val excluded = mutableSetOf<String>()
    var section = ""
    app.resources.getXml(R.xml.data_extraction_rules).use { x ->
      while (x.next() != XmlPullParser.END_DOCUMENT) {
        if (x.eventType != XmlPullParser.START_TAG) continue
        when (x.name) {
          "cloud-backup", "device-transfer" -> section = x.name
          "include" -> assertFalse("nothing is included in a cloud backup", section == "cloud-backup")
          "exclude" -> if (section == "cloud-backup" && x.getAttributeValue(null, "path") == ".") excluded += x.getAttributeValue(null, "domain")
        }
      }
    }
    assertEquals(setOf("root", "file", "database", "sharedpref", "external",
                       "device_root", "device_file", "device_database", "device_sharedpref"), excluded)
  }

  @Test
  fun `a chat's draft is kept until dropped, and dropping deletes its pictures`() {
    val d = app.draft(5)
    d.text = "half typed"
    val pic = File(app.cacheDir, "d.jpg").apply { writeText("x") }
    d.images += pic
    assertTrue(app.draft(5) === d)
    app.dropDraft(5)
    assertFalse(pic.exists())
    assertEquals("", app.draft(5).text)
  }
}
