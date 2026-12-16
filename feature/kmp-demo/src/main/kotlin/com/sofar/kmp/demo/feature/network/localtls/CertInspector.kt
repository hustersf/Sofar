package com.sofar.kmp.demo.feature.network.localtls

import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * 测试页用的证书解析工具（业务侧代码，不属于 SDK）：
 * 输出证书摘要，并从 SAN otherName（OID 1.0.15961.13.375）中解析 MAC。
 */
object CertInspector {

  private val MAC_OIDS = setOf("1.0.15961.13.375", "1.0.15961.13.375.0")
  private const val OID_SAN = "2.5.29.17"

  /** GeneralName 类型：dNSName [2] */
  private const val SAN_TYPE_DNS = 2

  /** DER tag：TBSCertificate 中的 extensions [3] EXPLICIT */
  private const val TAG_EXTENSIONS = 0xA3

  /** DER tag：GeneralName 中的 otherName [0] */
  private const val TAG_OTHER_NAME = 0xA0

  /** DER tag：OBJECT IDENTIFIER */
  private const val TAG_OID = 0x06

  /** 单字节无符号掩码 */
  private const val BYTE_MASK = 0xFF

  /** base-128 编码中低 7 位数据位 / 高位续接标志，及每组位数 */
  private const val LOW_7_BITS_MASK = 0x7F
  private const val HIGH_BIT_FLAG = 0x80
  private const val BITS_PER_BASE128_GROUP = 7
  private const val BITS_PER_BYTE = 8

  /** OID 首个子标识符编码：first = X * 40 + Y，X ∈ {0, 1, 2} */
  private const val OID_FIRST_ARC_FACTOR = 40L
  private const val OID_ARC_ROOT_JOINT = 2L

  /** otherName ::= SEQUENCE { type-id OID, value [0] EXPLICIT ANY } 的元素个数 */
  private const val OTHER_NAME_PART_COUNT = 2

  /** DER 头部最小长度：tag(1) + length(1) */
  private const val DER_MIN_HEADER_SIZE = 2

  /** 长格式 length 支持的最大字节数 */
  private const val DER_MAX_LENGTH_BYTES = 3

  fun parse(der: ByteArray): X509Certificate =
    CertificateFactory.getInstance("X.509")
      .generateCertificate(der.inputStream()) as X509Certificate

  fun sha256(der: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(der).joinToString("") { "%02x".format(it) }

  /** 证书摘要：subject / issuer / 有效期 / 指纹 / MAC */
  fun describe(der: ByteArray, indent: String = "  "): String {
    val cert = parse(der)
    val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply {
      timeZone = TimeZone.getTimeZone("UTC")
    }
    val macs = runCatching { macValues(der) }.fold(
      onSuccess = { if (it.isEmpty()) "（未找到）" else it.joinToString() },
      onFailure = { "解析失败: ${it.message}" },
    )
    return buildString {
      appendLine("${indent}subject : ${cert.subjectX500Principal.name}")
      appendLine("${indent}issuer  : ${cert.issuerX500Principal.name}")
      appendLine("${indent}valid   : ${fmt.format(cert.notBefore)} ~ ${fmt.format(cert.notAfter)}")
      appendLine("${indent}sha256  : ${sha256(der)}")
      // CIO 设置 serverName 后会强制按 DNS SAN 校验；为空则直接通过
      val dnsSans = runCatching {
        cert.subjectAlternativeNames?.filter { it[0] == SAN_TYPE_DNS }?.map { it[1].toString() }
          .orEmpty()
      }.getOrDefault(emptyList())
      appendLine("${indent}SAN DNS : ${if (dnsSans.isEmpty()) "（无）" else dnsSans.joinToString()}")
      append("${indent}MAC(SAN): $macs")
    }
  }

  /** 读取 SAN 中 MAC OID 对应的 otherName 值（原样字符串） */
  fun macValues(certDer: ByteArray): List<String> {
    val cert = Tlv.read(certDer, 0, certDer.size)
    val tbs = cert.children().first()
    val extWrapper = tbs.children().firstOrNull { it.tag == TAG_EXTENSIONS } ?: return emptyList()
    val san = extWrapper.children().first().children()
      .map { it.children() }
      .firstOrNull { decodeOid(it[0].value()) == OID_SAN }
      ?.last()?.value() ?: return emptyList()

    return Tlv.read(san, 0, san.size).children()
      .filter { it.tag == TAG_OTHER_NAME }
      .mapNotNull { otherName ->
        val parts = otherName.children()
        if (parts.size < OTHER_NAME_PART_COUNT || parts[0].tag != TAG_OID) return@mapNotNull null
        if (decodeOid(parts[0].value()) !in MAC_OIDS) return@mapNotNull null
        parts[1].children().firstOrNull()?.value()?.decodeToString()
      }
  }

  private fun decodeOid(bytes: ByteArray): String {
    val arcs = mutableListOf<Long>()
    var acc = 0L
    for (b in bytes) {
      val v = b.toInt() and BYTE_MASK
      acc = (acc shl BITS_PER_BASE128_GROUP) or (v and LOW_7_BITS_MASK).toLong()
      if (v and HIGH_BIT_FLAG == 0) {
        arcs += acc
        acc = 0
      }
    }
    val first = arcs.first()
    val head = when {
      first < OID_FIRST_ARC_FACTOR -> listOf(0L, first)
      first < OID_ARC_ROOT_JOINT * OID_FIRST_ARC_FACTOR -> listOf(1L, first - OID_FIRST_ARC_FACTOR)
      else -> listOf(OID_ARC_ROOT_JOINT, first - OID_ARC_ROOT_JOINT * OID_FIRST_ARC_FACTOR)
    }
    return (head + arcs.drop(1)).joinToString(".")
  }

  private class Tlv(
    val tag: Int,
    private val src: ByteArray,
    private val start: Int,
    private val length: Int
  ) {
    val end get() = start + length

    fun value(): ByteArray = src.copyOfRange(start, end)

    fun children(): List<Tlv> {
      val list = mutableListOf<Tlv>()
      var p = start
      while (p < end) {
        val child = read(src, p, end)
        list += child
        p = child.end
      }
      return list
    }

    companion object {
      fun read(src: ByteArray, offset: Int, limit: Int): Tlv {
        require(offset + DER_MIN_HEADER_SIZE <= limit) { "DER truncated" }
        var p = offset
        val tag = src[p++].toInt() and BYTE_MASK
        var len = src[p++].toInt() and BYTE_MASK
        if (len and HIGH_BIT_FLAG != 0) {
          val n = len and LOW_7_BITS_MASK
          require(n in 1..DER_MAX_LENGTH_BYTES && p + n <= limit) { "unsupported DER length" }
          len = 0
          repeat(n) { len = (len shl BITS_PER_BYTE) or (src[p++].toInt() and BYTE_MASK) }
        }
        require(p + len <= limit) { "DER value exceeds bounds" }
        return Tlv(tag, src, p, len)
      }
    }
  }
}
