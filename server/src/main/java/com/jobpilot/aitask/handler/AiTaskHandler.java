package com.jobpilot.aitask.handler;

import com.jobpilot.aitask.domain.AiTask;
import com.jobpilot.aitask.domain.AiTaskType;

/**
 * 异步任务处理器（按任务类型注册）。
 *
 * <p>实现必须满足：
 * <ul>
 *   <li><b>只用任务行的 user_id</b>，不信任 payload 中的身份字段；</li>
 *   <li><b>可重入</b>：失败重试可能多次执行，业务副作用需自行幂等
 *       （例如事实抽取按同内容去重）；</li>
 *   <li>成功返回结果 JSON（写入 {@code ai_tasks.result_json}）；抛异常表示可重试失败，
 *       由 worker 按 0..3 预算决定重排或终态。</li>
 * </ul>
 */
public interface AiTaskHandler {

    AiTaskType type();

    /** 执行任务并返回结果 JSON。 */
    String execute(AiTask task) throws Exception;
}
