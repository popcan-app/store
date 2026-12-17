package app.popcan.store.protocol

object Protocol {
    const val VERSION = 1

    const val DESCRIPTOR = "app.popcan.store.IStore"
    const val TRANSACTION_CALL = 1

    const val EVENTS_DESCRIPTOR = "app.popcan.store.IStoreEvents"
    const val TRANSACTION_EVENT = 1

    const val MAX_REQUEST_BYTES = 64 * 1024
    const val MAX_RESPONSE_BYTES = 512 * 1024
    const val MAX_EVENT_BYTES = 4 * 1024
    const val MAX_DEPTH = 8
    const val MAX_CALLS = 4
    const val CALL_TIMEOUT_MILLIS = 60_000L

    const val MAX_ID = 64
    const val MAX_PACKAGE = 223
    const val MAX_PACKAGES = 50
    const val MAX_QUERY = 200
    const val MAX_PERMISSION = 200
    const val MAX_PAGE_TOKEN = 4096
    const val MAX_SEARCH_APPS = 50
    const val MAX_REVIEWS = 20
    const val MAX_EMAIL = 254
    const val MAX_ACCOUNTS = 16
}

enum class ErrorCode(val wire: String, val message: String) {
    INVALID_REQUEST("invalid_request", "the request is not valid"),
    UNSUPPORTED_VERSION("unsupported_version", "this protocol version is not supported"),
    UNKNOWN_METHOD("unknown_method", "there is no such method"),
    BUSY("busy", "too many calls or downloads at once"),
    TIMEOUT("timeout", "the call took too long"),
    MODE_REQUIRED("mode_required", "no sign-in mode is selected"),
    ACCOUNT_REQUIRED("account_required", "name one of the accounts on the device"),
    ACCOUNT_UNKNOWN("account_unknown", "the account is not on the device"),
    CONSENT_REQUIRED("consent_required", "the owner has to allow access to the account"),
    SIGN_IN_REQUIRED("sign_in_required", "the owner has to sign in"),
    SIGN_IN_FAILED("sign_in_failed", "Google did not accept the sign-in"),
    NOT_FOUND("not_found", "Play does not offer this app or version here"),
    NOT_OWNED("not_owned", "the app is not free and the account does not own it"),
    NOT_SUPPORTED("not_supported", "the app is not available for this device or country"),
    RATE_LIMITED("rate_limited", "Google limits requests, try later"),
    NETWORK("network", "Google cannot be reached"),
    UPSTREAM("upstream", "Google answered with something unexpected"),
    INTEGRITY("integrity", "a downloaded file does not match its size or hash"),
    TOO_LARGE("too_large", "the answer or download is over the limit"),
    STORAGE("storage", "there is not enough space or the file cannot be written"),
    CANCELLED("cancelled", "the download was cancelled"),
    UNKNOWN_DOWNLOAD("unknown_download", "there is no such download or file"),
    INTERNAL("internal", "the store failed"),
}

class StoreException(val code: ErrorCode, cause: Throwable? = null) : Exception(code.message, cause)
