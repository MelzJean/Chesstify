package com.android.casipong.chesstify.vision.recognition

import android.content.Context
import android.os.Process
import android.util.Log
import com.android.casipong.chesstify.core.model.ChessPiece
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.ByteArrayInputStream
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.ZipInputStream
import kotlin.math.min

internal data class LoadedYoloSession(
    val interpreter: Interpreter,
    val modelMappedBuffer: ByteBuffer,
    val inputBuffer: ByteBuffer,
    val outputArray: Array<Array<FloatArray>>,
    val inputSize: Int,
    val channelsFirst: Boolean,
    val channelCount: Int,
    val anchorCount: Int,
    val boardClassId: Int,
    val classToPiece: Map<Int, ChessPiece>,
    val delegate: AutoCloseable? = null
)

/**
 * Loads `assets/chess_detector.tflite`, parses Ultralytics embedded ZIP class metadata,
 * configures XNNPACK FP16-enabled CPU execution, and probes dynamic `416x416` input resizing.
 */
internal object YoloModelLoader {

    private const val TAG = "YoloModelLoader"
    private const val MODEL_ASSET_NAME = "chess_detector.tflite"
    private const val MAX_INFERENCE_THREADS = 4
    private const val REDUCED_INPUT_SIZE = 416
    private const val WORKER_THREAD_PRIORITY = Process.THREAD_PRIORITY_DEFAULT + 2

    val defaultClassToPiece: Map<Int, ChessPiece> = mapOf(
        1 to ChessPiece.WHITE_KING,
        2 to ChessPiece.WHITE_QUEEN,
        3 to ChessPiece.WHITE_ROOK,
        4 to ChessPiece.WHITE_BISHOP,
        5 to ChessPiece.WHITE_KNIGHT,
        6 to ChessPiece.WHITE_PAWN,
        7 to ChessPiece.BLACK_KING,
        8 to ChessPiece.BLACK_QUEEN,
        9 to ChessPiece.BLACK_ROOK,
        10 to ChessPiece.BLACK_BISHOP,
        11 to ChessPiece.BLACK_KNIGHT,
        12 to ChessPiece.BLACK_PAWN
    )

    fun load(context: Context, allowAccelerators: Boolean = true): LoadedYoloSession? {
        val appContext = context.applicationContext
        val modelBuffer = loadModelAssetBuffer(appContext) ?: return null
        val (boardClassId, classToPiece) = loadClassMetadataFromBuffer(modelBuffer)

        val prevPriority = runCatching { Process.getThreadPriority(Process.myTid()) }
            .getOrDefault(Process.THREAD_PRIORITY_DEFAULT)
        runCatching { Process.setThreadPriority(WORKER_THREAD_PRIORITY) }
        var tflite: Interpreter?
        var delegate: AutoCloseable? = null
        val inputSize: Int
        try {
            val first = createBestEffortInterpreter(modelBuffer, allowAccelerators) ?: return null
            tflite = first.interpreter
            delegate = first.delegate
            // Never call resizeInput() on GPU/NNAPI delegates: static Ultralytics exports have fixed
            // [1, 640, 640, 3] shapes, and resizing an accelerated interpreter forces a second 50 MB
            // GPU graph compilation + ~400 MB transient native memory spike on cold start.
            // When running on CPU XNNPACK (including automatic fallback when GPU/NNAPI is absent),
            // probe dynamic 416x416 resizing for ~2.37x faster CPU inference.
            val canProbeDynamicCpuResize = first.isCpuXnnpack &&
                hasDynamicInputSignature(tflite!!)
            val reducedSize = if (canProbeDynamicCpuResize) {
                tryResizeForFasterInference(tflite!!)
            } else {
                null
            }
            inputSize = if (reducedSize != null) {
                reducedSize
            } else if (canProbeDynamicCpuResize) {
                runCatching { tflite!!.close() }
                val second = createBestEffortInterpreter(modelBuffer, allowAccelerators = false) ?: return null
                tflite = second.interpreter
                delegate = second.delegate
                YoloPostProcessor.MODEL_INPUT_SIZE
            } else {
                YoloPostProcessor.MODEL_INPUT_SIZE
            }
        } finally {
            runCatching { Process.setThreadPriority(prevPriority) }
        }
        val activeTflite = tflite ?: return null

        val outShape = activeTflite.getOutputTensor(0).shape()
        var channelsFirst = true
        var channelCount = 17
        var anchorCount = 8400
        if (outShape.size == 3) {
            val d1 = outShape[1]
            val d2 = outShape[2]
            if (d1 < d2) {
                channelsFirst = true
                channelCount = d1
                anchorCount = d2
            } else {
                channelsFirst = false
                channelCount = d2
                anchorCount = d1
            }
        }

        val inputBuffer = ByteBuffer.allocateDirect(1 * inputSize * inputSize * 3 * 4)
            .order(ByteOrder.nativeOrder())
        val outputArray = if (channelsFirst) {
            Array(1) { Array(channelCount) { FloatArray(anchorCount) } }
        } else {
            Array(1) { Array(anchorCount) { FloatArray(channelCount) } }
        }

        return LoadedYoloSession(
            interpreter = activeTflite,
            modelMappedBuffer = modelBuffer,
            inputBuffer = inputBuffer,
            outputArray = outputArray,
            inputSize = inputSize,
            channelsFirst = channelsFirst,
            channelCount = channelCount,
            anchorCount = anchorCount,
            boardClassId = boardClassId,
            classToPiece = classToPiece,
            delegate = delegate
        )
    }

    private fun hasDynamicInputSignature(tflite: Interpreter): Boolean =
        runCatching {
            tflite.getInputTensor(0).shapeSignature().any { it == -1 }
        }.getOrDefault(false)

    private fun tryResizeForFasterInference(tflite: Interpreter): Int? {
        return runCatching {
            tflite.resizeInput(0, intArrayOf(1, REDUCED_INPUT_SIZE, REDUCED_INPUT_SIZE, 3))
            tflite.allocateTensors()
            val outShape = tflite.getOutputTensor(0).shape()
            if (outShape.size != 3) return@runCatching null
            val anchors = maxOf(outShape[1], outShape[2])
            if (anchors == expectedAnchorCount(REDUCED_INPUT_SIZE)) {
                Log.i(TAG, "YOLO input resized to ${REDUCED_INPUT_SIZE}px for faster CPU inference")
                REDUCED_INPUT_SIZE
            } else {
                Log.i(TAG, "YOLO graph kept $anchors anchors; using native 640px input")
                null
            }
        }.getOrElse { err ->
            Log.i(TAG, "YOLO input resize unavailable; using native 640px input", err)
            null
        }
    }

    private fun expectedAnchorCount(size: Int): Int {
        val s8 = size / 8
        val s16 = size / 16
        val s32 = size / 32
        return s8 * s8 + s16 * s16 + s32 * s32
    }

    private data class CreatedInterpreter(
        val interpreter: Interpreter,
        val delegate: AutoCloseable?,
        val isCpuXnnpack: Boolean
    )

    @Suppress("DEPRECATION")
    private fun createBestEffortInterpreter(
        modelBuffer: ByteBuffer,
        allowAccelerators: Boolean
    ): CreatedInterpreter? {
        val threadCount = (Runtime.getRuntime().availableProcessors() / 2)
            .coerceIn(2, MAX_INFERENCE_THREADS)

        if (allowAccelerators) {
            // GPU delegate first when compatible.
            try {
                val compat = CompatibilityList()
                if (compat.isDelegateSupportedOnThisDevice) {
                    val gpuDelegate = GpuDelegate()
                    val gpuOptions = Interpreter.Options().apply {
                        addDelegate(gpuDelegate)
                        setAllowFp16PrecisionForFp32(true)
                    }
                    val interpreter = Interpreter(modelBuffer.duplicate(), gpuOptions)
                    Log.i(TAG, "YOLOv8 TFLite interpreter initialized with GPU delegate")
                    return CreatedInterpreter(interpreter, gpuDelegate, isCpuXnnpack = false)
                }
                Log.i(TAG, "GPU delegate not compatible; trying NNAPI/XNNPACK")
            } catch (t: Throwable) {
                Log.i(TAG, "GPU delegate unavailable for YOLOv8; falling back", t)
            }

            // NNAPI: can use on-device accelerators when available.
            try {
                val nnapiOptions = Interpreter.Options().apply {
                    setNumThreads(threadCount)
                    setUseNNAPI(true)
                    setAllowFp16PrecisionForFp32(true)
                }
                val nnapiInterpreter = Interpreter(modelBuffer.duplicate(), nnapiOptions)
                Log.i(TAG, "YOLOv8 TFLite interpreter initialized with NNAPI")
                return CreatedInterpreter(nnapiInterpreter, null, isCpuXnnpack = false)
            } catch (t: Throwable) {
                Log.i(TAG, "NNAPI unavailable for YOLOv8; falling back to CPU XNNPACK", t)
            }
        }

        return try {
            val options = Interpreter.Options().apply {
                setNumThreads(threadCount)
                setUseXNNPACK(true)
                setAllowFp16PrecisionForFp32(true)
            }
            CreatedInterpreter(
                interpreter = Interpreter(modelBuffer.duplicate(), options),
                delegate = null,
                isCpuXnnpack = true
            )
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to initialize YOLOv8 TFLite XNNPACK interpreter", t)
            null
        }
    }

    private fun loadModelAssetBuffer(context: Context): ByteBuffer? {
        return try {
            context.assets.openFd(MODEL_ASSET_NAME).use { afd ->
                FileInputStream(afd.fileDescriptor).use { fis ->
                    fis.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
                }
            }
        } catch (_: Throwable) {
            runCatching {
                context.assets.open(MODEL_ASSET_NAME).use { stream ->
                    val bytes = stream.readBytes()
                    ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply {
                        put(bytes)
                        rewind()
                    }
                }
            }.getOrNull()
        }
    }

    private fun loadClassMetadataFromBuffer(modelBuffer: ByteBuffer): Pair<Int, Map<Int, ChessPiece>> {
        runCatching {
            val total = modelBuffer.capacity()
            val tailLen = min(total, 16_384)
            val tail = ByteArray(tailLen)
            val dup = modelBuffer.duplicate()
            dup.position(total - tailLen)
            dup.get(tail)

            var pkOffset = -1
            for (i in 0..(tail.size - 4)) {
                if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
                    tail[i + 2] == 0x03.toByte() && tail[i + 3] == 0x04.toByte()
                ) {
                    pkOffset = i
                    break
                }
            }
            if (pkOffset < 0) return 0 to defaultClassToPiece

            ZipInputStream(ByteArrayInputStream(tail, pkOffset, tail.size - pkOffset)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (entry.name.endsWith("metadata.json")) {
                        val json = JSONObject(zip.readBytes().toString(Charsets.UTF_8))
                        val names = json.optJSONObject("names") ?: return 0 to defaultClassToPiece
                        val parsedPieces = HashMap<Int, ChessPiece>(12)
                        var parsedBoardId = 0
                        val keys = names.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val id = k.toIntOrNull() ?: continue
                            val label = names.optString(k)
                            if (label.equals("board", ignoreCase = true)) {
                                parsedBoardId = id
                            } else {
                                mapLabelToPiece(label)?.let { parsedPieces[id] = it }
                            }
                        }
                        if (parsedPieces.size == 12) {
                            return parsedBoardId to parsedPieces
                        }
                        return 0 to defaultClassToPiece
                    }
                    entry = zip.nextEntry
                }
            }
        }
        return 0 to defaultClassToPiece
    }

    private fun mapLabelToPiece(label: String): ChessPiece? = when (label.trim().lowercase()) {
        "white_king", "wk", "white-king" -> ChessPiece.WHITE_KING
        "white_queen", "wq", "white-queen" -> ChessPiece.WHITE_QUEEN
        "white_rook", "wr", "white-rook" -> ChessPiece.WHITE_ROOK
        "white_bishop", "wb", "white-bishop" -> ChessPiece.WHITE_BISHOP
        "white_knight", "wn", "white-knight" -> ChessPiece.WHITE_KNIGHT
        "white_pawn", "wp", "white-pawn" -> ChessPiece.WHITE_PAWN
        "black_king", "bk", "black-king" -> ChessPiece.BLACK_KING
        "black_queen", "bq", "black-queen" -> ChessPiece.BLACK_QUEEN
        "black_rook", "br", "black-rook" -> ChessPiece.BLACK_ROOK
        "black_bishop", "bb", "black-bishop" -> ChessPiece.BLACK_BISHOP
        "black_knight", "bn", "black-knight" -> ChessPiece.BLACK_KNIGHT
        "black_pawn", "bp", "black-pawn" -> ChessPiece.BLACK_PAWN
        else -> null
    }
}
