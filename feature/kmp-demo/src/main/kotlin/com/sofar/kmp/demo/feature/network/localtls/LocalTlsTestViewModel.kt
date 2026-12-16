package com.sofar.kmp.demo.feature.network.localtls

import android.annotation.SuppressLint
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sofar.kmp.network.engine.NetworkConfig
import com.sofar.kmp.network.engine.NetworkEngine
import com.sofar.kmp.network.tls.ChainStatus
import com.sofar.kmp.network.tls.LocalTlsEngine
import com.sofar.kmp.network.tls.TlsCertificateVerifier
import com.sofar.kmp.network.tls.TlsVerifyContext
import com.sofar.kmp.network.tls.setLocalTls
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.cio.endpoint
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.TextContent
import io.ktor.http.withCharset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Local TLS 真机测试（均通过 SDK 的 setLocalTls）：
 * 0. SNI 发送自测（本机回环）→ OkHttp / SSLSocket / 裸 CIO 实际发出的 server_name，不依赖设备
 * 1. 不带 SNI（SDK，trustAll） → 设备默认证书，作为对照
 * 2. 带 SNI（SDK，trustAll）   → 设备按 SNI 返回的证书（引擎由页面开关指定：CIO / OKHTTP+DNS 映射）
 * 3. 原生 SSLSocket 设置 SNI   → 不经 SDK，对照 Conscrypt 的行为
 * 4. 裸 CIO 正式流程           → 不经 SDK，对照 CIO 引擎本身的行为
 * 5. 正式流程（SDK：DAC 证书 + SNI + 回调 + POST）
 * 3、4 不经过 SDK，仅作对照；最终验收以 5 为准。
 * 判断 SNI 是否生效：对比 1 与 2 的 sha256 指纹，不同即生效。
 */
class LocalTlsTestViewModel : ViewModel() {

  private val _log = MutableStateFlow("等待测试...")
  val log: StateFlow<String> = _log.asStateFlow()

  private val _running = MutableStateFlow(false)
  val running: StateFlow<Boolean> = _running.asStateFlow()

  fun clear() {
    _log.value = ""
  }

  // ---------------- 用例 ----------------

  /** 用例 1：不带 SNI，固定 OKHTTP 引擎（CIO 必须设置 SNI） */
  fun case1NoSni(ip: String) = run("用例1 不带 SNI（trustAll，OKHTTP）") {
    val capture = CapturingVerifier()
    val engine = localEngine(ip, sni = null, engineType = LocalTlsEngine.OKHTTP, verifier = capture)
    requestAndReport(engine, capture)
  }

  fun case2SdkSni(ip: String, sni: String, engineType: LocalTlsEngine) =
    run("用例2 带 SNI（trustAll，$engineType），sni=[$sni]") {
      val capture = CapturingVerifier()
      val engine = localEngine(ip, sni = sni, engineType = engineType, verifier = capture)
      requestAndReport(engine, capture)
    }

  /** 用例 3：不经 SDK，原生 SSLSocket + SSLParameters 设置 SNI（诊断 Conscrypt 是否发送） */
  fun case3RawSocketSni(ip: String, sni: String) = run("用例3 原生 SSLSocket 设置 SNI，sni=[$sni]") {
    withContext(Dispatchers.IO) { rawHandshake(ip, sni.ifBlank { null }) }
  }

  /**
   * 用例 4：不经 SDK，直接用 CIO（Ktor 自带 TLS）。
   * 记录型 TrustManager：用 DAC 根证书做 PKIX 校验并记录结果，但一律放行，
   * 这样能分别看到：①链校验结果 ②CIO 强制域名校验是否通过 ③HTTP 结果。
   */
  fun case4RawCio(ip: String, sni: String) {
    val sniLabel = sni.ifBlank { "未设置（CIO 会把 IP 当 SNI 发送）" }
    run("用例4 裸 CIO 正式流程（DAC 证书 + serverName + POST），sni=[$sniLabel]") {
      val tm = RecordingDacTrustManager(DacCerts.ALL)
      val client = HttpClient(CIO) {
        engine {
          requestTimeout = REQUEST_TIMEOUT_MS
          endpoint {
            connectTimeout = CONNECT_TIMEOUT_MS.toLong()
            connectAttempts = 1
          }
          https {
            serverName = sni.ifBlank { null }
            trustManager = tm
          }
        }
        expectSuccess = false
      }
      try {
        val result = runCatching {
          val response = client.post("https://$ip/stok=/ds") {
            header(HttpHeaders.UserAgent, "DEMO_APP")
            header("SourceType", "demo_guard_app")
            setBody(
              TextContent(
                """{"method":"do","test_factory_default":{}}""",
                ContentType.Application.Json.withCharset(Charsets.UTF_8),
              )
            )
          }
          val body = response.bodyAsText().take(BODY_PREVIEW_MAX_CHARS)
          "HTTP ${response.status.value}\n  body: $body"
        }
        append(tm.report())
        append(
          result.fold(
            { "② CIO 域名校验: 通过\n③ 请求结果: $it" },
            {
              val hostnameFail = generateSequence(it) { e -> e.cause }
                .any { e -> e.message?.contains("No server host") == true }
              (if (hostnameFail) "② CIO 域名校验: ✘ 失败（证书 DNS SAN 与 SNI 不匹配）\n" else "") +
                  "③ 请求失败: ${describeError(it)}"
            },
          )
        )
      } finally {
        client.close()
      }
    }
  }

  /** 用例 5：正式流程（SDK setLocalTls + DAC 证书 + SNI + 回调 + POST） */
  fun case5Formal(ip: String, sni: String, engineType: LocalTlsEngine) = run(
    "用例5 正式流程（DAC 证书 + SNI + 回调，$engineType），sni=[${sni.ifBlank { "不发送" }}]",
  ) {
    val capture = CapturingVerifier { ctx ->
// 业务策略：链可信或仅有效期问题即接受（MAC 只打印，不比对）
      ctx.chainStatus == ChainStatus.Trusted || ctx.chainStatus is ChainStatus.ValidityOnly
    }
    val engine = NetworkEngine(
      NetworkConfig.Builder()
        .setBaseUrl("https://$ip/")
        .setTrustedCerts(DacCerts.ALL)
        .setLocalTls {
          setSni(sni.ifBlank { null })
          setEngine(engineType)
          setHostnameVerification(false)
          setVerifier(capture)
        }
        .build()
    )
    requestAndReport(engine, capture)
  }

  /** SNI 发送自测：本机回环抓 ClientHello，对比 OkHttp / SSLSocket / 裸 CIO 实际发出的 server_name（不依赖设备） */
  fun probeSni(customSni: String) = run("SNI 发送自测（本机回环抓 ClientHello）") {
    val snis = listOf("a.b", DEFAULT_SNI, customSni.trim())
      .filter { it.isNotEmpty() }
      .distinct()
    val results = withContext(Dispatchers.IO) { ClientHelloProbe.run(snis) }
    append(
      buildString {
        appendLine("说明：结果为服务端实际收到的 ClientHello 中的 server_name；a.b 为对照组")
        results.forEach { r ->
          val verdict = when {
            r.error != null -> "— ${r.error}"
            r.received != null -> "✔ 已发送 \"${r.received}\""
            else -> "✘ ClientHello 中无 server_name 扩展"
          }
          appendLine("[${r.sni}] ${r.path.label}: $verdict")
          r.extensionHex?.let { appendLine("    server_name 扩展 hex: $it") }
        }
      }.trimEnd(),
    )
    // 完整 ClientHello 只打到 logcat（较长），便于用 Wireshark "Import from Hex Dump" 复核
    results.forEach { r ->
      r.recordHex?.chunked(LOGCAT_CHUNK_SIZE)?.forEachIndexed { i, chunk ->
        Log.d(TAG, "ClientHello [${r.sni}] ${r.path.label} part$i: $chunk")
      }
    }
  }

// ---------------- 实现 ----------------

  /** trustAll 的 Local 引擎，用于对比设备按 SNI 返回的证书 */
  private fun localEngine(ip: String, sni: String?, engineType: LocalTlsEngine, verifier: TlsCertificateVerifier) =
    NetworkEngine(
      NetworkConfig.Builder()
        .setBaseUrl("https://$ip/")
        .setTrustAll(true)
        .setLocalTls {
          setSni(sni?.ifBlank { null })
          setEngine(engineType)
          setHostnameVerification(false)
          setVerifier(verifier)
        }
        .build()
    )

  /** POST /stok=/ds，并输出握手时捕获到的证书与 HTTP 结果 */
  private suspend fun requestAndReport(engine: NetworkEngine, capture: CapturingVerifier) {
    try {
      val result = runCatching {
// 相对路径，由 DefaultRequest 拼接 baseUrl（https://<ip>/）
        val response = engine.httpClient.post("stok=/ds") {
          header(HttpHeaders.UserAgent, "DEMO_APP")
          header("SourceType", "demo_guard_app")
          setBody(
            TextContent(
              """{"method":"do","test_factory_default":{}}""",
              ContentType.Application.Json.withCharset(Charsets.UTF_8),
            )
          )
        }
        val body = response.bodyAsText().take(BODY_PREVIEW_MAX_CHARS)
        "HTTP ${response.status.value}\n  body: $body"
      }
      append(describeContext(capture.captured.get()))
      append(result.fold({ "请求结果: $it" }, { "请求失败: ${describeError(it)}" }))
    } finally {
      engine.close()
    }
  }

  private fun describeContext(ctx: TlsVerifyContext?): String {
    if (ctx == null) return "握手回调: 未触发（请求在握手前失败，或复用了已有连接）"
    return buildString {
      appendLine("握手回调:")
      appendLine("  peerHost   : ${ctx.peerHost}")
      appendLine("  sni        : ${ctx.sni}")
      appendLine("  chainStatus: ${ctx.chainStatus}")
      appendLine("  证书链 ${ctx.chainDer.size} 张：")
      ctx.chainDer.forEachIndexed { i, der ->
        appendLine("  [$i]")
        appendLine(runCatching { CertInspector.describe(der, "    ") }.getOrElse { "    解析失败: ${it.message}" })
      }
    }.trimEnd()
  }

  /**
   * 不经 SDK：原生 SSLSocket + SSLParameters.serverNames，直接握手取证书。
   *
   * 诊断用测试页：握手失败的异常类型不可预知（SSL/IO/Conscrypt 内部异常等），
   * 需要全部捕获并把完整异常链输出到页面，因此有意捕获 Throwable。
   */
  @Suppress("TooGenericExceptionCaught")
  private fun rawHandshake(ip: String, sni: String?) {
    val sslContext = SSLContext.getInstance("TLS").apply {
      init(null, arrayOf(TrustAllManager), SecureRandom())
    }
    val socket = Socket()
    try {
      socket.connect(InetSocketAddress(ip, HTTPS_PORT), CONNECT_TIMEOUT_MS)
      socket.soTimeout = CONNECT_TIMEOUT_MS
      // 在 TCP 之上叠加 TLS：host 传 IP（Conscrypt 不会为 IP 发 SNI），SNI 只通过 SSLParameters 设置
      val tls = sslContext.socketFactory.createSocket(socket, ip, HTTPS_PORT, true) as SSLSocket
      sni?.let { applySni(tls, it) }
      append("getSSLParameters().serverNames（握手前，仅供参考）: ${tls.sslParameters.serverNames}")
      tls.startHandshake()
      append(describeHandshake(tls))
      tls.close()
    } catch (t: Throwable) {
      append("握手失败: ${describeError(t)}")
    } finally {
      runCatching { socket.close() }
    }
  }

  /** 通过 SSLParameters.serverNames 设置 SNI；SNIHostName 构造失败时只记录日志，不设置 */
  private fun applySni(tls: SSLSocket, sni: String) {
    val serverName = runCatching { SNIHostName(sni.toByteArray(Charsets.US_ASCII)) }
      .onFailure { append("构造 SNIHostName 失败: ${describeError(it)}") }
      .getOrNull() ?: return
    tls.sslParameters = tls.sslParameters.apply { serverNames = listOf(serverName) }
  }

  /** 握手成功后的协议、加密套件与证书链摘要 */
  private fun describeHandshake(tls: SSLSocket): String {
    val session = tls.session
    val chain = session.peerCertificates
    return buildString {
      appendLine("握手成功，${session.protocol} ${session.cipherSuite}，证书链 ${chain.size} 张：")
      chain.forEachIndexed { i, c ->
        appendLine("  [$i]")
        appendLine(CertInspector.describe(c.encoded, "    "))
      }
    }.trimEnd()
  }

  // ---------------- 工具 ----------------

  /**
   * 执行一个测试用例。
   *
   * 诊断用测试页：各用例可能抛出任意异常，统一兜底并输出到页面，
   * 避免单个用例异常导致崩溃或 running 状态无法复位，因此有意捕获 Throwable。
   */
  @Suppress("TooGenericExceptionCaught")
  private fun run(title: String, block: suspend () -> Unit) {
    // 在 launch 之前置位：避免快速连点时两个协程都通过检查
    if (_running.value) return
    _running.value = true
    viewModelScope.launch {
      append("\n========== $title ==========")
      try {
        block()
      } catch (t: Throwable) {
        append("异常: ${describeError(t)}")
      } finally {
        _running.value = false
      }
    }
  }

  private fun append(text: String) {
    Log.d(TAG, text)
    _log.value = (_log.value + "\n" + text).trimStart()
  }

  private fun describeError(t: Throwable): String = buildString {
    var e: Throwable? = t
    var depth = 0
    while (e != null && depth < MAX_CAUSE_DEPTH) {
      if (depth > 0) append("\n    caused by ")
      append("${e::class.java.name}: ${e.message}")
      e = e.cause
      depth++
    }
  }

  /** 记录握手上下文；next 为空时一律接受 */
  private class CapturingVerifier(
    private val next: ((TlsVerifyContext) -> Boolean)? = null,
  ) : TlsCertificateVerifier {
    val captured = AtomicReference<TlsVerifyContext?>(null)
    override fun verify(context: TlsVerifyContext): Boolean {
      captured.set(context)
      return next?.invoke(context) ?: true
    }
  }

  /** 用例 4：用 DAC 根证书做 PKIX 校验并记录结果，始终放行（仅诊断用） */
  @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
  private class RecordingDacTrustManager(anchorPems: List<String>) : X509TrustManager {
    private val delegate: X509TrustManager
    private val chain = AtomicReference<Array<out X509Certificate>?>(null)
    private val validation = AtomicReference<String?>(null)

    init {
      val cf = CertificateFactory.getInstance("X.509")
      val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
        load(null, null)
        anchorPems.forEachIndexed { i, pem -> setCertificateEntry("dac_$i", cf.generateCertificate(pem.byteInputStream())) }
      }
      delegate = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        .apply { init(ks) }
        .trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
      this.chain.set(chain)
      validation.set(
        runCatching { delegate.checkServerTrusted(chain, authType) }
          .fold({ "✔ 通过（可追溯到 DAC 根证书，含有效期）" }, { "✘ 不通过: ${it::class.java.simpleName}: ${it.message}" })
      )
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun getAcceptedIssuers(): Array<X509Certificate> = delegate.acceptedIssuers

    fun report(): String {
      val c = chain.get() ?: return "握手回调: 未触发（握手前失败）"
      return buildString {
        appendLine("① DAC 链校验: ${validation.get()}")
        appendLine("  证书链 ${c.size} 张：")
        c.forEachIndexed { i, cert ->
          appendLine("  [$i]")
          appendLine(CertInspector.describe(cert.encoded, "    "))
        }
      }.trimEnd()
    }
  }

  /** 仅用于用例 3 取证书 */
  @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
  private object TrustAllManager : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
  }

  companion object {
    private const val TAG = "LocalTlsTest"

    /** HTTPS 默认端口 */
    private const val HTTPS_PORT = 443

    /** 用例 4 裸 CIO 的整体请求超时 */
    private const val REQUEST_TIMEOUT_MS = 10_000L

    /** TCP 连接 / 读取超时 */
    private const val CONNECT_TIMEOUT_MS = 5_000

    /** 日志中响应 body 最多展示的字符数 */
    private const val BODY_PREVIEW_MAX_CHARS = 500

    /** logcat 单条日志约 4KB 上限，ClientHello hex 按此长度分段输出 */
    private const val LOGCAT_CHUNK_SIZE = 3000

    /** describeError 最多展开的 cause 层数 */
    private const val MAX_CAUSE_DEPTH = 6

    const val DEFAULT_IP = "192.168.68.177"
    const val DEFAULT_SNI = "Device 5MP Bullet(UN)"
  }
}
