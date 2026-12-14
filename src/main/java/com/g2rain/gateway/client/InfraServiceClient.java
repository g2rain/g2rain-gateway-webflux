package com.g2rain.gateway.client;


import com.g2rain.common.model.Result;
import com.g2rain.gateway.model.cache.I18nMessageVo;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * Infra 服务响应式 HTTP Service 客户端。
 *
 * <p>路径写全、类型级不加前缀；返回 {@code Mono<Result<…>>}，由调用方拆 {@code data} 与错误映射。</p>
 *
 * @author alpha
 * @since 2025/12/30
 */
public interface InfraServiceClient {

    @GetExchange("/i18n_message/list")
    Mono<Result<List<I18nMessageVo>>> errorMessages(@RequestParam("messageUsageCode") String messageUsageCode);
}
