package com.arthur.refineloop.pipeline.run;

/**
 * 编排运行状态机。
 *
 * <ul>
 *   <li>{@code RUNNING}：执行中（同 pipeline_id 至多一个）；</li>
 *   <li>{@code SUCCESS}：全阶段执行完毕（标的级失败不改变运行状态，只计入 item_failed）；</li>
 *   <li>{@code FAILED}：终态——门禁超截止仍不达标 / 总时长超限 / 执行异常；</li>
 *   <li>{@code RETRY_WAIT}：S0 门禁不达标，等待延迟触发唤醒续跑；</li>
 *   <li>{@code INTERRUPTED}：进程重启时仍处于 RUNNING / RETRY_WAIT 的运行，等待人工或 RETRY 触发续跑。</li>
 * </ul>
 */
public enum RunStatus {
    RUNNING,
    SUCCESS,
    FAILED,
    RETRY_WAIT,
    INTERRUPTED
}
