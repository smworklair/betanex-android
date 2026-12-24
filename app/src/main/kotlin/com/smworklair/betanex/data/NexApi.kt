package com.smworklair.betanex.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Response
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

@Serializable
data class LoginRequest(
    val tenant: String,
    val email: String,
    val password: String
)

@Serializable
data class SessionUserDto(
    val id: String,
    val email: String,
    @SerialName("display_name") val displayName: String = "",
    val roles: List<String> = emptyList(),
    val tenant: String = ""
)

@Serializable
data class AccountDto(
    val id: String,
    val code: String,
    val name: String,
    val type: String,
    val currency: String = "RUB",
    val balance: Long = 0L
)

@Serializable
data class EntryLineDto(
    @SerialName("account_id") val accountId: String,
    val side: String,
    val amount: Long
)

@Serializable
data class EntryDto(
    val id: String,
    val memo: String = "",
    val lines: List<EntryLineDto> = emptyList(),
    @SerialName("posted_at") val postedAt: String = ""
)

@Serializable
data class PostEntryRequest(
    val memo: String,
    val lines: List<EntryLineDto>
)

@Serializable
data class StatusDto(val status: String = "ok")

@Serializable
data class ProblemDto(
    val title: String? = null,
    val status: Int? = null,
    val detail: String? = null
)

/** Контракт Retrofit строго по betaNEX api/openapi.yaml */
interface NexApi {
    @POST("api/v1/auth/login")
    suspend fun login(@Body request: LoginRequest): SessionUserDto

    @POST("api/v1/auth/logout")
    suspend fun logout(): retrofit2.Response<Unit>

    @GET("api/v1/finance/accounts")
    suspend fun listAccounts(): List<AccountDto>

    @GET("api/v1/finance/entries")
    suspend fun listEntries(): List<EntryDto>

    @POST("api/v1/finance/entries")
    suspend fun postEntry(
        @Body request: PostEntryRequest,
        @Header("Idempotency-Key") idempotencyKey: String
    ): StatusDto
}

/** Хранит httpOnly-cookie `nex_session` между запросами. */
class InMemoryCookieJar : CookieJar {
    private val store = ConcurrentHashMap<String, List<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isNotEmpty()) store[url.host] = cookies
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> =
        store[url.host].orEmpty().filter { it.expiresAt >= System.currentTimeMillis() }

    fun clear() = store.clear()
}

/** Позволяет менять URL сервера `cmd/nexd` без пересоздания Retrofit. */
class BaseUrlHolder(initialUrl: String) {
    private val ref = AtomicReference(normalize(initialUrl))

    fun get(): String = ref.get()

    fun set(url: String): Boolean {
        val normalized = normalize(url)
        normalized.toHttpUrlOrNull() ?: return false
        ref.set(normalized)
        return true
    }

    private fun normalize(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.endsWith('/')) trimmed else "$trimmed/"
    }
}

private class DynamicBaseUrlInterceptor(private val holder: BaseUrlHolder) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val target = holder.get().toHttpUrlOrNull() ?: return chain.proceed(req)
        val newUrl = req.url.newBuilder()
            .scheme(target.scheme)
            .host(target.host)
            .port(target.port)
            .build()
        return chain.proceed(req.newBuilder().url(newUrl).build())
    }
}

object NexClientFactory {
    val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    fun parseHttpError(e: HttpException): String {
        val raw = runCatching { e.response()?.errorBody()?.string() }.getOrNull()
        val problem = raw?.let { runCatching { json.decodeFromString<ProblemDto>(it) }.getOrNull() }
        return problem?.detail?.takeIf { it.isNotBlank() }
            ?: problem?.title?.takeIf { it.isNotBlank() }
            ?: "HTTP ${e.code()}"
    }

    fun create(
        baseUrl: String,
        cookieJar: CookieJar = InMemoryCookieJar(),
        baseUrlHolder: BaseUrlHolder = BaseUrlHolder(baseUrl)
    ): NexApi {
        val client = OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .addInterceptor(DynamicBaseUrlInterceptor(baseUrlHolder))
            .build()

        return Retrofit.Builder()
            .baseUrl(baseUrlHolder.get())
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(NexApi::class.java)
    }
}
