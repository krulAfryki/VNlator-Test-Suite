package com.vnlator.suite

import android.util.Log
import java.io.File

/**
 * The text reader with the models of the unpacked package (<suiteDir>/models), or null when they are missing or ONNX
 * Runtime does not load. Cheap: the models load on the first read.
 */
fun OcrReader.Companion.create(suiteDir: File): TextReader? {
    val models = File(suiteDir, "models")
    if (!File(models, DETECTOR).isFile || !File(models, RECOGNIZER).isFile) {
        Log.w("OcrReader", "no text recognition models in $models")
        return null
    }
    try {
        // Loads the native libraries through the class loader of this package, which the app gave their folder.
        ai.onnxruntime.OrtEnvironment.getEnvironment()
    } catch (e: Throwable) {
        Log.w("OcrReader", "ONNX Runtime does not load", e)
        return null
    }
    return OcrReader(models = { name -> File(models, name).takeIf { it.isFile }?.readBytes() }, log = { Log.w("OcrReader", it) })
}
