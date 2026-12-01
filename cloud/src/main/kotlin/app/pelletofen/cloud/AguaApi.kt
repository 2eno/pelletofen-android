package app.pelletofen.cloud

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path

/** Endpoints of the cloud API (same as the manufacturer app). Constant headers come from [CloudHeaders]. */
interface AguaApi {
    @POST("appSignup")
    suspend fun appSignup(@Body body: AppSignupRequest): Response<JsonElement>

    @POST("userLogin")
    suspend fun userLogin(@Header("local") local: String, @Header("Authorization") appId: String, @Body body: LoginRequest): Response<JsonElement>

    @POST("refreshToken")
    suspend fun refreshToken(@Body body: RefreshRequest): Response<JsonElement>

    @POST("deviceList")
    suspend fun deviceList(@Header("local") local: String, @Header("Authorization") token: String, @Body body: JsonObject): Response<JsonElement>

    @POST("deviceGetInfo")
    suspend fun deviceGetInfo(@Header("local") local: String, @Header("Authorization") token: String, @Body body: DeviceRequest): Response<JsonElement>

    @POST("deviceGetRegistersMap")
    suspend fun deviceGetRegistersMap(
        @Header("local") local: String,
        @Header("Authorization") token: String,
        @Body body: RegistersMapRequest,
    ): Response<JsonElement>

    @POST("deviceGetBufferReading")
    suspend fun deviceGetBufferReading(
        @Header("local") local: String,
        @Header("Authorization") token: String,
        @Body body: BufferReadingRequest,
    ): Response<JsonElement>

    @POST("deviceRequestWriting")
    suspend fun deviceRequestWriting(@Header("local") local: String, @Header("Authorization") token: String, @Body body: WriteRequest): Response<JsonElement>

    @GET("deviceJobStatus/{id}")
    suspend fun deviceJobStatus(@Header("local") local: String, @Header("Authorization") token: String, @Path("id") id: String): Response<JsonElement>
}

@Serializable
data class AppSignupRequest(
    @SerialName("phone_type") val phoneType: String = "Android",
    @SerialName("phone_id") val phoneId: String,
    @SerialName("phone_version") val phoneVersion: String = "1.0",
    val language: String = "en",
    @SerialName("id_app") val idApp: String,
    @SerialName("push_notification_token") val pushToken: String,
    @SerialName("push_notification_active") val pushActive: Boolean = false,
)

@Serializable
data class LoginRequest(val email: String, val password: String) {
    override fun toString() = "LoginRequest(email=***, password=***)"
}

@Serializable
data class RefreshRequest(@SerialName("refresh_token") val refreshToken: String) {
    override fun toString() = "RefreshRequest(***)"
}

@Serializable
data class DeviceRequest(@SerialName("id_device") val idDevice: String, @SerialName("id_product") val idProduct: String)

@Serializable
data class RegistersMapRequest(
    @SerialName("id_device") val idDevice: String,
    @SerialName("id_product") val idProduct: String,
    @SerialName("last_update") val lastUpdate: String = "2018-06-03T08:59:54.043",
)

@Serializable
data class BufferReadingRequest(
    @SerialName("id_device") val idDevice: String,
    @SerialName("id_product") val idProduct: String,
    @SerialName("BufferId") val bufferId: Int = 1,
)

@Serializable
data class WriteRequest(
    @SerialName("id_device") val idDevice: String,
    @SerialName("id_product") val idProduct: String,
    @SerialName("Protocol") val protocol: String = "RWMSmaster",
    @SerialName("BitData") val bitData: List<Int>,
    @SerialName("Endianess") val endianess: List<String>,
    @SerialName("Items") val items: List<Int>,
    @SerialName("Masks") val masks: List<Long>,
    @SerialName("Values") val values: List<Long>,
)
