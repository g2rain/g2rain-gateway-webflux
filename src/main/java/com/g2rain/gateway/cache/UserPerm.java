package com.g2rain.gateway.cache;


import com.g2rain.common.exception.ExceptionConverter;
import com.g2rain.common.model.Result;
import com.g2rain.common.syncer.AbstractMessageStorage;
import com.g2rain.common.utils.Collections;
import com.g2rain.gateway.client.BasisServiceClient;
import com.g2rain.gateway.enums.SyncerEnum;
import com.g2rain.gateway.model.cache.BaseAuthority;
import com.g2rain.gateway.model.route.BaseAuthorityApiVo;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.AllArgsConstructor;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 用户接口权限缓存（WebFlux）：命中走内存；未命中走 Basis 拉全量接口权限并回填，同一加载键并发合并为单次 RPC。
 *
 * @author alpha
 * @since 2026/5/5
 */
@Slf4j
@Service
@AllArgsConstructor
public class UserPerm extends AbstractMessageStorage<Long, Long, Long> {
    private final BasisServiceClient basisServiceClient;

    /**
     * 用户的接口能力缓存
     * 外层 Key 是机构标识（便于按机构整棵失效）
     * 第二层 Key 是用户标识
     * 第三层 Key 是应用标识（与远端 {@code getApiPermissions(userId, applicationId)} 一致，避免同一用户多应用互相覆盖）
     * 最内层 Key 是接口标识
     */
    private static final Cache<Long, Map<Long, Map<Long, Map<Long, BaseAuthority>>>> USER_API_PERMISSIONS = Caffeine
        .newBuilder()
        .maximumSize(100_000)
        .expireAfterAccess(6, TimeUnit.HOURS)
        .build();

    /**
     * 同一 (机构, 用户, 应用) 在缓存未命中时，合并为单个 Basis RPC 与单个回填 Mono，避免并发风暴。
     */
    private final ConcurrentHashMap<LoadKey, Mono<Map<Long, BaseAuthority>>> inFlightLoads = new ConcurrentHashMap<>();

    @Override
    protected @NonNull String dataSource() {
        return SyncerEnum.USER_PERM.name();
    }

    @Override
    protected @NonNull Class<Long> getValueType() {
        return Long.class;
    }

    @Override
    protected @NonNull Long getKey(@NonNull Long value) {
        return value;
    }

    @Override
    protected void create(@NonNull Long key, Long value) {
        delete(key);
    }

    @Override
    protected void delete(@NonNull Long key) {
        USER_API_PERMISSIONS.invalidate(key);
    }

    @Override
    protected void update(@NonNull Long key, Long value) {
        delete(key);
    }

    @Override
    protected Long get(@NonNull Long key) {
        return key;
    }

    /**
     * 读取用户对某接口的权限（响应式）。
     *
     * <p>已加载过该用户在该应用下的权限表时，仅从内存取，不发起 RPC。</p>
     * <p>尚未加载时：对 {@code (organId, userId, appId)} 使用进程内 single-flight——多个并发请求共享同一次
     * {@link BasisServiceClient#getApiPermissions} 与一次缓存回填；完成后从 in-flight 表移除，便于后续失效再拉。</p>
     *
     * @param organId 机构 id
     * @param userId  用户 id（缓存维度）
     * @param roleIds 角色 id 集合；非空时回源优先按角色查询
     * @param appId   应用 id
     * @param apiId   接口（路由）id
     * @return 有权限记录时发出该项；无记录或参数非法时 {@link Mono#empty()}
     */
    public Mono<BaseAuthority> getApiPermission(Long organId, Long userId, List<Long> roleIds, Long appId, Long apiId) {
        if (Objects.isNull(organId) || Objects.isNull(userId) || Objects.isNull(appId) || Objects.isNull(apiId)) {
            return Mono.empty();
        }

        return Mono.defer(() -> {
            Map<Long, BaseAuthority> snapshot = getCachedSnapshot(organId, userId, appId);
            if (Objects.nonNull(snapshot)) {
                return Mono.justOrEmpty(snapshot.get(apiId));
            }

            LoadKey loadKey = new LoadKey(organId, userId, appId);
            Mono<Map<Long, BaseAuthority>> shared = inFlightLoads.computeIfAbsent(loadKey, k ->
                buildSharedLoadMono(organId, userId, roleIds, appId, k)
            );
            return shared.flatMap(m -> Mono.justOrEmpty(m.get(apiId)));
        });
    }

    /**
     * 构造「单次 RPC + 单次写缓存」的共享 Mono，并对多订阅者去重上游（{@link Mono#cache()}）。
     */
    private Mono<Map<Long, BaseAuthority>> buildSharedLoadMono(Long organId, Long userId, List<Long> roleIds,
                                                              Long appId, LoadKey loadKey) {
        Mono<List<BaseAuthorityApiVo>> rowsMono;
        if (Objects.isNull(appId) || (Collections.isEmpty(roleIds) && Objects.isNull(userId))) {
            rowsMono = Mono.just(List.of());
        } else {
            rowsMono = basisServiceClient.getApiPermissions(userId, roleIds, appId)
                .map(Result::getData)
                .map(rows -> Objects.requireNonNullElse(rows, List.<BaseAuthorityApiVo>of()))
                .onErrorMap(ExceptionConverter::findBusinessExceptionOrDefault)
                .defaultIfEmpty(List.of());
        }

        return rowsMono
            .map(UserPerm::buildAuthorityMap)
            .doOnNext(loaded -> mergeAppPermissions(organId, userId, appId, loaded))
            .cache()
            .doFinally(_ -> inFlightLoads.remove(loadKey));
    }

    private static Map<Long, BaseAuthority> buildAuthorityMap(List<BaseAuthorityApiVo> rows) {
        Map<Long, BaseAuthority> loaded = new ConcurrentHashMap<>();
        if (Collections.isEmpty(rows)) {
            return loaded;
        }

        for (BaseAuthorityApiVo vo : rows) {
            if (Objects.isNull(vo) || Objects.isNull(vo.getId())) {
                continue;
            }

            loaded.put(vo.getId(), toBaseAuthority(vo));
        }

        return loaded;
    }

    /**
     * 与原先同步实现一致：在机构维度上 compute 合并，避免覆盖其他用户数据。
     */
    private static void mergeAppPermissions(Long organId, Long userId, Long appId, Map<Long, BaseAuthority> loaded) {
        USER_API_PERMISSIONS.asMap().compute(organId, (_, o) ->
            Objects.requireNonNullElseGet(o, ConcurrentHashMap::new)
        ).computeIfAbsent(userId, _ -> new ConcurrentHashMap<>()).put(appId, loaded);
    }

    /**
     * @return 已缓存的该用户在该应用下的权限表（可能为空 Map）；{@code null} 表示尚未加载过，需要请求远端。
     */
    @SuppressWarnings("ConstantConditions")
    private static Map<Long, BaseAuthority> getCachedSnapshot(Long organId, Long userId, Long appId) {
        var userPerms = USER_API_PERMISSIONS.getIfPresent(organId);
        if (Objects.isNull(userPerms)) {
            return null;
        }

        var appPerms = userPerms.get(userId);
        if (Objects.isNull(appPerms)) {
            return null;
        }

        return appPerms.get(appId);
    }

    private static BaseAuthority toBaseAuthority(BaseAuthorityApiVo vo) {
        BaseAuthority result = new BaseAuthority();
        result.setId(vo.getId());
        result.setStatus(vo.getStatus());
        return result;
    }

    private record LoadKey(Long organId, Long userId, Long appId) {

    }
}
