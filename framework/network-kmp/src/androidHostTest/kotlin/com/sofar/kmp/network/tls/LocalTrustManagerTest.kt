package com.sofar.kmp.network.tls

import com.sofar.kmp.network.tls.TestCerts.x509
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.Date
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LocalTrustManagerTest {

  /** 所有证书都有效（SHORT 除外，它 2026-10-23 过期） */
  private val allValid = date("2027-01-01T00:00:00Z")

  /** SHORT 已过期，其余证书有效 */
  private val shortExpired = date("2026-11-01T00:00:00Z")

  /** 早于所有证书的 notBefore */
  private val beforeAll = date("2026-10-01T00:00:00Z")

  private fun date(iso: String) = Date.from(Instant.parse(iso))

  private fun trustManager(
    anchors: List<String> = listOf(TestCerts.ROOT),
    trustAll: Boolean = false,
    verifier: TlsCertificateVerifier? = null,
    at: Date? = allValid,
  ) = LocalTrustManager(anchors, trustAll, sni = "ipc.local", verifier = verifier, now = { at })

  private fun chain(vararg pems: String): Array<X509Certificate> = pems.map { x509(it) }.toTypedArray()

  // ---------------- ChainStatus ----------------

  @Test
  fun validChainIsTrusted() {
    val status = trustManager().evaluate(chain(TestCerts.LEAF, TestCerts.INTER).toList())
    assertEquals(ChainStatus.Trusted, status)
  }

  @Test
  fun chainIncludingRootIsTrusted() {
    val status = trustManager().evaluate(chain(TestCerts.LEAF, TestCerts.INTER, TestCerts.ROOT).toList())
    assertEquals(ChainStatus.Trusted, status)
  }

  @Test
  fun multipleAnchorsSecondAnchorMatchesIsTrusted() {
    val status = trustManager(anchors = listOf(TestCerts.OTHER_ROOT, TestCerts.ROOT))
      .evaluate(chain(TestCerts.LEAF, TestCerts.INTER).toList())
    assertEquals(ChainStatus.Trusted, status)
  }

  @Test
  fun expiredIntermediateIsValidityOnlyExpired() {
    val status = trustManager(at = shortExpired).evaluate(chain(TestCerts.LEAF_SHORT, TestCerts.SHORT).toList())
    assertEquals(ChainStatus.ValidityOnly(ChainStatus.ValidityOnly.Reason.EXPIRED), status)
  }

  @Test
  fun notYetValidIsValidityOnlyNotYetValid() {
    val status = trustManager(at = beforeAll).evaluate(chain(TestCerts.LEAF, TestCerts.INTER).toList())
    assertEquals(ChainStatus.ValidityOnly(ChainStatus.ValidityOnly.Reason.NOT_YET_VALID), status)
  }

  /** C 层漏洞场景：伪造叶子证书 + 过期中间证书，不能因为"只是过期"而放行 */
  @Test
  fun forgedLeafWithExpiredIntermediateIsUntrusted() {
    val status = trustManager(at = shortExpired).evaluate(chain(TestCerts.LEAF_FORGED, TestCerts.SHORT).toList())
    assertIs<ChainStatus.Untrusted>(status)
  }

  @Test
  fun forgedLeafWithValidIntermediateIsUntrusted() {
    val status = trustManager(at = date("2026-10-22T12:00:00Z"))
      .evaluate(chain(TestCerts.LEAF_FORGED, TestCerts.SHORT).toList())
    assertIs<ChainStatus.Untrusted>(status)
  }

  @Test
  fun wrongAnchorIsUntrusted() {
    val status = trustManager(anchors = listOf(TestCerts.OTHER_ROOT))
      .evaluate(chain(TestCerts.LEAF, TestCerts.INTER).toList())
    assertIs<ChainStatus.Untrusted>(status)
  }

  @Test
  fun trustAllIsNotChecked() {
    val status = trustManager(anchors = emptyList(), trustAll = true)
      .evaluate(chain(TestCerts.LEAF_FORGED).toList())
    assertEquals(ChainStatus.NotChecked, status)
  }

  // ---------------- 决策 ----------------

  @Test
  fun noVerifierTrustedAccepted() {
    trustManager().checkServerTrusted(chain(TestCerts.LEAF, TestCerts.INTER), "ECDHE_ECDSA")
  }

  @Test
  fun noVerifierValidityOnlyRejected() {
    assertFailsWith<CertificateException> {
      trustManager(at = shortExpired).checkServerTrusted(chain(TestCerts.LEAF_SHORT, TestCerts.SHORT), "ECDHE_ECDSA")
    }
  }

  @Test
  fun noVerifierUntrustedRejected() {
    assertFailsWith<CertificateException> {
      trustManager(anchors = listOf(TestCerts.OTHER_ROOT))
        .checkServerTrusted(chain(TestCerts.LEAF, TestCerts.INTER), "ECDHE_ECDSA")
    }
  }

  @Test
  fun noVerifierTrustAllAccepted() {
    trustManager(anchors = emptyList(), trustAll = true)
      .checkServerTrusted(chain(TestCerts.LEAF_FORGED), "ECDHE_ECDSA")
  }

  @Test
  fun verifierReceivesContextAndAcceptsValidityOnly() {
    var captured: TlsVerifyContext? = null
    val verifier = TlsCertificateVerifier { ctx ->
      captured = ctx
      ctx.chainStatus is ChainStatus.ValidityOnly
    }
    val serverChain = chain(TestCerts.LEAF_SHORT, TestCerts.SHORT)
    trustManager(verifier = verifier, at = shortExpired)
      .checkServerTrusted(serverChain, "ECDHE_ECDSA")

    val ctx = assertNotNull(captured)
    assertEquals("ipc.local", ctx.sni)
    assertEquals(serverChain.size, ctx.chainDer.size)
    assertTrue(ctx.leafDer.contentEquals(x509(TestCerts.LEAF_SHORT).encoded))
    assertTrue(ctx.leafSubject!!.contains("CN=ipc.local"))
  }

  @Test
  fun verifierCanOverrideUntrusted() {
    trustManager(anchors = listOf(TestCerts.OTHER_ROOT), verifier = { true })
      .checkServerTrusted(chain(TestCerts.LEAF, TestCerts.INTER), "ECDHE_ECDSA")
  }

  @Test
  fun verifierRejectsTrusted() {
    assertFailsWith<CertificateException> {
      trustManager(verifier = { false }).checkServerTrusted(chain(TestCerts.LEAF, TestCerts.INTER), "ECDHE_ECDSA")
    }
  }

  @Test
  fun verifierThrowingIsRejected() {
    assertFailsWith<CertificateException> {
      trustManager(verifier = { error("boom") })
        .checkServerTrusted(chain(TestCerts.LEAF, TestCerts.INTER), "ECDHE_ECDSA")
    }
  }

  @Test
  fun emptyChainIsRejected() {
    assertFailsWith<CertificateException> {
      trustManager().checkServerTrusted(emptyArray(), "ECDHE_ECDSA")
    }
  }
}
