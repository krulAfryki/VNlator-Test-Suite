package com.vnlator.suite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Base64
import java.util.zip.Inflater

/** The real models on the JVM build of ONNX Runtime. Skipped where one of them was not fetched; CI fetches both. */
class OcrReaderTest {
    private val models = File("../models")

    @Test
    fun readsMenuWords() {
        assumeTrue("no models: run lab/fetch-ocr.sh models",
            File(models, OcrReader.DETECTOR).isFile && File(models, OcrReader.RECOGNIZER).isFile)
        assumeTrue("no ONNX Runtime for the host: run lab/fetch-ocr-jvm.sh",
            runCatching { Class.forName("ai.onnxruntime.OrtEnvironment") }.isSuccess)
        OcrReader(models).use { reader ->
            val lines = reader.read(picture())
            val words = lines.map { OcrReader.normalize(it.text) }
            for (word in listOf("はじめから", "NEW GAME")) {
                assertTrue("$word not in $lines", words.any { OcrReader.normalize(word) in it })
            }
            val first = lines.first { OcrReader.normalize("はじめから") in OcrReader.normalize(it.text) }
            assertTrue("$first", first.centerX in 0.3f..0.65f && first.centerY in 0.2f..0.4f)
            // Every character has its place, left to right inside the box.
            for (line in lines) {
                val at = line.at!!
                assertEquals(line.text.length, at.size)
                assertTrue("$line ${at.toList()}", at.toList().zipWithNext().all { (a, b) -> a <= b })
                assertTrue("$line ${at.toList()}", at.first() >= line.left && at.last() <= line.right)
            }
            assertEquals(emptyList<TextBox>(), reader.read(Frame(640, 360, IntArray(640 * 360))))
        }
    }

    @Test
    fun missingModelsGiveNothingAndOneMessage() {
        val messages = ArrayList<String>()
        val reader = OcrReader({ null }, log = { messages.add(it) })
        assertEquals(emptyList<TextBox>(), reader.read(picture()))
        assertEquals(emptyList<TextBox>(), reader.read(picture()))
        reader.close()
        assertEquals(1, messages.size)
    }

    @Test
    fun normalizeFoldsWhatTheRecognizerConfuses() {
        assertEquals(OcrReader.normalize("NEW GAME"), OcrReader.normalize("ＮＥＷ　ＧＡＭＥ！"))
        assertEquals(OcrReader.normalize("ロード"), OcrReader.normalize("ﾛ一ド"))
        assertEquals(OcrReader.normalize("適用"), OcrReader.normalize("适用"))
        assertEquals(OcrReader.normalize("キャンセル"), OcrReader.normalize("キヤンセル"))
    }

    /** White "はじめから" and "NEW GAME" on black, one bit per pixel. */
    private fun picture(): Frame {
        val width = 320
        val height = 200
        val bits = ByteArray((width * height + 7) / 8)
        val inflater = Inflater()
        inflater.setInput(Base64.getDecoder().decode(PICTURE))
        inflater.inflate(bits)
        inflater.end()
        return Frame(width, height, IntArray(width * height) {
            if (bits[it / 8].toInt() shr (it % 8) and 1 == 1) -1 else 0xFF000000.toInt()
        })
    }

    private val PICTURE =
    "eNrt1z2P0zAYB/DHMkpACjHjIULzFXoLyknVhY2vURamG3xbkU6cEcMtBb4OG646dIlgveEGI1YGs2WIYh4nTal0dtoV5P/SNP7Jr0+jFCAkJC" +
    "QkJOS/SHSgnQIo+zlxNZ5AAZBBAiAG987lit5le64mDpf1bgZPdk5Rr5Nv4cS6ub0lRtwlFBKbOS72JXjGfQAZdlHUpXUMpHMzksbEiGOYGmPd" +
    "pJ/jvaS9i0B//02EYZnXXdvBAfRKUm3ywuf6fUGnRKy/lotDrla4hqLQ/d74XTPH64wrj4sG9433jnBZjrrTzknCtRlzmzMsmpRLyhtDRtyHZ9" +
    "hfygXlpasQXu1cji7igmjmKoQ3WycoQxdz3EjqdKq0brrnAE/7Xl7U3blx63DAqa0Flzu3q8PiEji/WNDCV6jnWW3rZSbWuYgl8bpJ+iVHN4Gf" +
    "jxTdOulyWTFBx8CAJmpqdwgvHK4pH+LsYvzVtqB0bu81rnqpsWmBJ5Dh8XPNbHeuOkgVNml7opLBXNodaZjvyaKu7SqHbw3xOZGHp3RISEhISE" +
    "jIEEnTNk/X+OZQgyKZUob43acNNrZEkZn2unhwhh5wEXTuJtZ0pue++Q1O0HHHdi6djrnH6JabbkHoaq97PjgCRXx1rLv1uqfoqqpzJ9GF352h" +
    "u/vVuSwdcadpy/acMse46s7rLge3YklSVV73epjfirV5VXnnZ93txWH3Y3AkGXUrdIuFdWmaHefiYrnxO3ace791WFdHOjbqCGvLzt18pny5UY" +
    "aOOzAfDzpu/8W0S8qTtc/9zVV46IWEhISEhPxr+QPOHiGd"
}
