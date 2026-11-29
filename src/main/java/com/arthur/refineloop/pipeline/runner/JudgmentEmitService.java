package com.arthur.refineloop.pipeline.runner;

import com.arthur.refineloop.capability.spi.FactBundle;
import com.arthur.refineloop.capability.spi.InterpretResult;
import com.arthur.refineloop.common.util.DateTimes;
import com.arthur.refineloop.data.entity.ReportEntity;
import com.arthur.refineloop.data.mapper.ReportMapper;
import com.arthur.refineloop.judgment.JudgmentArchiveService;
import com.arthur.refineloop.judgment.model.JudgmentArchiveRequest;
import com.arthur.refineloop.judgment.model.JudgmentInput;
import com.arthur.refineloop.judgment.model.MethodSnapshot;
import com.arthur.refineloop.pipeline.dsl.PipelineDefinition;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * emitJudgment 显式动作的唯一实现：报告占位行 → 方法快照 → 判断冻结存档。
 *
 * <p>为什么先写报告占位行：判断存档要求 {@code report_id NOT NULL}（降级判断也要有 DEGRADED 占位报告）；
 * 真实报告正文与文件归档属 T18，届时只替换本类的报告写入部分，存档路径不变。
 *
 * <p>降级判断与正常判断走同一条路径（能力详案 7.3）：{@code InterpretResult.degraded=true} 时
 * 写 status=DEGRADED 的占位报告，判断块由单元模板机械生成。
 */
@Slf4j
public class JudgmentEmitService {

    /** 正常判断的报告占位类型。 */
    public static final String REPORT_TYPE_MAIN = "P1_REPORT";

    /** 降级判断的报告占位类型。 */
    public static final String REPORT_TYPE_DEGRADED = "JUDGMENT_DEGRADED";

    private final ReportMapper reportMapper;
    private final JudgmentArchiveService archiveService;
    private final Clock clock;

    public JudgmentEmitService(ReportMapper reportMapper,
                               JudgmentArchiveService archiveService,
                               Clock clock) {
        this.reportMapper = reportMapper;
        this.archiveService = archiveService;
        this.clock = clock;
    }

    /**
     * 对单标的执行 emitJudgment：写报告占位行并存档判断。
     *
     * @param definition 所属流水线（方法版本快照来源）
     * @param runId      本次运行 id（事实与报告按同一 run 隔离）
     * @param bundle     该标的的事实视图（已含本次 run 的全部参与单元事实）
     * @param result     interpret 单元产出（正常或降级）
     */
    public void emit(PipelineDefinition definition, String runId,
                     FactBundle bundle, InterpretResult result) {
        long reportId = saveReportPlaceholder(runId, bundle, result);
        JudgmentArchiveRequest request = new JudgmentArchiveRequest(
                bundle.tsCode(), bundle.tradeDate(), definition.pipelineId(), runId,
                reportId, reportRef(bundle.tradeDate(), bundle.tsCode()),
                methodSnapshot(definition, bundle, result), new JudgmentInput(
                result.judgmentBlock(), result.degraded(), result.dataGaps()));
        archiveService.archive(request);
        log.info("[pipeline] 判断存档完成 runId={} stock={} degraded={}",
                runId, bundle.tsCode(), result.degraded());
    }

    /** 报告占位行（幂等：同 run 重跑复用同一 report_no）。 */
    private long saveReportPlaceholder(String runId, FactBundle bundle, InterpretResult result) {
        String reportNo = "RPT-" + runId + "-" + bundle.tsCode();
        ReportEntity existing = reportMapper.selectByReportNo(reportNo);
        if (existing != null) {
            return existing.getId();
        }
        ReportEntity entity = new ReportEntity();
        entity.setReportNo(reportNo);
        entity.setRunId(runId);
        entity.setTsCode(bundle.tsCode());
        entity.setTradeDate(bundle.tradeDate());
        entity.setReportType(result.degraded() ? REPORT_TYPE_DEGRADED : REPORT_TYPE_MAIN);
        entity.setTitle(bundle.tsCode() + " " + bundle.tradeDate()
                + (result.degraded() ? " 降级判断" : " 深度分析"));
        entity.setFilePath(null);
        entity.setStatus(result.degraded() ? "DEGRADED" : "READY");
        entity.setCreatedAt(DateTimes.now(clock));
        reportMapper.insert(entity);
        return entity.getId();
    }

    private String reportRef(String tradeDate, String tsCode) {
        return "reports/" + tradeDate + "/" + tsCode + ".md";
    }

    /**
     * 方法版本快照：methodVersion/school 来自流水线定义；参与单元 = 事实视图里的上游事实单元
     * + 当前产出判断的解读单元自身（判断块自报 unit_id/unit_version 必须能在 method.units 中对上）。
     * 真正的版本快照与一致性强校验属 T16，这里如实冻结本次判断用了什么。
     */
    private MethodSnapshot methodSnapshot(PipelineDefinition definition, FactBundle bundle,
                                          InterpretResult result) {
        List<MethodSnapshot.UnitRef> units = new ArrayList<>();
        for (Map.Entry<String, com.arthur.refineloop.capability.spi.FactResult> entry : bundle.all().entrySet()) {
            units.add(new MethodSnapshot.UnitRef(entry.getKey(),
                    entry.getValue().unitVersion(),
                    new LinkedHashMap<>(entry.getValue().payload())));
        }
        Object unitId = result.judgmentBlock().get("unit_id");
        Object unitVersion = result.judgmentBlock().get("unit_version");
        if (unitId instanceof String id && unitVersion instanceof String version
                && units.stream().noneMatch(ref -> ref.unitId().equals(id))) {
            units.add(new MethodSnapshot.UnitRef(id, version,
                    new LinkedHashMap<>(result.judgmentBlock())));
        }
        return new MethodSnapshot(definition.methodVersion(), definition.school(), units);
    }
}
