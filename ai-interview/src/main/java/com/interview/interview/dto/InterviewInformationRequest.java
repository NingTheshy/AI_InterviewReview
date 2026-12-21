package com.interview.interview.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDateTime;

/** 面试所有者可编辑的基础信息；不包含音频、简历或评分字段。 */
@Data
public class InterviewInformationRequest {
    @Size(max = 200)
    private String title;
    @Size(max = 100)
    private String companyName;
    @NotBlank(message = "岗位名称不能为空")
    @Size(max = 100)
    private String positionTitle;
    @Size(max = 50)
    private String industry;
    @Size(max = 50)
    private String interviewRound;
    private LocalDateTime interviewAt;
    @NotBlank(message = "面试类型不能为空")
    @Pattern(regexp = "coding|behavioral|system_design|comprehensive", message = "面试类型不合法")
    private String interviewType;
    @NotBlank(message = "岗位JD不能为空")
    @Size(max = 10000)
    private String jdText;
}
