package com.sofar.kmp.network.cache.core.monitor

class DefaultSdkLogger(private val isDebug: Boolean) : ISdkLogger {

  private companion object {
    const val PREFIX = "NetworkCache"
  }

  override fun d(tag: String, msg: String) {
    if (isDebug) {
      println("D/$PREFIX [$tag] $msg")
    }
  }

  override fun w(tag: String, msg: String) {
    if (isDebug) {
      println("W/$PREFIX [$tag] $msg")
    }
  }

  override fun e(tag: String, msg: String, throwable: Throwable?) {
    if (isDebug) {
      println("E/$PREFIX [$tag] $msg")
      throwable?.printStackTrace()
    }
  }
}
