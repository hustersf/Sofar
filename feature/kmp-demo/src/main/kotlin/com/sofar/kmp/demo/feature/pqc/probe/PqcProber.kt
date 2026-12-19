package com.sofar.kmp.demo.feature.pqc.probe

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 本地探测结果：客户端实际发出的 ClientHello
 * Local probe result: the ClientHello actually sent by the client
 */
class LocalProbeResult(val path: PqcPath, val info: ClientHelloInfo?, val error: String?)

/**
 * 远端探测结果：服务端回显的实际协商结果
 * Remote probe result: negotiated parameters echoed by the server
 */
class RemoteProbeResult(
  val path: PqcPath,
  /** 服务端回显的密钥交换算法（Cloudflare trace 的 kex 字段） */
  val kex: String?,
  /** 服务端回显的 TLS 版本 */
  val tls: String?,
  /** 冷启动整请求耗时（DNS + TCP + TLS + HTTP），仅作量级参考 */
  val elapsedMs: Long,
  val clientNote: String?,
  val error: String?,
)

/**
 * 两种验证方式：
 * 1. 本地：127.0.0.1 起 TCP 服务端，抓客户端 ClientHello，看是否声明 / 携带 X25519MLKEM768（离线、与服务端无关）
 * 2. 远端：请求 Cloudflare PQ 测试站的 /cdn-cgi/trace，读服务端回显的 kex（实际协商结果）
 */
class PqcProber(private val clients: PqcClients) {

  suspend fun probeLocal(path: PqcPath): LocalProbeResult = withContext(Dispatchers.IO) {
    ServerSocket(0, 1, InetAddress.getByName(LOOPBACK)).use { server ->
      server.soTimeout = CAPTURE_TIMEOUT_MS.toInt()
      val executor = Executors.newSingleThreadExecutor()
      try {
        val captured = executor.submit<ByteArray> {
          server.accept().use { conn ->
            conn.soTimeout = CAPTURE_TIMEOUT_MS.toInt()
            ClientHelloParser.readFirstRecord(DataInputStream(conn.getInputStream()))
          }
        }
        runCatching { clients.fetch(path, "https://$LOOPBACK:${server.localPort}/") }
        val record = runCatching { captured.get(CAPTURE_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
          .getOrElse { return@withContext LocalProbeResult(path, null, "未收到 ClientHello: ${it.cause ?: it}") }
        runCatching { LocalProbeResult(path, ClientHelloParser.parse(record), null) }
          .getOrElse { LocalProbeResult(path, null, "ClientHello 解析失败: ${it.message}") }
      } finally {
        executor.shutdownNow()
      }
    }
  }

  suspend fun probeRemote(path: PqcPath, url: String = TRACE_URL): RemoteProbeResult {
    val start = System.nanoTime()
    val result = runCatching { clients.fetch(path, url) }
    val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
    return result.fold(
      onSuccess = {
        val trace = parseTrace(it.body)
        RemoteProbeResult(path, trace["kex"], trace["tls"], elapsedMs, it.note, null)
      },
      onFailure = { RemoteProbeResult(path, null, null, elapsedMs, null, "${it::class.simpleName}: ${it.message}") },
    )
  }

  private fun parseTrace(body: String): Map<String, String> = body.lineSequence()
    .map { it.trim() }
    .filter { '=' in it }
    .associate { it.substringBefore('=') to it.substringAfter('=') }

  companion object {
    const val TRACE_URL = "https://www.cloudflare.com/cdn-cgi/trace"
    private const val LOOPBACK = "127.0.0.1"
    private const val CAPTURE_TIMEOUT_MS = 6_000L
  }
}
