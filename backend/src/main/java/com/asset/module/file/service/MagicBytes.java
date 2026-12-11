package com.asset.module.file.service;

import java.util.Set;

/**
 * 文件头（魔数）识别。
 *
 * <p>扩展名和客户端传的 {@code Content-Type} 都不可信：把 exe 改名成 png
 * 一样能混过白名单。上传时读前 16 字节判断真实类型，与扩展名不一致直接拒绝。
 *
 * <p>docx / xlsx 本质是 ZIP 容器，doc / xls 是 OLE2 复合文档，
 * 这里按「容器族」放行（不解析内部 XML），足以挡住可执行文件伪装。
 */
public final class MagicBytes {

    private MagicBytes() {
    }

    /** @return 该魔数允许对应的扩展名集合；空集表示无法识别（调用方应拒绝） */
    public static Set<String> allowedExtensions(byte[] head) {
        if (head == null) return Set.of();

        if (magic(head, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) return Set.of("png");
        if (magic(head, 0xFF, 0xD8, 0xFF)) return Set.of("jpg", "jpeg");
        if (magic(head, 'G', 'I', 'F', '8')) return Set.of("gif");
        if (magic(head, '%', 'P', 'D', 'F', '-')) return Set.of("pdf");
        if (magic(head, 'R', 'I', 'F', 'F') && head.length >= 12
                && magicAt(head, 8, 'W', 'E', 'B', 'P')) return Set.of("webp");
        if (magic(head, 0x42, 0x4D)) return Set.of("bmp");
        // OLE2（doc / xls）
        if (magic(head, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1)) {
            return Set.of("doc", "xls");
        }
        // ZIP（docx / xlsx 等 OOXML）
        if (magic(head, 0x50, 0x4B, 0x03, 0x04)
                || magic(head, 0x50, 0x4B, 0x05, 0x06)
                || magic(head, 0x50, 0x4B, 0x07, 0x08)) {
            return Set.of("docx", "xlsx");
        }
        return Set.of();
    }

    private static boolean magic(byte[] data, int... expected) {
        return magicAt(data, 0, expected);
    }

    private static boolean magicAt(byte[] data, int offset, int... expected) {
        if (data.length < offset + expected.length) return false;
        for (int i = 0; i < expected.length; i++) {
            if ((data[offset + i] & 0xFF) != (expected[i] & 0xFF)) return false;
        }
        return true;
    }
}
