package com.asset.module.lead.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 跟进记录（表 {@code lead_follow}）。
 *
 * <p>只追加、不修改：跟进是过程证据，改一条等于改历史。
 * 需要纠正时新增一条，而不是覆盖旧记录。
 */
@Data
@TableName("lead_follow")
public class LeadFollow {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long leadId;

    private String content;

    /** PHONE / WECHAT / VISIT / OTHER */
    private String followType;

    private LocalDateTime nextTime;

    /** 本次跟进后的线索状态 */
    private String statusAfter;

    private Long operatorId;

    private String operatorName;

    private LocalDateTime createdAt;
}
