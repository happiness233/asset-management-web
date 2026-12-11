package com.asset.module.file.mapper;

import com.asset.module.file.entity.UploadFile;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/** 上传文件元数据 Mapper */
@Mapper
public interface UploadFileMapper extends BaseMapper<UploadFile> {
}
