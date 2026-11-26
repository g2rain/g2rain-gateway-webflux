package com.g2rain.gateway.filters;


import com.g2rain.common.enums.SessionType;
import com.g2rain.common.exception.SystemErrorCode;
import com.g2rain.common.utils.Strings;
import com.g2rain.gateway.cache.AnonymousPerm;
import com.g2rain.gateway.cache.DefaultPerm;
import com.g2rain.gateway.cache.MemberPerm;
import com.g2rain.gateway.cache.UserPerm;
import com.g2rain.gateway.config.MemberPermissionProperties;
import com.g2rain.gateway.enums.GatewayErrorCode;
import com.g2rain.gateway.exception.GatewayException;
import com.g2rain.gateway.model.context.EdgePrincipalContext;
import com.g2rain.gateway.model.context.EdgePrincipalContextHolder;
import com.g2rain.gateway.utils.Constants;
import com.g2rain.gateway.whitelist.WhiteListResolver;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.Objects;

/**
 * 接口权限校验：基于已匹配的 {@link Route#getId()}（与 {@link ServerWebExchangeUtils#GATEWAY_ROUTE_ATTR} 一致）
 * 做 Passport / MEMBER / User 鉴权
 *
 * @author alpha
 * @since 2026/05/07
 */
@Slf4j
@Component
@AllArgsConstructor
public class ApiPermissionFilter implements GlobalFilter, Ordered {

    private final DefaultPerm defaultPerm;

    private final UserPerm userPerm;

    private final MemberPerm memberPerm;

    private final AnonymousPerm anonymousPerm;

    private final MemberPermissionProperties memberPermissionProperties;

    private final WhiteListResolver whiteListResolver;

    @Override
    public @NonNull Mono<@NonNull Void> filter(@NonNull ServerWebExchange exchange, @NonNull GatewayFilterChain chain) {
        String filterName = this.getClass().getSimpleName();
        if (whiteListResolver.shouldExclude(filterName, exchange)) {
            return chain.filter(exchange);
        }

        return EdgePrincipalContextHolder.get().flatMap(context ->
            authorize(exchange, chain, context)
        );
    }

    @SuppressWarnings("ConstantConditions")
    private Mono<Void> authorize(ServerWebExchange exchange, GatewayFilterChain chain, EdgePrincipalContext context) {
        Route gatewayRoute = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        String routeId = gatewayRoute != null ? gatewayRoute.getId() : null;
        Long applicationId = context.getApplicationId();
        Long apiId = null;
        if (Strings.isNotBlank(routeId)) {
            try {
                apiId = Long.valueOf(routeId);
            } catch (Exception _) {

            }
        }

        if (Objects.isNull(apiId)) {
            return Mono.error(new GatewayException(SystemErrorCode.UNAUTHORIZED, applicationId));
        }

        if (SessionType.isPassport(context.getSessionType())) {
            return defaultPerm.hasApiPermission(apiId).flatMap(ok -> {
                if (ok) {
                    return chain.filter(exchange);
                }

                return Mono.error(new GatewayException(SystemErrorCode.UNAUTHORIZED, applicationId));
            });
        }

        if (SessionType.isMember(context.getSessionType())) {
            return authorizeMember(exchange, chain, context, apiId, applicationId);
        }

        if (SessionType.isAnonymous(context.getSessionType())) {
            return authorizeAnonymous(exchange, chain, context, apiId, applicationId);
        }

        return userPerm.getApiPermission(context.getOrganId(), context.getUserId(), context.getRoleIds(),
                applicationId, apiId)
            .switchIfEmpty(Mono.error(new GatewayException(SystemErrorCode.UNAUTHORIZED, applicationId)))
            .flatMap(userApiPermission -> {
                if (Strings.equals(Constants.AUTHORIZATION_ACTIVATED, userApiPermission.getStatus())) {
                    return chain.filter(exchange);
                }

                return Mono.error(new GatewayException(GatewayErrorCode.SUBSCRIPTION_EXPIRED));
            });
    }

    private Mono<Void> authorizeMember(ServerWebExchange exchange, GatewayFilterChain chain,
                                       EdgePrincipalContext context, Long apiId, Long applicationId) {
        if (!isValidMemberPrincipal(context)) {
            return Mono.error(new GatewayException(SystemErrorCode.UNAUTHENTICATED, "MEMBER"));
        }

        Long organId = context.getOrganId();
        if (memberPermissionProperties.isShadow()) {
            return defaultPerm.hasApiPermission(apiId).flatMap(defaultOk ->
                memberPerm.hasApiPermission(organId, apiId)
                    .onErrorResume(err -> {
                        log.warn("MEMBER shadow MemberPerm load failed organId={} apiId={}", organId, apiId, err);
                        return Mono.just(Boolean.FALSE);
                    })
                    .flatMap(memberOk -> {
                        if (!Objects.equals(defaultOk, memberOk)) {
                            log.warn("MEMBER permission shadow mismatch organId={} apiId={} defaultPerm={} memberPerm={}",
                                organId, apiId, defaultOk, memberOk);
                        }
                        if (defaultOk) {
                            return chain.filter(exchange);
                        }
                        return Mono.error(new GatewayException(SystemErrorCode.UNAUTHORIZED, applicationId));
                    })
            );
        }

        return memberPerm.hasApiPermission(organId, apiId)
            .onErrorMap(err -> {
                if (err instanceof GatewayException) {
                    return err;
                }
                return new GatewayException(GatewayErrorCode.MEMBER_PERM_UNAVAILABLE);
            })
            .flatMap(ok -> {
                if (ok) {
                    return chain.filter(exchange);
                }
                return Mono.error(new GatewayException(SystemErrorCode.UNAUTHORIZED, applicationId));
            });
    }

    /**
     * ANONYMOUS：接入码仍启用且机构已开通该接口才放行；不走员工角色链。
     */
    private Mono<Void> authorizeAnonymous(ServerWebExchange exchange, GatewayFilterChain chain,
                                          EdgePrincipalContext context, Long apiId, Long applicationId) {
        return anonymousPerm.hasApiPermission(context.getOrganId(), context.getEntryId(), apiId)
            .onErrorMap(err -> err instanceof GatewayException
                ? err
                : new GatewayException(GatewayErrorCode.ANONYMOUS_PERM_UNAVAILABLE))
            .flatMap(ok -> {
                if (ok) {
                    return chain.filter(exchange);
                }
                return Mono.error(new GatewayException(SystemErrorCode.UNAUTHORIZED, applicationId));
            });
    }

    private static boolean isValidMemberPrincipal(EdgePrincipalContext context) {
        Long organId = context.getOrganId();
        Long memberId = context.getMemberId();
        return Objects.nonNull(organId) && organId > 0
            && Objects.nonNull(memberId) && memberId > 0
            && Objects.isNull(context.getUserId())
            && Objects.isNull(context.getPassportId());
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 500;
    }
}
