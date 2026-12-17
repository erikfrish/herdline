package io.github.erikfrish.herdline.core.hex

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HexDictationTest {
    @Test
    fun wavHasStandardHeader() {
        val pcm = ByteArray(100) { it.toByte() }
        val wav = encodeWav(pcm)
        val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(144, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals(136, b.getInt(4))
        assertEquals("WAVEfmt ", String(wav, 8, 8))
        assertEquals(16, b.getInt(16))
        assertEquals(1, b.getShort(20).toInt())
        assertEquals(1, b.getShort(22).toInt())
        assertEquals(16000, b.getInt(24))
        assertEquals(32000, b.getInt(28))
        assertEquals(2, b.getShort(32).toInt())
        assertEquals(16, b.getShort(34).toInt())
        assertEquals("data", String(wav, 36, 4))
        assertEquals(100, b.getInt(40))
        assertEquals(pcm.toList(), wav.drop(44))
    }

    @Test
    fun statusInstalled() {
        val s = parseHexStatus(
            """{"ok":true,"installed":true,"os":"linux","version":"hex 3.8.1","selected_model":"orukeet","models":[
            {"id":"orukeet","name":"Orukeet","size":"739 MB","installed":true,"selected":true,"languages":26},
            {"id":"big","name":"Big","size":"2 GB","installed":false,"selected":false,"languages":99}]}""",
        ).getOrThrow()
        assertTrue(s.installed)
        assertEquals("hex 3.8.1", s.version)
        assertEquals("orukeet", s.selectedModel)
        assertEquals(listOf("orukeet", "big"), s.models.map { it.id })
        assertTrue(s.models[0].selected)
        assertFalse(s.models[1].installed)
        assertEquals(26, s.models[0].languages)
    }

    @Test
    fun statusNotInstalledMacWithBrew() {
        val s = parseHexStatus("""{"ok":true,"installed":false,"os":"macos","has_brew":true,"version":null,"selected_model":null,"models":[]}""").getOrThrow()
        assertFalse(s.installed)
        assertEquals("macos", s.os)
        assertTrue(s.hasBrew)
        assertEquals(null, s.version)
        assertEquals(null, s.selectedModel)
        assertTrue(s.models.isEmpty())
    }

    @Test
    fun statusError() {
        val r = parseHexStatus("""{"ok":false,"code":"unavailable","message":"ssh down"}""")
        assertEquals("ssh down", r.exceptionOrNull()?.message)
    }

    @Test
    fun transcribeAnswers() {
        assertEquals(HexTranscribeResult.Ok("hello world"), parseHexTranscribe("""{"ok":true,"text":" hello world "}"""))
        assertEquals(HexTranscribeResult.NoSpeech, parseHexTranscribe("""{"ok":false,"code":"no_speech","message":"x"}"""))
        assertEquals(HexTranscribeResult.NotInstalled, parseHexTranscribe("""{"ok":false,"code":"not_installed","message":"x"}"""))
        assertEquals(HexTranscribeResult.Failed("boom"), parseHexTranscribe("""{"ok":false,"code":"failed","message":"boom"}"""))
    }

    private fun tf(text: String, at: Int) = TextFieldValue(text, TextRange(at))

    @Test
    fun insertIntoEmpty() {
        val r = insertDictatedText(TextFieldValue(""), "hi there")
        assertEquals("hi there", r.text)
        assertEquals(TextRange(8), r.selection)
    }

    @Test
    fun appendAfterWordAddsSpace() {
        val r = insertDictatedText(tf("hello", 5), "world")
        assertEquals("hello world", r.text)
        assertEquals(TextRange(11), r.selection)
    }

    @Test
    fun insertInMiddleSpacesBothSides() {
        val r = insertDictatedText(tf("ab", 1), "X")
        assertEquals("a X b", r.text)
        assertEquals(TextRange(3), r.selection)
    }

    @Test
    fun replacesSelectionAndKeepsExistingWhitespace() {
        val r = insertDictatedText(TextFieldValue("one two three", TextRange(4, 7)), "2")
        assertEquals("one 2 three", r.text)
        assertEquals(TextRange(5), r.selection)
    }

    private fun pcm(vararg v: Int): ByteArray =
        ByteBuffer.allocate(v.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { b -> v.forEach { b.putShort(it.toShort()) } }.array()

    @Test
    fun levelIsZeroForSilenceAndGrowsWithLoudness() {
        val quiet = pcm(*IntArray(64) { 30 })
        val loud = pcm(*IntArray(64) { 8000 })
        assertEquals(0f, pcmLevel(pcm(*IntArray(64)), 128), 0f)
        assertEquals(0f, pcmLevel(quiet, 0), 0f)
        assertTrue(pcmLevel(loud, 128) > pcmLevel(quiet, 128))
        assertTrue(pcmLevel(loud, 128) in 0.5f..1f)
        assertEquals(1f, pcmLevel(pcm(*IntArray(64) { 32767 }), 128), 0f)
    }

    @Test
    fun errorKindsAreDistinctAndDefaultUiIsIdle() {
        val ui = HexUi()
        assertEquals(HexPhase.Idle, ui.phase)
        assertEquals(HexErrorKind.Generic, ui.errorKind)
        assertFalse(ui.hasPendingAudio)
        assertEquals(4, HexErrorKind.entries.size)
    }
}
