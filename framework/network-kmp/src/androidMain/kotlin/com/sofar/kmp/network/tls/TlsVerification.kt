package com.sofar.kmp.network.tls

/**
 * SDK 给出的证书链校验结论。只陈述事实，是否接受由 [TlsCertificateVerifier] 决定。
 */
sealed class ChainStatus {
  /** 完全可信：签名、CA 约束、有效期均通过，并能追溯到预置锚点 */
  data object Trusted : ChainStatus()

  /** 仅有效期不满足（已过期 / 尚未生效），其余校验均通过 */
  data class ValidityOnly(val reason: Reason) : ChainStatus() {
    enum class Reason { EXPIRED, NOT_YET_VALID }
  }

  /** 不可信：签名错误、找不到信任锚、CA 约束不满足、链上有效期无交集等 */
  data class Untrusted(val cause: Throwable) : ChainStatus()

  /** 未执行链校验（配置了 trustAll） */
  data object NotChecked : ChainStatus()
}

/**
 * 握手阶段交给业务的上下文。
 *
 * @property peerHost 对端 host。OkHttp 路径为连接的 IP；CIO（设置 SNI）路径拿不到对端信息，取值等于 [sni]，
 *   不代表实际连接地址。可能为 null
 * @property sni 本次连接发送的 SNI，未设置时为 null
 * @property chainDer 服务端证书链（DER 编码），[0] 为叶子证书；业务可据此完全自行校验
 * @property leafSubject 叶子证书主题，仅用于日志或展示
 * @property chainStatus SDK 的链校验结论
 */
class TlsVerifyContext internal constructor(
  val peerHost: String?,
  val sni: String?,
  val chainDer: List<ByteArray>,
  val leafSubject: String?,
  val chainStatus: ChainStatus,
) {
  val leafDer: ByteArray get() = chainDer.first()
}

/**
 * 握手阶段的最终决策（相当于 OpenSSL verify callback）。
 *
 * - 返回值即最终结果：true 继续握手，false 握手失败；抛出异常视为 false
 * - 在 TLS 握手线程上同步调用，不可挂起，不要做耗时操作
 * - 对 [ChainStatus.Untrusted] / [ChainStatus.NotChecked] 返回 true 等于关闭证书校验；
 *   此时 MAC 等证书内容校验也没有安全意义（攻击者可自签携带任意内容的证书）
 */
fun interface TlsCertificateVerifier {
  fun verify(context: TlsVerifyContext): Boolean
}
