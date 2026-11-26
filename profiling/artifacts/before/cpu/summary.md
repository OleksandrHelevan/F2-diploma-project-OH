# CPU flame graph: before (steady state)

Samples: 870 (steady-state window: 45 s starting at second 62039, HTTP worker threads only)

## Self time by category

| Category | Samples | Share |
|---|---:|---:|
| jdk | 184 |  21.1% |
| hibernate | 152 |  17.5% |
| tomcat | 116 |  13.3% |
| spring other | 82 |   9.4% |
| spring web | 49 |   5.6% |
| jackson json | 41 |   4.7% |
| postgres driver | 40 |   4.6% |
| spring-security | 37 |   4.3% |
| other | 36 |   4.1% |
| concurrency | 29 |   3.3% |
| jwt (nimbus) | 28 |   3.2% |
| redis client | 20 |   2.3% |
| nio / network | 20 |   2.3% |
| crypto | 17 |   2.0% |
| application | 8 |   0.9% |
| jdk internal | 6 |   0.7% |
| hikari pool | 5 |   0.6% |

## Top 25 methods by self time

| Method | Samples | Share |
|---|---:|---:|
| `java.lang.Class.cast` | 11 |   1.3% |
| `org.apache.tomcat.util.http.parser.HttpHeaderParser.parseHeader` | 9 |   1.0% |
| `java.util.regex.Pattern$CharPropertyGreedy.match` | 7 |   0.8% |
| `java.util.Objects.requireNonNull` | 7 |   0.8% |
| `java.util.concurrent.ConcurrentHashMap.tabAt` | 6 |   0.7% |
| `java.lang.ThreadLocal$ThreadLocalMap.getEntry` | 6 |   0.7% |
| `org.apache.coyote.http11.Http11Processor.service` | 5 |   0.6% |
| `java.math.MutableBigInteger.mulsub` | 5 |   0.6% |
| `java.lang.String.length` | 5 |   0.6% |
| `com.nimbusds.jose.util.Base64Codec.decode` | 4 |   0.5% |
| `org.hibernate.sql.results.graph.entity.internal.EntityInitializerImpl.preLoad` | 4 |   0.5% |
| `org.postgresql.core.v3.QueryExecutorImpl.sendBind` | 4 |   0.5% |
| `org.hibernate.resource.transaction.spi.TransactionCoordinator.isTransactionActive` | 4 |   0.5% |
| `java.math.BigInteger.toByteArray` | 4 |   0.5% |
| `org.postgresql.core.v3.QueryExecutorImpl.processResults` | 4 |   0.5% |
| `org.springframework.aop.framework.CglibAopProxy$DynamicAdvisedInterceptor.intercept` | 3 |   0.3% |
| `java.math.BigInteger.shiftLeftImplWorker` | 3 |   0.3% |
| `org.apache.coyote.http11.Http11InputBuffer.parseRequestLine` | 3 |   0.3% |
| `sun.security.rsa.RSAUtil.createAlgorithmId` | 3 |   0.3% |
| `java.math.BigInteger.montReduce` | 3 |   0.3% |
| `org.apache.coyote.http11.Http11Processor.prepareResponse` | 3 |   0.3% |
| `com.nimbusds.jose.shaded.gson.Gson.fromJson` | 3 |   0.3% |
| `tools.jackson.databind.ser.BeanPropertyWriter.get` | 3 |   0.3% |
| `jdk.jfr.events.SocketReadEvent.commit` | 3 |   0.3% |
| `java.util.concurrent.ConcurrentLinkedDeque.unlink` | 3 |   0.3% |

## Top 25 methods by inclusive time (on the stack)

| Method | Samples | Share |
|---|---:|---:|
| `org.apache.catalina.core.ApplicationFilterChain.doFilter` | 482 |  55.4% |
| `org.springframework.web.filter.CompositeFilter$VirtualFilterChain.doFilter` | 450 |  51.7% |
| `org.springframework.security.web.FilterChainProxy$VirtualFilterChain.doFilter` | 425 |  48.9% |
| `org.springframework.web.filter.OncePerRequestFilter.doFilter` | 386 |  44.4% |
| `jdk.internal.reflect.DirectMethodHandleAccessor.invoke` | 369 |  42.4% |
| `java.lang.reflect.Method.invoke` | 369 |  42.4% |
| `org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter.doFilterInternal` | 350 |  40.2% |
| `org.springframework.security.oauth2.server.resource.web.OAuth2ProtectedResourceMetadataFilter.doFilterInternal` | 338 |  38.9% |
| `org.springframework.web.servlet.FrameworkServlet.processRequest` | 336 |  38.6% |
| `org.springframework.aop.framework.ReflectiveMethodInvocation.proceed` | 336 |  38.6% |
| `org.springframework.web.servlet.DispatcherServlet.doService` | 335 |  38.5% |
| `org.springframework.web.servlet.DispatcherServlet.doDispatch` | 335 |  38.5% |
| `org.springframework.web.servlet.FrameworkServlet.doGet` | 330 |  37.9% |
| `org.springframework.security.web.authentication.logout.LogoutFilter.doFilter` | 325 |  37.4% |
| `jakarta.servlet.http.HttpServlet.service` | 323 |  37.1% |
| `org.springframework.web.servlet.FrameworkServlet.service` | 317 |  36.4% |
| `org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter.invokeHandlerMethod` | 313 |  36.0% |
| `org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter.handleInternal` | 313 |  36.0% |
| `org.springframework.web.servlet.mvc.method.AbstractHandlerMethodAdapter.handle` | 309 |  35.5% |
| `org.springframework.security.web.csrf.CsrfFilter.doFilterInternal` | 309 |  35.5% |
| `org.apache.tomcat.websocket.server.WsFilter.doFilter` | 305 |  35.1% |
| `org.springframework.web.servlet.mvc.method.annotation.ServletInvocableHandlerMethod.invokeAndHandle` | 305 |  35.1% |
| `org.springframework.aop.support.AopUtils.invokeJoinpointUsingReflection` | 297 |  34.1% |
| `org.springframework.web.servlet.resource.ResourceUrlEncodingFilter.doFilter` | 295 |  33.9% |
| `org.springframework.transaction.interceptor.TransactionAspectSupport.invokeWithinTransaction` | 286 |  32.9% |
