package com.sofar.kmp.demo.feature.pqc.probe

import java.io.DataInputStream

/**
 * ClientHello 中与密钥交换相关的字段
 * Key-exchange related fields of a ClientHello
 */
class ClientHelloInfo(
  /** 整条 TLS 记录字节数（含 5 字节记录头），可用于评估 PQC 带来的握手包增量 */
  val recordSize: Int,
  /** supported_versions 扩展；为空表示客户端不支持 TLS 1.3 */
  val supportedVersions: List<Int>,
  /** supported_groups 扩展（客户端声明支持的密钥交换组，按优先级排序） */
  val supportedGroups: List<Int>,
  /** key_share 扩展：group → key_exchange 字节数（客户端首包实际携带的公钥） */
  val keyShares: List<Pair<Int, Int>>,
) {
  val offersTls13: Boolean get() = TlsNamedGroups.TLS_1_3 in supportedVersions
  val offersPqc: Boolean get() = TlsNamedGroups.X25519_MLKEM768 in supportedGroups
  val sendsPqcKeyShare: Boolean get() = keyShares.any { it.first == TlsNamedGroups.X25519_MLKEM768 }
}

/**
 * ClientHello 解析（RFC 8446 §4.1.2 / §4.2）
 * ClientHello parser (RFC 8446 §4.1.2 / §4.2)
 */
object ClientHelloParser {

  private const val U8_SIZE = 1
  private const val U16_SIZE = 2
  private const val TLS_RECORD_HEADER_SIZE = 5
  private const val TLS_RECORD_LENGTH_OFFSET = 3
  private const val CONTENT_TYPE_HANDSHAKE = 0x16
  private const val HANDSHAKE_TYPE_CLIENT_HELLO = 0x01
  private const val HANDSHAKE_HEADER_SIZE = 4
  private const val PROTOCOL_VERSION_SIZE = 2
  private const val RANDOM_SIZE = 32
  private const val EXTENSION_HEADER_SIZE = 4

  /** KeyShareEntry 头：group(2) + key_exchange 长度(2) */
  private const val KEY_SHARE_ENTRY_HEADER_SIZE = 4

  private const val EXT_SUPPORTED_GROUPS = 0x000A
  private const val EXT_SUPPORTED_VERSIONS = 0x002B
  private const val EXT_KEY_SHARE = 0x0033

  private const val BYTE_MASK = 0xFF
  private const val BITS_PER_BYTE = 8

  /** 读取第一个 TLS 记录（含记录头） */
  fun readFirstRecord(input: DataInputStream): ByteArray {
    val header = ByteArray(TLS_RECORD_HEADER_SIZE)
    input.readFully(header)
    require(header[0].toInt() == CONTENT_TYPE_HANDSHAKE) { "不是 TLS Handshake 记录: 0x%02x".format(header[0]) }
    val body = ByteArray(u16(header, TLS_RECORD_LENGTH_OFFSET))
    input.readFully(body)
    return header + body
  }

  fun parse(record: ByteArray): ClientHelloInfo {
    var p = TLS_RECORD_HEADER_SIZE
    require(record[p].toInt() == HANDSHAKE_TYPE_CLIENT_HELLO) { "不是 ClientHello" }
    p += HANDSHAKE_HEADER_SIZE + PROTOCOL_VERSION_SIZE + RANDOM_SIZE
    p += U8_SIZE + u8(record, p)        // session_id
    p += U16_SIZE + u16(record, p)      // cipher_suites
    p += U8_SIZE + u8(record, p)        // compression_methods

    var versions = emptyList<Int>()
    var groups = emptyList<Int>()
    var shares = emptyList<Pair<Int, Int>>()
    if (p < record.size) {
      val extEnd = p + U16_SIZE + u16(record, p)
      p += U16_SIZE
      while (p + EXTENSION_HEADER_SIZE <= extEnd) {
        val type = u16(record, p)
        val len = u16(record, p + U16_SIZE)
        val data = record.copyOfRange(p + EXTENSION_HEADER_SIZE, p + EXTENSION_HEADER_SIZE + len)
        when (type) {
          EXT_SUPPORTED_VERSIONS -> versions = parseU16List(data, lengthSize = U8_SIZE)
          EXT_SUPPORTED_GROUPS -> groups = parseU16List(data, lengthSize = U16_SIZE)
          EXT_KEY_SHARE -> shares = parseKeyShares(data)
        }
        p += EXTENSION_HEADER_SIZE + len
      }
    }
    return ClientHelloInfo(record.size, versions, groups, shares)
  }

  /** 列表格式：长度前缀（1 或 2 字节）+ 若干 uint16 */
  private fun parseU16List(data: ByteArray, lengthSize: Int): List<Int> {
    val listLen = if (lengthSize == U8_SIZE) u8(data, 0) else u16(data, 0)
    val end = minOf(lengthSize + listLen, data.size)
    return (lengthSize until end step U16_SIZE).map { u16(data, it) }
  }

  /** KeyShareClientHello：client_shares 长度(2) + [group(2) + key_exchange 长度(2) + key_exchange] */
  private fun parseKeyShares(data: ByteArray): List<Pair<Int, Int>> {
    val result = mutableListOf<Pair<Int, Int>>()
    val end = minOf(U16_SIZE + u16(data, 0), data.size)
    var p = U16_SIZE
    while (p + KEY_SHARE_ENTRY_HEADER_SIZE <= end) {
      val group = u16(data, p)
      val keyLen = u16(data, p + U16_SIZE)
      result += group to keyLen
      p += KEY_SHARE_ENTRY_HEADER_SIZE + keyLen
    }
    return result
  }

  private fun u8(b: ByteArray, i: Int) = b[i].toInt() and BYTE_MASK
  private fun u16(b: ByteArray, i: Int) = (u8(b, i) shl BITS_PER_BYTE) or u8(b, i + 1)
}
