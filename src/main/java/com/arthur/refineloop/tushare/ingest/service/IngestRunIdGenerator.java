package com.arthur.refineloop.tushare.ingest.service;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 接入作业 runId 生成器：{@code <前缀><yyyyMMddHHmmss>-<十六进制序号>}。
 *
 * <p>统一收口（此前编排与单表入口各养了一份时间格式器和序号器）：同毫秒内不重码靠序号尾段，
 * 前缀区分触发来源（编排 R / 单表 M / 回填计划 BF-）。与流水线域的
 * {@code pipeline.run.RunIdGenerator} 口径不同，两者互不相干。
 */
@Component
public class IngestRunIdGenerator {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final Clock clock;
    private final AtomicInteger seq = new AtomicInteger();

    public IngestRunIdGenerator(Clock clock) {
        this.clock = clock;
    }

    /** 生成一个带来源前缀的唯一 runId。 */
    public String next(String prefix) {
        return prefix + LocalDateTime.now(clock).format(FMT) + "-"
                + Integer.toHexString(seq.incrementAndGet() & 0xFFFF);
    }
}
