package com.sofar.kmp.network.engine

import com.sofar.kmp.network.ProtocolClassExtension
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCClass

/**
 * Adds an iOS [NSURLProtocol][platform.Foundation.NSURLProtocol] subclass to this configuration.
 *
 * Supply only protocol classes compatible with `NSURLProtocol`, and add them before [NetworkConfig.Builder.build].
 * Registration is scoped to the engine-created client's `NSURLSession`; this function does not register the
 * class globally.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
fun NetworkConfig.Builder.addProtocolClass(protocolClass: ObjCClass): NetworkConfig.Builder =
  addPlatformExtension(ProtocolClassExtension(protocolClass))
