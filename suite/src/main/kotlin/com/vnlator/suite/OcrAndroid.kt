package com.vnlator.suite

import android.content.Context
import android.util.Log
import java.io.IOException

private const val ASSETS = "testlab/ocr"

/**
 * The text reader with the models bundled in the APK (.github/scripts/fetch-testlab-ocr.sh), or null when this build
 * has no models or ONNX Runtime does not load. Cheap: the models load on the first read.
 */
fun OcrReader.Companion.create(context: Context): TextReader? {
    val assets = context.applicationContext.assets
    val present = try {
        val names = assets.list(ASSETS).orEmpty()
        DETECTOR in names && RECOGNIZER in names
    } catch (e: IOException) {
        false
    }
    if (!present) {
        Log.w("OcrReader", "this build has no text recognition models")
        return null
    }
    try {
        ai.onnxruntime.OrtEnvironment.getEnvironment()
    } catch (e: Throwable) {
        Log.w("OcrReader", "ONNX Runtime does not load", e)
        return null
    }
    return OcrReader(
        models = { name -> assets.open("$ASSETS/$name").use { it.readBytes() } },
        log = { Log.w("OcrReader", it) },
    )
}
