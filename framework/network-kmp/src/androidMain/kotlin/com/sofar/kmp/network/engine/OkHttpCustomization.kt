package com.sofar.kmp.network.engine

import com.sofar.kmp.network.PlatformEngineExtension
import okhttp3.OkHttpClient

/**
 * 定制 SDK 内部创建的 OkHttpClient（兜底入口，用于 SDK 内置能力覆盖不到的场景）。
 *
 * 约定：
 * - 在 SDK 默认配置、证书策略、Local TLS 之后执行，优先级最高
 * - 每创建一个 OkHttpClient 执行一次（不同超时配置对应不同 client），可能执行多次，实现必须可重入
 * - connect / read / write 超时会被 [NetworkConfig] 的超时配置覆盖，请通过 NetworkConfig 设置
 * - 默认与其他 NetworkEngine（包括 Local TLS）共享 Ktor 内部的连接池；
 *   任一 Engine close() 会清空该池中的空闲连接
 */
fun interface OkHttpCustomizer {
  fun customize(builder: OkHttpClient.Builder)
}

internal class OkHttpExtension(val customizer: OkHttpCustomizer) : PlatformEngineExtension()

/** 创建 OkHttp 定制扩展项（可交给 common 业务代码，再调用 [NetworkConfig.Builder.addPlatformExtension]） */
fun okHttpExtension(customizer: OkHttpCustomizer): PlatformEngineExtension = OkHttpExtension(customizer)

/** 添加 OkHttpClient 定制项，按添加顺序执行；只对该配置创建的 client 生效 */
fun NetworkConfig.Builder.configureOkHttp(customizer: OkHttpCustomizer): NetworkConfig.Builder =
  addPlatformExtension(OkHttpExtension(customizer))
