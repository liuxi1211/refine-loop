package com.arthur.refineloop.pipeline;

import com.arthur.refineloop.common.error.ErrorCode;

/**
 * 流水线域错误码（5001-5099，规范 04 §3.3 分段登记）。
 */
public enum PipelineErrorCode implements ErrorCode {

    RUN_CONFLICT(5001, "同流水线已有运行中的编排"),
    INVALID_DEFINITION(5002, "流水线定义不合法"),
    RUN_NOT_FOUND(5003, "流水线运行不存在"),
    TRIGGER_CONFLICT(5004, "触发已被消费或状态冲突"),
    UNIT_NOT_AVAILABLE(5005, "流水线引用的能力单元未注册或类型不匹配");

    private final int code;
    private final String message;

    PipelineErrorCode(int code, String message) {
        this.code = code;
        this.message = message;
    }

    @Override
    public int code() {
        return code;
    }

    @Override
    public String message() {
        return message;
    }
}
