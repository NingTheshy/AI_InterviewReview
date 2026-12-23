package com.interview.interview.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.interview.interview.entity.InterviewComment;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.util.List;
import java.time.LocalDateTime;

/** 评论树查询、并发写入锁及评论回收清理操作。 */
@Mapper
public interface InterviewCommentMapper extends BaseMapper<InterviewComment> {
    /** 串行化同一篇面经的评论发表与级联删除。 */
    Long lockExperience(@Param("experienceId") Long experienceId);
    /** 根评论和直接回复分别分页，仅返回仍可见的评论。 */
    Page<InterviewComment> selectThreadPage(Page<InterviewComment> page,
                                            @Param("experienceId") Long experienceId,
                                            @Param("parentId") Long parentId);

    InterviewComment selectAnyById(@Param("id") Long id);

    /**
     * 分批查询直接子节点，调用方逐层遍历以实现任意深度的级联删除。
     */
    List<Long> selectChildIds(@Param("parentIds") List<Long> parentIds);

    /**
     * 批量隐藏评论并记录七天后的物理清理时间，仅更新当前未删除记录。
     */
    int softDeleteIds(@Param("ids") List<Long> ids);

    /**
     * 每次最多物理清理 500 条超过保留期的已删除评论，限制单次事务规模。
     */
    int purgeExpiredDeleted();

    Page<InterviewComment> selectAdminPage(Page<InterviewComment> page,
                                           @Param("keyword") String keyword,
                                           @Param("author") String author,
                                           @Param("experience") String experience,
                                           @Param("userId") Long userId,
                                           @Param("status") Integer status,
                                           @Param("startTime") LocalDateTime startTime,
                                           @Param("endTime") LocalDateTime endTime);

    /**
     * 供管理端读取正常或已删除评论及父评论上下文，不受公开可见性限制。
     */
    InterviewComment selectAdminById(@Param("id") Long id);
}
