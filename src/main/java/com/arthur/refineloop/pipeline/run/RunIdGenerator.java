package com.arthur.refineloop.pipeline.run;

import com.arthur.refineloop.common.ApiException;
import com.arthur.refineloop.data.mapper.PipelineRunMapper;
import com.arthur.refineloop.pipeline.PipelineErrorCode;

import java.util.regex.Pattern;

/**
 * 运行编号生成：{@code R-{yyyyMMdd}-{pipelineId}-{seq}}（与判断编号 {@code J-…} 同口径）。
 *
 * <p>纯类，由 {@code config.PipelineConfig} 装配。序号按 (trade_date, pipeline_id) 全局递增，
 * 字典序 = 数值序；并发创建由 {@code uk_pipeline_run} 唯一索引兜底（run_id 冲突时由调用方重取）。
 */
public class RunIdGenerator {

    /** 编号前缀。 */
    public static final String PREFIX = "R";

    /** 序号上限：4 位定长（同日同流水线上万次运行不在真实业务范围内）。 */
    public static final int MAX_SEQUENCE = 9999;

    private static final Pattern TRADE_DATE = Pattern.compile("^\\d{8}$");
    private static final Pattern PIPELINE_ID = Pattern.compile("^[A-Z][A-Z0-9-]{0,7}$");

    private final PipelineRunMapper runMapper;

    public RunIdGenerator(PipelineRunMapper runMapper) {
        this.runMapper = runMapper;
    }

    /**
     * 生成下一个 run_id。
     *
     * @throws ApiException 5002 入参非法 / 现有编号无法解析；序号耗尽
     */
    public String next(String tradeDate, String pipelineId) {
        if (tradeDate == null || !TRADE_DATE.matcher(tradeDate).matches()) {
            throw ApiException.of(PipelineErrorCode.INVALID_DEFINITION,
                    "tradeDate 必须为 yyyyMMdd（当前 " + tradeDate + "）");
        }
        if (pipelineId == null || !PIPELINE_ID.matcher(pipelineId).matches()) {
            throw ApiException.of(PipelineErrorCode.INVALID_DEFINITION,
                    "pipelineId 必须为大写字母开头、仅大写/数字/连字符、1~8 位（当前 " + pipelineId + "）");
        }
        String prefix = PREFIX + "-" + tradeDate + "-" + pipelineId + "-";
        String latest = runMapper.selectLatestRunId(prefix);
        int sequence = latest == null || !latest.startsWith(prefix) ? 1 : parseSequence(latest) + 1;
        if (sequence > MAX_SEQUENCE) {
            throw ApiException.of(PipelineErrorCode.INVALID_DEFINITION,
                    "交易日 " + tradeDate + " 流水线 " + pipelineId + " 的运行序号已超过 " + MAX_SEQUENCE);
        }
        return prefix + String.format("%04d", sequence);
    }

    private int parseSequence(String latestRunId) {
        int dash = latestRunId.lastIndexOf('-');
        String tail = dash < 0 ? "" : latestRunId.substring(dash + 1);
        if (tail.isEmpty() || !tail.chars().allMatch(Character::isDigit)) {
            throw ApiException.of(PipelineErrorCode.INVALID_DEFINITION,
                    "现有运行编号无法解析序号（期望 R-yyyyMMdd-P1-0001）：" + latestRunId);
        }
        return Integer.parseInt(tail);
    }
}
