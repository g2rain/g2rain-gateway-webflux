package com.g2rain.gateway.filters;


import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.exception.SystemErrorCode;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Moments;
import com.g2rain.common.utils.Strings;
import com.g2rain.common.web.ApplicationScope;
import com.g2rain.common.web.DPoPJWTPayload;
import com.g2rain.gateway.exception.GatewayException;
import com.g2rain.gateway.model.context.EdgePrincipalContext;
import com.g2rain.gateway.model.context.EdgePrincipalContextHolder;
import com.g2rain.gateway.enums.GatewayErrorCode;
import com.g2rain.gateway.utils.ClientPubKeyMatcher;
import com.g2rain.gateway.utils.Constants;
import com.g2rain.gateway.whitelist.WhiteListResolver;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.text.ParseException;
import java.time.Instant;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 网关层 DPoP（Demonstrating Proof-of-Possession）鉴权过滤器。
 *
 * <p>
 * 校验 {@code DPoP} 请求头中的 Proof JWT：头部 typ、JWK、签名，以及 payload 中的
 * {@code iat}、{@code jti}、{@code htm}、{@code htu} 等字段；并将签名算法、预期 query/body 摘要
 * 写入 {@link EdgePrincipalContext}，供 {@link SignVerificationFilter} 使用。
 * </p>
 * <p>
 * 若 {@link EdgePrincipalContext#isStaticTokenAuthenticated()} 为真（已由 {@link ApiKeyFilter} 完成静态令牌鉴权），则跳过本过滤器。
 * MEMBER 与其它会话同一协议，不因 {@link com.g2rain.common.enums.SessionType#MEMBER} 跳过。
 * </p>
 *
 * @author alpha
 * @since 2025/10/6
 */
@Slf4j
@Component
@AllArgsConstructor
public class GatewayDPoPAuthFilter implements GlobalFilter, Ordered {

    /**
     * Micrometer 观测注册表。
     */
    private final ObservationRegistry registry;

    /**
     * Micrometer Tracing 核心追踪器
     */
    private final Tracer tracer;

    /**
     * 白名单解析器
     */
    private final WhiteListResolver whiteListResolver;

    /**
     * 全局过滤入口。
     * <p>
     * 若命中白名单则跳过，否则解析并验证 DPoP Proof，
     * 校验成功后将鉴权上下文写入 {@link EdgePrincipalContextHolder}。
     * </p>
     *
     * @param exchange 当前请求上下文
     * @param chain    网关过滤链
     * @return 过滤链结果
     */
    @Override
    public @NonNull Mono<@NonNull Void> filter(@org.jspecify.annotations.NonNull ServerWebExchange exchange, @NonNull GatewayFilterChain chain) {
        // 当前请求对象
        ServerHttpRequest request = exchange.getRequest();

        // 检查当前请求是否命中白名单规则
        // 如果命中白名单，则跳过当前 Filter 的处理，直接进入下一个 Filter
        String filterName = this.getClass().getSimpleName();
        if (whiteListResolver.shouldExclude(filterName, exchange)) {
            return chain.filter(exchange);
        }

        return EdgePrincipalContextHolder.get().flatMap(context -> {
            if (context.isStaticTokenAuthenticated()) {
                return chain.filter(exchange);
            }

            return verifyDpop(exchange, chain, request);
        });
    }

    private Mono<Void> verifyDpop(ServerWebExchange exchange, GatewayFilterChain chain, ServerHttpRequest request) {
        // 解析 DPoP proof
        String jwt = request.getHeaders().getFirst(Constants.CLIENT_PROOF_HEADER);
        if (Strings.isBlank(jwt)) {
            throw new GatewayException(SystemErrorCode.PARAM_REQUIRED, "DPoP");
        }

        SignedJWT signedJWT;
        try {
            // noinspection ConstantConditions
            signedJWT = SignedJWT.parse(jwt);
        } catch (ParseException e) {
            log.error("failed to verifyDpop", e);
            return Mono.error(new GatewayException(SystemErrorCode.PARAM_VAL_INVALID, "DPoP Proof"));
        }

        // 签名校验
        String hashAlgorithm = verifyHeader(signedJWT);

        // 校验（typ、签名、jti、防重放、htm、htu 等）
        DPoPJWTPayload payload = verifyPayload(request, signedJWT);

        return EdgePrincipalContextHolder.get().flatMap(context -> {
            if (!ClientPubKeyMatcher.matches(context.getClientPublicKey(), signedJWT.getHeader().getJWK())) {
                throw new GatewayException(GatewayErrorCode.TOKEN_INVALID, "token");
            }

            boolean isAcdNotAuthorized = Stream
                .ofNullable(context.getApplicationScopes())
                .flatMap(Collection::stream)
                .map(ApplicationScope::getApplicationCode)
                .noneMatch(acd -> Objects.equals(acd, payload.getAcd()));

            if (isAcdNotAuthorized) {
                return Mono.error(new GatewayException(SystemErrorCode.UNAUTHORIZED, payload.getAcd()));
            }

            // 直接获取当前 Observation, 并把 requestId 作为一个"高基数标签"塞进去
            Observation observation = registry.getCurrentObservation();
            if (Objects.nonNull(observation)) {
                observation.highCardinalityKeyValue(KeyValue.of(Constants.REQUEST_ID, payload.getJti()));
            }

            // 构建鉴权上下文并继续过滤链
            return buildPrincipalContext(context, hashAlgorithm, payload).then(chain.filter(exchange));
        });
    }

    /**
     * 校验 JWT Header。
     * <p>
     * 包括 typ 类型、JWK 类型与签名正确性。
     * </p>
     *
     * @param signedJWT 已解析的 SignedJWT
     * @return payload 使用的哈希算法（ph_alg）
     */
    private String verifyHeader(SignedJWT signedJWT) {
        try {
            JWSHeader header = signedJWT.getHeader();

            // 校验 typ
            if (!Constants.CLIENT_PROOF_JWT_TYPE.equalsIgnoreCase(header.getType().toString())) {
                throw new GatewayException(SystemErrorCode.PARAM_VAL_INVALID, "DPoP Proof typ");
            }

            // 校验 JWK 类型
            JWK jwk = header.getJWK();
            // 客户端只生成 ES256（P-256）密钥，其他算法或曲线一律拒绝
            if (!(jwk instanceof ECKey ecKey)
                || !JWSAlgorithm.ES256.equals(header.getAlgorithm())
                || !Curve.P_256.equals(ecKey.getCurve())) {
                throw new GatewayException(SystemErrorCode.PARAM_VAL_INVALID, "DPoP Proof JWK");
            }

            // 校验签名
            JWSVerifier verifier = new ECDSAVerifier(ecKey.toECPublicKey());
            if (!signedJWT.verify(verifier)) {
                throw new GatewayException(SystemErrorCode.PARAM_VAL_INVALID, "DPoP Proof JWS");
            }

            // context参数：在当前的方法体内, 只是为了设置参数hash算法名称
            return header.getCustomParams().getOrDefault("ph_alg", "").toString();
        } catch (JOSEException e) {
            log.error("failed to verifyHeader", e);
            throw new GatewayException(SystemErrorCode.PARAM_VAL_INVALID, "DPoP Proof JWS");
        }
    }

    /**
     * 校验 JWT Payload。
     * <p>
     * 校验 iat、jti、htm、htu 及请求方法匹配性。
     * </p>
     *
     * @param request   当前请求
     * @param signedJWT 已解析的 SignedJWT
     * @return 解析后的 {@link DPoPJWTPayload}
     */
    private DPoPJWTPayload verifyPayload(ServerHttpRequest request, SignedJWT signedJWT) {
        try {
            // 校验时间戳
            JWTClaimsSet claims = signedJWT.getJWTClaimsSet();
            Date iat = claims.getIssueTime();
            Instant now = Instant.now();

            // iat 为空
            if (Objects.isNull(iat)) {
                throw new GatewayException(SystemErrorCode.PARAM_VAL_INVALID, "DPoP Proof iat");
            }

            // iat 过期 || 未来
            Instant timestamp = iat.toInstant();
            if (timestamp.isAfter(now.plusSeconds(30)) || timestamp.isBefore(now.minusSeconds(60))) {
                throw new GatewayException(SystemErrorCode.PARAM_VAL_INVALID, "DPoP Proof iat");
            }

            // 校验 jti
            String jti = claims.getJWTID();
            if (Objects.isNull(jti)) {
                throw new GatewayException(SystemErrorCode.PARAM_VAL_INVALID, "DPoP Proof jti");
            }

            // 校验 htm
            String htm = claims.getStringClaim("htm");
            if (Strings.isBlank(htm)) {
                throw new GatewayException(SystemErrorCode.PARAM_REQUIRED, "DPoP Proof htm");
            }

            // 校验请求方法是否匹配
            if (!htm.equalsIgnoreCase(request.getMethod().name())) {
                throw new GatewayException(SystemErrorCode.PARAM_VAL_INVALID, "DPoP Proof htm");
            }

            // 校验 htu
            String htu = claims.getStringClaim("htu");
            if (Strings.isBlank(htu)) {
                throw new GatewayException(SystemErrorCode.PARAM_REQUIRED, "DPoP Proof htu");
            }

            if (!htu.equals(request.getPath().toString())) {
                throw new BusinessException(SystemErrorCode.PARAM_VAL_INVALID, "DPoP Proof htu");
            }

            // 构建 DPoP JWT payload
            DPoPJWTPayload payload = new DPoPJWTPayload();
            payload.setHtu(htu);
            payload.setHtm(htm);
            payload.setJti(jti);
            payload.setIat(iat.getTime());
            payload.setAcd(claims.getStringClaim("acd"));
            payload.setPha(claims.getStringClaim("pha"));
            return payload;
        } catch (ParseException e) {
            log.error("failed to verifyPayload", e);
            throw new GatewayException(SystemErrorCode.PARAM_VAL_INVALID, "DPoP Proof");
        }
    }

    /**
     * 构建并填充鉴权上下文。
     *
     * @param context       当前请求的鉴权上下文
     * @param hashAlgorithm 哈希算法名称
     * @param payload       DPoP Proof Payload
     */
    private Mono<Void> buildPrincipalContext(EdgePrincipalContext context, String hashAlgorithm, DPoPJWTPayload payload) {
        List<ApplicationScope> scopes = context.getApplicationScopes();
        if (Collections.isEmpty(scopes)) {
            return Mono.error(new GatewayException(SystemErrorCode.UNAUTHORIZED, "applicationScopes"));
        }

        ApplicationScope scope = scopes.stream().filter(s ->
            Objects.equals(s.getApplicationCode(), payload.getAcd())
        ).findFirst().orElse(null);

        if (Objects.isNull(scope)) {
            return Mono.error(new GatewayException(SystemErrorCode.UNAUTHORIZED, payload.getAcd()));
        }
        if (scope.getApplicationId() == null || scope.getApplicationId() <= 0L) {
            return Mono.error(new GatewayException(SystemErrorCode.UNAUTHORIZED, "applicationId"));
        }
        if (scope.getApplicationOrganId() == null || scope.getApplicationOrganId() <= 0L) {
            return Mono.error(new GatewayException(SystemErrorCode.UNAUTHORIZED, "applicationOrganId"));
        }

        // 通过 micrometer 获取 traceId
        String traceId = Optional.ofNullable(tracer.currentSpan())
            .map(Span::context).map(TraceContext::traceId)
            .orElseGet(() ->
                UUID.randomUUID().toString().replace("-", "")
            );

        context.setTraceId(traceId);
        context.setHashAlgorithm(hashAlgorithm);
        context.setRequestId(payload.getJti());
        context.setRequestTime(Moments.formatEpochMillis(payload.getIat()));
        context.setParamHashStr(payload.getPha());
        context.setApplicationCode(payload.getAcd());
        // 通过请求所属应用编码换算 应用标识+应用所属应用标识
        context.setApplicationId(scope.getApplicationId());
        context.setApplicationOrganId(scope.getApplicationOrganId());
        return Mono.empty();
    }

    /**
     * 定义过滤器执行顺序。
     *
     * @return 执行优先级
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 400;
    }
}
