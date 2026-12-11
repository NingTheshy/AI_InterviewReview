package com.interview.interview.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.interview.interview.entity.UserResume;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Delete;

import java.time.LocalDateTime;
import java.util.List;

/** 简历版本、解析任务及无引用隐藏简历的清理查询。 */
@Mapper
public interface UserResumeMapper extends BaseMapper<UserResume> {
    /**
     * 仅在同一用户未隐藏的版本内按文件摘要复用，不跨用户合并简历。
     */
    @Select("SELECT * FROM user_resume WHERE user_id=#{userId} AND content_hash=#{contentHash} " +
            "AND deleted=0 ORDER BY id DESC LIMIT 1")
    UserResume findReusable(@Param("userId") Long userId, @Param("contentHash") String contentHash);

    /**
     * 仅空令牌或过期租约允许原子接管解析，并清除上次错误。
     */
    @Update("UPDATE user_resume SET processing_token=#{token}, lease_expires_at=#{leaseExpiresAt}, " +
            "heartbeat_at=NOW(), parse_status=0, parse_error=NULL WHERE id=#{id} AND deleted=0 AND " +
            "(processing_token IS NULL OR lease_expires_at IS NULL OR lease_expires_at<NOW())")
    int claimParse(@Param("id") Long id, @Param("token") String token,
                   @Param("leaseExpiresAt") LocalDateTime leaseExpiresAt);

    /**
     * 校验解析令牌仍有效且简历未隐藏，供后台保存前检查。
     */
    @Select("SELECT COUNT(*) FROM user_resume WHERE id=#{id} AND processing_token=#{token} AND deleted=0")
    int ownsParse(@Param("id") Long id, @Param("token") String token);

    /**
     * 按当前令牌回写解析失败并释放租约，避免队列拒绝留下永久解析中状态。
     */
    @Update("UPDATE user_resume SET parse_status=2, parse_error=#{message}, processing_token=NULL, " +
            "lease_expires_at=NULL, heartbeat_at=NOW() WHERE id=#{id} AND processing_token=#{token} AND deleted=0")
    int failParse(@Param("id") Long id, @Param("token") String token, @Param("message") String message);

    /**
     * 查找解析中但租约已失效的可见简历，供应用启动恢复。
     */
    @Select("SELECT * FROM user_resume WHERE parse_status=0 AND deleted=0 AND " +
            "(lease_expires_at IS NULL OR lease_expires_at<NOW())")
    List<UserResume> selectRecoverable();

    @Select("SELECT COUNT(*) FROM interview WHERE resume_id=#{resumeId}")
    int countInterviewReferences(@Param("resumeId") Long resumeId);

    /**
     * 每批最多查询 100 份没有任何面试引用的隐藏简历，避免误清理历史面试材料。
     */
    @Select("SELECT r.* FROM user_resume r WHERE r.deleted=1 AND NOT EXISTS " +
            "(SELECT 1 FROM interview i WHERE i.resume_id=r.id) LIMIT 100")
    List<UserResume> selectHiddenUnreferenced();

    /**
     * 删除时再次检查隐藏状态和面试引用，返回删除数量决定是否可以清理文件。
     */
    @Delete("DELETE FROM user_resume WHERE id=#{id} AND deleted=1 AND NOT EXISTS " +
            "(SELECT 1 FROM interview i WHERE i.resume_id=#{id})")
    int physicallyDelete(@Param("id") Long id);
}
