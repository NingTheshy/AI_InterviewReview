package com.interview.auth.service;

import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Path;

/**
 * 头像存储服务接口。
 *
 * <p>定义头像保存、公开读取路径解析和旧文件清理的业务契约，具体图片处理与本地存储由实现类负责。</p>
 */
public interface AvatarStorageService {

    /**
     * 校验上传图片并保存为统一尺寸的头像。
     *
     * @param file 上传的 JPG 或 PNG 图片，最大 5 MB
     * @return 系统生成的头像相对地址，格式为 {@code /avatars/{文件名}.png}
     */
    String store(MultipartFile file);

    /**
     * 解析系统生成的头像文件名，只允许读取有效的本地 PNG 头像。
     *
     * @param filename 系统生成的头像文件名，不包含目录
     * @return 可用于公开读取的本地文件路径
     */
    Path resolvePublicFile(String filename);

    /**
     * 清理旧头像，忽略外部 URL 或不符合系统头像路径约定的值。
     *
     * @param avatar 已保存的头像相对地址
     */
    void deleteStoredAvatar(String avatar);
}
