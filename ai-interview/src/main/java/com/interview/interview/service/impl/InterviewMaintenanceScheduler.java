package com.interview.interview.service.impl;

import com.interview.interview.entity.Interview;
import com.interview.interview.mapper.InterviewMapper;
import com.interview.interview.service.InterviewAsyncService;
import com.interview.interview.service.ResumeAsyncService;
import com.interview.interview.mapper.UserResumeMapper;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 恢复中断任务并清理超过七天恢复期的面试敏感数据。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InterviewMaintenanceScheduler {

    private final InterviewMapper interviewMapper;
    private final InterviewAsyncService interviewAsyncService;
    private final ResumeAsyncService resumeAsyncService;
    private final UserResumeMapper resumeMapper;
    private final InterviewCleanupService cleanupService;
    private final CommentCleanupService commentCleanupService;

    /**
     * 应用就绪后恢复租约过期的未完成任务；任务领取仍由数据库条件更新决定。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterruptedTasks() {
        // 1. 恢复未完成且租约过期的面试；真正执行前仍由异步服务原子领取租约。
        for (Interview interview : interviewMapper.selectRecoverable()) {
            try {
                interviewAsyncService.processInterview(interview.getId());
            } catch (RuntimeException e) {
                log.error("恢复面试任务提交失败: interviewId={}", interview.getId(), e);
            }
        }
        // 2. 简历解析先生成新令牌并领取执行权，再投递任务，防止多个实例重复恢复。
        resumeMapper.selectRecoverable().forEach(resume -> {
            String token = UUID.randomUUID().toString();
            if (resumeMapper.claimParse(resume.getId(), token, LocalDateTime.now().plusMinutes(5)) > 0) {
                try {
                    resumeAsyncService.parse(resume.getId(), token);
                } catch (RuntimeException e) {
                    log.error("恢复简历解析任务提交失败: resumeId={}", resume.getId(), e);
                    resumeMapper.failParse(resume.getId(), token, "系统任务队列繁忙，请稍后重试");
                }
            }
        });
    }

    /**
     * 定期清理过期评论、超过恢复期的面试及无引用的隐藏简历；逐条调用独立事务服务。
     */
    @Scheduled(fixedDelayString = "${interview.retention.cleanup-interval-ms:3600000}")
    public void purgeExpiredInterviews() {
        // 1. 评论与面试分别执行各自保留策略，清理交给独立 Bean 以经过事务代理。
        commentCleanupService.purgeExpiredComments();
        for (Interview interview : interviewMapper.selectExpiredDeleted()) {
            cleanupService.purgeInterview(interview);
        }
        // 2. 面试清理完成后再检查已移除简历，仅无任何面试引用时允许物理删除。
        resumeMapper.selectHiddenUnreferenced().forEach(cleanupService::purgeResume);
    }
}
