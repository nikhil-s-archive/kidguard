package dev.kidguard

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotesTest {
    private var n = 0
    private fun id() = "%08x".format(++n)
    private fun set(l: List<StickyNotes.Note>, j: String, by: String = "p", now: Long = 1000) = StickyNotes.set(l, JSONObject(j), by, "Mẹ", now, ::id)

    @Test fun newNoteGetsIdAndClamps() {
        val (l, id) = set(emptyList(), """{"text":"hi","w":2,"h":0.01,"x":-1,"y":5,"color":"red"}""")
        val a = l.single()
        assertEquals(id, a.id); assertEquals("p", a.by); assertEquals("Mẹ", a.who)
        assertEquals(0.9f, a.w, 0f); assertEquals(0.1f, a.h, 0f); assertEquals(0f, a.x, 0f); assertEquals(1f, a.y, 0f)
        assertEquals("yellow", a.color)
    }

    @Test fun emptyTextRefused() { assertNull(set(emptyList(), """{"text":"  "}""").second) }

    @Test fun positionKeptWhenLeftOut() {
        val (l, id) = set(emptyList(), """{"text":"a","x":0.5,"y":0.4}""")
        val moved = StickyNotes.patch(l, id!!, 2000) { it.copy(x = 0.1f, y = 0.2f) }
        val (l2, _) = set(moved, """{"id":"$id","text":"b"}""", now = 3000)
        assertEquals("b", l2.single().text); assertEquals(0.1f, l2.single().x, 0f); assertEquals(0.2f, l2.single().y, 0f); assertEquals(3000L, l2.single().upd)
    }

    @Test fun maxSixDropsOldestKidNoteThenRefuses() {
        var l = emptyList<StickyNotes.Note>()
        l = set(l, """{"text":"k1"}""", "k", 1).first
        for (i in 2..6) l = set(l, """{"text":"p$i"}""", "p", i.toLong()).first
        assertEquals(6, l.size)
        l = set(l, """{"text":"new"}""", "p", 10).first
        assertEquals(6, l.size); assertFalse(l.any { it.text == "k1" }); assertTrue(l.any { it.text == "new" })
        assertNull(set(l, """{"text":"more"}""", "p", 11).second)   // only parent notes left: refuse
    }

    @Test fun kidCannotChangeParentNote() {
        val (l, id) = set(emptyList(), """{"text":"a"}""")
        assertNull(set(l, """{"id":"$id","text":"x"}""", "k").second)
        assertEquals(l, StickyNotes.del(l, id!!, "k"))
        assertTrue(StickyNotes.del(l, id, "p").isEmpty())
    }

    @Test fun clearKeepsKidNotes() {
        var l = set(emptyList(), """{"text":"p"}""").first
        l = set(l, """{"text":"k"}""", "k").first
        assertEquals(listOf("k"), StickyNotes.clear(l).map { it.text })
    }

    @Test fun todoToggle() {
        val t = "Homework\n- [ ] math\n- [x] read"
        assertEquals("Homework\n- [x] math\n- [x] read", StickyNotes.toggleLine(t, 1))
        assertEquals("Homework\n- [ ] math\n- [ ] read", StickyNotes.toggleLine(t, 2))
        assertEquals(t, StickyNotes.toggleLine(t, 0))
        assertTrue(StickyNotes.isTodo("- [x] a")); assertTrue(StickyNotes.todoDone("- [x] a")); assertEquals("a", StickyNotes.todoText("- [ ] a"))
    }

    @Test fun mediaRules() {
        assertNotNull(set(emptyList(), """{"text":"","media":{"kind":"img","fid":"ab12"}}""").second)
        assertNull(set(emptyList(), """{"text":"x","media":{"kind":"web","url":"https://x.com/a"}}""", "k").second)   // web: parent only
        assertNotNull(set(emptyList(), """{"text":"x","media":{"kind":"web","url":"https://x.com/a"}}""", "p").second)
        assertNull(set(emptyList(), """{"text":"x","media":{"kind":"web","url":"javascript:alert(1)"}}""", "p").second)
        val (l, id) = set(emptyList(), """{"text":"x","media":{"kind":"video","fid":"f1"}}""")
        assertTrue(StickyNotes.waits(l.single(), { false })); assertFalse(StickyNotes.waits(l.single(), { true }))
        assertEquals("", set(l, """{"id":"$id","media":null}""").first.single().mKind)
    }

    @Test fun jsonRoundTrip() {
        val l = set(emptyList(), """{"text":"a","media":{"kind":"web","url":"https://x.com"}}""").first
        assertEquals(l, StickyNotes.parse(StickyNotes.toJson(l)))
    }
}
