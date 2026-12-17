package dev.kidguard

import dev.kidguard.FilesLogic.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilesLogicTest {
    @Test fun rejectsTraversalAndJunk() {
        for (bad in listOf("", ".", "..", "../x", "..\\x", "a/b", "/etc/passwd", "x\u0000y", "a\nb", " .. ", "...", "  "))
            assertNull(bad, FilesLogic.cleanName(bad))
    }

    @Test fun cleansNames() {
        assertEquals("bài tập.pdf", FilesLogic.cleanName("bài tập.pdf"))
        assertEquals("a_b_.txt", FilesLogic.cleanName("a<b*.txt"))
        assertEquals("hidden", FilesLogic.cleanName(".hidden"))
        assertEquals("a b.txt", FilesLogic.cleanName("  a    b.txt. "))
        val long = "x".repeat(300) + ".jpeg"
        val c = FilesLogic.cleanName(long)!!
        assertEquals(FilesLogic.MAX_NAME, c.length); assertTrue(c.endsWith(".jpeg"))
    }

    @Test fun uniquifies() {
        val taken = setOf("a.pdf", "a (1).pdf", "noext")
        assertEquals("a (2).pdf", FilesLogic.unique("a.pdf") { it in taken })
        assertEquals("noext (1)", FilesLogic.unique("noext") { it in taken })
        assertEquals("b.pdf", FilesLogic.unique("b.pdf") { it in taken })
    }

    @Test fun sizeCaps() {
        assertNull(FilesLogic.sizeError(0, FilesLogic.MAX_LAN))
        assertNull(FilesLogic.sizeError(FilesLogic.MAX_LAN, FilesLogic.MAX_LAN))
        assertEquals("too big", FilesLogic.sizeError(FilesLogic.MAX_LAN + 1, FilesLogic.MAX_LAN))
        assertEquals("too big", FilesLogic.sizeError(FilesLogic.MAX_RELAY + 1, FilesLogic.MAX_RELAY))
        assertEquals("length required", FilesLogic.sizeError(-1, FilesLogic.MAX_LAN))
        assertEquals(1, FilesLogic.chunks(0)); assertEquals(1, FilesLogic.chunks(FilesLogic.CHUNK.toLong()))
        assertEquals(50, FilesLogic.chunks(FilesLogic.MAX_RELAY)); assertEquals(51, FilesLogic.chunks(FilesLogic.MAX_RELAY + 1))
    }

    private fun e(id: Int, dir: String, at: Long) = Entry("%016x".format(id), dir, "f$id", 10, at, FilesLogic.OCTET, FilesLogic.NEW, "/secret/path/$id")

    @Test fun listJsonNewestFirstNoPaths() {
        val a = FilesLogic.listJson(listOf(e(1, "in", 100), e(2, "out", 300), e(3, "in", 200)), 2)
        assertEquals(2, a.length())
        assertEquals("0000000000000002", a.getJSONObject(0).getString("id"))
        assertEquals("0000000000000003", a.getJSONObject(1).getString("id"))
        val o = a.getJSONObject(0)
        assertFalse(o.has("loc")); assertFalse(o.has("mime"))
        assertEquals(setOf("id", "dir", "name", "size", "at", "st"), o.keys().asSequence().toSet())
    }

    @Test fun indexRoundTripAndCaps() {
        val l = listOf(e(1, "in", 1), e(2, "out", 2))
        assertEquals(l, FilesLogic.parseIndex(FilesLogic.indexJson(l)))
        assertEquals(emptyList<Entry>(), FilesLogic.parseIndex("junk"))
        assertEquals(1, FilesLogic.parseIndex("""[{"id":"../../x","dir":"in"},{"id":"00000000000000aa","dir":"out"}]""").size)
        var list = emptyList<Entry>()
        for (i in 1..260) list = FilesLogic.add(list, e(i, "out", i.toLong()))
        assertEquals(260, list.size)   // no count cap (2026-12-07)
        assertEquals(260, FilesLogic.add(list, e(5, "out", 5)).size)   // the same id replaces
        assertEquals(100, FilesLogic.count(0)); assertEquals(200, FilesLogic.count(999)); assertEquals(7, FilesLogic.count(7))
    }

    @Test fun disposition() {
        assertEquals("attachment; filename=\"b_i t_p.pdf\"; filename*=UTF-8''b%C3%A0i%20t%E1%BA%ADp.pdf", FilesLogic.disposition("bài tập.pdf"))
    }

    @Test fun intakeRejectsEmptyAndOverQuota() {
        org.junit.Assert.assertEquals("empty", FilesLogic.intakeError(0, 0))
        org.junit.Assert.assertNull(FilesLogic.intakeError(10, 0))
        org.junit.Assert.assertEquals("quota", FilesLogic.intakeError(10, FilesLogic.MAX_IN_TOTAL))
    }

    @Test fun chatAttachmentsAreExemptFromCaps() {
        org.junit.Assert.assertNull(FilesLogic.intakeError(10, FilesLogic.MAX_IN_TOTAL, true))
        org.junit.Assert.assertEquals("empty", FilesLogic.intakeError(0, 0, true))
        var l = emptyList<FilesLogic.Entry>()
        val keep = FilesLogic.Entry("00000000000000aa", FilesLogic.OUT, "a", 1, 1, "image/jpeg", FilesLogic.NEW, "", true, 0)
        l = FilesLogic.add(l, keep)
        for (i in 1..120) l = FilesLogic.add(l, FilesLogic.Entry("%016x".format(i + 1000), FilesLogic.OUT, "f$i", 1, 10L + i, "x/y", FilesLogic.NEW))
        org.junit.Assert.assertTrue(l.any { it.id == keep.id })   // the oldest entry is still there
        val back = FilesLogic.parseIndex(FilesLogic.indexJson(l)).first { it.id == keep.id }
        org.junit.Assert.assertTrue(back.chat)
    }

    @Test fun thumbFidComplementsEveryDigit() {
        org.junit.Assert.assertEquals("fedcba9876543210", FilesLogic.thumbFid("0123456789abcdef"))
        org.junit.Assert.assertTrue(FilesLogic.isId(FilesLogic.thumbFid("a1b2c3d4e5f60718")))
        org.junit.Assert.assertEquals("a1b2c3d4e5f60718", FilesLogic.thumbFid(FilesLogic.thumbFid("a1b2c3d4e5f60718")))
    }

    @Test fun popsUpOnlyForParentPicturesAndVideos() {
        assertTrue(FilesLogic.popsUp(true, FilesLogic.IN, "image/jpeg"))
        assertTrue(FilesLogic.popsUp(true, FilesLogic.IN, "image/gif"))
        assertTrue(FilesLogic.popsUp(true, FilesLogic.IN, "video/mp4"))
        assertFalse(FilesLogic.popsUp(true, FilesLogic.IN, "audio/mp4"))
        assertFalse(FilesLogic.popsUp(true, FilesLogic.IN, "application/pdf"))
        assertFalse(FilesLogic.popsUp(false, FilesLogic.IN, "image/png"))
        assertFalse(FilesLogic.popsUp(true, FilesLogic.OUT, "image/png"))
    }

    @Test fun gifAndSample() {
        assertTrue(FilesLogic.isGif("image/gif; x=1", "a")); assertTrue(FilesLogic.isGif("application/octet-stream", "A.GIF")); assertFalse(FilesLogic.isGif("image/png", "a.png"))
        assertEquals(1, FilesLogic.sampleFor(1000, 800, 1080)); assertEquals(4, FilesLogic.sampleFor(4000, 3000, 1000)); assertEquals(1, FilesLogic.sampleFor(4000, 3000, 0))
    }
}
