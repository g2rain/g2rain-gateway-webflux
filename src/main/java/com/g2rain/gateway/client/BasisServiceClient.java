package com.g2rain.gateway.client;


import com.g2rain.common.model.Result;
import com.g2rain.gateway.model.auth.StaticAccessTokenResolve;
import com.g2rain.gateway.model.cache.AppIdName;
import com.g2rain.gateway.model.cache.OrganIdName;
import com.g2rain.gateway.model.route.BaseAuthorityApiVo;
import com.g2rain.gateway.model.route.RouteDefinitionVo;
import com.g2rain.gateway.model.route.ServiceRegistryVo;
import com.g2rain.gateway.model.route.SessionApiPermissionVo;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.PostExchange;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Basis 服务响应式 HTTP Service 客户端。
 *
 * <p>路径写全、类型级不加前缀；返回 {@code Mono<Result<…>>}，由调用方拆 {@code data} 与错误映射。</p>
 *
 * @author alpha
 * @since 2025/12/30
 */
public interface BasisServiceClient {

    @PostExchange("/organ/id_name_map")
    Mono<Result<List<OrganIdName>>> organIdNameMap(@RequestBody Map<String, Set<Long>> body);

    @PostExchange("/application/id_name_map")
    Mono<Result<List<AppIdName>>> appIdNameMap(@RequestBody Map<String, Set<Long>> body);

    @GetExchange("/resource_api/route_definitions")
    Mono<Result<List<RouteDefinitionVo>>> selectRouteDefinitions();

    @GetExchange("/authority/apis")
    Mono<Result<List<BaseAuthorityApiVo>>> getApiPermissions(
        @RequestParam(value = "userId", required = false) Long userId,
        @RequestParam(value = "roleIds", required = false) List<Long> roleIds,
        @RequestParam("applicationId") Long applicationId);

    @GetExchange("/authority/passport_api_permissions")
    Mono<Result<List<Long>>> getPassportApiPermissions();

    @GetExchange("/authority/session_api_permissions")
    Mono<Result<SessionApiPermissionVo>> getSessionApiPermissions(@RequestParam("sessionType") String sessionType, @RequestParam("organId") Long organId);

    @GetExchange("/login_token/static_access_token_context")
    Mono<Result<StaticAccessTokenResolve>> fetchStaticTokenResolve(@RequestParam("apiKey") String apiKey);

    @GetExchange("/service_registry/list")
    Mono<Result<List<ServiceRegistryVo>>> getServiceRegistry();
}
