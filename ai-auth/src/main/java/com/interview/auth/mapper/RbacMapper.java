package com.interview.auth.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

/** RBAC 关联查询接口。 */
@Mapper
public interface RbacMapper {

    List<String> selectRoleCodesByUserId(@Param("userId") Long userId);

    /**
     * 通过有效角色及 role_permission 取权限并集，不为 ADMIN 角色额外增加隐式权限。
     */
    List<String> selectPermissionCodesByUserId(@Param("userId") Long userId);

    List<String> selectPermissionCodesByRoleIds(@Param("roleIds") Collection<Long> roleIds);

    /**
     * 统计启用账号中实际持有指定权限的人数，供最后管理者保护使用。
     */
    long countActiveUsersWithPermission(@Param("permissionCode") String permissionCode);
}
