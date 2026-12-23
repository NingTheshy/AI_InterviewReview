package com.interview.interview.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 整篇面经的互动关系和计数；唯一约束保证每用户每面经仅一条点赞或收藏。 */
@Mapper
public interface ExperienceInteractionMapper {
    int incrementView(@Param("experienceId") Long experienceId);

    int countComments(@Param("experienceId") Long experienceId);
    /**
     * 利用用户与面经的唯一键忽略重复点赞，返回实际插入数量。
     */
    int addLike(@Param("experienceId") Long experienceId, @Param("userId") Long userId);

    int removeLike(@Param("experienceId") Long experienceId, @Param("userId") Long userId);

    /**
     * 利用用户与面经的唯一键忽略重复收藏，返回实际插入数量。
     */
    int addFavorite(@Param("experienceId") Long experienceId, @Param("userId") Long userId);

    int removeFavorite(@Param("experienceId") Long experienceId, @Param("userId") Long userId);

    int hasLike(@Param("experienceId") Long experienceId, @Param("userId") Long userId);

    int hasFavorite(@Param("experienceId") Long experienceId, @Param("userId") Long userId);

    /**
     * 按实际关系变化累加计数，并将最小值限制为零。
     */
    int changeLikeCount(@Param("experienceId") Long experienceId, @Param("delta") int delta);

    int changeFavoriteCount(@Param("experienceId") Long experienceId, @Param("delta") int delta);

    int clearLikes(@Param("experienceId") Long experienceId);

    int clearFavorites(@Param("experienceId") Long experienceId);

    int clearComments(@Param("experienceId") Long experienceId);

    /**
     * 只分页返回仍公开可见的已收藏面经，避免下架或删除内容出现在收藏列表。
     */
    java.util.List<Long> favoriteIds(@Param("userId") Long userId, @Param("offset") int offset, @Param("size") int size);

    long favoriteTotal(@Param("userId") Long userId);
}
