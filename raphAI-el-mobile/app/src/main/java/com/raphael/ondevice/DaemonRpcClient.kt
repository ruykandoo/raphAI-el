package com.raphael.ondevice

import android.util.Log
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.params.KeyParameter
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Daemon RPC Client - HMAC-signed JSON-RPC over WireGuard to device daemon
 */
class DaemonRpcClient(
    private val daemonHost: String = "10.0.0.1",  // WireGuard IP of daemon
    private val daemonPort: Int = 8443,
    private val sharedSecret: String = "changeme-secret",
    private val useHttps: Boolean = false
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private val baseUrl = "${if (useHttps) "https" else "http"}://$daemonHost:$daemonPort"
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    companion object {
        private const val TAG = "DaemonRpcClient"
    }

    data class RpcResponse(
        val status: String,
        val result: String?,
        val error: String?
    )

    /** Execute RPC call */
    suspend fun call(action: String, payload: Map<String, Any>? = null): RpcResponse = withContext(Dispatchers.IO) {
        val body = mapOf("action" to action, "payload" to payload)
        val json = com.google.gson.Gson().toJson(body)
        val signature = hmacSha256(json, sharedSecret)

        val request = Request.Builder()
            .url("$baseUrl/rpc")
            .addHeader("Content-Type", "application/json")
            .addHeader("X-Signature", signature)
            .post(RequestBody.create(json, jsonMediaType))
            .build()

        try {
            val response = client.newCall(request).execute()
            val responseBody = response.body?.string() ?: return RpcResponse("error", null, "Empty response")

            if (!response.isSuccessful) {
                return RpcResponse("error", null, "HTTP ${response.code}: $responseBody")
            }

            val parsed = com.google.gson.Gson().fromJson(responseBody, RpcResponse::class.java)
            parsed
        } catch (e: Exception) {
            Log.e(TAG, "RPC call failed: $action", e)
            RpcResponse("error", null, e.message ?: "Unknown error")
        }
    }

    // Convenience methods for pre-approved commands
    suspend fun wol(): RpcResponse = call("wol")
    suspend fun unlock(): RpcResponse = call("unlock")
    suspend fun stats(): RpcResponse = call("stats")
    suspend fun apps(): RpcResponse = call("apps")

    /** Verify daemon connectivity */
    suspend fun healthCheck(): Boolean = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url("$baseUrl/health").build()
            val response = client.newCall(request).execute()
            response.isSuccessful
        } catch (e: Exception) {
            false
        }
    }

    private fun hmacSha256(data: String, key: String): String {
        val mac = HMac(org.bouncycastle.crypto.digests.SHA256Digest())
        mac.init(KeyParameter(key.toByteArray(StandardCharsets.UTF_8)))
        val out = ByteArray(32)
        mac.update(data.toByteArray(StandardCharsets.UTF_8), 0, data.length)
        mac.doFinal(out, 0)
        return out.joinToString("") { "%02x".format(it) }
    }

    fun updateConfig(host: String, port: Int, secret: String, https: Boolean) {
        // Note: Would need to recreate client for HTTPS cert pinning
    }

    fun shutdown() {
        scope.cancel()
        client.dispatcher.executorService.shutdown()
    }
}