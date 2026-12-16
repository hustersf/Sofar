package com.sofar.kmp.network.engine

import java.io.DataInputStream

/** 测试工具：读取第一个 TLS 记录（ClientHello），返回 server_name 中的 host_name；无该扩展返回 null */
internal object ClientHelloSni {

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

  /** uint8 / uint16 字段长度（长度前缀、类型字段） */
  private const val U8_SIZE = 1
  private const val U16_SIZE = 2

  /** Extension 头：extension_type(2) + extension_data 长度(2) */
  private const val EXTENSION_HEADER_SIZE = 4

  /** ExtensionType：server_name(0) */
  private const val EXTENSION_TYPE_SERVER_NAME = 0x0000

  /** server_name 扩展数据中第一个名称长度字段的偏移：server_name_list 长度(2) + name_type(1) */
  private const val HOST_NAME_LENGTH_OFFSET = 3

  /** server_name 扩展数据中第一个名称的偏移：HOST_NAME_LENGTH_OFFSET + 名称长度(2) */
  private const val HOST_NAME_OFFSET = 5

  /** 单字节无符号掩码 */
  private const val BYTE_MASK = 0xFF
  private const val BITS_PER_BYTE = 8

  fun read(input: DataInputStream): String? {
    val header = ByteArray(TLS_RECORD_HEADER_SIZE).also { input.readFully(it) }
    require(header[0].toInt() == CONTENT_TYPE_HANDSHAKE) { "not a TLS handshake record" }
    val body = ByteArray(u16(header, TLS_RECORD_LENGTH_OFFSET)).also { input.readFully(it) }
    val r = header + body

    var p = TLS_RECORD_HEADER_SIZE
    require(r[p].toInt() == HANDSHAKE_TYPE_CLIENT_HELLO) { "not a ClientHello" }
    p += HANDSHAKE_HEADER_SIZE
    p += PROTOCOL_VERSION_SIZE + RANDOM_SIZE   // version + random
    p += U8_SIZE + u8(r, p)                    // session_id
    p += U16_SIZE + u16(r, p)                  // cipher_suites
    p += U8_SIZE + u8(r, p)                    // compression_methods
    if (p >= r.size) return null
    val end = p + U16_SIZE + u16(r, p)
    p += U16_SIZE                              // extensions 总长度
    while (p + EXTENSION_HEADER_SIZE <= end) {
      val type = u16(r, p)
      val len = u16(r, p + U16_SIZE)         // 跳过 extension_type
      val data = p + EXTENSION_HEADER_SIZE
      if (type == EXTENSION_TYPE_SERVER_NAME) {
        val nameLen = u16(r, data + HOST_NAME_LENGTH_OFFSET)
        return String(r, data + HOST_NAME_OFFSET, nameLen, Charsets.ISO_8859_1)
      }
      p = data + len
    }
    return null
  }

  private fun u8(b: ByteArray, i: Int) = b[i].toInt() and BYTE_MASK
  private fun u16(b: ByteArray, i: Int) = (u8(b, i) shl BITS_PER_BYTE) or u8(b, i + 1)
}
