package com.asset.module.invite.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 平台邀请码（表 {@code sys_invite_code}）。
 *
 * <p>企业注册的唯一准入凭证：没有邀请码不能自助注册企业账号，
 * 这是「平台定向邀请企业入驻」的体现，不是可绕过的表单校验。
 */
@Data
@TableName("sys_invite_code")
public class InviteCode {

    public static final String UNUSED = "UNUSED";
    public static final String USED = "USED";
    public static final String DISABLED = "DISABLED";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String code;

    /** 预分配给的意向企业（备注用，不参与校验） */
    private String companyHint;

    private String status;

    private Long usedBy;

    private LocalDateTime usedAt;

    /** 为空表示长期有效 */
    private LocalDateTime expireAt;

    private String remark;

    /** 作废原因（status=DISABLED 时必填，便于追责与解释） */
    private String voidReason;

    private LocalDateTime voidedAt;

    private Long voidedBy;

    /**
     * 逻辑删除：发错码 / 测试码从列表移除，数据仍留库备查。
     *
     * <p>加了 {@code @TableLogic} 后，注册校验查询也会自动排除已删除的码——
     * 删掉的码不能再被用来注册，这正是不物理删除的前提下想要的效果。
     */
    @TableLogic
    private Integer deleted;

    private LocalDateTime deletedAt;

    private Long createdBy;

    private LocalDateTime createdAt;
}
