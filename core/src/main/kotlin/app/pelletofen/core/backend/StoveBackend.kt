package app.pelletofen.core.backend

import app.pelletofen.core.command.RegisterWrite
import app.pelletofen.core.register.RegisterMap

/** A stove of the account (`deviceList` + `deviceGetInfo`). */
data class StoveDevice(
    val id: String,
    val idDevice: String,
    val idProduct: String,
    val name: String,
    val serial: String? = null,
    val productName: String? = null,
    val isOnline: Boolean? = null,
    val idRegistersMap: String? = null,
    val mac: String? = null,
) {
    /** Stable key for local data (schedules, history, cache). */
    val key: String get() = "$idDevice/$idProduct"
}

/** Register map plus its raw JSON (`registers` array) for the local cache. */
class LoadedRegisterMap(val map: RegisterMap, val registersJson: String, val idRegistersMap: String?)

/** Errors of a stove backend, mapped to user-facing messages in the app. */
sealed class StoveException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** No connection to the cloud (DNS, TLS, timeout …). */
    class Network(cause: Throwable) : StoveException("cloud unreachable: ${cause.javaClass.simpleName}", cause)

    /** Email or password wrong. */
    class InvalidCredentials : StoveException("login failed: invalid credentials")

    /** Credentials missing (not logged in). */
    class NotLoggedIn : StoveException("not logged in")

    /** Unexpected HTTP status. */
    class Http(val code: Int, val path: String, val serverMessage: String? = null) :
        StoveException("HTTP $code on $path" + (serverMessage?.let { ": $it" } ?: ""))

    /** The stove did not answer the buffer read in time (offline, module busy). */
    class StoveNotResponding(val seconds: Int) : StoveException("stove did not respond within $seconds s")

    /** The cloud accepted a write but the stove did not confirm it (no "Cmd"). */
    class WriteNotConfirmed(val status: String?) : StoveException("write not confirmed (status '${status ?: "-"}')")

    /** The cloud answered a write with 401. The command may or may not have run: read the state before retrying. */
    class WriteAuthRejected : StoveException("write rejected with HTTP 401 (state unknown, not repeated)")

    /** Response could not be interpreted. */
    class Protocol(message: String) : StoveException(message)
}

/** Access to stoves: the real cloud or the simulated demo stove. */
interface StoveBackend {
    val isDemo: Boolean

    suspend fun devices(): List<StoveDevice>

    suspend fun registerMap(device: StoveDevice): LoadedRegisterMap

    /** Reads the register buffer (offset → raw word). */
    suspend fun readBuffer(device: StoveDevice): Map<Int, Long>

    /** Writes registers in one request. Returns only if the stove confirmed the write. */
    suspend fun write(device: StoveDevice, writes: List<RegisterWrite>)
}
