package com.interview.auth.service;

import java.util.Set;

/** RBAC 权限解析和用户角色管理服务。 */
public interface RbacService {

    /**
     * 返回用户当前有效角色码，禁用或删除的角色不参与授权。
     */
    Set<String> getRoleCodes(Long userId);

    /**
     * 返回有效角色关联权限的并集，供后端授权和当前用户信息接口统一使用。
     */
    Set<String> getPermissionCodes(Long userId);

    /**
     * 注册时自动分配预置普通用户角色，保证账号有默认身份。
     */
    void assignDefaultRole(Long userId);

    /**
     * 整体替换目标账号角色并执行越权及最后管理者保护；空角色集合恢复普通用户。
     */
    void replaceUserRoles(Long operatorUserId, Long targetUserId, Set<String> roleCodes);

    /**
     * 禁用账号前检查是否会失去最后一个有效权限管理者。
     */
    void assertCanDisableUser(Long operatorUserId, Long targetUserId);

    /**
     * 判断是否存在启用且实际具有角色分配权限的用户，供首次管理员引导使用。
     */
    boolean hasEffectivePermissionManager();
}
