# Allocation flame graph: after (steady state)

Samples: 28049

## Self time by category

| Category | Samples | Share |
|---|---:|---:|
| jdk | 15658 |  55.8% |
| jwt (nimbus) | 2393 |   8.5% |
| jdk internal | 1720 |   6.1% |
| postgres driver | 1414 |   5.0% |
| spring other | 1413 |   5.0% |
| crypto | 1071 |   3.8% |
| hibernate | 875 |   3.1% |
| other | 787 |   2.8% |
| concurrency | 629 |   2.2% |
| jackson json | 461 |   1.6% |
| spring web | 413 |   1.5% |
| redis client | 412 |   1.5% |
| spring-security | 291 |   1.0% |
| tomcat | 200 |   0.7% |
| nio / network | 182 |   0.6% |
| hikari pool | 69 |   0.2% |
| application | 61 |   0.2% |

## Top 25 methods by self time

| Method | Samples | Share |
|---|---:|---:|
| `java.util.Arrays.copyOf` | 1957 |   7.0% |
| `java.util.Arrays.copyOfRangeByte` | 1946 |   6.9% |
| `jdk.internal.misc.Unsafe.allocateUninitializedArray` | 942 |   3.4% |
| `com.nimbusds.jose.shaded.gson.stream.JsonReader.<init>` | 912 |   3.3% |
| `java.util.Arrays.copyOfRange` | 849 |   3.0% |
| `java.util.LinkedHashMap.newNode` | 730 |   2.6% |
| `org.postgresql.core.PGStream.receiveTupleV3` | 720 |   2.6% |
| `java.lang.Object.clone` | 681 |   2.4% |
| `sun.security.provider.DigestBase.engineDigest` | 667 |   2.4% |
| `java.lang.String.encodeUTF8` | 624 |   2.2% |
| `java.lang.StringUTF16.compress` | 607 |   2.2% |
| `java.nio.HeapByteBuffer.<init>` | 523 |   1.9% |
| `java.util.HashMap.newNode` | 513 |   1.8% |
| `java.lang.StringLatin1.newString` | 421 |   1.5% |
| `com.nimbusds.jose.util.Base64Codec.decode` | 416 |   1.5% |
| `java.util.HashMap.resize` | 388 |   1.4% |
| `jdk.internal.misc.Unsafe.allocateInstance` | 345 |   1.2% |
| `java.lang.Throwable.fillInStackTrace` | 326 |   1.2% |
| `java.nio.HeapCharBuffer.<init>` | 317 |   1.1% |
| `java.util.ArrayList.iterator` | 299 |   1.1% |
| `sun.util.calendar.Gregorian.newCalendarDate` | 292 |   1.0% |
| `java.nio.ByteBuffer.allocate` | 256 |   0.9% |
| `java.util.regex.Matcher.<init>` | 249 |   0.9% |
| `java.nio.CharBuffer.wrap` | 239 |   0.9% |
| `com.nimbusds.jose.shaded.gson.stream.JsonReader.nextQuotedValue` | 224 |   0.8% |

## Top 25 methods by inclusive time (on the stack)

| Method | Samples | Share |
|---|---:|---:|
| `org.apache.catalina.core.ApplicationFilterChain.doFilter` | 17284 |  61.6% |
| `org.springframework.web.filter.CompositeFilter$VirtualFilterChain.doFilter` | 17240 |  61.5% |
| `org.springframework.security.web.FilterChainProxy$VirtualFilterChain.doFilter` | 17083 |  60.9% |
| `org.springframework.web.filter.OncePerRequestFilter.doFilter` | 16131 |  57.5% |
| `org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter.doFilterInternal` | 15348 |  54.7% |
| `org.springframework.security.oauth2.server.resource.web.OAuth2ProtectedResourceMetadataFilter.doFilterInternal` | 14596 |  52.0% |
| `org.springframework.security.web.authentication.logout.LogoutFilter.doFilter` | 13681 |  48.8% |
| `org.springframework.security.web.csrf.CsrfFilter.doFilterInternal` | 13322 |  47.5% |
| `org.springframework.web.filter.CorsFilter.doFilterInternal` | 13118 |  46.8% |
| `org.springframework.security.web.header.HeaderWriterFilter.doHeadersAfter` | 12829 |  45.7% |
| `org.springframework.security.web.header.HeaderWriterFilter.doFilterInternal` | 12671 |  45.2% |
| `org.springframework.security.web.context.SecurityContextHolderFilter.doFilter` | 12525 |  44.7% |
| `org.springframework.security.web.context.request.async.WebAsyncManagerIntegrationFilter.doFilterInternal` | 12140 |  43.3% |
| `org.springframework.security.web.session.DisableEncodeUrlFilter.doFilterInternal` | 11687 |  41.7% |
| `org.springframework.security.web.FilterChainProxy.doFilterInternal` | 11538 |  41.1% |
| `org.springframework.web.filter.ServletRequestPathFilter.doFilter` | 11497 |  41.0% |
| `org.springframework.security.web.FilterChainProxy.doFilter` | 11472 |  40.9% |
| `org.springframework.web.filter.CompositeFilter.doFilter` | 11385 |  40.6% |
| `org.springframework.security.config.annotation.web.configuration.WebSecurityConfiguration$CompositeFilterChainProxy.doFilter` | 11328 |  40.4% |
| `org.springframework.web.filter.DelegatingFilterProxy.invokeDelegate` | 11291 |  40.3% |
| `org.springframework.web.filter.DelegatingFilterProxy.doFilter` | 11254 |  40.1% |
| `org.springframework.web.filter.RequestContextFilter.doFilterInternal` | 11005 |  39.2% |
| `org.springframework.web.filter.FormContentFilter.doFilterInternal` | 10686 |  38.1% |
| `org.springframework.web.filter.CharacterEncodingFilter.doFilterInternal` | 9725 |  34.7% |
| `org.springframework.security.authentication.ProviderManager.authenticate` | 9402 |  33.5% |
