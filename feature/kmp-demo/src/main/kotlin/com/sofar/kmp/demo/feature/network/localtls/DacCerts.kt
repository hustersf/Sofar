package com.sofar.kmp.demo.feature.network.localtls

/**
 * 设备 DAC 根证书示例（两套自签根 CA，对应 PRD / UAT）。
 * 仅用于 Demo 演示与真机测试页。
 */
object DacCerts {

  val ROOT_1 = """
        -----BEGIN CERTIFICATE-----
        MIIBkjCCATmgAwIBAgIUIpYXzHF86wOACQF0qcxEhqy/9ikwCgYIKoZIzj0EAwIw
        FzEVMBMGA1UEAwwMVGVzdCBSb290IENBMB4XDTI2MTAyMjA4NDE0M1oXDTM2MTAx
        OTA4NDE0M1owFzEVMBMGA1UEAwwMVGVzdCBSb290IENBMFkwEwYHKoZIzj0CAQYI
        KoZIzj0DAQcDQgAEONLiKTjwxE5fpsjKt9HJAzpn5uQtYafEdKFWZvSz/7OPYBQC
        vX+EdRu+aB2A4LgTjuqMgUyrAMPBfhHzjTpGgqNjMGEwHQYDVR0OBBYEFEpaI8Gc
        zkF94hO9jDWX4RugGjxcMB8GA1UdIwQYMBaAFEpaI8GczkF94hO9jDWX4RugGjxc
        MA8GA1UdEwEB/wQFMAMBAf8wDgYDVR0PAQH/BAQDAgEGMAoGCCqGSM49BAMCA0cA
        MEQCIAUoThrcbWYnM0NnvDwxLhlCSAV+Bn5L1ulDh1gT48QpAiAljE7S2ImisOos
        w32cA6OUfyg9MvJc7a564YEySwrtag==
        -----END CERTIFICATE-----
    """.trimIndent()

  val ROOT_2 = """
        -----BEGIN CERTIFICATE-----
        MIIBlDCCATugAwIBAgIUDJ7/+iLauZzoht/294Alfxk71F4wCgYIKoZIzj0EAwIw
        GDEWMBQGA1UEAwwNT3RoZXIgUm9vdCBDQTAeFw0yNjEwMjIwODQxNDRaFw0zNjEw
        MTkwODQxNDRaMBgxFjAUBgNVBAMMDU90aGVyIFJvb3QgQ0EwWTATBgcqhkjOPQIB
        BggqhkjOPQMBBwNCAAToIBuegBWKtaYp2Dpw5f12sKIYRSdKdyCt5WHeBFEw4Pa1
        sOlwcSn8NsqUKwElwTTfWtiwUZ5Iwm18v+wPq8Oeo2MwYTAdBgNVHQ4EFgQUAabj
        9cLQHDlEdHjK1vs+Rq+a/m4wHwYDVR0jBBgwFoAUAabj9cLQHDlEdHjK1vs+Rq+a
        /m4wDwYDVR0TAQH/BAUwAwEB/zAOBgNVHQ8BAf8EBAMCAQYwCgYIKoZIzj0EAwID
        RwAwRAIgHT1E9HxV978oyHJ5goHVltnv5hid1be9BoAiTCalIRoCIC1K4q0mbaio
        jBC80O630c1G5dP7m1uSIFFZsUkz0U0c
        -----END CERTIFICATE-----
    """.trimIndent()

  val ALL: List<String> = listOf(ROOT_1, ROOT_2)
}
