# Allocation flame graph: before (steady state)

Samples: 28047

## Self time by category

| Category | Samples | Share |
|---|---:|---:|
| jdk | 15488 |  55.2% |
| jwt (nimbus) | 2351 |   8.4% |
| spring other | 1582 |   5.6% |
| postgres driver | 1507 |   5.4% |
| jdk internal | 1486 |   5.3% |
| crypto | 1391 |   5.0% |
| hibernate | 1104 |   3.9% |
| other | 746 |   2.7% |
| concurrency | 619 |   2.2% |
| spring web | 446 |   1.6% |
| jackson json | 328 |   1.2% |
| spring-security | 300 |   1.1% |
| tomcat | 203 |   0.7% |
| redis client | 200 |   0.7% |
| nio / network | 125 |   0.4% |
| hikari pool | 111 |   0.4% |
| application | 60 |   0.2% |

## Top 25 methods by self time

| Method | Samples | Share |
|---|---:|---:|
| `java.util.Arrays.copyOf` | 2000 |   7.1% |
| `java.util.Arrays.copyOfRangeByte` | 1905 |   6.8% |
| `sun.security.provider.DigestBase.engineDigest` | 1028 |   3.7% |
| `com.nimbusds.jose.shaded.gson.stream.JsonReader.<init>` | 890 |   3.2% |
| `java.util.Arrays.copyOfRange` | 861 |   3.1% |
| `jdk.internal.misc.Unsafe.allocateUninitializedArray` | 828 |   3.0% |
| `java.lang.Object.clone` | 785 |   2.8% |
| `java.util.LinkedHashMap.newNode` | 720 |   2.6% |
| `org.postgresql.core.PGStream.receiveTupleV3` | 688 |   2.5% |
| `java.lang.StringUTF16.compress` | 615 |   2.2% |
| `java.nio.HeapByteBuffer.<init>` | 507 |   1.8% |
| `java.lang.String.encodeUTF8` | 474 |   1.7% |
| `java.util.HashMap.newNode` | 467 |   1.7% |
| `java.lang.StringLatin1.newString` | 395 |   1.4% |
| `java.lang.Throwable.fillInStackTrace` | 386 |   1.4% |
| `com.nimbusds.jose.util.Base64Codec.decode` | 381 |   1.4% |
| `java.util.HashMap.resize` | 379 |   1.4% |
| `java.nio.HeapCharBuffer.<init>` | 360 |   1.3% |
| `jdk.internal.misc.Unsafe.allocateInstance` | 314 |   1.1% |
| `sun.util.calendar.Gregorian.newCalendarDate` | 307 |   1.1% |
| `java.util.ArrayList.iterator` | 288 |   1.0% |
| `java.nio.ByteBuffer.allocate` | 285 |   1.0% |
| `java.nio.CharBuffer.wrap` | 260 |   0.9% |
| `java.util.regex.Matcher.<init>` | 246 |   0.9% |
| `org.springframework.boot.loader.net.protocol.jar.JarUrlConnection.open` | 227 |   0.8% |

## Top 25 methods by inclusive time (on the stack)

| Method | Samples | Share |
|---|---:|---:|
| `org.apache.catalina.core.ApplicationFilterChain.doFilter` | 16764 |  59.8% |
| `org.springframework.web.filter.CompositeFilter$VirtualFilterChain.doFilter` | 16627 |  59.3% |
| `org.springframework.security.web.FilterChainProxy$VirtualFilterChain.doFilter` | 16444 |  58.6% |
| `org.springframework.web.filter.OncePerRequestFilter.doFilter` | 15484 |  55.2% |
| `org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter.doFilterInternal` | 14712 |  52.5% |
| `org.springframework.security.oauth2.server.resource.web.OAuth2ProtectedResourceMetadataFilter.doFilterInternal` | 14016 |  50.0% |
| `org.springframework.security.web.authentication.logout.LogoutFilter.doFilter` | 13153 |  46.9% |
| `org.springframework.security.web.csrf.CsrfFilter.doFilterInternal` | 12955 |  46.2% |
| `org.springframework.web.filter.CorsFilter.doFilterInternal` | 12812 |  45.7% |
| `org.springframework.security.web.header.HeaderWriterFilter.doHeadersAfter` | 12614 |  45.0% |
| `org.springframework.security.web.header.HeaderWriterFilter.doFilterInternal` | 12479 |  44.5% |
| `org.springframework.security.web.context.SecurityContextHolderFilter.doFilter` | 12305 |  43.9% |
| `org.springframework.security.web.context.request.async.WebAsyncManagerIntegrationFilter.doFilterInternal` | 11995 |  42.8% |
| `org.springframework.security.web.session.DisableEncodeUrlFilter.doFilterInternal` | 11542 |  41.2% |
| `org.springframework.security.web.FilterChainProxy.doFilterInternal` | 11392 |  40.6% |
| `org.springframework.security.web.FilterChainProxy.doFilter` | 11324 |  40.4% |
| `org.springframework.web.filter.ServletRequestPathFilter.doFilter` | 11314 |  40.3% |
| `org.springframework.web.filter.CompositeFilter.doFilter` | 11222 |  40.0% |
| `org.springframework.security.config.annotation.web.configuration.WebSecurityConfiguration$CompositeFilterChainProxy.doFilter` | 11179 |  39.9% |
| `org.springframework.web.filter.DelegatingFilterProxy.invokeDelegate` | 11142 |  39.7% |
| `org.springframework.web.filter.DelegatingFilterProxy.doFilter` | 11096 |  39.6% |
| `org.springframework.web.filter.RequestContextFilter.doFilterInternal` | 10836 |  38.6% |
| `org.springframework.web.filter.FormContentFilter.doFilterInternal` | 10530 |  37.5% |
| `jdk.internal.reflect.DirectMethodHandleAccessor.invoke` | 10233 |  36.5% |
| `java.lang.reflect.Method.invoke` | 10071 |  35.9% |
