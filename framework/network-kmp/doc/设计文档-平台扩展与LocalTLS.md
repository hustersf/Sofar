# network-kmp 平台引擎扩展与 Local TLS 设计

## 背景

App 通过局域网 IP 直连设备时，HTTPS 连接有以下要求：

| 编号 | 要求 |
| --- | --- |
| R1 | 设置 SNI。设备根据 SNI 选择返回哪一套证书（DAC 证书）。设备 SNI 不是常规域名，例如 `Device 8MP Turret(UN)`，包含空格和括号，不含 `.` |
| R2 | 同时预置多套根证书（PRD / UAT），任意一套能验证通过即可 |
| R3 | 可以接受过期 / 尚未生效的证书（设备时间不准、证书过期等场景） |
| R4 | 握手阶段由业务做最终决定，例如校验证书中的 MAC 是否与目标设备一致 |

`network-kmp` 基于 Ktor Client（Android 使用 OkHttp 引擎，iOS 使用 Darwin 引擎），证书相关的配置只有 `trustAll`（信任所有证书）和 `trustedCerts`（只信任给定证书）两项。这两项是跨平台的通用配置，无法表达上述要求：SNI 的发送、证书校验的细节、握手阶段的回调，都依赖各平台底层网络引擎，且两个平台的实现方式完全不同。

整体方案分两层：

```mermaid
flowchart TB
    subgraph L1[KMP 层：平台引擎扩展机制（通用能力）]
        direction LR
        A1[Android：configureOkHttp<br/>业务直接定制 OkHttp]
        I1[iOS：addProtocolClass<br/>业务的 NSURLProtocol 接管传输]
    end
    subgraph L2[Android：Local TLS（基于平台扩展的封装，简化业务使用）]
        LT[setLocalTls<br/>SNI + 证书校验 + 业务回调]
    end
    L1 --> L2
```

1. **KMP 层：平台引擎扩展机制。** 提供一个通用入口，让各平台把引擎配置交给业务控制，SDK 只负责接入，逻辑由业务实现。
2. **Android：Local TLS。** 平台扩展只提供能力，SNI、证书校验、业务回调都要业务自己实现，门槛高且容易出安全问题。为了简化业务侧的使用，SDK 在 Android 上进一步封装了 `setLocalTls`：业务只需要提供 SNI、根证书和校验回调。
3. **iOS：** 通过平台扩展机制接入业务的 `NSURLProtocol`。

---

## 一、KMP 层设计

### 1.1 平台引擎扩展机制

common 层定义一个不透明的类型 `PlatformEngineExtension`：common 层只负责持有和传递，具体含义由各平台解释。各平台提供自己的扩展，业务通过 `NetworkConfig` 传给 SDK。

| 平台 | 扩展 | 作用 |
| --- | --- | --- |
| Android | `configureOkHttp` | 业务直接定制 SDK 内部的 OkHttpClient |
| Android | `setLocalTls` | SDK 封装的 Local TLS（第二部分） |
| iOS | `addProtocolClass` | 把业务的 `NSURLProtocol` 注册到 SDK 的 `NSURLSession` |

`configureOkHttp` 和 `addProtocolClass` 是对等的通用能力：SDK 不预设业务逻辑，只提供接入点。以后有新的平台定制需求，也通过同一套机制扩展。

```kotlin
NetworkConfig.Builder()
    .setBaseUrl("https://192.168.0.60/")
    .configureOkHttp { builder -> /* 业务定制 OkHttpClient.Builder */ }   // Android
    // .addProtocolClass(MyURLProtocol)                                    // iOS
    .build()
```

### 1.2 配置的优先级

局域网直连业务的证书校验规则，与 SDK 内置的证书策略存在冲突：

| | SDK 内置 `trustedCerts` | 局域网直连业务 |
| --- | --- | --- |
| 有效期 | 证书过期即校验失败 | 需要可以接受过期证书（R3） |
| 业务参与 | 没有回调，SDK 直接判定 | 握手阶段由业务做最终决定（R4） |

两者配置的是引擎上的同一批 TLS 参数（TrustManager、域名校验等），同时生效时谁覆盖谁需要有明确的规则。因此 `HttpClient` 按固定顺序配置，后执行的覆盖先执行的：

```text
① SDK 核心配置（序列化、超时、日志、baseUrl）
② 接入方配置（httpClientConfig、业务拦截器）
③ SDK 证书策略（trustAll / trustedCerts）
④ 平台扩展                                    ← 优先级最高
```

- 平台扩展放在 SDK 证书策略之后：业务的校验规则覆盖 SDK 内置的规则。
- 扩展可以声明"由我全权负责 TLS"，此时 SDK 直接跳过第 ③ 步，内置策略不再生效，两套规则不会同时存在（Android 的 Local TLS 使用这一点）。
- 不使用平台扩展的业务不受影响，仍按 SDK 内置的证书策略校验。

### 1.3 显式选择引擎

原来创建 `HttpClient` 时不指定引擎，由 classpath 上的引擎决定。Android 引入第二个引擎（第二部分）之后，这种方式选择结果不可控。现在由各平台根据配置显式决定引擎：

| 平台 | 引擎 |
| --- | --- |
| Android | 默认 OkHttp；设置了 SNI 的 Local TLS 使用 Ktor CIO |
| iOS | Darwin |

### 1.4 配置校验前置

扩展组合是否合法（例如同一个扩展设置了两次、扩展之间冲突、缺少必要配置），在 `NetworkConfig.Builder.build()` 时由各平台校验，不合法时立即抛异常，不拖到第一次请求才暴露。

### 1.5 兼容性

不使用平台扩展时，引擎和证书策略与原来一致，现有调用方不需要修改。

---

## 二、Android 设计

### 2.1 为什么封装 Local TLS

如果只提供平台扩展，满足 R1～R4 的全部 TLS 细节都要由业务自己完成：

| 业务需要自己做的事 | 难点 |
| --- | --- |
| 用预置根证书构建 TrustManager / SSLContext | 需要熟悉 JSSE |
| 接受过期证书（R3） | 实现不当（例如"过期就跳过校验"）会放行伪造证书 |
| 在握手阶段做业务校验（R4） | 需要自定义 TrustManager，并处理好异常与拒绝的关系 |
| 发送设备 SNI（R1） | OkHttp 发不出设备 SNI，需要更换引擎（见 2.3） |
| 处理域名校验 | 设备证书通常不含 IP，默认的域名校验会失败，容易遗漏 |

这些逻辑与具体业务无关，每个业务各写一遍既重复又容易出安全问题。因此 SDK 在 Android 上把它们封装成 `setLocalTls`，业务只需要提供三样东西：**SNI、根证书、校验回调**。

### 2.2 使用方式

信任的根证书复用 `NetworkConfig.trustedCerts`，Local TLS 只增加 SNI 和业务回调：

```kotlin
NetworkConfig.Builder()
    .setBaseUrl("https://192.168.0.60/")                     // URL 保持设备 IP
    .setTrustedCerts(listOf(DAC_ROOT_PRD, DAC_ROOT_UAT))     // R2
    .setLocalTls {
        setSni("Device 8MP Turret(UN)")                       // R1；不设置则不发送 SNI
        setEngine(LocalTlsEngine.CIO)                         // 非标准 SNI 需指定 CIO；默认 OKHTTP
        setVerifier(MacBindingVerifier(expectedMac))          // R4：业务最终决策
    }
    .build()
```

引擎由使用方指定，SDK 不判断 SNI 格式；证书校验两种引擎共用：

```mermaid
flowchart LR
    A[setLocalTls] --> B{setEngine}
    B -->|OKHTTP（默认）| D[OkHttp<br/>有 SNI 时 DNS 映射]
    B -->|CIO（必须设置 SNI）| C[Ktor CIO<br/>SNI 原样发送]
    C --> E[同一套证书校验]
    D --> E
    E --> F[业务 verifier<br/>最终决定]
```

| 引擎 | 适用 SNI | 说明 |
| --- | --- | --- |
| `OKHTTP`（默认） | 无 SNI，或标准主机名（含 `.`，可作为 URL host） | 设置 SNI 时：请求 host 改写为 SNI，自定义 DNS 解析回设备 IP，强制直连；HTTP `Host` 头为 SNI；baseUrl host 必须是设备 IP。SDK 不按 OkHttp 规则校验 SNI：OkHttp 不接受的 host 在请求时报错，Conscrypt 不认可的 SNI（如不含 `.`）静默不发送 |
| `CIO` | 任意可打印 ASCII（含空格、括号、无 `.`） | 必须设置 SNI（否则 CIO 会把 IP 当 SNI 发送）；仅 TLS 1.2 / HTTP/1.1；证书含 DNS SAN 时强制与 SNI 匹配；不能与 configureOkHttp 同用 |

### 2.3 SNI 的发送：设置 SNI 时使用 Ktor CIO 引擎

OkHttp 在 URL host 为 IP 时不发送 SNI，而局域网直连时 URL 就是设备 IP。在 OkHttp 上尝试了两种方式发送设备 SNI：

| 方式 | 做法 | 结果 |
| --- | --- | --- |
| 方式一 | URL host 改为 SNI，再用自定义 DNS 解析到设备 IP | 设备 SNI 包含空格和括号，不是合法的 URL host，请求无法构造 |
| 方式二 | 保持 URL 为 IP，在 TLS 连接上通过 `SSLParameters` 显式设置 SNI | SNI 没有发出 |

方式二中，SNI 在握手时会按"必须是含 `.` 的域名"的规则被过滤，不符合的 SNI **不报错、直接不发送**。因此无论 OkHttp 怎么配置，设备 SNI 都发不出去。

**验证方法：** 在本机起一个临时服务端，接收客户端发出的 ClientHello 并解析其中的 SNI，对比实际发出了什么。

| 发送方式 | `a.b`（对照组） | `Device 8MP Turret(UN)`（设备 SNI） |
| --- | --- | --- |
| OkHttp 方式一 | 发出 | 请求无法构造 |
| OkHttp 方式二 | 发出 | 未发出 |
| Ktor CIO | 发出 | 原样发出 |

结论：OkHttp 无法发出设备 SNI，Ktor CIO 可以。随后在真机上直连设备验证：通过 CIO 发送设备 SNI，拿到了设备的 DAC 证书，后续请求正常。

方案对比：

| 方案 | 结论 |
| --- | --- |
| OkHttp | 不可行，两种方式都发不出设备 SNI |
| OkHttp + 第三方 TLS 实现 | 需要额外引入 TLS 库，体积和维护成本高 |
| **Ktor CIO 引擎** | 可行。CIO 自带 TLS 实现，SNI 原样写入；与现有 Ktor 体系一致 |

CIO 也有限制：只支持 TLS 1.2 / HTTP/1.1；证书含 DNS SAN 时会强制校验其与 SNI 匹配。新固件将改用标准 SNI，届时 OkHttp 方式一可用，因此 **引擎由使用方通过 `setEngine` 指定**：默认 OKHTTP（标准 SNI 走方式一 DNS 映射），旧固件的非标准 SNI 指定 CIO。两种引擎使用同一套证书校验（2.4），对业务表现一致。

### 2.4 证书校验：SDK 给结论，业务做决定

系统自带的证书校验只有"通过 / 不通过"两种结果：证书一过期就失败（无法满足 R3），也没有回调让业务参与（无法满足 R4）。因此 Local TLS 使用自定义的证书校验，分两步：

**第一步：SDK 校验证书链，给出结论。** 只信任 `trustedCerts` 中的根证书，结论分 4 种：

| 结论 | 含义 |
| --- | --- |
| `Trusted` | 完全可信 |
| `ValidityOnly` | 只有有效期不满足（已过期 / 尚未生效），签名等其余校验全部通过 |
| `Untrusted` | 不可信：签名错误、不是由预置根证书签发等 |
| `NotChecked` | 配置了 trustAll，未校验 |

**第二步：业务根据结论和证书内容做最终决定。** SDK 在握手过程中回调业务的 verifier，传入校验结论和设备发来的证书。业务返回 true 继续握手，返回 false 中止握手。以 MAC 绑定为例：

```kotlin
class MacBindingVerifier(private val expectedMac: String) : TlsCertificateVerifier {
    override fun verify(context: TlsVerifyContext): Boolean {
        // 1. 先确认证书链可信（是否接受过期证书由业务决定）
        val chainOk = context.chainStatus == ChainStatus.Trusted ||
            context.chainStatus is ChainStatus.ValidityOnly
        // 2. 再比对证书中的 MAC
        return chainOk && macOf(context.leafDer) == expectedMac
    }
}
```

不设置 verifier 时，只接受 `Trusted`；接受过期证书必须由业务显式声明。

### 2.5 安全规则

| 规则 | 原因 |
| --- | --- |
| **接受过期证书只放宽时间检查，签名校验不跳过** | 如果"过期就跳过校验"，攻击者可以用一张真实但过期的中间证书，配合伪造的叶子证书通过校验。实现上，有效期不满足时会在证书有效期内的时间点重新做一次完整校验，签名照常检查 |
| **业务必须先确认证书链可信，再校验 MAC** | 证书链不可信时，攻击者可以自签一张带任意 MAC 的证书 |
| **MAC 绑定由业务负责** | 同一 CA 签发的其他设备的证书同样可信，SDK 无法区分是不是目标设备 |

握手过程中，TLS 层还会用证书公钥验证设备的签名，只拿到证书、没有私钥的攻击者无法完成握手。

### 2.6 约束

| 项目 | 说明 |
| --- | --- |
| CIO 只支持 TLS 1.2 / HTTP/1.1 | 设备只支持 TLS 1.3 时无法使用 SNI 路径 |
| CIO 的域名校验无法关闭 | 证书含 DNS SAN 且与 SNI 不一致时握手失败 |
| 设置 SNI 时不能同时使用 `configureOkHttp` | CIO 不是 OkHttp |
| verifier 在握手线程上同步执行 | 不能做耗时操作，所需数据需提前准备 |
| 同一连接只校验一次 | 连接复用时不会再次回调 verifier；校验条件变化时需重建网络实例 |
| 依赖变化 | Android 新增 CIO 引擎依赖，APK 体积增加 |

---

## 三、iOS 设计

iOS 通过平台引擎扩展机制提供 `addProtocolClass`（与 Android 的 `configureOkHttp` 对等）：业务实现 `NSURLProtocol` 子类接管传输，SDK 把它注册到当前 client 的 `NSURLSession`，只对该 client 生效，未被接管的请求仍走 SDK 原有的证书策略。

```kotlin
NetworkConfig.Builder()
    .setBaseUrl("https://192.168.0.60/")
    .addProtocolClass(LocalTlsURLProtocol)   // 业务实现的 NSURLProtocol 子类
    .build()
```
