package com.sofar.kmp.demo.feature.network.localtls

import android.annotation.SuppressLint
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.cio.endpoint
import io.ktor.client.request.get
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * SNI 发送自测：在 127.0.0.1 起临时 TCP 服务端，接收客户端发来的 ClientHello（明文），
 * 解析其中的 server_name 扩展，得到"实际发到网络上的 SNI"。不完成握手，不依赖设备。
 *
 * 发送方式（均不经过 SDK）：
 * - OKHTTP：URL host = SNI，自定义 Dns 指向 127.0.0.1（Conscrypt）
 * - SSL_PARAMETERS：原生 SSLSocket + SSLParameters.serverNames（Conscrypt）
 * - KTOR_CIO：URL 保持 IP，https.serverName 设置 SNI（Ktor 自带 TLS，SDK 设置 SNI 时即走此方式）
 */
object ClientHelloProbe {

  enum class Path(val label: String) {
    OKHTTP("OkHttp"),
    SSL_PARAMETERS("SSLSocket+SSLParameters"),
    KTOR_CIO("Ktor CIO(https.serverName)"),
  }

  class Result(
    val sni: String,
    val path: Path,
    /** 服务端实际收到的 SNI；null 表示 ClientHello 中没有 server_name 扩展 */
    val received: String?,
    /** 跳过 / 失败原因；为 null 表示成功捕获 ClientHello */
    val error: String?,
    /** server_name 扩展的原始字节（hex），没有该扩展时为 null */
    val extensionHex: String?,
    /** 整条 ClientHello 记录的原始字节（hex） */
    val recordHex: String?,
  )

  private const val TIMEOUT_MS = 3_000

  /** 等待服务端抓到 ClientHello 的超时：客户端连接 + 握手各占一个 TIMEOUT_MS */
  private const val CAPTURE_TIMEOUT_MS = TIMEOUT_MS * 2L

  /** uint8 / uint16 字段长度（长度前缀、类型字段） */
  private const val U8_SIZE = 1
  private const val U16_SIZE = 2

  /** TLS 记录头：ContentType(1) + ProtocolVersion(2) + length(2) */
  private const val TLS_RECORD_HEADER_SIZE = 5

  /** 记录头中 length 字段的偏移 */
  private const val TLS_RECORD_LENGTH_OFFSET = 3

  /** ContentType：handshake(22) */
  private const val CONTENT_TYPE_HANDSHAKE = 0x16

  /** HandshakeType：client_hello(1) */
  private const val HANDSHAKE_TYPE_CLIENT_HELLO = 0x01

  /** Handshake 头：HandshakeType(1) + length(3) */
  private const val HANDSHAKE_HEADER_SIZE = 4

  /** ClientHello.legacy_version 长度 */
  private const val PROTOCOL_VERSION_SIZE = 2

  /** ClientHello.random 长度 */
  private const val RANDOM_SIZE = 32

  /** Extension 头：extension_type(2) + extension_data 长度(2) */
  private const val EXTENSION_HEADER_SIZE = 4

  /** ExtensionType：server_name(0) */
  private const val EXTENSION_TYPE_SERVER_NAME = 0x0000

  /** ServerName 条目头：name_type(1) + 名称长度(2) */
  private const val SERVER_NAME_ENTRY_HEADER_SIZE = 3

  /** NameType：host_name(0) */
  private const val NAME_TYPE_HOST_NAME = 0

  /** 单字节无符号掩码 */
  private const val BYTE_MASK = 0xFF
  private const val BITS_PER_BYTE = 8

  /** 阻塞执行，请在 IO 线程调用 */
  fun run(snis: List<String>): List<Result> =
    snis.flatMap { sni -> Path.entries.map { path -> probe(sni, path) } }

  private fun probe(sni: String, path: Path): Result {
    ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
      server.soTimeout = TIMEOUT_MS
      val executor = Executors.newSingleThreadExecutor()
      try {
        val captured = executor.submit<ByteArray> {
          server.accept().use { conn ->
            conn.soTimeout = TIMEOUT_MS
            readFirstTlsRecord(DataInputStream(conn.getInputStream()))
          }
        }
// 客户端握手必然失败（服务端读完 ClientHello 就关闭），这里只负责把 ClientHello 发出去
        runCatching { connect(path, sni, server.localPort) }

        val record = runCatching { captured.get(CAPTURE_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
          .getOrElse { return Result(sni, path, null, "未收到 ClientHello: ${it.cause ?: it}", null, null) }
        val ext = runCatching { findServerNameExtension(record) }
          .getOrElse { return Result(sni, path, null, "ClientHello 解析失败: ${it.message}", null, record.hex()) }
        return Result(sni, path, ext?.let(::parseHostName), null, ext?.hex(), record.hex())
      } finally {
        executor.shutdownNow()
      }
    }
  }

  // ---------------- 客户端 ----------------

  private fun connect(path: Path, sni: String, port: Int) {
    val sslContext = SSLContext.getInstance("TLS").apply { init(null, arrayOf(TrustAll), SecureRandom()) }
    when (path) {
      Path.OKHTTP -> {
        val url = "https://$sni:$port/".toHttpUrlOrNull()!!
        val loopback = listOf(InetAddress.getByName("127.0.0.1"))
        OkHttpClient.Builder()
          .proxy(Proxy.NO_PROXY)
          .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
              if (hostname.equals(url.host, ignoreCase = true)) loopback else Dns.SYSTEM.lookup(hostname)
          })
          .sslSocketFactory(sslContext.socketFactory, TrustAll)
          .hostnameVerifier { _, _ -> true }
          .retryOnConnectionFailure(false)
          .connectTimeout(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
          .readTimeout(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
          .build()
          .newCall(Request.Builder().url(url).build())
          .execute()
          .close()
      }

      Path.SSL_PARAMETERS -> {
        Socket().use { raw ->
          raw.connect(InetSocketAddress("127.0.0.1", port), TIMEOUT_MS)
          raw.soTimeout = TIMEOUT_MS
          val tls = sslContext.socketFactory.createSocket(raw, "127.0.0.1", port, true) as SSLSocket
          tls.sslParameters = tls.sslParameters.apply {
            serverNames = listOf(SNIHostName(sni.toByteArray(Charsets.US_ASCII)))
          }
          tls.startHandshake()
        }
      }

      Path.KTOR_CIO -> runBlocking {
        HttpClient(CIO) {
          engine {
            requestTimeout = TIMEOUT_MS.toLong()
            endpoint {
              connectTimeout = TIMEOUT_MS.toLong()
              connectAttempts = 1
            }
            https {
              serverName = sni
              trustManager = TrustAll
            }
          }
        }.use { it.get("https://127.0.0.1:$port/") }
      }
    }
  }

  // ---------------- ClientHello 解析（RFC 8446 / RFC 6066） ----------------

  /** 读取第一个 TLS 记录的完整字节（含 5 字节记录头） */
  private fun readFirstTlsRecord(input: DataInputStream): ByteArray {
    val header = ByteArray(TLS_RECORD_HEADER_SIZE)
    input.readFully(header)
    require(header[0].toInt() == CONTENT_TYPE_HANDSHAKE) { "不是 TLS Handshake 记录: 0x%02x".format(header[0]) }
    val body = ByteArray(u16(header, TLS_RECORD_LENGTH_OFFSET))
    input.readFully(body)
    return header + body
  }

  /** 返回 server_name 扩展的 extension_data；没有该扩展时返回 null */
  private fun findServerNameExtension(record: ByteArray): ByteArray? {
    var p = TLS_RECORD_HEADER_SIZE                     // 跳过记录头
    require(record[p].toInt() == HANDSHAKE_TYPE_CLIENT_HELLO) { "不是 ClientHello" }
    p += HANDSHAKE_HEADER_SIZE
    p += PROTOCOL_VERSION_SIZE + RANDOM_SIZE           // legacy_version + random
    p += U8_SIZE + u8(record, p)                       // session_id
    p += U16_SIZE + u16(record, p)                     // cipher_suites
    p += U8_SIZE + u8(record, p)                       // compression_methods
    if (p >= record.size) return null                  // 没有扩展
    val extEnd = p + U16_SIZE + u16(record, p)
    p += U16_SIZE                                      // extensions 总长度
    while (p + EXTENSION_HEADER_SIZE <= extEnd) {
      val type = u16(record, p)
      val len = u16(record, p + U16_SIZE)            // 跳过 extension_type
      val dataStart = p + EXTENSION_HEADER_SIZE
      if (type == EXTENSION_TYPE_SERVER_NAME) return record.copyOfRange(dataStart, dataStart + len)
      p = dataStart + len
    }
    return null
  }

  /** ServerNameList → 第一个 host_name（name_type = 0） */
  private fun parseHostName(ext: ByteArray): String? {
    var p = U16_SIZE                            // 跳过 server_name_list 长度
    while (p + SERVER_NAME_ENTRY_HEADER_SIZE <= ext.size) {
      val nameType = u8(ext, p)
      val len = u16(ext, p + U8_SIZE)         // 跳过 name_type
      val start = p + SERVER_NAME_ENTRY_HEADER_SIZE
      if (nameType == NAME_TYPE_HOST_NAME) return String(ext, start, len, Charsets.ISO_8859_1)
      p = start + len
    }
    return null
  }

  private fun u8(b: ByteArray, i: Int) = b[i].toInt() and BYTE_MASK
  private fun u16(b: ByteArray, i: Int) = (u8(b, i) shl BITS_PER_BYTE) or u8(b, i + 1)
  private fun ByteArray.hex() = joinToString(" ") { "%02x".format(it) }

  @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
  private object TrustAll : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
  }
}
