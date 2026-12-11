package com.interview.common.utils;

import java.util.regex.Pattern;

/** 仅允许系统生成的本地头像地址进入用户响应。 */
public final class AvatarPaths {
    private static final Pattern LOCAL_AVATAR = Pattern.compile("^/avatars/[0-9a-f]{32}\\.png$");

    private AvatarPaths() {}

    /**
     * 仅保留系统生成的相对头像地址；旧外部 URL 返回空，由前端显示默认头像。
     */
    public static String visibleUrl(String avatar) {
        return avatar != null && LOCAL_AVATAR.matcher(avatar).matches() ? avatar : null;
    }

    /**
     * 从已校验的头像地址提取单个文件名，不接受任意路径。
     */
    public static String filename(String avatar) {
        String visible = visibleUrl(avatar);
        return visible == null ? null : visible.substring("/avatars/".length());
    }
}
