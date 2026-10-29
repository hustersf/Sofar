package com.sofar.kmp.network.cache.ktor.exception

import io.ktor.client.statement.HttpResponse
import kotlinx.serialization.Transient

/**
 * 网络请求异常，封装非 2xx 的网络响应。
 * 类似于 Retrofit 的 HttpException。
 */
class HttpException(
  val code: Int,
  val statusMessage: String,
  @Transient val response: HttpResponse? = null
) : Exception("HTTP $code $statusMessage") {
  constructor(response: HttpResponse) : this(
    code = response.status.value,
    statusMessage = response.status.description,
    response = response
  )
}
