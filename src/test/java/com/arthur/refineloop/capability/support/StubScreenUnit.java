package com.arthur.refineloop.capability.support;

import com.arthur.refineloop.capability.spi.BatchFactResult;
import com.arthur.refineloop.capability.spi.ComputeUnit;
import com.arthur.refineloop.capability.spi.FactContext;
import com.arthur.refineloop.capability.spi.FactDataStatus;
import com.arthur.refineloop.capability.spi.FactResult;
import com.arthur.refineloop.capability.spi.StockPool;
import com.arthur.refineloop.capability.spi.UnitScope;
import com.arthur.refineloop.capability.spi.UnitType;
import com.arthur.refineloop.capability.spi.annotation.CapabilityUnit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 测试用初筛单元（T13 的正式单元落地前，供流水线引擎联调与 DSL 校验测试使用）。
 *
 * <p>演示 screen 单元的池收缩契约：逐标的 payload 布尔字段 {@code passed}；
 * Runner 只保留本阶段全部 screen 单元都 passed 的标的。
 */
@CapabilityUnit(id = StubScreenUnit.UNIT_ID, version = "v1.0",
        type = UnitType.COMPUTE, scope = UnitScope.BATCH, modelProfile = "none")
public class StubScreenUnit implements ComputeUnit {

    public static final String UNIT_ID = "screen_test_filter";

    private final Set<String> passedCodes;

    public StubScreenUnit(Set<String> passedCodes) {
        this.passedCodes = Set.copyOf(passedCodes);
    }

    @Override
    public BatchFactResult computeBatch(FactContext ctx, StockPool pool) {
        List<FactResult> facts = new ArrayList<>();
        for (String tsCode : pool.tsCodes()) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("passed", passedCodes.contains(tsCode));
            facts.add(new FactResult(tsCode, UNIT_ID, "v1.0", "v1.0",
                    FactDataStatus.COMPLETE, payload,
                    passedCodes.contains(tsCode) ? List.of() : List.of("测试初筛未通过")));
        }
        return new BatchFactResult(facts);
    }
}
