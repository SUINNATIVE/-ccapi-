package com.example.canonlutsync

import com.burgstaller.okhttp.AuthenticationCacheInterceptor
import com.burgstaller.okhttp.CachingAuthenticatorDecorator
import com.burgstaller.okhttp.DispatchingAuthenticator
import com.burgstaller.okhttp.basic.BasicAuthenticator
import com.burgstaller.okhttp.digest.CachingAuthenticator
import com.burgstaller.okhttp.digest.Credentials
import com.burgstaller.okhttp.digest.DigestAuthenticator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class CanonCcapiClient(
    private val cameraIp: String,
    private val port: Int = 8080,
    username: String = "",
    password: String = "",
) {
    private val baseUrl = "http://$cameraIp:$port"
    private val client: OkHttpClient
    private var pollingUrl: String? = null

    @Volatile private var isPolling = false

    init {
        val builder = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)

        if (username.isNotEmpty()) {
            val creds = Credentials(username, password)
            val authenticator = DispatchingAuthenticator.Builder()
                .with("digest", DigestAuthenticator(creds))
                .with("basic", BasicAuthenticator(creds))
                .build()
            val authCache = ConcurrentHashMap<String, CachingAuthenticator>()
            builder.authenticator(CachingAuthenticatorDecorator(authenticator, authCache))
                .addInterceptor(AuthenticationCacheInterceptor(authCache))
        }
        client = builder.build()
    }

    /** Discover the CCAPI event/polling endpoint from the root capability document. */
    suspend fun connectAndDiscover(): Boolean = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("$baseUrl/ccapi").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@withContext false
            val body = response.body?.string() ?: return@withContext false
            val json = runCatching { JSONObject(body) }.getOrNull() ?: return@withContext false
            val keys = json.keys()
            while (keys.hasNext()) {
                val verKey = keys.next()
                val endpoints = json.optJSONArray(verKey) ?: continue
                for (i in 0 until endpoints.length()) {
                    val endpoint = endpoints.optJSONObject(i) ?: continue
                    val path = endpoint.optString("path")
                    val supportsGet = endpoint.optBoolean("get") ||
                        endpoint.opt("get") == 1 ||
                        (!endpoint.has("get") && endpoint.optString("method").equals("GET", ignoreCase = true))
                    if (path.endsWith("/event/polling") && supportsGet) {
                        pollingUrl = "$baseUrl$path"
                        return@withContext true
                    }
                }
            }
            false
        }
    }

    fun startSyncLoop(
        scope: CoroutineScope,
        downloadDir: File,
        preferDisplayPreview: Boolean = true,
        onStatus: (String) -> Unit,
        onNewPhotoSynced: suspend (File) -> Unit,
    ) {
        val targetPollingUrl = pollingUrl ?: return
        isPolling = true

        scope.launch(Dispatchers.IO) {
            while (isActive && isPolling) {
                try {
                    val req = Request.Builder().url("$targetPollingUrl?continue=on").build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            delay(1000)
                            return@use
                        }
                        val bodyStr = resp.body?.string().orEmpty()
                        if (bodyStr.isEmpty()) return@use
                        val addedArray = runCatching {
                            JSONObject(bodyStr).optJSONArray("addedcontents")
                        }.getOrNull() ?: return@use

                        for (i in 0 until addedArray.length()) {
                            val contentPath = addedArray.optString(i)
                            if (contentPath.isEmpty()) continue
                            val upper = contentPath.substringAfterLast('/').uppercase()
                            if (upper.endsWith(".JPG") || upper.endsWith(".JPEG")) {
                                withContext(Dispatchers.Main) {
                                    onStatus("同步中: ${contentPath.substringAfterLast("/")}")
                                }
                                val file = downloadImage(contentPath, downloadDir, preferDisplayPreview)
                                if (file != null) {
                                    withContext(Dispatchers.Main) { onNewPhotoSynced(file) }
                                }
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    delay(1000)
                }
            }
        }
    }

    /** Fetch a displayed-size JPG if supported by the camera, otherwise the original. */
    private fun downloadImage(contentPath: String, dir: File, useDisplaySize: Boolean): File? {
        dir.mkdirs()
        val outFile = File(dir, contentPath.substringAfterLast("/"))
        val candidates = if (useDisplaySize) listOf("$contentPath?kind=display", contentPath) else listOf(contentPath)
        for (urlPath in candidates) {
            val req = Request.Builder().url("$baseUrl$urlPath").build()
            try {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body ?: return@use
                    body.byteStream().use { input ->
                        outFile.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (outFile.length() == 0L) {
                        outFile.delete()
                        return@use
                    }
                    return outFile
                }
            } catch (_: Exception) {
                outFile.delete()
            }
        }
        return null
    }

    fun stop() {
        isPolling = false
    }
}
