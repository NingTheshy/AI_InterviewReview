package com.interview.interview.service;

import com.interview.interview.entity.UserResume;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/** 用户简历库服务。 */
public interface ResumeService {
    /**
     * 上传 PDF 后立即返回解析中记录；相同用户的相同内容可复用未隐藏版本。
     */
    UserResume upload(Long userId, MultipartFile file);
    /**
     * 列出当前用户未隐藏的简历版本，包含解析状态和失败原因。
     */
    List<UserResume> list(Long userId);
    /**
     * 查询单份可见简历并验证所属用户，不能读取其他用户简历。
     */
    UserResume get(Long resumeId, Long userId);
    /**
     * 要求简历属于用户、未隐藏、解析成功且正文非空，作为面试创建前置检查。
     */
    UserResume requireReady(Long resumeId, Long userId);
    /**
     * 对无有效解析租约的简历重新提交解析，生成新任务令牌。
     */
    void retry(Long resumeId, Long userId);
    /**
     * 仅从用户简历库隐藏；历史面试快照及引用的原文件继续保留。
     */
    void delete(Long resumeId, Long userId);
}
