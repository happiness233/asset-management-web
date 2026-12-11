package com.asset.module.cert.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

import java.time.LocalDateTime;

/** 认证中心的请求 / 响应体（都很小，集中在一个文件里，按用途分段） */
public final class CertDtos {

    private CertDtos() {
    }

    // ------------------------------------------------------------------
    //  用户端
    // ------------------------------------------------------------------

    /**
     * 提交个人实名。
     *
     * <p>两张证件照**必填**：只凭姓名和号码无法判断是不是本人，也无法核对证件与本人一致。
     * 材料的存储/访问由文件服务负责，这里只校验"有没有传"。
     */
    public record IdentitySubmitRequest(
            @NotBlank(message = "请填写真实姓名") String realName,

            @NotBlank(message = "请填写身份证号")
            @Pattern(regexp = "^\\d{17}[\\dXx]$", message = "身份证号格式不正确")
            String idCard,

            @NotBlank(message = "请上传身份证人像面照片") String idCardFrontUrl,

            @NotBlank(message = "请上传身份证国徽面照片") String idCardBackUrl
    ) {
    }

    /**
     * 我的认证状态。
     *
     * <p>身份证号**只返回脱敏值**：这个接口给页面渲染用，页面不需要、也不该拿到明文。
     */
    public record MyCertificationVO(
            String role,
            String userType,
            String identityStatus,
            String identityRejectReason,
            String realName,
            String idCardMasked,
            String idCardFrontUrl,
            String idCardBackUrl,
            LocalDateTime identitySubmittedAt,
            String enterpriseStatus,
            String rejectReason,
            String company,
            String creditCode,
            String contactTitle,
            String inviteCode,
            String licenseUrl,
            String authLetterUrl,
            LocalDateTime enterpriseSubmittedAt,
            String phone,
            LocalDateTime createdAt
    ) {
    }

    /**
     * 提交企业资质。
     *
     * <p>营业执照与授权委托书**必传**：一张证明"这家公司存在"，
     * 一张证明"提交材料的人有权代表这家公司"。少任何一张都不能过。
     */
    public record EnterpriseSubmitRequest(
            @NotBlank(message = "请填写单位名称（营业执照全称）") String company,

            @NotBlank(message = "请填写统一社会信用代码")
            // 字符集按 GB 32100：数字 + 除 I/O/S/V/Z 之外的大写字母（X 是合法字符，别排掉）
            @Pattern(regexp = "^[0-9ABCDEFGHJKLMNPQRTUWXY]{18}$",
                    message = "统一社会信用代码为 18 位，且不含 I/O/S/V/Z")
            String creditCode,

            String contactTitle,

            @NotBlank(message = "请上传营业执照扫描件") String licenseUrl,

            @NotBlank(message = "请上传经办人授权委托书") String authLetterUrl
    ) {
    }

    // ------------------------------------------------------------------
    //  后台
    // ------------------------------------------------------------------

    /** 审核结论：通过/驳回 + 原因（驳回必填） */
    public record IdentityReviewRequest(Boolean approved, String rejectReason, String remark) {
    }

    /**
     * 待审队列行（前端 {@code ReviewQueueRow}）。
     *
     * <p>{@code id} 是**账号 ID**，不是实名记录 ID：审核动作的对象是"这个人"，
     * 前端抽屉拿它去取账号详情、去提交结论。
     */
    public record ReviewQueueRow(
            Long id,
            String type,
            String title,
            String subtitle,
            LocalDateTime submittedAt,
            long waitHours,
            String extra
    ) {
    }

    /**
     * 企业资质申请记录（含历史）。
     *
     * <p>列表脱敏、且**不含材料地址**：营业执照 / 授权书 URL 只能由审核详情接口
     * 按需下发，不能跟着列表撒给所有能打开企业管理页的人。
     */
    public record EnterpriseApplicationVO(
            Long userId,
            String username,
            String company,
            String creditCodeMasked,
            String contactName,
            String contactPhoneMasked,
            String contactTitle,
            String status,
            java.time.LocalDateTime appliedAt,
            java.time.LocalDateTime reviewedAt,
            String rejectReason,
            long publishedCount,
            boolean materialsComplete,
            String identityStatus
    ) {
    }

    /** 审核中心的四类计数 */
    public record ReviewCountsVO(long identity, long enterprise, long asset, long consignment) {
        public long total() {
            return identity + enterprise + asset + consignment;
        }
    }

    /**
     * 后台用户详情（审核抽屉用）。
     *
     * <p>与列表的差别只有一处：这里会带证件照地址，但仍然**只给脱敏号码**。
     * 要看完整号码必须单独调用带审计的敏感信息接口，不能靠"返回字段多一点"糊过去。
     */
    public record AdminUserDetailVO(
            Long id,
            String username,
            String nickname,
            String realName,
            String phone,
            String role,
            String userType,
            String status,
            String identityStatus,
            String identityRejectReason,
            String idCardMasked,
            String idCardFrontUrl,
            String idCardBackUrl,
            LocalDateTime identitySubmittedAt,
            String enterpriseStatus,
            String company,
            String creditCode,
            String contactTitle,
            String inviteCode,
            /** 营业执照扫描件（审核抽屉要给全证据） */
            String licenseUrl,
            /** 经办人授权委托书 */
            String authLetterUrl,
            LocalDateTime enterpriseSubmittedAt,
            String enterpriseRejectReason,
            LocalDateTime createdAt
    ) {
    }
}
