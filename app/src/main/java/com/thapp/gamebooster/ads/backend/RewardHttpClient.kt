package com.thapp.gamebooster.ads.backend

import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

@Singleton
class RewardHttpClient @Inject constructor() {
    data class Reply(val status: Int, val text: String)
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    suspend fun request(url: String, bearer: String, body: String?): Reply = suspendCancellableCoroutine {
        continuation ->
        val builder = Request.Builder().url(url)
            .header("Authorization", "Bearer $bearer")
            .header("Accept", "application/json")
        if (body == null) builder.get()
        else builder.post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
        val call = client.newCall(builder.build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use {
                        val bytes = it.body?.byteStream()?.use { input ->
                            val buffer = ByteArray(16_385)
                            var count = 0
                            while (count < buffer.size) {
                                val read = input.read(buffer, count, buffer.size - count)
                                if (read < 0) break
                                count += read
                            }
                            check(count < buffer.size) { "Reward response exceeds size limit." }
                            buffer.copyOf(count)
                        } ?: ByteArray(0)
                        Reply(it.code, String(bytes, Charsets.UTF_8))
                    }
                    if (continuation.isActive) continuation.resume(result)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }
}
