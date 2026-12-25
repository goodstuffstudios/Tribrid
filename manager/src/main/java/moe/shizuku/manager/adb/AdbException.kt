package moe.shizuku.manager.adb

@Suppress("NOTHING_TO_INLINE")
inline fun adbError(message: Any): Nothing = throw AdbException(message.toString())

open class AdbException : Exception {

    constructor(message: String, cause: Throwable?) : super(message, cause)
    constructor(message: String) : super(message)
    constructor(cause: Throwable) : super(cause)
    constructor()
}

class AdbInvalidPairingCodeException : AdbException()

class AdbKeyException(cause: Throwable) : AdbException(cause)

/** The phone asked whether to allow this app's debugging key, and nobody said yes. */
class AdbNotApprovedException(cause: Throwable) :
    java.io.IOException("Debugging wasn't approved on the phone. Start again and tap Allow, with Always allow ticked", cause)
