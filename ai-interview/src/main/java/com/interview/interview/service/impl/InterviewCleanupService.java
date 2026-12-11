package com.interview.interview.service.impl;

import com.interview.interview.entity.Interview;
import com.interview.interview.entity.UserResume;
import com.interview.interview.mapper.InterviewMapper;
import com.interview.interview.mapper.UserResumeMapper;
import com.interview.interview.mapper.QuestionStandardCacheMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 将单条清理放在独立 Spring Bean 中，保证调度器调用能经过事务代理。 */
@Service
@RequiredArgsConstructor
public class InterviewCleanupService {
    private final InterviewMapper interviewMapper;
    private final UserResumeMapper resumeMapper;
    private final QuestionStandardCacheMapper standardCacheMapper;

    @Value("${interview.file.upload-dir:./uploads}")
    private String uploadDir;

    /**
     * 清理面试私人笔记、问题、个性化缓存及音频，并抹除敏感正文和模型快照。
     *
     * <p>独立发布的面经与互动保留；共享简历由其自身生命周期管理。文件删除失败抛异常，数据库事务回滚。</p>
     */
    @Transactional
    public void purgeInterview(Interview interview) {
        interviewMapper.physicallyDeleteNotes(interview.getId());
        interviewMapper.physicallyDeleteFavorites(interview.getId());
        interviewMapper.physicallyDeleteQuestions(interview.getId());
        standardCacheMapper.deletePersonalByInterview(interview.getId());
        interviewMapper.markPurged(interview.getId());
        // 这里只删除本场音频，共享简历和独立发布的面经由各自生命周期管理。
        deleteFile(interview.getAudioFilePath());
    }

    /**
     * 仅在简历已隐藏且没有面试引用时删除记录，再清理原始文件。
     */
    @Transactional
    public void purgeResume(UserResume resume) {
        if (resumeMapper.physicallyDelete(resume.getId()) > 0) deleteFile(resume.getFilePath());
    }

    private void deleteFile(String filename) {
        if (filename == null || filename.isBlank() || filename.contains("/") || filename.contains("\\")) return;
        Path directory = Path.of(uploadDir).toAbsolutePath().normalize();
        Path file = directory.resolve(filename).normalize();
        if (!file.startsWith(directory)) return;
        try { Files.deleteIfExists(file); }
        catch (IOException e) { throw new IllegalStateException("清理文件失败: " + filename, e); }
    }
}
