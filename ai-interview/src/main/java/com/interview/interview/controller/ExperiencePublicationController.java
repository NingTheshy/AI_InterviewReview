package com.interview.interview.controller;

import com.interview.common.result.Result;
import com.interview.common.utils.SecurityUtils;
import com.interview.interview.dto.ExperiencePublicationRequest;
import com.interview.interview.dto.ExperiencePublicationResponse;
import com.interview.interview.dto.ExperienceEditorResponse;
import com.interview.interview.service.ExperienceService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** 当前用户管理一场面试的唯一公开面经。 */
@RestController
@RequestMapping("/interviews/{interviewId}/publication")
@RequiredArgsConstructor
@PreAuthorize("hasAuthority('experience:publish')")
public class ExperiencePublicationController {
    private final ExperienceService experienceService;

    /**
     * 按当前用户身份发布选题快照，不能由客户端指定发布者。
     */
    @PostMapping
    public Result<ExperiencePublicationResponse> publish(@PathVariable Long interviewId,
            @Valid @RequestBody ExperiencePublicationRequest request) {
        return Result.success(experienceService.publish(interviewId, SecurityUtils.getCurrentUserId(), request));
    }

    /**
     * 返回仅作者可见的发布候选题，公开接口不使用此完整编辑数据。
     */
    @GetMapping("/candidates")
    public Result<ExperienceEditorResponse> candidates(@PathVariable Long interviewId) {
        return Result.success(experienceService.editor(interviewId, SecurityUtils.getCurrentUserId()));
    }

    @GetMapping
    public Result<ExperiencePublicationResponse> get(@PathVariable Long interviewId) {
        return Result.success(experienceService.getPublication(interviewId, SecurityUtils.getCurrentUserId()));
    }

}
