package com.interview.auth.mapper;

import com.interview.auth.entity.UserRole;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 用户角色关联数据访问接口。 */
@Mapper
public interface UserRoleMapper {

    /** 删除指定用户的全部角色关系。 */
    int deleteByUserId(@Param("userId") Long userId);

    /** 新增一条用户角色关系；联合主键由数据库保证不重复。 */
    int insertRelation(UserRole relation);
}
