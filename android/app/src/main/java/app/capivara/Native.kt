package app.capivara

/** Núcleo em Rust (libcapivara.so): o mesmo servidor do Capivara desktop. */
object Native {
    init {
        System.loadLibrary("capivara")
    }

    /** Sobe o servidor local e devolve a porta (ou -1; ver [lastError]). */
    @JvmStatic external fun start(config: String, host: NativeHost): Int

    @JvmStatic external fun lastError(): String
}
