package com.asset.module.system.service;

import com.asset.common.cache.CacheStore;
import com.asset.common.exception.BusinessException;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.module.system.entity.AccountCapability;
import com.asset.module.system.mapper.AccountCapabilityMapper;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 账号类型能力标签：读取（带缓存）+ 后台增删改。
 *
 * <p>能力标签是纯展示配置，匿名接口每次注册/进资料页都要读，所以缓存 5 分钟；
 * 后台写后立即清缓存，运营改完马上生效。缓存走统一 {@link CacheStore}（内存/Redis 由配置决定），
 * 不用进程内裸 Map。
 */
@Service
public class AccountCapabilityService {

    private static final String CACHE_KEY = "account:capabilities";
    private static final Duration CACHE_TTL = Duration.ofMinutes(5);
    private static final TypeReference<Map<String, List<String>>> MAP_TYPE = new TypeReference<>() {};

    private final AccountCapabilityMapper mapper;
    private final CacheStore cache;
    private final ObjectMapper json;
    private final AdminOperationLogger operationLogger;

    public AccountCapabilityService(AccountCapabilityMapper mapper, CacheStore cache,
                                    ObjectMapper json, AdminOperationLogger operationLogger) {
        this.mapper = mapper;
        this.cache = cache;
        this.json = json;
        this.operationLogger = operationLogger;
    }

    /** 按账号类型取启用的能力标签（有序），供匿名展示接口用 */
    public List<String> capabilitiesOf(String accountCode) {
        return all().getOrDefault(accountCode, List.of());
    }

    /** 全部配置：{PERSONAL=[...], ENTERPRISE=[...]}，带缓存 */
    public Map<String, List<String>> all() {
        String cached = cache.get(CACHE_KEY).orElse(null);
        if (cached != null) {
            try { return json.readValue(cached, MAP_TYPE); } catch (Exception ignored) { /* 缓存坏了就回源 */ }
        }
        Map<String, List<String>> result = mapper.selectList(Wrappers.<AccountCapability>lambdaQuery()
                        .eq(AccountCapability::getEnabled, 1)
                        .orderByAsc(AccountCapability::getAccountCode)
                        .orderByAsc(AccountCapability::getSortNo))
                .stream()
                .collect(Collectors.groupingBy(
                        AccountCapability::getAccountCode,
                        LinkedHashMap::new,
                        Collectors.mapping(AccountCapability::getLabel, Collectors.toList())));
        try { cache.set(CACHE_KEY, json.writeValueAsString(result), CACHE_TTL); } catch (Exception ignored) {}
        return result;
    }

    /** 后台列表：含停用项，按类型+顺序 */
    public List<AccountCapability> listForAdmin() {
        return mapper.selectList(Wrappers.<AccountCapability>lambdaQuery()
                .orderByAsc(AccountCapability::getAccountCode)
                .orderByAsc(AccountCapability::getSortNo)
                .orderByAsc(AccountCapability::getId))
                .stream()
                .sorted(Comparator.comparing(AccountCapability::getAccountCode,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(AccountCapability::getSortNo, Comparator.nullsLast(Comparator.naturalOrder())))
                .collect(Collectors.toList());
    }

    /** 新增标签：同类型下重名拒绝 */
    @Transactional
    public AccountCapability create(String accountCode, String label, Integer sortNo) {
        String code = normalizeCode(accountCode);
        String text = normalizeLabel(label);
        Long dup = mapper.selectCount(Wrappers.<AccountCapability>lambdaQuery()
                .eq(AccountCapability::getAccountCode, code)
                .eq(AccountCapability::getLabel, text));
        if (dup != null && dup > 0) throw BusinessException.badRequest("该账号类型下已有同名能力标签");
        AccountCapability row = new AccountCapability();
        row.setAccountCode(code);
        row.setLabel(text);
        row.setSortNo(sortNo == null ? 99 : sortNo);
        row.setEnabled(1);
        mapper.insert(row);
        clearCache();
        audit("CREATE", "新增能力标签", null, code + " / " + text);
        return row;
    }

    /** 修改标签：名称、顺序、启用状态 */
    @Transactional
    public void update(Long id, String label, Integer sortNo, Integer enabled) {
        AccountCapability row = mapper.selectById(id);
        if (row == null) throw BusinessException.badRequest("标签不存在");
        if (label != null && !label.trim().isEmpty()) {
            String text = label.trim();
            Long dup = mapper.selectCount(Wrappers.<AccountCapability>lambdaQuery()
                    .eq(AccountCapability::getAccountCode, row.getAccountCode())
                    .eq(AccountCapability::getLabel, text)
                    .ne(AccountCapability::getId, id));
            if (dup != null && dup > 0) throw BusinessException.badRequest("该账号类型下已有同名能力标签");
            row.setLabel(text);
        }
        if (sortNo != null) row.setSortNo(sortNo);
        if (enabled != null) row.setEnabled(enabled == 0 ? 0 : 1);
        mapper.updateById(row);
        clearCache();
        audit("UPDATE", "修改能力标签", null, row.getAccountCode() + " / " + row.getLabel());
    }

    /** 删除标签 */
    @Transactional
    public void delete(Long id) {
        if (mapper.selectById(id) == null) throw BusinessException.badRequest("标签不存在");
        mapper.deleteById(id);
        clearCache();
        audit("DELETE", "删除能力标签", null, String.valueOf(id));
    }

    /** 后台写操作留审计（不改变业务结果，日志失败不影响配置生效） */
    private void audit(String action, String label, String before, String after) {
        try {
            AdminPrincipal actor = AuthContext.get();
            if (actor != null) {
                operationLogger.log(actor, "系统", "ACCOUNT_CAPABILITY", "系统", label,
                        action + "账号类型能力标签", "后台配置", before, after);
            }
        } catch (Exception ignored) { /* 审计失败不阻断配置变更 */ }
    }

    /** 写操作后清缓存，前端下次读即刻生效 */
    private void clearCache() {
        try { cache.delete(CACHE_KEY); } catch (Exception ignored) {}
    }

    private static String normalizeCode(String code) {
        String c = code == null ? "" : code.trim().toUpperCase();
        if (!"PERSONAL".equals(c) && !"ENTERPRISE".equals(c)) {
            throw BusinessException.badRequest("账号类型只能是 PERSONAL 或 ENTERPRISE");
        }
        return c;
    }

    private static String normalizeLabel(String label) {
        String text = label == null ? "" : label.trim();
        if (text.isEmpty()) throw BusinessException.badRequest("能力标签不能为空");
        if (text.length() > 16) throw BusinessException.badRequest("能力标签最多 16 个字符");
        return text;
    }
}
