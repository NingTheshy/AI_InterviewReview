package com.interview.interview.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.interview.interview.entity.Interview;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/** 面试持久化操作，包含任务令牌条件更新、行锁及回收站专用查询。 */
@Mapper
public interface InterviewMapper extends BaseMapper<Interview> {

    /**
     * 管理端查询未物理清理的记录；deleted 条件为空时包含回收站记录。
     */
    Page<Interview> selectAdminPage(Page<Interview> page, @Param("title") String title,
            @Param("userKeyword") String userKeyword, @Param("company") String company,
            @Param("position") String position, @Param("status") Integer status,
            @Param("deleted") Integer deleted, @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to);

    /**
     * 事务内锁定用户现有的处理中面试，供创建、重试和重评检查任务占用。
     */
    Interview selectActiveForUpdate(@Param("userId") Long userId);

    /**
     * 仅令牌为空或租约失效时原子领取任务；返回 0 表示未取得执行权。
     */
    int claimTask(@Param("id") Long id, @Param("token") String token,
                  @Param("leaseExpiresAt") LocalDateTime leaseExpiresAt);

    /**
     * 只为当前令牌对应且未删除的任务续租；返回 0 时工作线程应停止回写。
     */
    int heartbeat(@Param("id") Long id, @Param("token") String token,
                  @Param("leaseExpiresAt") LocalDateTime leaseExpiresAt);

    /**
     * 以任务令牌和处理中状态为条件完成任务，同时释放令牌和租约。
     */
    int completeTask(@Param("id") Long id, @Param("token") String token);

    /**
     * 原子标记重评完成并清理上次错误，应在评分替换事务内调用。
     */
    int completeReanalysis(@Param("id") Long id, @Param("token") String token);

    /**
     * 按是否存在旧评分回退状态，并记录本次重评错误，不清空旧结果。
     */
    int failReanalysis(@Param("id") Long id, @Param("token") String token,
                       @Param("fallbackStatus") int fallbackStatus, @Param("message") String message);

    /**
     * 仅当前令牌持有者可写入失败原因，避免旧线程覆盖新任务状态。
     */
    int finishTaskWithError(@Param("id") Long id, @Param("token") String token, @Param("status") int status,
                            @Param("errorCode") String errorCode, @Param("message") String message);

    /**
     * 查找未删除且租约失效的处理中记录；查询结果仍需领取后才能执行。
     */
    List<Interview> selectRecoverable();

    /**
     * 检查当前令牌归属及删除状态；该查询本身不加行锁，也不等价于后续写入的原子授权。
     */
    int ownsTask(@Param("id") Long id, @Param("token") String token);

    /**
     * 锁定未删除的面试，供结果替换事务重新验证令牌并串行提交评分。
     */
    Interview selectForUpdate(@Param("id") Long id);

    /**
     * 绕过默认逻辑删除过滤读取回收站记录，调用方仍需校验归属与恢复期限。
     */
    Interview selectDeletedById(@Param("id") Long id);

    /**
     * 读取任意删除状态的记录，仅供已有独立权限校验的管理及生命周期流程使用。
     */
    Interview selectAnyById(@Param("id") Long id);

    List<Interview> selectRecycleBin(@Param("userId") Long userId);

    /**
     * 记录七天恢复期限并立即清除任务令牌，使后台旧任务不能继续持久化。
     */
    int moveToRecycleBin(@Param("id") Long id, @Param("userId") Long userId);

    /**
     * 仅恢复未清理且仍在保留期内的记录；不触发模型处理或重新发布面经。
     */
    int restore(@Param("id") Long id, @Param("userId") Long userId);

    List<Interview> selectExpiredDeleted();

    int physicallyDeleteQuestions(@Param("interviewId") Long interviewId);

    int physicallyDeleteNotes(@Param("interviewId") Long interviewId);

    int physicallyDeleteFavorites(@Param("interviewId") Long interviewId);

    int physicallyDeleteComments(@Param("interviewId") Long interviewId);

    int physicallyDeleteShares(@Param("interviewId") Long interviewId);

    /**
     * 清空面试敏感材料、模型快照和简历引用，保留最小删除记录。
     */
    int markPurged(@Param("id") Long id);
}
