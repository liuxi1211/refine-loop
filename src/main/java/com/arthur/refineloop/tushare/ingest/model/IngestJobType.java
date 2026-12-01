package com.arthur.refineloop.tushare.ingest.model;

import com.arthur.refineloop.common.dict.DictEnum;
import com.arthur.refineloop.common.dict.DictTypes;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 数据接入作业类型（{@code ingest_log.job_type} 的唯一取值集合）。
 *
 * <p>INCR：按最新业务日期自动解析起点的每日增量；FULL：从 {@code ingest.full-start-date} 起全量重拉；
 * BACKFILL：同 FULL 语义的历史回填（区别仅在运维界面的展示与入口）。
 *
 * <p>实现 {@link DictEnum} 后前端 {@code /api/common/dicts} 直接拿到「增量/全量/回填」文案，
 * 不再各自维护映射。
 */
public enum IngestJobType implements DictEnum {

    INCR("INCR", "增量", "ok"),
    FULL("FULL", "全量", "run"),
    BACKFILL("BACKFILL", "回填", "run");

    private final String code;
    private final String label;
    private final String color;

    IngestJobType(String code, String label, String color) {
        this.code = code;
        this.label = label;
        this.color = color;
    }

    @Override
    public String dictType() {
        return DictTypes.JOB_TYPE;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public String label() {
        return label;
    }

    @Override
    public String color() {
        return color;
    }

    @Override
    public int sort() {
        return ordinal() * 10;
    }

    /** FULL/BACKFILL 都代表「无视增量起点、从全量起始日期拉取」。 */
    public boolean isFullRange() {
        return this == FULL || this == BACKFILL;
    }

    public static List<String> codes() {
        return Arrays.stream(values()).map(IngestJobType::code).toList();
    }

    /** 按 code 解析（容忍大小写与空白）；未知返回 empty。 */
    public static Optional<IngestJobType> from(String code) {
        if (code == null) {
            return Optional.empty();
        }
        String normalized = code.trim().toUpperCase(Locale.ROOT);
        return Arrays.stream(values()).filter(type -> type.code.equals(normalized)).findFirst();
    }
}
