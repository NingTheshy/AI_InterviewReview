package com.interview.interview.service;

import org.springframework.http.MediaType;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;

/** 上传文件的授权下载契约；鉴权和 Range 校验先完成，再开始写响应流。 */
public interface FileService {
    /**
     * 验证用户对文件引用的所有权并解析可选的单区间 Range，不在此阶段写出响应。
     */
    FileDownload prepareUserDownload(String filename, Long userId, String rangeHeader);

    /**
     * 供拥有管理端查看权限的调用方准备面试音频下载。
     */
    FileDownload prepareAdminInterviewAudio(Long interviewId, String rangeHeader);

    /**
     * 验证短时 HMAC 签名后准备整段文件下载，不依赖用户登录态。
     */
    FileDownload prepareAsrDownload(String filename, long expires, String token);

    /**
     * 只复制已经校验的文件字节范围；响应头由控制器根据下载描述设置。
     */
    void copy(FileDownload download, OutputStream output) throws IOException;

    record FileDownload(Path path, String filename, MediaType contentType, long fileSize,
                        long start, long end, boolean partial) {
        public long length() {
            return partial ? end - start + 1 : fileSize;
        }
    }
}
