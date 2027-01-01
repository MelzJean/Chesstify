package com.android.casipong.chesstify.engine

/**
 * JNI bridge to the native C++ Stockfish library (`libstockfish_jni.so`).
 */
object StockfishNativeBridge {
    init {
        System.loadLibrary("stockfish_jni")
    }

    external fun nativeInit(): Boolean
    external fun nativeSendCommand(command: String): Boolean
    external fun nativeReadLine(): String?
}
