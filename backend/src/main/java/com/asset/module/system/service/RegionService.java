package com.asset.module.system.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 行政区划（省 / 市州 / 区县，GB/T 2260 六位码）。
 *
 * <p>口径：
 * <ul>
 *   <li>只返回 {@code enabled = 1}；撤并的区划靠 {@code merged_to} 指向新码，**不物理删除**，
 *       否则历史资产上的旧代码就查不到名字了；</li>
 *   <li>排序按 {@code level, sort_no, code}，与国标表的推荐顺序一致；</li>
 *   <li>一次把整棵树发出去（全量约 3400 条、180KB）——
 *       比级联选择器每展开一级打一次请求快得多，也避免"点到第三级才发现数据缺一级"。</li>
 * </ul>
 *
 * <p><b>数据来源</b>：库里的国标区划表，由 RegionImportService 整批导入。
 * 正式环境必须按 docs/06 §8.10 R4 导入国标全量（约 3400 条），接口与前端代码不需要改。
 */
@Service
public class RegionService {

    private final JdbcTemplate jdbc;

    public RegionService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 整棵树（省级为根，children 逐级挂载） */
    public List<Map<String, Object>> tree() {
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT code, parent_code, level, name, pinyin FROM sys_region"
                        + " WHERE enabled = 1 ORDER BY level, sort_no, code",
                (rs, i) -> {
                    Map<String, Object> node = new LinkedHashMap<>();
                    node.put("code", rs.getString("code"));
                    node.put("name", rs.getString("name"));
                    String parent = rs.getString("parent_code");
                    if (parent != null && !parent.isBlank()) node.put("parentCode", parent);
                    node.put("level", rs.getInt("level"));
                    String pinyin = rs.getString("pinyin");
                    if (pinyin != null && !pinyin.isBlank()) node.put("pinyin", pinyin);
                    return node;
                });

        Map<String, Map<String, Object>> index = new LinkedHashMap<>();
        rows.forEach(n -> index.put((String) n.get("code"), n));

        List<Map<String, Object>> roots = new ArrayList<>();
        for (Map<String, Object> node : rows) {
            String parent = (String) node.get("parentCode");
            if (parent == null) {
                roots.add(node);
                continue;
            }
            Map<String, Object> p = index.get(parent);
            if (p == null) {
                // 父级被停用/缺失：挂到根上，避免整块区划在页面上凭空消失
                roots.add(node);
                continue;
            }
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> children =
                    (List<Map<String, Object>>) p.computeIfAbsent("children", k -> new ArrayList<>());
            children.add(node);
        }
        return roots;
    }

    /**
     * 撤并别名：旧码 → 新码 + 新名称。
     *
     * <p>撤并的区划是 {@code enabled = 0}，不会出现在 tree 里；但历史资产上存的还是旧码，
     * 前端 {@code findRegion(旧码)} 必须能跟到新节点，否则卡片上的地区会变成空白。
     */
    public List<Map<String, Object>> aliases() {
        return jdbc.query(
                "SELECT r.code, r.merged_to, t.name FROM sys_region r"
                        + " LEFT JOIN sys_region t ON t.code = r.merged_to"
                        + " WHERE r.merged_to IS NOT NULL",
                (rs, i) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("code", rs.getString("code"));
                    row.put("mergedTo", rs.getString("merged_to"));
                    String name = rs.getString("name");
                    if (name != null) row.put("name", name);
                    return row;
                });
    }

    /** 按上级取下一级（parentCode 为空返回省级） */
    public List<Map<String, Object>> children(String parentCode) {
        if (parentCode == null || parentCode.isBlank()) {
            return jdbc.query("SELECT code, name, level, pinyin FROM sys_region"
                            + " WHERE enabled = 1 AND parent_code IS NULL ORDER BY sort_no, code",
                    (rs, i) -> node(rs.getString("code"), rs.getString("name"),
                            null, rs.getInt("level"), rs.getString("pinyin")));
        }
        Map<String, Object> parent = jdbc.query(
                "SELECT name, level FROM sys_region WHERE code = ?",
                rs -> rs.next() ? node(parentCode, rs.getString("name"), null,
                        rs.getInt("level"), null) : null, parentCode);
        if (parent == null) return List.of();
        return jdbc.query("SELECT code, name, level, pinyin FROM sys_region"
                        + " WHERE enabled = 1 AND parent_code = ? ORDER BY sort_no, code",
                (rs, i) -> node(rs.getString("code"), rs.getString("name"),
                        parentCode, rs.getInt("level"), rs.getString("pinyin")), parentCode);
    }

    /** 关键词搜索：中文名包含 或 拼音前缀（限 50 条，避免下拉框被拉爆） */
    public List<Map<String, Object>> search(String keyword) {
        if (keyword == null || keyword.isBlank()) return List.of();
        String kw = keyword.trim();
        return jdbc.query("SELECT code, parent_code, level, name, pinyin FROM sys_region"
                        + " WHERE enabled = 1 AND (name LIKE ? OR pinyin LIKE ?)"
                        + " ORDER BY level, sort_no, code LIMIT 50",
                (rs, i) -> node(rs.getString("code"), rs.getString("name"),
                        rs.getString("parent_code"), rs.getInt("level"), rs.getString("pinyin")),
                "%" + kw + "%", kw.toUpperCase() + "%");
    }

    private static Map<String, Object> node(String code, String name, String parentCode,
                                            int level, String pinyin) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("code", code);
        node.put("name", name);
        if (parentCode != null && !parentCode.isBlank()) node.put("parentCode", parentCode);
        node.put("level", level);
        if (pinyin != null && !pinyin.isBlank()) node.put("pinyin", pinyin);
        return node;
    }
}
