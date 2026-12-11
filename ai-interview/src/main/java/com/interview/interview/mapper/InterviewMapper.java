package com.interview.interview.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.interview.interview.entity.Interview;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Delete;

import java.time.LocalDateTime;
import java.util.List;

/** 面试持久化操作，包含任务令牌条件更新、行锁及回收站专用查询。 */
@Mapper
public interface InterviewMapper extends BaseMapper<Interview> {

    /**
     * 管理端查询未物理清理的记录；deleted 条件为空时包含回收站记录。
     */
    @Select("<script>SELECT i.* FROM interview i LEFT JOIN user u ON u.id=i.user_id " +
            "WHERE i.purged_at IS NULL " +
            "<if test='title != null and title != \"\"'>AND i.title LIKE CONCAT('%',#{title},'%') </if>" +
            "<if test='userKeyword != null and userKeyword != \"\"'>AND (u.username LIKE CONCAT('%',#{userKeyword},'%') OR u.nickname LIKE CONCAT('%',#{userKeyword},'%') OR CAST(i.user_id AS CHAR)=#{userKeyword}) </if>" +
            "<if test='company != null and company != \"\"'>AND i.company_name LIKE CONCAT('%',#{company},'%') </if>" +
            "<if test='position != null and position != \"\"'>AND i.position_title LIKE CONCAT('%',#{position},'%') </if>" +
            "<if test='status != null'>AND i.status=#{status} </if>" +
            "<if test='deleted != null'>AND i.deleted=#{deleted} </if>" +
            "<if test='from != null'>AND i.created_at &gt;= #{from} </if>" +
            "<if test='to != null'>AND i.created_at &lt;= #{to} </if>" +
            "ORDER BY i.created_at DESC, i.id DESC</script>")
    Page<Interview> selectAdminPage(Page<Interview> page, @Param("title") String title,
            @Param("userKeyword") String userKeyword, @Param("company") String company,
            @Param("position") String position, @Param("status") Integer status,
            @Param("deleted") Integer deleted, @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to);

    /**
     * 事务内锁定用户现有的处理中面试，供创建、重试和重评检查任务占用。
     */
    @Select("SELECT * FROM interview WHERE user_id=#{userId} AND status=0 AND deleted=0 LIMIT 1 FOR UPDATE")
    Interview selectActiveForUpdate(@Param("userId") Long userId);

    /**
     * 仅令牌为空或租约失效时原子领取任务；返回 0 表示未取得执行权。
     */
    @Update("UPDATE interview SET processing_token=#{token}, lease_expires_at=#{leaseExpiresAt}, " +
            "heartbeat_at=NOW(), status=0 WHERE id=#{id} AND deleted=0 AND " +
            "(processing_token IS NULL OR lease_expires_at IS NULL OR lease_expires_at < NOW())")
    int claimTask(@Param("id") Long id, @Param("token") String token,
                  @Param("leaseExpiresAt") LocalDateTime leaseExpiresAt);

    /**
     * 只为当前令牌对应且未删除的任务续租；返回 0 时工作线程应停止回写。
     */
    @Update("UPDATE interview SET heartbeat_at=NOW(), lease_expires_at=#{leaseExpiresAt} " +
            "WHERE id=#{id} AND processing_token=#{token} AND deleted=0")
    int heartbeat(@Param("id") Long id, @Param("token") String token,
                  @Param("leaseExpiresAt") LocalDateTime leaseExpiresAt);

    /**
     * 以任务令牌和处理中状态为条件完成任务，同时释放令牌和租约。
     */
    @Update("UPDATE interview SET status=1, processing_step=4, processing_token=NULL, lease_expires_at=NULL, " +
            "heartbeat_at=NOW(), last_error_code=NULL, error_message=NULL WHERE id=#{id} AND processing_token=#{token} " +
            "AND status=0 AND deleted=0")
    int completeTask(@Param("id") Long id, @Param("token") String token);

    /**
     * 原子标记重评完成并清理上次错误，应在评分替换事务内调用。
     */
    @Update("UPDATE interview SET status=1, processing_step=4, reanalysis_status='COMPLETED', reanalysis_error=NULL, " +
            "processing_token=NULL, lease_expires_at=NULL, heartbeat_at=NOW(), last_error_code=NULL, error_message=NULL " +
            "WHERE id=#{id} AND processing_token=#{token} AND status=0 AND deleted=0")
    int completeReanalysis(@Param("id") Long id, @Param("token") String token);

    /**
     * 按是否存在旧评分回退状态，并记录本次重评错误，不清空旧结果。
     */
    @Update("UPDATE interview SET status=#{fallbackStatus}, reanalysis_status='FAILED', reanalysis_error=#{message}, " +
            "processing_token=NULL, lease_expires_at=NULL, heartbeat_at=NOW() WHERE id=#{id} " +
            "AND processing_token=#{token} AND deleted=0")
    int failReanalysis(@Param("id") Long id, @Param("token") String token,
                       @Param("fallbackStatus") int fallbackStatus, @Param("message") String message);

    /**
     * 仅当前令牌持有者可写入失败原因，避免旧线程覆盖新任务状态。
     */
    @Update("UPDATE interview SET status=#{status}, processing_token=NULL, lease_expires_at=NULL, heartbeat_at=NOW(), " +
            "last_error_code=#{errorCode}, error_message=#{message} WHERE id=#{id} AND processing_token=#{token} AND deleted=0")
    int finishTaskWithError(@Param("id") Long id, @Param("token") String token, @Param("status") int status,
                            @Param("errorCode") String errorCode, @Param("message") String message);

    /**
     * 查找未删除且租约失效的处理中记录；查询结果仍需领取后才能执行。
     */
    @Select("SELECT * FROM interview WHERE status=0 AND deleted=0 AND " +
            "(lease_expires_at IS NULL OR lease_expires_at < NOW())")
    List<Interview> selectRecoverable();

    /**
     * 检查当前令牌归属及删除状态；该查询本身不加行锁，也不等价于后续写入的原子授权。
     */
    @Select("SELECT COUNT(*) FROM interview WHERE id=#{id} AND processing_token=#{token} AND deleted=0")
    int ownsTask(@Param("id") Long id, @Param("token") String token);

    /**
     * 锁定未删除的面试，供结果替换事务重新验证令牌并串行提交评分。
     */
    @Select("SELECT * FROM interview WHERE id=#{id} AND deleted=0 FOR UPDATE")
    Interview selectForUpdate(@Param("id") Long id);

    /**
     * 绕过默认逻辑删除过滤读取回收站记录，调用方仍需校验归属与恢复期限。
     */
    @Select("SELECT * FROM interview WHERE id=#{id} AND deleted=1")
    Interview selectDeletedById(@Param("id") Long id);

    /**
     * 读取任意删除状态的记录，仅供已有独立权限校验的管理及生命周期流程使用。
     */
    @Select("SELECT * FROM interview WHERE id=#{id}")
    Interview selectAnyById(@Param("id") Long id);

    @Select("SELECT * FROM interview WHERE user_id=#{userId} AND deleted=1 AND purged_at IS NULL " +
            "ORDER BY deleted_at DESC")
    List<Interview> selectRecycleBin(@Param("userId") Long userId);

    /**
     * 记录七天恢复期限并立即清除任务令牌，使后台旧任务不能继续持久化。
     */
    @Update("UPDATE interview SET deleted=1, deleted_at=NOW(), purge_after=DATE_ADD(NOW(), INTERVAL 7 DAY), " +
            "processing_token=NULL, lease_expires_at=NULL WHERE id=#{id} AND user_id=#{userId} AND deleted=0")
    int moveToRecycleBin(@Param("id") Long id, @Param("userId") Long userId);

    /**
     * 仅恢复未清理且仍在保留期内的记录；不触发模型处理或重新发布面经。
     */
    @Update("UPDATE interview SET deleted=0, deleted_at=NULL, purge_after=NULL WHERE id=#{id} AND user_id=#{userId} " +
            "AND deleted=1 AND purged_at IS NULL AND purge_after>NOW()")
    int restore(@Param("id") Long id, @Param("userId") Long userId);

    @Select("SELECT * FROM interview WHERE deleted=1 AND purged_at IS NULL AND purge_after<=NOW()")
    List<Interview> selectExpiredDeleted();

    @Delete("DELETE FROM interview_question WHERE interview_id=#{interviewId}")
    int physicallyDeleteQuestions(@Param("interviewId") Long interviewId);

    @Delete("DELETE FROM interview_note WHERE interview_id=#{interviewId}")
    int physicallyDeleteNotes(@Param("interviewId") Long interviewId);

    @Delete("DELETE FROM interview_favorite WHERE interview_id=#{interviewId}")
    int physicallyDeleteFavorites(@Param("interviewId") Long interviewId);

    @Delete("DELETE c FROM interview_comment c JOIN interview_experience e ON c.experience_id=e.id WHERE e.interview_id=#{interviewId}")
    int physicallyDeleteComments(@Param("interviewId") Long interviewId);

    @Delete("DELETE FROM interview_experience WHERE interview_id=#{interviewId}")
    int physicallyDeleteShares(@Param("interviewId") Long interviewId);

    /**
     * 清空面试敏感材料、模型快照和简历引用，保留最小删除记录。
     */
    @Update("UPDATE interview SET audio_file_path=NULL, audio_file_size=NULL, resume_file_path=NULL, resume_text=NULL, " +
            "jd_text=NULL, transcript_text=NULL, transcript_segments=NULL, dialogue_turns=NULL, overall_score=NULL, dimension_content=NULL, " +
            "dimension_logic=NULL, dimension_expression=NULL, dimension_professional=NULL, dimension_communication=NULL, " +
            "improvement_summary=NULL, strengths=NULL, weaknesses=NULL, asr_config_snapshot=NULL, llm_config_snapshot=NULL, " +
            "resume_id=NULL, purged_at=NOW() WHERE id=#{id} AND deleted=1")
    int markPurged(@Param("id") Long id);
}
