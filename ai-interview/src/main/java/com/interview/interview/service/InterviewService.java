package com.interview.interview.service;

import com.interview.common.result.PageResult;
import com.interview.interview.dto.InterviewDetailResponse;
import com.interview.interview.dto.InterviewListResponse;
import com.interview.interview.dto.InterviewStatusResponse;
import com.interview.interview.dto.SpeakerRoleMappingRequest;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 面试服务接口
 * <p>
 * 提供面试记录的核心业务操作，包括上传、查询、删除和重试处理。
 * </p>
 */
public interface InterviewService {

    /**
     * 上传面试记录
     * <p>
     * 校验独立上传且解析成功的简历，保存音频和 JD 信息，创建面试记录，
     * 并触发异步 AI 处理流程。
     * </p>
     *
     * @param userId        用户 ID
     * @param audioFile     音频文件（必填）
     * @param resumeId      当前用户已解析成功的简历 ID（必填）
     * @param jdText        职位描述文本（必填）
     * @param title         面试标题
     * @param companyName   公司名称
     * @param positionTitle 职位名称
     * @param industry      行业
     * @param interviewType 面试类型（coding/behavioral/system_design/comprehensive）
     * @return 新建面试记录的 ID
     */
    Long upload(Long userId, MultipartFile audioFile, Long resumeId,
                String jdText, String title, String companyName,
                String positionTitle, String industry, String interviewType);

    /** 可选的面试轮次与真实面试时间由上传者填写；历史记录保持为空。 */
    Long upload(Long userId, MultipartFile audioFile, Long resumeId,
                String jdText, String title, String companyName,
                String positionTitle, String industry, String interviewType,
                String interviewRound, java.time.LocalDateTime interviewAt);

    /**
     * 分页查询当前用户的面试记录
     *
     * @param userId        用户 ID
     * @param page          页码（从 1 开始）
     * @param size          每页大小
     * @param companyName   公司名称筛选（模糊匹配）
     * @param positionTitle 职位筛选（模糊匹配）
     * @param industry      行业筛选（精确匹配）
     * @param interviewType 面试类型筛选（精确匹配）
     * @return 面试记录分页结果
     */
    PageResult<InterviewListResponse> list(Long userId, int page, int size,
                                           String companyName, String positionTitle,
                                           String industry, String interviewType,
                                           String keyword, Integer status, String sortBy);

    default PageResult<InterviewListResponse> list(Long userId, int page, int size,
            String companyName, String positionTitle, String industry, String interviewType, String sortBy) {
        return list(userId, page, size, companyName, positionTitle, industry, interviewType, null, null, sortBy);
    }

    /**
     * 获取面试详情（仅限记录所有者）
     *
     * @param id     面试 ID
     * @param userId 当前用户 ID（用于权限校验）
     * @return 面试详情（含问题列表和评分）
     * @throws com.interview.common.exception.BusinessException 面试不存在或无权限
     */
    InterviewDetailResponse getDetail(Long id, Long userId);

    /** 管理员读取普通记录或回收站内尚未清理的完整复盘。 */
    InterviewDetailResponse getDetailForAdmin(Long id);

    /**
     * 删除面试记录（软删除，仅限记录所有者）
     *
     * @param id     面试 ID
     * @param userId 当前用户 ID
     * @throws com.interview.common.exception.BusinessException 面试不存在或无权限
     */
    void delete(Long id, Long userId);

    /**
     * 查询面试处理进度（仅限记录所有者）
     *
     * @param id     面试 ID
     * @param userId 当前用户 ID（用于权限校验）
     * @return 面试处理进度信息
     * @throws com.interview.common.exception.BusinessException 面试不存在或无权限
     */
    InterviewStatusResponse getStatus(Long id, Long userId);

    /**
     * 重试失败或已取消的面试。
     *
     * <p>生成新的任务令牌与模型配置快照；存在完整转写时复用转写，不重复调用 ASR。
     * 已完成面试使用 {@link #reanalyze(Long, Long)}，不属于重试范围。</p>
     *
     * @param id     面试 ID
     * @param userId 当前用户 ID
     * @throws com.interview.common.exception.BusinessException 面试不存在、无权限、状态不允许或用户已有其他处理中任务
     */
    void retry(Long id, Long userId);

    /** 取消处理中任务并保留已经落库的阶段产物。 */
    void cancel(Long id, Long userId);

    /** 管理员取消处理中的面试，沿用任务令牌失效规则并记录管理员操作原因。 */
    void cancelByAdmin(Long id, Long ownerUserId);

    /** 已完成面试只重新执行问答识别和评分。 */
    void reanalyze(Long id, Long userId);

    /** 兼容旧客户端的标题修改入口；完整信息编辑使用 updateInformation。 */
    void updateTitle(Long id, Long userId, String title);

    /** 保存本人面试信息；评分上下文变化且有转写时自动重评，返回是否启动重评。 */
    boolean updateInformation(Long id, Long userId,
            com.interview.interview.dto.InterviewInformationRequest request);

    /** 查询当前用户七天内可恢复的面试。 */
    List<InterviewListResponse> recycleBin(Long userId);

    /** 恢复尚未到期且未清理的面试。 */
    void restore(Long id, Long userId);

    /** 更新说话人角色并只重跑问答识别和评分阶段。 */
    void updateSpeakerRoles(Long id, Long userId, SpeakerRoleMappingRequest request);
}
