package com.asset.module.file.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 上传文件（表 {@code sys_upload_file}）。
 *
 * <p>库里只存元数据，文件本体在 {@code app.upload.path} 下的 `yyyy/MM/uuid.ext`。
 * 为什么不把二进制塞进数据库：证件照单张 2MB 起步，`MEDIUMTEXT` 存 base64 会把
 * 列表响应、备份体积和慢查询一起拖垮——这也是这轮要改掉的东西。
 */
@Data
@TableName("sys_upload_file")
public class UploadFile {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 原始文件名（下载/展示用，不参与路径拼接） */
    private String fileName;

    /** 存储键：`yyyy/MM/uuid.ext`，不可猜且天然分目录 */
    private String fileKey;

    /** 对外访问地址：`/files/{fileKey}` */
    private String url;

    private String contentType;

    private Long sizeBytes;

    /** 业务用途：ID_CARD / LICENSE / AUTH_LETTER / ASSET_IMAGE / OTHER */
    private String bizType;

    private Long uploaderId;

    /** 缩略图存储键 `yyyy/MM/uuid.jpg`；为空表示没有（PDF / WebP / 生成失败）（v5.65） */
    private String thumbKey;

    /** 内容扫描结论：CLEAN / INFECTED / UNAVAILABLE（v5.65） */
    private String scanStatus;

    /** 扫描引擎：heuristic / clamav / none */
    private String scanEngine;

    private LocalDateTime scanAt;

    private LocalDateTime createdAt;
}
