package dev.primecd

import dev.primecd.library.Importer
import dev.primecd.library.Wanted
import org.junit.Assert.assertEquals
import org.junit.Test

class ImportTest {
    @Test
    fun exportifyCsv() {
        val csv = """
            "Track URI","Track Name","Album Name","Artist Name(s)","Release Date","Duration (ms)"
            "spotify:track:1","Babydoll","Babydoll","Jamie Miller","2026-01-01","178822"
            "spotify:track:2","BbY WOW, Pt. 2","X","KAROL G,Judeline","2026-01-01","201000"
        """.trimIndent()
        val src = Importer.parseText(csv, "файла")
        assertEquals("CSV", src.service)
        assertEquals(listOf(Wanted("Jamie Miller", "Babydoll", 178822), Wanted("KAROL G", "BbY WOW, Pt. 2", 201000)), src.wanted)
    }

    @Test
    fun tuneMyMusicCsv() {
        val csv = "Track name,Artist name,Album,Playlist name,Type,ISRC\nНе виновен,ICEGERGERT,Альбом,Мой,Playlist,X\n"
        assertEquals(listOf(Wanted("ICEGERGERT", "Не виновен")), Importer.parseText(csv, "файла").wanted)
    }

    @Test
    fun plainLines() {
        val text = """
            1. Daft Punk - Get Lucky
            02) Кино — Группа крови (4:45)
            Bohemian Rhapsody
            https://example.com/skip
        """.trimIndent()
        assertEquals(listOf(
            Wanted("Daft Punk", "Get Lucky"),
            Wanted("Кино", "Группа крови", 285_000),
            Wanted("", "Bohemian Rhapsody"),
        ), Importer.parseText(text, "списка").wanted)
    }
}
