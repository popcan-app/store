package app.popcan.store

import app.popcan.store.auth.DeviceAccounts
import app.popcan.store.auth.TokenAnswer
import app.popcan.store.auth.Vault

class MemoryVault : Vault {
    private val values = HashMap<String, ByteArray>()

    override fun read(name: String) = values[name]

    override fun write(name: String, value: ByteArray) {
        values[name] = value
    }

    override fun clear() = values.clear()
}

object NoAccounts : DeviceAccounts<String> {
    override fun emails(): List<String> = emptyList()

    override suspend fun token(email: String, rejected: String?): TokenAnswer<String> = error("no accounts")
}
