package com.asset.module.system.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.admin.service.AdminOperationLogger;
import com.asset.security.AdminPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 国标行政区划（GB/T 2260）全量导入。
 *
 * <p>为什么要有这个接口：国标区划数据由运维整批导入，避免逐条手改 SQL；
 * 导入后级联选择器才能覆盖全部区县。
 *
 * <p>四条硬约束：
 * <ol>
 *   <li><b>先全量校验、再一次性写入</b>：任何一行格式错就整批 400 并回滚，
 *       绝不允许「导了一半」把区划树弄成半残；</li>
 *   <li><b>父级与撤并目标必须存在</b>（本次文件 ∪ 库中已有），否则树会断、撤并会指空；</li>
 *   <li><b>撤并不物理删除</b>：REPLACE 模式只把没出现在新表里的旧码置 {@code enabled=0}，
 *       历史资产上的旧代码仍能查到记录；</li>
 *   <li><b>只认 UTF-8 / GBK</b>：办公软件导出的 CSV 常是 GBK，按 UTF-8 硬解会全是乱码。</li>
 * </ol>
 */
@Service
public class RegionImportService {

    /** 国标全量约 3400 行，留一倍余量 */
    private static final int MAX_ROWS = 8_000;

    private static final List<String> COLUMNS = List.of(
            "code", "parent_code", "level", "name", "short_name", "pinyin",
            "sort_no", "enabled", "merged_to");

    private final JdbcTemplate jdbc;
    private final AdminOperationLogger operationLogger;

    public RegionImportService(JdbcTemplate jdbc, AdminOperationLogger operationLogger) {
        this.jdbc = jdbc;
        this.operationLogger = operationLogger;
    }

    /** 导入结果（给运维看，也是接口响应体） */
    public record ImportResult(long total, long inserted, long updated, long disabled,
                               long provinces, long cities, long districts, String mode) {
        public Map<String, Object> toMap() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("total", total);
            data.put("inserted", inserted);
            data.put("updated", updated);
            data.put("disabled", disabled);
            data.put("provinces", provinces);
            data.put("cities", cities);
            data.put("districts", districts);
            data.put("mode", mode);
            return data;
        }
    }

    private record Row(String code, String parentCode, int level, String name,
                       String shortName, String pinyin, int sortNo, int enabled,
                       String mergedTo, int line) {
    }

    /**
     * @param mode MERGE（增量 upsert）或 REPLACE（旧码停用 + 全量刷新）
     */
    @Transactional
    public ImportResult importCsv(MultipartFile file, String mode, AdminPrincipal actor) {
        if (actor == null || !actor.isSystem()) {
            throw BusinessException.forbidden("只有系统管理员可以导入行政区划数据");
        }
        if (file == null || file.isEmpty()) {
            throw BusinessException.badRequest("请选择要导入的 CSV 文件");
        }
        String upper = mode == null || mode.isBlank() ? "MERGE" : mode.trim().toUpperCase(Locale.ROOT);
        if (!upper.equals("MERGE") && !upper.equals("REPLACE")) {
            throw BusinessException.badRequest("mode 只能是 MERGE 或 REPLACE");
        }

        List<Row> rows = parse(file);
        Set<String> existing = new HashSet<>();
        jdbc.queryForList("SELECT code FROM sys_region").forEach(m -> existing.add(String.valueOf(m.get("code"))));
        validate(rows, existing);

        Set<String> inFile = new HashSet<>();
        for (Row r : rows) inFile.add(r.code);

        long inserted = rows.stream().filter(r -> !existing.contains(r.code)).count();
        long updated = rows.size() - inserted;

        long disabled = 0;
        if (upper.equals("REPLACE")) {
            // 只停用、不删除：历史资产上引用的旧区划代码仍可追溯
            disabled = existing.stream().filter(c -> !inFile.contains(c)).count();
            jdbc.update("UPDATE sys_region SET enabled = 0 WHERE enabled = 1");
        }

        List<Object[]> batch = new ArrayList<>(rows.size());
        for (Row r : rows) {
            batch.add(new Object[]{
                    r.code, r.parentCode, r.level, r.name, r.shortName, r.pinyin,
                    r.sortNo, r.enabled, r.mergedTo
            });
        }
        jdbc.batchUpdate("INSERT INTO sys_region"
                        + " (code, parent_code, level, name, short_name, pinyin, sort_no, enabled,"
                        + "  merged_to, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), NOW())"
                        + " ON DUPLICATE KEY UPDATE"
                        + " parent_code = VALUES(parent_code), level = VALUES(level),"
                        + " name = VALUES(name), short_name = VALUES(short_name),"
                        + " pinyin = VALUES(pinyin), sort_no = VALUES(sort_no),"
                        + " enabled = VALUES(enabled), merged_to = VALUES(merged_to),"
                        + " updated_at = NOW()",
                batch);

        Map<String, Object> count = jdbc.queryForMap(
                "SELECT SUM(level = 1) p, SUM(level = 2) c, SUM(level = 3) d FROM sys_region WHERE enabled = 1");
        long provinces = number(count.get("p"));
        long cities = number(count.get("c"));
        long districts = number(count.get("d"));

        operationLogger.log(actor, "系统", "REGION_IMPORT", "行政区划", "GB/T 2260",
                "导入行政区划（" + upper + "）",
                "rows=" + rows.size() + " inserted=" + inserted + " updated=" + updated
                        + " disabled=" + disabled,
                "导入前 " + inserted + " 新增 / " + updated + " 更新 / " + disabled + " 停用",
                "导入完成（事务提交）");
        return new ImportResult(rows.size(), inserted, updated, disabled,
                provinces, cities, districts, upper);
    }

    /** 当前库里的区划统计（导入页展示用） */
    public Map<String, Object> stats() {
        Map<String, Object> data = jdbc.queryForMap(
                "SELECT COUNT(*) total, SUM(enabled = 1) enabled,"
                        + " SUM(enabled = 1 AND level = 1) provinces,"
                        + " SUM(enabled = 1 AND level = 2) cities,"
                        + " SUM(enabled = 1 AND level = 3) districts,"
                        + " SUM(merged_to IS NOT NULL) merged"
                        + " FROM sys_region");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", number(data.get("total")));
        result.put("enabled", number(data.get("enabled")));
        result.put("provinces", number(data.get("provinces")));
        result.put("cities", number(data.get("cities")));
        result.put("districts", number(data.get("districts")));
        result.put("merged", number(data.get("merged")));
        return result;
    }

    // ------------------------------------------------------------------
    //  CSV 解析与校验
    // ------------------------------------------------------------------

    private List<Row> parse(MultipartFile file) {
        String text;
        try {
            text = decode(file.getBytes());
        } catch (Exception e) {
            throw BusinessException.badRequest("读取 CSV 失败：" + e.getMessage());
        }
        if (text == null || text.isBlank()) {
            throw BusinessException.badRequest("CSV 文件为空");
        }
        String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n");

        // 第一行可以是表头（含 code），也可以直接是数据行
        int[] index = defaultIndex();
        int start = 0;
        String first = lines.length > 0 ? stripBom(lines[0]) : "";
        if (!first.isBlank() && first.toLowerCase(Locale.ROOT).contains("code")) {
            index = headerIndex(splitCsv(first));
            start = 1;
        }

        List<Row> rows = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (int i = start; i < lines.length; i++) {
            int lineNo = i + 1;
            String raw = i == 0 ? stripBom(lines[i]) : lines[i];
            if (raw.isBlank() || raw.trim().startsWith("#")) continue;
            if (rows.size() >= MAX_ROWS) {
                errors.add("第 " + lineNo + " 行：超过单次导入上限 " + MAX_ROWS + " 行");
                break;
            }
            List<String> cells = splitCsv(raw);
            Row row = toRow(cells, index, lineNo, errors);
            if (row != null) rows.add(row);
        }
        if (!errors.isEmpty()) {
            throw BusinessException.badRequest("导入校验未通过（" + errors.size() + " 处）："
                    + String.join("；", errors.subList(0, Math.min(8, errors.size()))));
        }
        if (rows.isEmpty()) {
            throw BusinessException.badRequest("CSV 里没有可导入的数据行");
        }
        return rows;
    }

    private Row toRow(List<String> cells, int[] index, int lineNo, List<String> errors) {
        String code = cell(cells, index[0]);
        String parent = cell(cells, index[1]);
        String levelRaw = cell(cells, index[2]);
        String name = cell(cells, index[3]);
        String pinyin = cell(cells, index[5]);
        String merged = cell(cells, index[8]);

        if (!code.matches("\\d{6}")) {
            errors.add("第 " + lineNo + " 行：code 必须是 6 位数字（" + code + "）");
            return null;
        }
        if (name.isEmpty()) {
            errors.add("第 " + lineNo + " 行：name 不能为空");
            return null;
        }
        int level;
        try {
            level = Integer.parseInt(levelRaw.isEmpty() ? "3" : levelRaw);
        } catch (NumberFormatException e) {
            errors.add("第 " + lineNo + " 行：level 不是整数");
            return null;
        }
        if (level < 1 || level > 3) {
            errors.add("第 " + lineNo + " 行：level 只能是 1 / 2 / 3");
            return null;
        }
        if (level == 1 && !parent.isEmpty()) {
            errors.add("第 " + lineNo + " 行：省级不能有 parent_code");
            return null;
        }
        if (level > 1 && !parent.matches("\\d{6}")) {
            errors.add("第 " + lineNo + " 行：" + level + " 级必须有 6 位 parent_code");
            return null;
        }
        if (!merged.isEmpty() && (!merged.matches("\\d{6}") || merged.equals(code))) {
            errors.add("第 " + lineNo + " 行：merged_to 必须是别的有效 6 位码");
            return null;
        }
        int sortNo = 0;
        String sortRaw = cell(cells, index[6]);
        if (!sortRaw.isEmpty()) {
            try {
                sortNo = Integer.parseInt(sortRaw);
            } catch (NumberFormatException e) {
                errors.add("第 " + lineNo + " 行：sort_no 不是整数");
                return null;
            }
        }
        String enabledRaw = cell(cells, index[7]).toLowerCase(Locale.ROOT);
        int enabled = enabledRaw.isEmpty() || enabledRaw.equals("1") || enabledRaw.equals("true") ? 1 : 0;

        return new Row(code, parent.isEmpty() ? null : parent, level, name,
                blankToNull(cell(cells, index[4])), blankToNull(pinyin), sortNo, enabled,
                blankToNull(merged), lineNo);
    }

    private void validate(List<Row> rows, Set<String> existing) {
        Set<String> codes = new HashSet<>();
        List<String> errors = new ArrayList<>();
        for (Row r : rows) {
            if (!codes.add(r.code)) {
                errors.add("第 " + r.line + " 行：code " + r.code + " 在文件里重复");
            }
        }
        Set<String> all = new HashSet<>(existing);
        all.addAll(codes);
        for (Row r : rows) {
            if (r.parentCode != null && r.parentCode.equals(r.code)) {
                // 不设区的地级市（东莞 / 中山 / 儋州等）在原始国标表里常有一条同码的区县占位，
                // 放行会让树构建时把自己挂成子节点 → JSON 序列化栈溢出
                errors.add("第 " + r.line + " 行：parent_code 不能指向自己（" + r.code + "）");
            }
            if (r.parentCode != null && !all.contains(r.parentCode)) {
                errors.add("第 " + r.line + " 行：父级 " + r.parentCode + " 不存在于文件或库中");
            }
            if (r.mergedTo != null && !all.contains(r.mergedTo)) {
                errors.add("第 " + r.line + " 行：撤并目标 " + r.mergedTo + " 不存在");
            }
        }
        if (!errors.isEmpty()) {
            throw BusinessException.badRequest("导入校验未通过（" + errors.size() + " 处）："
                    + String.join("；", errors.subList(0, Math.min(8, errors.size()))));
        }
    }

    // ------------------------------------------------------------------

    /** UTF-8 严格解码，失败回退 GBK（办公软件导出的 CSV 常见） */
    private String decode(byte[] bytes) throws CharacterCodingException {
        try {
            return stripBom(StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString());
        } catch (CharacterCodingException e) {
            return stripBom(new String(bytes, java.nio.charset.Charset.forName("GBK")));
        }
    }

    /** 支持双引号包裹、逗号与转义双引号；不做引号内换行（国标表无此需求） */
    private List<String> splitCsv(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cur.append('"');
                    i++;
                } else {
                    quoted = !quoted;
                }
            } else if (c == ',' && !quoted) {
                cells.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        cells.add(cur.toString().trim());
        return cells;
    }

    private int[] headerIndex(List<String> header) {
        int[] index = new int[COLUMNS.size()];
        boolean[] filled = new boolean[COLUMNS.size()];
        for (int i = 0; i < header.size(); i++) {
            String h = header.get(i).trim().toLowerCase(Locale.ROOT).replace(" ", "_");
            int col = COLUMNS.indexOf(h);
            if (col >= 0 && !filled[col]) {
                index[col] = i;
                filled[col] = true;
            }
        }
        // 必备列缺一不可，其余按默认位置兜底
        if (!filled[0] || !filled[2] || !filled[3]) {
            throw BusinessException.badRequest("CSV 表头必须包含 code / level / name");
        }
        for (int c = 0; c < COLUMNS.size(); c++) {
            if (!filled[c]) index[c] = -1; // 无该列时视为空值，不能按位置乱取别的列
        }
        return index;
    }

    private int[] defaultIndex() {
        int[] index = new int[COLUMNS.size()];
        for (int i = 0; i < index.length; i++) index[i] = i;
        return index;
    }

    private String cell(List<String> cells, int i) {
        return i >= 0 && i < cells.size() ? cells.get(i).trim() : "";
    }

    private static String stripBom(String s) {
        return s != null && !s.isEmpty() && s.charAt(0) == '\uFEFF' ? s.substring(1) : s;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static long number(Object v) {
        return v instanceof Number n ? n.longValue() : 0L;
    }
}
