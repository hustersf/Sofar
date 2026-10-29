
package com.sofar.kmp.network.cache.ktor

import com.sofar.kmp.network.engine.NetworkEngine
import io.ktor.util.reflect.TypeInfo
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer

// 封装序列化工具类
internal object CacheSerializer {

  /**
   * 将对象转为 String (用于生成 CacheKey)
   */
  fun <T> encodeToString(serializer: KSerializer<T>, value: T): String {
    return NetworkEngine.sdkJson.encodeToString(serializer, value)
  }

  /**
   * 将对象转为 ByteArray 存入磁盘
   */
  fun <T> encodeToBytes(serializer: KSerializer<T>, value: T): ByteArray {
    return encodeToString(serializer, value).encodeToByteArray()
  }

  /**
   * 从 String 恢复对象
   */
  fun <T> decodeFromString(serializer: KSerializer<T>, string: String): T {
    return NetworkEngine.sdkJson.decodeFromString(serializer, string)
  }

  /**
   * 从 ByteArray 恢复对象
   */
  fun <T> decodeFromBytes(serializer: KSerializer<T>, bytes: ByteArray): T {
    return decodeFromString(serializer, bytes.decodeToString())
  }

  /**
   * 辅助方法：从 Ktor 的 TypeInfo 获取序列化器 (用于 Request)
   */
  fun resolveSerializer(typeInfo: TypeInfo?): KSerializer<Any?>? {
    val type = typeInfo?.kotlinType ?: return null
    @Suppress("UNCHECKED_CAST")
    return NetworkEngine.sdkJson.serializersModule.serializer(type)
  }
}
