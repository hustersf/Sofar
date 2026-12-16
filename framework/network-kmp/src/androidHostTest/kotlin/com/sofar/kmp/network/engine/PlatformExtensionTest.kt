package com.sofar.kmp.network.engine

import com.sofar.kmp.network.tls.LocalTlsConfig
import com.sofar.kmp.network.tls.LocalTlsEngine
import com.sofar.kmp.network.tls.TestCerts
import com.sofar.kmp.network.tls.setLocalTls
import io.ktor.client.engine.cio.CIOEngineConfig
import io.ktor.client.engine.okhttp.OkHttpConfig
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.DataInputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * 验证平台扩展的接入与执行顺序。不访问网络：在最后一个 customizer 里加一个直接返回假响应的应用拦截器。
 */
class PlatformExtensionTest {

  private val engines = mutableListOf<NetworkEngine>()

  @AfterTest
  fun tearDown() = engines.forEach { it.close() }

  private val defaultHostnameVerifier: HostnameVerifier = OkHttpClient.Builder().build().hostnameVerifier

  /** 记录 customizer 执行时 builder 的状态，以及最终请求的 URL */
  private class Probe {
    var snapshot: OkHttpClient? = null
    var requestedUrl: String? = null
    var invocations = 0

    val customizer = OkHttpCustomizer { builder ->
      invocations++
      snapshot = builder.build()
      builder.addInterceptor(
        Interceptor { chain ->
          requestedUrl = chain.request().url.toString()
          Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(HTTP_OK)
            .message("OK")
            .body("ok".toResponseBody("text/plain".toMediaType()))
            .build()
        },
      )
    }
  }

  private fun engine(block: NetworkConfig.Builder.() -> Unit): NetworkEngine =
    NetworkEngine(NetworkConfig.Builder().apply(block).build()).also { engines += it }

  private fun NetworkEngine.call(path: String = "api/test"): String = runBlocking { httpClient.get(path).bodyAsText() }

  @Test
  fun okHttpCustomizerIsInvoked() {
    val probe = Probe()
    val engine = engine {
      setBaseUrl("https://192.168.0.60/")
      configureOkHttp(probe.customizer)
    }
    assertEquals("ok", engine.call())
    assertTrue(probe.invocations >= 1)
    assertEquals("https://192.168.0.60/api/test", probe.requestedUrl)
  }

  @Test
  fun okHttpCustomizerRunsAfterSdkCertificatePolicy() {
    val probe = Probe()
    val engine = engine {
      setBaseUrl("https://192.168.0.60/")
      setTrustAll(true)
      configureOkHttp(probe.customizer)
    }
    engine.call()
    // trustAll 设置的 hostnameVerifier 已经生效 → 说明证书策略先于 customizer 执行，customizer 可覆盖它
    val snapshot = assertNotNull(probe.snapshot)
    assertNotSame(defaultHostnameVerifier, snapshot.hostnameVerifier)
  }

  @Test
  fun localTlsReplacesSdkCertificatePolicyAndKeepsDefaultHostnameVerifier() {
    val probe = Probe()
    val engine = engine {
      setBaseUrl("https://192.168.0.60/")
      setTrustedCerts(listOf(TestCerts.ROOT))
      setLocalTls { setHostnameVerification(true) }
      configureOkHttp(probe.customizer)
    }
    engine.call()
    val snapshot = assertNotNull(probe.snapshot)
    // SDK 的 configureCustomCertificate 会把 hostnameVerifier 设为全放行；被跳过时保持默认
    assertSame(defaultHostnameVerifier, snapshot.hostnameVerifier)
  }

  @Test
  fun localTlsDisableHostnameVerification() {
    val probe = Probe()
    val engine = engine {
      setBaseUrl("https://192.168.0.60/")
      setTrustedCerts(listOf(TestCerts.ROOT))
      setLocalTls { setHostnameVerification(false) }
      configureOkHttp(probe.customizer)
    }
    engine.call()
    assertNotSame(defaultHostnameVerifier, assertNotNull(probe.snapshot).hostnameVerifier)
  }

  // ---------------- 引擎选择 ----------------

  @Test
  fun noLocalTlsUsesOkHttpExplicitly() {
    val engine = engine { setBaseUrl("https://192.168.0.60/") }
    assertIs<OkHttpConfig>(engine.httpClient.engine.config)
  }

  @Test
  fun localTlsWithoutSniUsesOkHttp() {
    val engine = engine {
      setBaseUrl("https://192.168.0.60/")
      setTrustAll(true)
      setLocalTls { }
    }
    assertIs<OkHttpConfig>(engine.httpClient.engine.config)
  }

  @Test
  fun localTlsWithSniUsesOkHttpByDefault() {
    val engine = engine {
      setBaseUrl("https://192.168.0.60/")
      setTrustAll(true)
      setLocalTls { setSni(STANDARD_SNI) }
    }
    assertIs<OkHttpConfig>(engine.httpClient.engine.config)
  }

  @Test
  fun localTlsCioEngineUsesCio() {
    val engine = engine {
      setBaseUrl("https://192.168.0.60/")
      setTrustAll(true)
      setLocalTls {
        setSni(RAW_SNI)
        setEngine(LocalTlsEngine.CIO)
      }
    }
    assertIs<CIOEngineConfig>(engine.httpClient.engine.config)
  }

  @Test
  fun localTlsCioEngineRequiresSni() {
    assertFailsWith<IllegalArgumentException> {
      NetworkConfig.Builder().setLocalTls { setEngine(LocalTlsEngine.CIO) }
    }
  }

  @Test
  fun localTlsCioEngineRejectsConfigureOkHttp() {
    // build() 时即失败，不等到首次请求
    assertFailsWith<IllegalArgumentException> {
      NetworkConfig.Builder()
        .setBaseUrl("https://192.168.0.60/")
        .setTrustAll(true)
        .setLocalTls {
          setSni(RAW_SNI)
          setEngine(LocalTlsEngine.CIO)
        }
        .configureOkHttp { }
        .build()
    }
  }

  @Test
  fun localTlsOkHttpSniRewritesHostAndMapsDns() {
    val probe = Probe()
    val engine = engine {
      setBaseUrl("https://192.168.0.60:8443/")
      setTrustAll(true)
      setLocalTls { setSni(STANDARD_SNI) }
      configureOkHttp(probe.customizer)
    }
    engine.call("api/test?x=1")
    // 请求 host 改写为 SNI，端口 / 路径 / 查询参数保持不变
    assertEquals("https://$STANDARD_SNI:8443/api/test?x=1", probe.requestedUrl)
    val snapshot = assertNotNull(probe.snapshot)
    assertEquals(listOf(InetAddress.getByName("192.168.0.60")), snapshot.dns.lookup(STANDARD_SNI))
    assertEquals(Proxy.NO_PROXY, snapshot.proxy)
  }

  /** SDK 不按 OkHttp 的 URL host 规则校验 SNI：OkHttp 不接受的 SNI 也能 build */
  @Test
  fun localTlsOkHttpDoesNotApplyOkHttpHostRules() {
    val engine = engine {
      setBaseUrl("https://192.168.0.60/")
      setTrustAll(true)
      setLocalTls { setSni(RAW_SNI) }
    }
    assertIs<OkHttpConfig>(engine.httpClient.engine.config)
  }

  @Test
  fun localTlsOkHttpSniRequiresIpBaseUrl() {
    assertFailsWith<IllegalArgumentException> {
      NetworkConfig.Builder()
        .setBaseUrl("https://device.example.com/")
        .setTrustAll(true)
        .setLocalTls { setSni(STANDARD_SNI) }
        .build()
    }
  }

  /** 抓取 CIO 实际发出的 ClientHello：不含 '.'、带空格括号的 SNI 原样写入 server_name */
  @Test
  fun localTlsCioEngineSendsRawSniInClientHello() {
    val captured = captureClientHelloSni {
      setSni(RAW_SNI)
      setEngine(LocalTlsEngine.CIO)
    }
    assertEquals(RAW_SNI, captured)
  }

  /** 抓取 OkHttp + DNS 映射实际发出的 ClientHello：SNI 映射到回环地址后由系统 TLS 发送 */
  @Test
  fun localTlsOkHttpSniSendsSniInClientHello() {
    val captured = captureClientHelloSni { setSni(STANDARD_SNI) }
    assertEquals(STANDARD_SNI, captured)
  }

  /** 本机回环起一个只读 ClientHello 的服务端，返回客户端发出的 SNI */
  private fun captureClientHelloSni(localTls: LocalTlsConfig.Builder.() -> Unit): String? =
    ServerSocket(0, 1, InetAddress.getByName(LOOPBACK_IP)).use { server ->
      server.soTimeout = SERVER_ACCEPT_TIMEOUT_MS
      val executor = Executors.newSingleThreadExecutor()
      try {
        val captured = executor.submit<String?> {
          server.accept().use { conn -> ClientHelloSni.read(DataInputStream(conn.getInputStream())) }
        }
        val engine = engine {
          setBaseUrl("https://$LOOPBACK_IP:${server.localPort}/")
          setTrustAll(true)
          setConnectTimeout(CLIENT_TIMEOUT_MS)
          setSocketTimeout(CLIENT_TIMEOUT_MS)
          setLocalTls(localTls)
        }
// 服务端读完 ClientHello 即关闭，客户端请求必然失败；这里只关心发出的 SNI
        runCatching {
          runBlocking { withTimeout(REQUEST_TIMEOUT_MS) { engine.httpClient.get("x").bodyAsText() } }
        }
        captured.get(CAPTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
      } finally {
        executor.shutdownNow()
      }
    }

  @Test
  fun localTlsWithoutTrustSourceFails() {
    assertFailsWith<IllegalArgumentException> {
      NetworkConfig.Builder()
        .setBaseUrl("https://192.168.0.60/")
        .setLocalTls { }
        .build()
    }
  }

  @Test
  fun localTlsSniMustBePrintableAscii() {
    assertFailsWith<IllegalArgumentException> {
      NetworkConfig.Builder().setLocalTls { setSni("摄像头") }
    }
    assertFailsWith<IllegalArgumentException> {
      NetworkConfig.Builder().setLocalTls { setSni("a\u0000b") }
    }
    assertFailsWith<IllegalArgumentException> {
      NetworkConfig.Builder().setLocalTls { setSni("a".repeat(TOO_LONG_SNI_LENGTH)) }
    }
  }

  @Test
  fun localTlsSniMustNotBeIp() {
    assertFailsWith<IllegalArgumentException> {
      NetworkConfig.Builder().setLocalTls { setSni("192.168.0.60") }
    }
  }

  @Test
  fun localTlsCanOnlyBeSetOnce() {
    assertFailsWith<IllegalArgumentException> {
      NetworkConfig.Builder()
        .setBaseUrl("https://192.168.0.60/")
        .setTrustAll(true)
        .setLocalTls { }
        .setLocalTls { }
        .build()
    }
  }

  @Test
  fun closeBeforeUseDoesNotCreateClient() {
    NetworkEngine(NetworkConfig.Builder().build()).close()
  }

  private companion object {
    /** 假响应的 HTTP 状态码 */
    const val HTTP_OK = 200

    /** 本机回环服务端 accept / read 超时 */
    const val SERVER_ACCEPT_TIMEOUT_MS = 5_000

    /** 被测引擎的连接 / socket 超时 */
    const val CLIENT_TIMEOUT_MS = 3_000L

    /** 客户端整个请求的协程超时 */
    const val REQUEST_TIMEOUT_MS = 5_000L

    /** 等待服务端抓到 ClientHello 的超时 */
    const val CAPTURE_TIMEOUT_SECONDS = 5L

    /** 超过 LocalTls 的 SNI 长度上限（MAX_SNI_LENGTH = 255）1 个字符 */
    const val TOO_LONG_SNI_LENGTH = 256

    /** 标准主机名形式的 SNI（全小写，断言不依赖 OkHttp 的大小写规范化） */
    const val STANDARD_SNI = "device-cert.local"

    /** 非标准 SNI（空格、括号、不含 '.'），只能走 CIO */
    const val RAW_SNI = "Device 8MP Turret(UN)"

    const val LOOPBACK_IP = "127.0.0.1"
  }
}
