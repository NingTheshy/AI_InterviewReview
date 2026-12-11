package com.interview.interview.service;

import com.interview.common.result.PageResult;
import com.interview.interview.dto.ExperienceDetailResponse;
import com.interview.interview.dto.ExperienceListResponse;
import com.interview.interview.dto.ExperiencePublicationResponse;
import com.interview.interview.dto.ExperiencePublicationRequest;
import com.interview.interview.dto.ExperienceEditorResponse;

/**
 * 面经服务接口
 * <p>
 * 提供公开面经广场的浏览功能，包括列表查询和详情查看。
 * 面经来源于用户主动公开的分享记录。
 * </p>
 */
public interface ExperienceService {

    /**
     * 分页查询已发布且未下架的面经。
     *
     * @param page 从 1 开始的页码
     * @param size 每页数量，范围为 1～100
     * @param keyword 标题关键字
     * @param positionTitle 岗位关键字
     * @param sortBy publishedAt、viewCount 或 likeCount；为空时按发布时间
     * @return 不含私人复盘字段的面经卡片列表
     */
    PageResult<ExperienceListResponse> listPublic(int page, int size,
                                                  String keyword, String positionTitle, String sortBy);

    /**
     * 按数字 ID 查询公开题目快照并累加浏览量，不返回原回答、简历、转写或私人笔记。
     *
     * @param id 面经 ID
     * @param viewerId 当前浏览者 ID；游客为 null，用于返回点赞和收藏状态
     * @return 公开详情，答案字段遵守作者的整篇开关
     */
    ExperienceDetailResponse getDetail(Long id, Long viewerId);
    /**
     * 从当前面试或旧面经快照创建一次新发布；校验所有权及管理员下架限制。
     */
    ExperiencePublicationResponse publish(Long interviewId, Long userId, ExperiencePublicationRequest request);
    /**
     * 查询本场面试当前发布记录，仅允许作者读取。
     */
    ExperiencePublicationResponse getPublication(Long interviewId, Long userId);
    /**
     * 取得发布候选题及已选项，供面试所有者在提交前预览。
     */
    ExperienceEditorResponse editor(Long interviewId, Long userId);
    /**
     * 按面经 ID 读取作者编辑数据；原面试清理后仍可使用已有快照。
     */
    ExperienceEditorResponse editPublished(Long experienceId, Long userId);
    /**
     * 修改作者面经的标题、选题与答案开关，不修改原题或标准答案文字。
     */
    ExperiencePublicationResponse updatePublication(Long experienceId, Long userId, ExperiencePublicationRequest request);
    /**
     * 删除作者发布记录并清理互动；旧链接失效，保留重发所需快照。
     */
    void deletePublication(Long experienceId, Long userId);
    /**
     * 分页查询当前用户的面经发布记录，包含可管理的历史状态。
     */
    PageResult<ExperiencePublicationResponse> mine(Long userId, int page, int size);
    /**
     * 分页查询当前用户收藏且仍公开可见的整篇面经。
     */
    PageResult<ExperienceListResponse> favorites(Long userId, int page, int size);
    /**
     * 设置或取消当前用户对整篇面经的点赞，重复操作不重复计数。
     */
    void like(Long experienceId, Long userId, boolean enabled);
    /**
     * 设置或取消当前用户对整篇面经的收藏，区别于已移除的私人题目收藏。
     */
    void favorite(Long experienceId, Long userId, boolean enabled);
}
