package com.asset.security;

import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 管理员数据范围（{@code sys_user.scope_regions}）在查询端的落地。
 *
 * <p><b>为什么必须在服务端做</b>：前端只把它用于"顶栏显示范围文案"，
 * 真实接口不传这个参数——只要有人直接调接口，就能看到全国数据。授权范围属于鉴权，
 * 不能靠界面过滤。
 *
 * <p>三条口径：
 * <ol>
 *   <li><b>SYSTEM / SUPER 不受限</b>：它们本来就管全平台；</li>
 *   <li><b>未配置 = 不限</b>：`scope_regions` 为 NULL 或空数组表示"按默认业务范围"，不是"什么都看不到"；</li>
 *   <li><b>只按 {@code asset.region} 过滤</b>：当前库用城市枚举（HANGZHOU / SHANGHAI…）。
 *       接入真实行政区划后改成 `city_code` 前缀匹配即可，调用方只依赖 {@link #existsFor(String)}，
 *       不需要逐个改。</li>
 * </ol>
 *
 * <p>区域值直接拼进 SQL（无法用占位符表示 IN 列表），因此**必须白名单校验**：
 * 只允许 `[A-Z0-9_]{2,32}`，非法值直接丢弃并按不限处理。
 */
@Service
public class DataScopeService {

    private static final Logger log = LoggerFactory.getLogger(DataScopeService.class);
    private static final java.util.regex.Pattern SAFE = java.util.regex.Pattern.compile("[A-Z0-9_]{2,32}");

    private final SysUserMapper userMapper;
    private final ObjectMapper json = new ObjectMapper();

    public DataScopeService(SysUserMapper userMapper) {
        this.userMapper = userMapper;
    }

    /** 当前请求的数据范围 */
    public RegionScope current() {
        AdminPrincipal principal = AuthContext.get();
        if (principal == null || principal.accountId() == null) return RegionScope.ALL;
        if (principal.isSystem() || principal.isSuper()) return RegionScope.ALL;

        SysUser user = userMapper.selectById(principal.accountId());
        if (user == null) return RegionScope.ALL;
        List<String> regions = parse(user.getScopeRegions());
        if (regions.isEmpty()) return RegionScope.ALL;
        return new RegionScope(regions);
    }

    private List<String> parse(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try {
            List<String> list = json.readValue(raw, new TypeReference<List<String>>() { });
            List<String> safe = list.stream()
                    .filter(v -> v != null && SAFE.matcher(v).matches())
                    .distinct()
                    .toList();
            if (safe.size() != list.size()) {
                log.warn("scope_regions 含非法区域值，已丢弃：{}", raw);
            }
            return safe;
        } catch (Exception e) {
            log.warn("scope_regions 解析失败，按不限处理：{}", raw);
            return List.of();
        }
    }

    /**
     * 解析后的范围。
     *
     * @param regions 生效区域；空列表表示不限
     */
    public record RegionScope(List<String> regions) {

        public static final RegionScope ALL = new RegionScope(List.of());

        public boolean restricted() {
            return !regions.isEmpty();
        }

        /**
         * 生成可直接拼进 WHERE 的 EXISTS 条件（限定资产区域）。
         *
         * @param assetIdColumn 外部查询里指向 {@code asset.id} 的列，例如 {@code l.asset_id}
         * @return 不受限时返回 {@code null}，调用方据此跳过拼接
         */
        public String existsFor(String assetIdColumn) {
            if (!restricted()) return null;
            String in = regions.stream().map(r -> "'" + r + "'").collect(Collectors.joining(","));
            return "EXISTS (SELECT 1 FROM asset sa WHERE sa.id = " + assetIdColumn
                    + " AND sa.deleted = 0 AND sa.region IN (" + in + "))";
        }

        /** 区域集合（用于内存过滤已查出的记录，如回收站裸 SQL） */
        public boolean contains(String region) {
            return !restricted() || (region != null && regions.contains(region));
        }
    }
}
