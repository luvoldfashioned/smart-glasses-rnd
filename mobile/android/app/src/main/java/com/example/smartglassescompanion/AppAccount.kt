package com.example.smartglassescompanion

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject

internal val serverBaseUrl = BuildConfig.SSUDAM_SERVER_URL.trimEnd('/')
internal val accountLoginEnabled = BuildConfig.SSUDAM_SUPABASE_URL.isNotBlank()

internal object AppAccount {
    private data class Session(val access: String, val refresh: String, val expiresAt: Long)
    private val mediaType = "application/json".toMediaType()
    private val client = OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    private val lock = Any()
    private var session: Session? = null
    private val signedInState = MutableStateFlow(false)
    val signedIn = signedInState.asStateFlow()

    suspend fun signIn(email: String, password: String) = withContext(Dispatchers.IO) {
        val account = exchange("password", JSONObject().put("email", email).put("password", password))
        val check = Request.Builder().url("$serverBaseUrl/v1/sessions?limit=1")
            .header("Authorization", "Bearer ${account.access}").build()
        client.newCall(check).execute().use { response ->
            if (!response.isSuccessful) throw IOException(when (response.code) {
                403 -> "이 계정에 연결된 가족이 없습니다."
                400 -> "이 계정의 가족 연결 설정을 확인해 주세요."
                else -> "쓰담 서버 연결을 확인해 주세요. (HTTP ${response.code})"
            })
        }
        synchronized(lock) {
            session = account
            signedInState.value = true
        }
    }

    fun signOut() = synchronized(lock) { clear() }

    val interceptor = Interceptor { chain ->
        val request = chain.request()
        if (!accountLoginEnabled) return@Interceptor chain.proceed(request)
        val base = serverBaseUrl.toHttpUrl()
        val url = request.url
        if (url.scheme != base.scheme || url.host != base.host ||
            url.port != base.port || !url.encodedPath.startsWith("/v1/")) {
            throw IOException("쓰담 서버 주소를 확인해 주세요.")
        }
        val token = synchronized(lock) { accessToken() }
        val response = chain.proceed(request.newBuilder().header("Authorization", "Bearer $token").build())
        if (response.code == 401) synchronized(lock) {
            if (session?.access == token) clear()
        }
        response
    }

    private fun accessToken(): String {
        val current = session ?: throw IOException("쓰담에 로그인해 주세요.")
        if (System.currentTimeMillis() + 30_000 < current.expiresAt) return current.access
        try {
            return exchange("refresh_token", JSONObject().put("refresh_token", current.refresh)).also {
                session = it
            }.access
        } catch (error: InvalidLogin) {
            clear()
            throw error
        }
    }

    private fun clear() {
        session = null
        signedInState.value = false
    }

    private fun exchange(grant: String, payload: JSONObject): Session {
        val base = BuildConfig.SSUDAM_SUPABASE_URL.trimEnd('/').toHttpUrl()
        require(base.isHttps)
        val url = base.newBuilder().addPathSegments("auth/v1/token")
            .addQueryParameter("grant_type", grant).build()
        val request = Request.Builder().url(url)
            .header("apikey", BuildConfig.SSUDAM_SUPABASE_PUBLISHABLE_KEY)
            .post(payload.toString().toRequestBody(mediaType)).build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                if (response.code in listOf(400, 401, 403)) {
                    throw InvalidLogin(if (grant == "password") "이메일과 비밀번호를 확인해 주세요."
                        else "로그인 시간이 지났어요. 다시 로그인해 주세요.")
                }
                throw IOException("로그인 서버에 연결하지 못했습니다. (HTTP ${response.code})")
            }
            try {
                val json = JSONObject(response.body?.string().orEmpty())
                val access = json.getString("access_token")
                val refresh = json.getString("refresh_token")
                val expiresIn = json.getLong("expires_in")
                if (access.isBlank() || refresh.isBlank() || expiresIn <= 0) throw JSONException("Invalid session")
                Session(access, refresh, System.currentTimeMillis() + expiresIn * 1000)
            } catch (_: JSONException) {
                throw IOException("로그인 응답을 읽지 못했습니다.")
            }
        }
    }

    private class InvalidLogin(message: String) : IOException(message)
}
