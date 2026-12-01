import { get } from './http'
import type { StatsToday } from './types'

/**
 * 今日统计。轻查询（作业计数/调用汇总/质量门 + 只读总览快照），永远快速返回；
 * 表健康度部分来自总览快照，冷缓存时为空（前端渲染「—」，由表清单请求异步填充）。
 */
export function fetchStatsToday(silent = false): Promise<StatsToday> {
  return get<StatsToday>('/api/ops/stats/today', undefined, { silent, timeoutMs: 30_000 })
}
