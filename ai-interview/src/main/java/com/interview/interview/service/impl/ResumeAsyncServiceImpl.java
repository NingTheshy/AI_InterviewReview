package com.interview.interview.service.impl;

import com.interview.common.utils.PdfParser;
import com.interview.interview.entity.UserResume;
import com.interview.interview.mapper.UserResumeMapper;
import com.interview.interview.service.ResumeAsyncService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.UUID;

/** 使用租约和令牌保护的简历异步解析器。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResumeAsyncServiceImpl implements ResumeAsyncService {
    private final UserResumeMapper resumeMapper;

    @Value("${interview.file.upload-dir:./uploads}")
    private String uploadDir;

    /**
     * 解析本地 PDF，正文为空视为失败；保存成功或失败前检查任务令牌，防止旧任务回写。
     */
    @Override
    @Async("asyncExecutor")
    public void parse(Long resumeId, String processingToken) {
        // 1. 读取本轮解析记录并核对令牌，已删除或已被重试替换的任务直接停止。
        UserResume resume = resumeMapper.selectById(resumeId);
        if (resume == null || processingToken == null || !processingToken.equals(resume.getProcessingToken())) {
            return;
        }
        try {
            // 2. 从本地 PDF 提取正文，空正文按解析失败处理，禁止后续绑定为有效简历。
            String text = PdfParser.extractText(Path.of(uploadDir, resume.getFilePath()).toFile());
            if (text == null || text.isBlank()) {
                throw new IllegalArgumentException("简历未解析出有效文本，请更换PDF文件");
            }
            // 3. 解析返回后再次核对执行权，避免长耗时解析覆盖新任务状态。
            if (resumeMapper.ownsParse(resumeId, processingToken) == 0) return;
            resume.setParsedText(text.trim());
            resume.setParseStatus(UserResume.PARSE_SUCCESS);
            resume.setParseError(null);
            resume.setProcessingToken(null);
            resume.setLeaseExpiresAt(null);
            resume.setHeartbeatAt(LocalDateTime.now());
            resumeMapper.updateById(resume);
        } catch (Exception e) {
            log.warn("简历异步解析失败: resumeId={}", resumeId, e);
            // 4. 失败只回写仍属于本线程的任务，并保留可展示的失败原因供用户重试。
            if (resumeMapper.ownsParse(resumeId, processingToken) > 0) {
                resume.setParseStatus(UserResume.PARSE_FAILED);
                resume.setParseError(limit(e.getMessage()));
                resume.setProcessingToken(null);
                resume.setLeaseExpiresAt(null);
                resume.setHeartbeatAt(LocalDateTime.now());
                resumeMapper.updateById(resume);
            }
        }
    }

    private String limit(String message) {
        String value = message == null || message.isBlank() ? "简历解析失败" : message;
        return value.length() > 500 ? value.substring(0, 500) : value;
    }
}
