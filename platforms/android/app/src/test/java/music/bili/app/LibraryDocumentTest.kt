package music.bili.app

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.charset.CharacterCodingException

class LibraryDocumentTest {
    @Test fun acceptsExactByteLimitAndPreservesSplitUtf8AndBom() {
        val text = "\uFEFF{\"歌单\":\"夜色🎵\"}"
        val bytes = text.toByteArray()
        val input = object : ByteArrayInputStream(bytes) {
            var closed = false
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(1, len))
            override fun close() { closed = true }
        }
        assertEquals(text, readLibraryDocument(input, bytes.size))
        assertTrue(input.closed)
    }

    @Test fun stopsOneBytePastLimitEvenForMultibyteText() {
        val bytes = "夜色新声".toByteArray()
        val input = ByteArrayInputStream(bytes)
        assertThrows(IOException::class.java) { readLibraryDocument(input, 6) }
        assertEquals(bytes.size - 7, input.available())
    }

    @Test fun rejectsMalformedAndTruncatedUtf8ButLeavesFormatValidationToRust() {
        for (bytes in listOf(byteArrayOf(0xFF.toByte()), byteArrayOf(0xE6.toByte(), 0xAD.toByte()))) {
            assertThrows(CharacterCodingException::class.java) { readLibraryDocument(bytes.inputStream()) }
        }
        assertEquals("plain text", readLibraryDocument("plain text".byteInputStream()))
    }
}
