package com.interview.interview.controller;

import com.interview.common.result.PageResult;
import com.interview.common.result.Result;
import com.interview.common.utils.SecurityUtils;
import com.interview.interview.dto.InterviewDetailResponse;
import com.interview.interview.dto.InterviewListResponse;
import com.interview.interview.dto.InterviewStatusResponse;
import com.interview.interview.dto.SpeakerRoleMappingRequest;
import com.interview.interview.dto.InterviewTitleRequest;
import com.interview.interview.dto.InterviewInformationRequest;
import com.interview.interview.service.InterviewService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.Valid;
import java.util.List;
import java.time.LocalDateTime;
import org.springframework.format.annotation.DateTimeFormat;

/**
 * 面试控制器
 * <p>
 * 提供面试记录的上传、查询、删除、重试等接口。
 * </p>
 */
@Tag(name = "面试模块")
@RestController
@RequestMapping("/interviews")
@RequiredArgsConstructor
public class InterviewController {

    private final InterviewService interviewService;

    /**
     * 上传面试（音频 + 已解析简历 + JD）
     *
     * @param audioFile     音频文件
     * @param jdText        职位描述文本
     * @param title         面试标题
     * @param companyName   公司名称
     * @param positionTitle 职位名称
     * @param industry      行业
     * @param interviewType 面试类型
     * @return 新建面试记录 ID
     */
    @Operation(summary = "上传面试")
    @PostMapping("/upload")
    @PreAuthorize("hasAuthority('interview:create')")
    public Result<Long> upload(
            @RequestParam("audioFile") MultipartFile audioFile,
            @RequestParam("resumeId") Long resumeId,
            @RequestParam("jdText") @NotBlank(message = "岗位JD不能为空") String jdText,
            @RequestParam(value = "title", required = false) String title,
            @RequestParam(value = "companyName", required = false) String companyName,
            @RequestParam("positionTitle") @NotBlank(message = "岗位名称不能为空") String positionTitle,
            @RequestParam(value = "industry", required = false) String industry,
            @RequestParam("interviewType") @NotBlank(message = "面试类型不能为空") String interviewType,
            @RequestParam(value = "interviewRound", required = false) String interviewRound,
            @RequestParam(value = "interviewAt", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime interviewAt) {
        Long userId = SecurityUtils.getCurrentUserId();
        Long id = interviewService.upload(userId, audioFile, resumeId, jdText,
                title, companyName, positionTitle, industry, interviewType, interviewRound, interviewAt);
        return Result.success(id);
    }

    /**
     * 获取当前用户的面试记录列表
     *
     * @param page          页码
     * @param size          每页大小
     * @param companyName   公司名称筛选
     * @param positionTitle 职位筛选
     * @param industry      行业筛选
     * @param interviewType 面试类型筛选
     * @return 面试记录列表（分页）
     */
    @Operation(summary = "获取面试记录列表")
    @GetMapping
    @PreAuthorize("hasAuthority('interview:read')")
    public Result<PageResult<InterviewListResponse>> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) String companyName,
            @RequestParam(required = false) String positionTitle,
            @RequestParam(required = false) String industry,
            @RequestParam(required = false) String interviewType,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "createdAt") String sortBy) {
        Long userId = SecurityUtils.getCurrentUserId();
        return Result.success(interviewService.list(userId, page, size,
                companyName, positionTitle, industry, interviewType, keyword, status, sortBy));
    }

    /**
     * 获取面试详情
     *
     * @param id 面试 ID
     * @return 面试详情（含问题列表和评分）
     */
    @Operation(summary = "获取面试详情")
    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('interview:read')")
    public Result<InterviewDetailResponse> getDetail(@PathVariable Long id) {
        Long userId = SecurityUtils.getCurrentUserId();
        return Result.success(interviewService.getDetail(id, userId));
    }

    /**
     * 删除面试记录（软删除）
     *
     * @param id 面试 ID
     * @return 操作结果
     */
    @Operation(summary = "删除面试记录")
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('interview:manage')")
    public Result<Void> delete(@PathVariable Long id) {
        Long userId = SecurityUtils.getCurrentUserId();
        interviewService.delete(id, userId);
        return Result.success();
    }

    /**
     * 查询面试处理进度
     *
     * @param id 面试 ID
     * @return 面试处理进度信息
     */
    @Operation(summary = "查询处理进度")
    @GetMapping("/{id}/status")
    @PreAuthorize("hasAuthority('interview:read')")
    public Result<InterviewStatusResponse> getStatus(@PathVariable Long id) {
        Long userId = SecurityUtils.getCurrentUserId();
        return Result.success(interviewService.getStatus(id, userId));
    }

    /**
     * 重新处理失败的面试
     *
     * @param id 面试 ID
     * @return 操作结果
     */
    @Operation(summary = "重新处理失败的面试")
    @PostMapping("/{id}/retry")
    @PreAuthorize("hasAuthority('interview:manage')")
    public Result<Void> retry(@PathVariable Long id) {
        Long userId = SecurityUtils.getCurrentUserId();
        interviewService.retry(id, userId);
        return Result.success();
    }

    /**
     * 取消自己的处理中任务，保留已完成阶段供后续重试。
     */
    @Operation(summary = "取消正在处理的面试")
    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('interview:manage')")
    public Result<Void> cancel(@PathVariable Long id) {
        interviewService.cancel(id, SecurityUtils.getCurrentUserId());
        return Result.success();
    }

    /**
     * 对自己的已完成面试重新识别问答与评分，复用原转写。
     */
    @Operation(summary = "重新分析已完成面试")
    @PostMapping("/{id}/reanalyze")
    @PreAuthorize("hasAuthority('interview:manage')")
    public Result<Void> reanalyze(@PathVariable Long id) {
        interviewService.reanalyze(id, SecurityUtils.getCurrentUserId());
        return Result.success();
    }

    /**
     * 仅开放标题修改，不能通过该接口变更评分所用的材料。
     */
    @Operation(summary = "修改面试标题")
    @PutMapping("/{id}/title")
    @PreAuthorize("hasAuthority('interview:manage')")
    public Result<Void> updateTitle(@PathVariable Long id, @Valid @RequestBody InterviewTitleRequest request) {
        interviewService.updateTitle(id, SecurityUtils.getCurrentUserId(), request.getTitle());
        return Result.success();
    }

    /** 保存本人面试信息；返回是否已提交基于原转写的重新分析。 */
    @Operation(summary = "编辑面试信息和岗位JD，必要时自动重新分析")
    @PutMapping("/{id}/information")
    @PreAuthorize("hasAuthority('interview:manage')")
    public Result<Boolean> updateInformation(@PathVariable Long id,
            @Valid @RequestBody InterviewInformationRequest request) {
        return Result.success(interviewService.updateInformation(id, SecurityUtils.getCurrentUserId(), request));
    }

    /**
     * 读取当前用户可恢复的回收站列表。
     */
    @Operation(summary = "获取七天内可恢复的面试")
    @GetMapping("/recycle-bin")
    @PreAuthorize("hasAuthority('interview:read')")
    public Result<List<InterviewListResponse>> recycleBin() {
        return Result.success(interviewService.recycleBin(SecurityUtils.getCurrentUserId()));
    }

    /**
     * 恢复自己的七天保留期内面试，不再次调用模型。
     */
    @Operation(summary = "恢复已删除的面试")
    @PostMapping("/{id}/restore")
    @PreAuthorize("hasAuthority('interview:manage')")
    public Result<Void> restore(@PathVariable Long id) {
        interviewService.restore(id, SecurityUtils.getCurrentUserId());
        return Result.success();
    }

    /**
     * 接收角色校正映射并发起重新分析，不能修改转写原文和时间戳。
     */
    @Operation(summary = "校正说话人角色并重新分析")
    @PutMapping("/{id}/speaker-roles")
    @PreAuthorize("hasAuthority('interview:manage')")
    public Result<Void> updateSpeakerRoles(@PathVariable Long id,
                                           @Valid @RequestBody SpeakerRoleMappingRequest request) {
        interviewService.updateSpeakerRoles(id, SecurityUtils.getCurrentUserId(), request);
        return Result.success();
    }
}
