package com.vnlator.suite

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

/** One neural network: a float picture 1x3xHxW in, a float tensor out. */
internal interface OcrNet : AutoCloseable {
    class Out(val data: FloatArray, val shape: LongArray)
    fun run(input: FloatArray, height: Int, width: Int): Out
    /** The character list stored in the model file, or null. */
    fun characters(): String?
}

/**
 * ONNX Runtime. The same ai.onnxruntime classes come from onnxruntime-android in the app and from
 * onnxruntime in the unit tests and the lab. Nothing else in the package refers to them.
 */
internal class OrtNet(model: ByteArray, threads: Int) : OcrNet {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(threads)
        options.setInterOpNumThreads(1)
        // Waiting threads must sleep: the game being tested needs the processor.
        options.addConfigEntry("session.intra_op.allow_spinning", "0")
        // Every picture has another size; keeping buffers per size would only add memory.
        options.setMemoryPatternOptimization(false)
        options.setCPUArenaAllocator(false)
        env.createSession(model, options)
    }
    private val inputName = session.inputNames.first()

    override fun run(input: FloatArray, height: Int, width: Int): OcrNet.Out =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, height.toLong(), width.toLong())).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val out = result.get(0) as OnnxTensor
                val buffer = out.floatBuffer
                val data = FloatArray(buffer.remaining())
                buffer.get(data)
                OcrNet.Out(data, out.info.shape)
            }
        }

    override fun characters(): String? = session.metadata.customMetadata["character"]

    override fun close() = session.close()
}
