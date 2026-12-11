package com.asset.common.api;

import java.util.List;

/**
 * 分页结果（与前端 {@code PageData<T>} 一致：`{list, total, page, size}`）。
 *
 * <p>不用 MyBatis-Plus 的 {@code Page} 直接返回：它的 JSON 结构是 `{records, total, ...}`，
 * 与前端既有契约不一致，前端每个列表都要改。分页是展示层契约，不该由 ORM 决定形状。
 */
public record PageData<T>(List<T> list, long total, int page, int size) {

    public static <T> PageData<T> of(List<T> list, long total, int page, int size) {
        return new PageData<>(list, total, page, size);
    }

    public static <T> PageData<T> empty(int page, int size) {
        return new PageData<>(List.of(), 0, page, size);
    }
}
