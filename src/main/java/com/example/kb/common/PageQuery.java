package com.example.kb.common;

/**
 * 分页约定（E-08）：page 从 0 开始，size 默认 20，上限 100。
 */
public record PageQuery(int page, int size) {

    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;

    public static PageQuery of(Integer page, Integer size) {
        int p = page == null ? 0 : page;
        int s = size == null ? DEFAULT_SIZE : size;
        if (p < 0) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "page 不能小于 0");
        }
        if (s <= 0) {
            throw new KbException(ErrorCode.VALIDATION_FAILED, "size 必须大于 0");
        }
        if (s > MAX_SIZE) {
            s = MAX_SIZE;
        }
        return new PageQuery(p, s);
    }

    public int offset() {
        return page * size;
    }
}
