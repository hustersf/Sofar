package com.sofar.kmp.demo.feature.cache.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sofar.kmp.demo.feature.cache.service.CacheDemoInitializer
import com.sofar.kmp.demo.feature.cache.service.CacheDemoService
import com.sofar.kmp.network.cache.core.NetworkCache
import com.sofar.kmp.network.cache.core.policy.LoadPolicy
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 单次发射结果
 */
data class CacheEmission(
  val index: Int,
  val source: String,
  val uuid: String,
  val costMs: Long
)

/**
 * 网络缓存功能演示 ViewModel
 */
class CacheDemoViewModel : ViewModel() {

  private val _logs = MutableStateFlow<List<String>>(emptyList())
  val logs: StateFlow<List<String>> = _logs.asStateFlow()

  private val _emissions = MutableStateFlow<List<CacheEmission>>(emptyList())
  val emissions: StateFlow<List<CacheEmission>> = _emissions.asStateFlow()

  private val _errorMessage = MutableStateFlow<String?>(null)
  val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

  private val service by lazy { CacheDemoService() }

  private var requestJob: Job? = null

  init {
    // 订阅 NetworkCache 的 monitor 事件
    viewModelScope.launch {
      CacheDemoInitializer.events.collect { log(it) }
    }
  }

  fun request(loadPolicy: LoadPolicy) {
    requestJob?.cancel()
    val startTime = System.currentTimeMillis()
    _logs.value = emptyList()
    _emissions.value = emptyList()
    _errorMessage.value = null

    requestJob = viewModelScope.launch {
      var receiveCount = 0
      service.getUuid(loadPolicy)
        .onStart {
          CacheDemoInitializer.networkArrived = false
          log("[$loadPolicy] request start")
        }.catch {
          log("[$loadPolicy] request catch: ${it.message}")
          _errorMessage.value = "Failed: ${it.message}"
        }.onCompletion {
          log("[$loadPolicy] request onCompletion, total=$receiveCount")
          if (receiveCount == 0 && _errorMessage.value == null) {
            _errorMessage.value = "No data (cache miss or expired)"
          }
        }.collect { response ->
          receiveCount++
          val cost = System.currentTimeMillis() - startTime
          // NetworkCache 不标记数据来源，这里根据 monitor 的网络回调近似判断
          val source = if (CacheDemoInitializer.networkArrived) "network" else "cache"
          log("receive #$receiveCount from $source, uuid=${response.uuid}, cost=${cost}ms")
          _emissions.update {
            it + CacheEmission(receiveCount, source, response.uuid, cost)
          }
        }
    }
  }

  fun clearCache() {
    requestJob?.cancel()
    NetworkCache.clearAll()
    _logs.value = emptyList()
    _emissions.value = emptyList()
    _errorMessage.value = null
    log("cache cleared")
  }

  private fun log(message: String) {
    val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date())
    _logs.update { it + "[$time] $message" }
  }
}
