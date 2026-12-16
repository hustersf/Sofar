package com.sofar.kmp.network.tls

import android.annotation.SuppressLint
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.cert.CertPathValidator
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateFactory
import java.security.cert.CertificateNotYetValidException
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedTrustManager

/**
 * Local TLS 的 TrustManager：链校验 → [ChainStatus] → 决策（verifier 或默认规则）。
 *
 * 链校验约定：
 * - 只信任 anchorPems（每个元素一张证书），不合并系统 CA，不检查吊销，不做域名校验
 * - 有效期不满足时，以链上所有证书有效期交集内的时间点重新校验；通过则为 ValidityOnly
 *   （签名、CA 约束照常校验，等价于 OpenSSL X509_V_FLAG_NO_CHECK_TIME）
 */
@SuppressLint("CustomX509TrustManager")
internal class LocalTrustManager(
  anchorPems: List<String>,
  private val trustAll: Boolean,
  private val sni: String?,
  private val verifier: TlsCertificateVerifier?,
  /** 校验时使用的"当前时间"；仅供测试注入，返回 null 表示使用系统当前时间 */
  private val now: () -> Date? = { null },
) : X509ExtendedTrustManager() {

  private val certFactory: CertificateFactory = CertificateFactory.getInstance("X.509")

  private val anchorCerts: List<X509Certificate> = anchorPems.map { pem ->
    certFactory.generateCertificate(pem.byteInputStream(Charsets.UTF_8)) as X509Certificate
  }

  private val anchors: Set<TrustAnchor> = anchorCerts.map { TrustAnchor(it, null) }.toSet()

  // ---------------- server ----------------

  override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?, socket: Socket?) =
    check(chain, (socket as? SSLSocket)?.handshakeSession?.peerHost)

  override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?, engine: SSLEngine?) =
    check(chain, engine?.peerHost)

  /** CIO 引擎调用此重载，拿不到对端 host；设置了 SNI 时以 SNI 作为 peerHost */
  override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) =
    check(chain, sni)

  // ---------------- client：本端只作为 TLS 客户端 ----------------

  override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?, socket: Socket?) =
    throw CertificateException("client authentication not supported")

  override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?, engine: SSLEngine?) =
    throw CertificateException("client authentication not supported")

  override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) =
    throw CertificateException("client authentication not supported")

  override fun getAcceptedIssuers(): Array<X509Certificate> = anchorCerts.toTypedArray()

  // ---------------- 核心逻辑 ----------------

  /**
   * verifier 是业务回调，可能抛出任意异常，因此有意捕获 Exception：
   * 异常视为拒绝，并作为 cause 放进统一抛出的 CertificateException，保留原始异常便于排查。
   */
  @Suppress("TooGenericExceptionCaught")
  private fun check(chain: Array<X509Certificate>?, peerHost: String?) {
    if (chain.isNullOrEmpty()) throw CertificateException("empty server certificate chain")

    val context = TlsVerifyContext(
      peerHost = peerHost,
      sni = sni,
      chainDer = chain.map { it.encoded },
      leafSubject = chain[0].subjectX500Principal.name,
      chainStatus = evaluate(chain.toList()),
    )
    var verifierError: Exception? = null
    val accepted = try {
      decide(context)
    } catch (e: Exception) {
      verifierError = e
      false
    }
    if (!accepted) {
      throw CertificateException(
        "TLS certificate rejected, chainStatus=${context.chainStatus}",
        verifierError,
      )
    }
  }

  /** verifier 返回值为最终结果；未设置时只接受 Trusted，以及 trustAll 下的 NotChecked */
  private fun decide(context: TlsVerifyContext): Boolean =
    verifier?.verify(context)
      ?: (context.chainStatus == ChainStatus.Trusted || context.chainStatus == ChainStatus.NotChecked)

  internal fun evaluate(chain: List<X509Certificate>): ChainStatus {
    if (trustAll) return ChainStatus.NotChecked

    // 服务端可能把根证书一起下发；PKIX 的 path 中不能包含锚点本身
    val path = chain.toMutableList()
    while (path.isNotEmpty() && path.last() in anchorCerts) path.removeAt(path.lastIndex)
    if (path.isEmpty()) return ChainStatus.Trusted

    val failure = validate(path, date = now()) ?: return ChainStatus.Trusted
    val reason = failure.validityReason() ?: return ChainStatus.Untrusted(failure)

    // 仅有效期问题：以有效期交集内的时间点重新校验，签名等其余检查照常执行
    val notBefore = path.maxOf { it.notBefore.time }
    val notAfter = path.minOf { it.notAfter.time }
    if (notBefore > notAfter) {
      return ChainStatus.Untrusted(
        CertificateException("certificate chain has no overlapping validity period")
      )
    }
    val retry = validate(path, date = Date(notBefore)) ?: return ChainStatus.ValidityOnly(reason)
    return ChainStatus.Untrusted(retry)
  }

  /** 校验通过返回 null，否则返回失败原因 */
  private fun validate(path: List<X509Certificate>, date: Date?): Exception? = try {
    val params = PKIXParameters(anchors).apply {
      isRevocationEnabled = false
      if (date != null) this.date = date
    }
    CertPathValidator.getInstance("PKIX").validate(certFactory.generateCertPath(path), params)
    null
  } catch (e: GeneralSecurityException) {
    e
  }

  private fun Exception.validityReason(): ChainStatus.ValidityOnly.Reason? {
    val basicReason = (this as? CertPathValidatorException)?.reason
    return when {
      basicReason == CertPathValidatorException.BasicReason.EXPIRED ||
          cause is CertificateExpiredException -> ChainStatus.ValidityOnly.Reason.EXPIRED

      basicReason == CertPathValidatorException.BasicReason.NOT_YET_VALID ||
          cause is CertificateNotYetValidException -> ChainStatus.ValidityOnly.Reason.NOT_YET_VALID

      else -> null
    }
  }
}
