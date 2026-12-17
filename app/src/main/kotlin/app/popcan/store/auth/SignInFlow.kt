package app.popcan.store.auth

import app.popcan.store.protocol.ErrorCode
import java.security.SecureRandom

enum class SignInState(val wire: String) {
    IDLE("idle"),
    OPEN("open"),
    EXCHANGING("exchanging"),
    DONE("done"),
    FAILED("failed"),
}

class SignInFlow(private val clock: () -> Long, private val ticket: () -> String = ::randomTicket) {
    private var current: String? = null
    private var deadline = 0L
    private var closed: (() -> Unit)? = null

    var state = SignInState.IDLE
        @Synchronized get() {
            expire()
            return field
        }
        private set

    var error: ErrorCode? = null
        @Synchronized get
        private set

    @Synchronized
    fun begin(): String {
        close()
        val next = ticket()
        current = next
        deadline = clock() + LIFETIME_MILLIS
        error = null
        state = SignInState.OPEN
        return next
    }

    @Synchronized
    fun attach(ticket: String?, onClosed: () -> Unit): Boolean {
        if (!isOpen(ticket)) return false
        closed = onClosed
        return true
    }

    @Synchronized
    fun isOpen(ticket: String?): Boolean = ticket != null && ticket == current && state == SignInState.OPEN

    @Synchronized
    fun remaining(): Long = (deadline - clock()).coerceAtLeast(0)

    @Synchronized
    fun take(ticket: String?): Boolean {
        if (!isOpen(ticket)) return false
        state = SignInState.EXCHANGING
        close()
        return true
    }

    @Synchronized
    fun finish(ticket: String, failure: ErrorCode?): Boolean {
        if (ticket != current || state != SignInState.EXCHANGING) return false
        current = null
        error = failure
        state = if (failure == null) SignInState.DONE else SignInState.FAILED
        return true
    }

    @Synchronized
    fun isExchanging(ticket: String): Boolean = ticket == current && state == SignInState.EXCHANGING

    @Synchronized
    fun cancel(ticket: String? = null) {
        if (ticket != null && ticket != current) return
        current = null
        error = null
        state = SignInState.IDLE
        close()
    }

    private fun expire() {
        if (deadline != 0L && clock() >= deadline) {
            deadline = 0
            if (current != null) {
                current = null
                error = ErrorCode.TIMEOUT
                state = SignInState.FAILED
                close()
            }
        }
    }

    private fun close() {
        val listener = closed
        closed = null
        listener?.invoke()
    }

    companion object {
        const val LIFETIME_MILLIS = 15 * 60_000L

        private fun randomTicket(): String {
            val bytes = ByteArray(16).also(SecureRandom()::nextBytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
