package com.sofar.kmp.network.cache.core.monitor

interface ISdkLogger {
  fun d(tag: String, msg: String)
  fun w(tag: String, msg: String)
  fun e(tag: String, msg: String, throwable: Throwable? = null)
}
