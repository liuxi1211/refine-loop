package com.arthur.refineloop.pipeline.dsl;

import java.util.List;

/**
 * 门禁结论。
 *
 * @param passed  是否放行
 * @param reasons 不达标原因（passed=true 时为空；落 run.error_msg 供运维排查）
 */
public record GateResult(boolean passed, List<String> reasons) {

    public GateResult {
        reasons = reasons == null ? List.of() : List.copyOf(reasons);
    }

    public static GateResult pass() {
        return new GateResult(true, List.of());
    }

    public static GateResult fail(List<String> reasons) {
        if (reasons == null || reasons.isEmpty()) {
            throw new IllegalArgumentException("不达标的门禁结论必须给出原因");
        }
        return new GateResult(false, reasons);
    }
}
