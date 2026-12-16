package com.sofar.kmp.network.tls

import com.sofar.kmp.network.PlatformEngineExtension
import com.sofar.kmp.network.engine.NetworkConfig

/**
 * Local TLS 使用的引擎（由使用方指定，SDK 不判断 SNI 格式）。
 */
enum class LocalTlsEngine {
  /**
   * OkHttp + 系统 TLS（Conscrypt），默认值。支持 TLS 1.2 / 1.3。
   * 设置 SNI 时采用 DNS 映射：请求 host 由设备 IP 改写为 SNI，自定义 Dns 解析回设备 IP。
   * - SNI 能否作为 URL host、是否发送由 OkHttp / 系统 TLS 决定，SDK 不按 OkHttp 规则预先校验：
   *   OkHttp 不接受的 host（如含空格）在请求时报错；Conscrypt 不认可的 SNI（如不含 '.'）会静默不发送
   * - HTTP Host 头为 SNI；Ktor 层看到的仍是 IP，configureOkHttp 添加的拦截器看到的是 SNI
   * - 只改写 host 等于 baseUrl 中设备 IP 的请求，因此 baseUrl 的 host 必须是设备 IP
   * - 强制直连（NO_PROXY），否则自定义 Dns 不生效
   */
  OKHTTP,

  /**
   * Ktor CIO（Ktor 自带 TLS），SNI 原样写入 ClientHello（允许空格、括号、不含 '.'），
   * 用于兼容非标准 SNI 的设备。URL 与 Host 头保持设备 IP。
   * - 必须设置 SNI：CIO 未设置 serverName 时会把 URL 中的 IP 当作 SNI 发送（违反 RFC 6066）
   * - 仅支持 TLS 1.2，不支持 HTTP/2
   * - 证书含 DNS SAN 时强制校验其与 SNI 匹配，无法关闭（[LocalTlsConfig.hostnameVerification] 不生效）
   * - 不能同时使用 configureOkHttp
   */
  CIO,
}

/**
 * Android Local（直连设备）TLS 配置。
 *
 * 信任来源复用 [NetworkConfig.trustedCerts] / [NetworkConfig.trustAll]，此处不重复定义。
 * 设置后 SDK 跳过内置证书策略，由 Local TLS 全权负责：
 * - 链校验：只信任 trustedCerts，结论以 [ChainStatus] 交给 [verifier] 做最终决策
 * - 引擎与 SNI 发送方式见 [LocalTlsEngine]；OKHTTP 设置 SNI 时 NetworkConfig.baseUrl 的 host 必须是设备 IP
 *
 * 注意：NetworkEngine 的 httpClientConfig 中如强转 `HttpClientConfig<OkHttpConfig>` 并调用 `engine { config {} }`，
 * 在 CIO 引擎下会抛 ClassCastException；需按 `engine {}` 中实际的配置类型分支处理。
 *
 * 安全提示：关闭 [hostnameVerification] 且未设置 [verifier] 时，任何能追溯到 trustedCerts 的证书都会被接受，
 * 同一 CA 签发的其他设备可冒充目标设备。建议通过 verifier 校验 MAC 等设备身份。
 */
class LocalTlsConfig private constructor(builder: Builder) {

  /** TLS SNI；null 表示不发送。不能是 IP。是否满足 OkHttp / Conscrypt 的主机名要求由使用方负责，见 [engine] */
  val sni: String? = builder.sni

  /** 使用的引擎，默认 [LocalTlsEngine.OKHTTP] */
  val engine: LocalTlsEngine = builder.engine

  /**
   * 握手阶段最终决策。为 null 时使用默认规则：
   * 接受 [ChainStatus.Trusted]；配置了 trustAll 时接受 [ChainStatus.NotChecked]；其余拒绝。
   */
  val verifier: TlsCertificateVerifier? = builder.verifier

  /**
   * 是否校验证书域名，仅 [LocalTlsEngine.OKHTTP] 生效（OkHostnameVerifier：设置 SNI 时按 SNI 校验，否则按 IP 校验）；
   * trustAll 时不校验。[LocalTlsEngine.CIO] 下见其说明。
   * 设备证书通常不含对应 SAN，Local 场景一般关闭，由 verifier（如 MAC 绑定）保证设备身份。
   */
  val hostnameVerification: Boolean = builder.hostnameVerification

  class Builder {
    internal var sni: String? = null
    internal var engine: LocalTlsEngine = LocalTlsEngine.OKHTTP
    internal var verifier: TlsCertificateVerifier? = null
    internal var hostnameVerification: Boolean = true

    fun setSni(sni: String?) = apply { this.sni = sni?.trim()?.takeIf { it.isNotEmpty() } }
    fun setEngine(engine: LocalTlsEngine) = apply { this.engine = engine }
    fun setVerifier(verifier: TlsCertificateVerifier?) = apply { this.verifier = verifier }
    fun setHostnameVerification(enabled: Boolean) = apply { this.hostnameVerification = enabled }

    fun build(): LocalTlsConfig {
      sni?.let { s ->
        require(!s.isIpLiteral()) { "SNI must not be an IP or contain ':': $s" }
        require(s.length <= MAX_SNI_LENGTH) { "SNI too long (${s.length} > $MAX_SNI_LENGTH): $s" }
        require(s.all { it in ' '..'~' }) { "SNI must be printable ASCII: $s" }
      }
      require(engine != LocalTlsEngine.CIO || sni != null) {
        "LocalTlsEngine.CIO requires sni (CIO would send the IP as SNI otherwise)"
      }
      return LocalTlsConfig(this)
    }

    private companion object {
      /** DNS 名称上限 */
      const val MAX_SNI_LENGTH = 255
    }
  }
}

internal class LocalTlsExtension(val config: LocalTlsConfig) : PlatformEngineExtension() {
  override val replacesCertificatePolicy: Boolean get() = true
}

/** 创建 Local TLS 扩展项（可交给 common 业务代码，再调用 [NetworkConfig.Builder.addPlatformExtension]） */
fun localTlsExtension(block: LocalTlsConfig.Builder.() -> Unit): PlatformEngineExtension =
  LocalTlsExtension(LocalTlsConfig.Builder().apply(block).build())

/** 启用 Local TLS（每个 NetworkConfig 只能设置一次） */
fun NetworkConfig.Builder.setLocalTls(block: LocalTlsConfig.Builder.() -> Unit): NetworkConfig.Builder =
  addPlatformExtension(localTlsExtension(block))

private val IPV4_REGEX = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

/** IPv4 走正则；包含冒号视为 IPv6（URL host 不带中括号） */
internal fun String.isIpLiteral(): Boolean = IPV4_REGEX.matches(this) || contains(':')
