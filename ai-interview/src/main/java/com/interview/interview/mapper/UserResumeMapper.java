package com.interview.interview.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.interview.interview.entity.UserResume;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/** 简历版本、解析任务及无引用隐藏简历的清理查询。 */
@Mapper
public interface UserResumeMapper extends BaseMapper<UserResume> {
    /**
     * 仅在同一用户未隐藏的版本内按文件摘要复用，不跨用户合并简历。
     */
    UserResume findReusable(@Param("userId") Long userId, @Param("contentHash") String contentHash);

    /**
     * 仅空令牌或过期租约允许原子接管解析，并清除上次错误。
     */
    int claimParse(@Param("id") Long id, @Param("token") String token,
                   @Param("leaseExpiresAt") LocalDateTime leaseExpiresAt);

    /**
     * 校验解析令牌仍有效且简历未隐藏，供后台保存前检查。
     */
    int ownsParse(@Param("id") Long id, @Param("token") String token);

    /**
     * 按当前令牌回写解析失败并释放租约，避免队列拒绝留下永久解析中状态。
     */
    int failParse(@Param("id") Long id, @Param("token") String token, @Param("message") String message);

    /**
     * 查找解析中但租约已失效的可见简历，供应用启动恢复。
     */
    List<UserResume> selectRecoverable();

    int countInterviewReferences(@Param("resumeId") Long resumeId);

    /**
     * 每批最多查询 100 份没有任何面试引用的隐藏简历，避免误清理历史面试材料。
     */
    List<UserResume> selectHiddenUnreferenced();

    /**
     * 删除时再次检查隐藏状态和面试引用，返回删除数量决定是否可以清理文件。
     */
    int physicallyDelete(@Param("id") Long id);
}
