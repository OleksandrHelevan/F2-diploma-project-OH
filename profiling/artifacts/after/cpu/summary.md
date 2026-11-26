# CPU flame graph: after (steady state)

Samples: 740 (steady-state window: 45 s starting at second 63620, HTTP worker threads only)

## Self time by category

| Category | Samples | Share |
|---|---:|---:|
| jdk | 179 |  24.2% |
| tomcat | 116 |  15.7% |
| hibernate | 100 |  13.5% |
| spring other | 69 |   9.3% |
| postgres driver | 45 |   6.1% |
| jackson json | 35 |   4.7% |
| spring web | 32 |   4.3% |
| spring-security | 32 |   4.3% |
| jwt (nimbus) | 27 |   3.6% |
| concurrency | 21 |   2.8% |
| other | 20 |   2.7% |
| redis client | 19 |   2.6% |
| application | 13 |   1.8% |
| nio / network | 10 |   1.4% |
| crypto | 9 |   1.2% |
| hikari pool | 8 |   1.1% |
| jdk internal | 5 |   0.7% |

## Top 25 methods by self time

| Method | Samples | Share |
|---|---:|---:|
| `org.apache.tomcat.util.http.parser.HttpHeaderParser.parseHeader` | 29 |   3.9% |
| `java.util.regex.Pattern$CharPropertyGreedy.match` | 19 |   2.6% |
| `com.nimbusds.jose.util.Base64Codec.decode` | 10 |   1.4% |
| `java.lang.Class.cast` | 7 |   0.9% |
| `java.lang.String.coder` | 6 |   0.8% |
| `org.postgresql.core.v3.QueryExecutorImpl.processResults` | 5 |   0.7% |
| `java.math.MutableBigInteger.mulsub` | 5 |   0.7% |
| `com.nimbusds.jose.util.Base64Codec.decodeDigit` | 5 |   0.7% |
| `com.bricklayers.userservice.cache.UserProfileCache.fromCache` | 4 |   0.5% |
| `java.lang.Character.charCount` | 4 |   0.5% |
| `org.springframework.data.jpa.repository.query.AbstractJpaQuery$LazyTupleConverter.<init>` | 4 |   0.5% |
| `org.springframework.security.oauth2.jwt.NimbusJwtDecoder.createJwt` | 4 |   0.5% |
| `java.lang.invoke.DirectMethodHandle.allocateInstance` | 4 |   0.5% |
| `org.hibernate.query.spi.AbstractSelectionQuery.beforeQuery` | 3 |   0.4% |
| `org.hibernate.event.internal.DefaultLoadEventListener.proxyOrLoad` | 3 |   0.4% |
| `java.lang.String.checkIndex` | 3 |   0.4% |
| `org.postgresql.core.PGStream.receiveTupleV3` | 3 |   0.4% |
| `java.math.MutableBigInteger.divideMagnitude` | 3 |   0.4% |
| `java.math.BigInteger.montReduce` | 3 |   0.4% |
| `org.apache.coyote.http11.Http11Processor.prepareResponse` | 3 |   0.4% |
| `org.apache.catalina.connector.Request.parseCookies` | 3 |   0.4% |
| `org.springframework.transaction.support.AbstractPlatformTransactionManager.startTransaction` | 3 |   0.4% |
| `org.apache.coyote.http11.Http11Processor.service` | 3 |   0.4% |
| `java.util.concurrent.ConcurrentHashMap.tabAt` | 3 |   0.4% |
| `java.util.regex.Pattern.lambda$union$4` | 3 |   0.4% |

## Top 25 methods by inclusive time (on the stack)

| Method | Samples | Share |
|---|---:|---:|
| `org.apache.catalina.core.ApplicationFilterChain.doFilter` | 413 |  55.8% |
| `org.springframework.web.filter.CompositeFilter$VirtualFilterChain.doFilter` | 397 |  53.6% |
| `org.springframework.security.web.FilterChainProxy$VirtualFilterChain.doFilter` | 376 |  50.8% |
| `org.springframework.web.filter.OncePerRequestFilter.doFilter` | 357 |  48.2% |
| `org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter.doFilterInternal` | 329 |  44.5% |
| `org.springframework.security.oauth2.server.resource.web.OAuth2ProtectedResourceMetadataFilter.doFilterInternal` | 317 |  42.8% |
| `org.springframework.security.web.authentication.logout.LogoutFilter.doFilter` | 300 |  40.5% |
| `org.springframework.security.web.csrf.CsrfFilter.doFilterInternal` | 292 |  39.5% |
| `jdk.internal.reflect.DirectMethodHandleAccessor.invoke` | 280 |  37.8% |
| `java.lang.reflect.Method.invoke` | 278 |  37.6% |
| `org.springframework.web.filter.CorsFilter.doFilterInternal` | 275 |  37.2% |
| `org.springframework.web.servlet.DispatcherServlet.doDispatch` | 262 |  35.4% |
| `org.springframework.web.servlet.FrameworkServlet.processRequest` | 262 |  35.4% |
| `org.springframework.web.servlet.FrameworkServlet.doGet` | 259 |  35.0% |
| `org.springframework.web.servlet.DispatcherServlet.doService` | 259 |  35.0% |
| `org.springframework.security.web.header.HeaderWriterFilter.doHeadersAfter` | 258 |  34.9% |
| `jakarta.servlet.http.HttpServlet.service` | 257 |  34.7% |
| `org.springframework.security.web.header.HeaderWriterFilter.doFilterInternal` | 256 |  34.6% |
| `org.springframework.web.servlet.FrameworkServlet.service` | 252 |  34.1% |
| `org.springframework.aop.support.AopUtils.invokeJoinpointUsingReflection` | 251 |  33.9% |
| `org.apache.tomcat.websocket.server.WsFilter.doFilter` | 248 |  33.5% |
| `org.springframework.web.servlet.resource.ResourceUrlEncodingFilter.doFilter` | 244 |  33.0% |
| `org.springframework.aop.framework.ReflectiveMethodInvocation.proceed` | 240 |  32.4% |
| `org.springframework.security.web.context.SecurityContextHolderFilter.doFilter` | 234 |  31.6% |
| `org.springframework.security.web.FilterChainProxy.lambda$doFilterInternal$2` | 234 |  31.6% |
