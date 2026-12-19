package com.sofar.kmp.demo.feature.pqc.probe

import android.os.Build
import com.sofar.kmp.network.engine.NetworkConfig
import com.sofar.kmp.network.engine.NetworkEngine
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.cio.endpoint
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import org.conscrypt.Conscrypt
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * 一次请求的结果
 * Result of a single request
 */
class FetchResult(
  val body: String,
  /** 客户端侧可读到的握手信息（协商的 TLS 版本、group 等），读不到时为 null */
  val note: String?,
)

/**
 * 按 [PqcPath] 构造客户端并发起 HTTPS GET；每次请求新建连接，避免会话复用影响结果
 * Builds a client per [PqcPath] and issues an HTTPS GET; a fresh connection each time to avoid session reuse
 */
class PqcClients {

  private val systemTrustManager: X509TrustManager by lazy {
    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
      .apply { init(null as KeyStore?) }
      .trustManagers
      .filterIsInstance<X509TrustManager>()
      .first()
  }

  /** 独立 Conscrypt：只用于本链路，不 insertProviderAt，避免影响其他链路 */
  private val conscryptProvider by lazy { Conscrypt.newProvider() }
  private val conscryptTrustManager: X509TrustManager by lazy { Conscrypt.getDefaultX509TrustManager() }

  suspend fun fetch(path: PqcPath, url: String): FetchResult = withContext(Dispatchers.IO) {
    when (path) {
      PqcPath.OKHTTP_DEFAULT -> okHttpFetch(baseOkHttp().build(), url)
      PqcPath.OKHTTP_COMPAT_FACTORY -> okHttpFetch(compatOkHttp(), url)
      PqcPath.KMP_DEFAULT -> kmpFetch(url, trustAll = false)
      PqcPath.KMP_TRUST_ALL -> kmpFetch(url, trustAll = true)
      PqcPath.KTOR_CIO -> cioFetch(url)
      PqcPath.SYSTEM_NAMED_GROUPS -> rawSocketFetch(systemSslContext().socketFactory, url, ::applyNamedGroups)
      PqcPath.CONSCRYPT_BUNDLED -> okHttpFetch(conscryptOkHttp(), url) { Conscrypt.getGroupName(it) }
    }
  }

// ---------------- OkHttp ----------------

  private fun baseOkHttp() = OkHttpClient.Builder()
    .connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
    .readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
    .retryOnConnectionFailure(false)

  private fun compatOkHttp(): OkHttpClient {
    val factory = CompatProtocolSocketFactory(systemSslContext().socketFactory)
    return baseOkHttp().sslSocketFactory(factory, systemTrustManager).build()
  }

  private fun conscryptOkHttp(): OkHttpClient {
    val ctx = SSLContext.getInstance("TLS", conscryptProvider).apply { init(null, arrayOf(conscryptTrustManager), null) }
    return baseOkHttp().sslSocketFactory(ctx.socketFactory, conscryptTrustManager).build()
  }

  /** 通过 EventListener 拿到实际 SSLSocket，读取协商的 TLS 版本（以及可选的 group） */
  private fun okHttpFetch(client: OkHttpClient, url: String, groupName: ((SSLSocket) -> String?)? = null): FetchResult {
    val note = AtomicReference<String?>()
    val listener = object : EventListener() {
      override fun connectionAcquired(call: Call, connection: Connection) {
        val socket = connection.socket() as? SSLSocket ?: return
        val group = groupName?.let { runCatching { it(socket) }.getOrNull() }
        note.set("client: tls=${socket.session.protocol}" + (group?.let { ", group=$it" } ?: ""))
      }
    }
    val request = Request.Builder().url(url).build()
    client.newBuilder().eventListener(listener).build().newCall(request).execute().use { resp ->
      return FetchResult(resp.body?.string() ?: "", note.get())
    }
  }

  // ---------------- kmp-network / Ktor ----------------

  private suspend fun kmpFetch(url: String, trustAll: Boolean): FetchResult {
    val config = NetworkConfig.Builder()
      .setBaseUrl(url)
      .setConnectTimeout(TIMEOUT_MS)
      .setSocketTimeout(TIMEOUT_MS)
      .setTrustAll(trustAll)
      .build()
    val engine = NetworkEngine(config)
    try {
      return FetchResult(engine.httpClient.get(url).bodyAsText(), null)
    } finally {
      engine.close()
    }
  }

  private suspend fun cioFetch(url: String): FetchResult = HttpClient(CIO) {
    engine {
      requestTimeout = TIMEOUT_MS
      endpoint {
        connectTimeout = TIMEOUT_MS
        connectAttempts = 1
      }
    }
  }.use { FetchResult(it.get(url).bodyAsText(), null) }

// ---------------- 原生 SSLSocket ----------------

  private fun systemSslContext(): SSLContext =
    SSLContext.getInstance("TLS").apply { init(null, arrayOf(systemTrustManager), null) }

  /** 原生 SSLSocket 发送 HTTP/1.1 GET；[configure] 在握手前调用，返回值写入 note */
  private fun rawSocketFetch(factory: SSLSocketFactory, url: String, configure: (SSLSocket) -> String?): FetchResult {
    val uri = URI(url)
    val port = if (uri.port > 0) uri.port else HTTPS_PORT
    Socket().use { raw ->
      raw.connect(InetSocketAddress(uri.host, port), TIMEOUT_MS.toInt())
      raw.soTimeout = TIMEOUT_MS.toInt()
      (factory.createSocket(raw, uri.host, port, true) as SSLSocket).use { tls ->
        tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        val configured = configure(tls)
        tls.startHandshake()
        val path = uri.rawPath.ifEmpty { "/" }
        val req = "GET $path HTTP/1.1\r\nHost: ${uri.host}\r\nUser-Agent: pqc-demo\r\nConnection: close\r\n\r\n"
        tls.outputStream.apply { write(req.toByteArray(Charsets.US_ASCII)) }.flush()
        val resp = tls.inputStream.readBytes().toString(Charsets.UTF_8)
        return FetchResult(resp.substringAfter("\r\n\r\n"), "client: tls=${tls.session.protocol}, $configured")
      }
    }
  }

  /** 反射调用 SSLParameters.setNamedGroups（Java 20 API）；Android 不提供时抛异常，结果即为“不支持 opt-in” */
  private fun applyNamedGroups(socket: SSLSocket): String {
    val setter = runCatching {
      SSLParameters::class.java.getMethod("setNamedGroups", Array<String>::class.java)
    }.getOrNull()
      ?: throw UnsupportedOperationException("SSLParameters.setNamedGroups 不存在（API ${Build.VERSION.SDK_INT}）")
    val params = socket.sslParameters
    setter.invoke(params, PQC_FIRST_GROUPS)
    socket.sslParameters = params
    return "namedGroups=${readNamedGroups(socket.sslParameters) ?: "读取失败"}"
  }

  companion object {
    const val TIMEOUT_MS = 8_000L
    private const val HTTPS_PORT = 443

    /** opt-in 时声明的 group 顺序：PQC 优先，经典算法兜底 */
    private val PQC_FIRST_GROUPS = arrayOf("X25519MLKEM768", "X25519", "secp256r1", "secp384r1")

    /** 反射读取 SSLParameters.getNamedGroups；API 不存在时返回 null */
    fun readNamedGroups(params: SSLParameters): String? = runCatching {
      val getter = SSLParameters::class.java.getMethod("getNamedGroups")
      (getter.invoke(params) as? Array<*>)?.joinToString() ?: "null（使用实现默认值）"
    }.getOrNull()
  }
}

/**
 * 等效包装：enabledProtocols = 全部非 SSL 协议
 */
private class CompatProtocolSocketFactory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {

  override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
  override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
  override fun createSocket(): Socket = delegate.createSocket()
  override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket =
    upgrade(delegate.createSocket(s, host, port, autoClose))

  override fun createSocket(host: String?, port: Int): Socket = upgrade(delegate.createSocket(host, port))
  override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
    upgrade(delegate.createSocket(host, port, localHost, localPort))

  override fun createSocket(host: InetAddress?, port: Int): Socket = upgrade(delegate.createSocket(host, port))
  override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
    upgrade(delegate.createSocket(address, port, localAddress, localPort))

  private fun upgrade(socket: Socket): Socket = socket.also {
    if (it is SSLSocket) {
      it.enabledProtocols = it.supportedProtocols.filterNot { p -> p.uppercase().contains("SSL") }.toTypedArray()
    }
  }
}
