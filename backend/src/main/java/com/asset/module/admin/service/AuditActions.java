package com.asset.module.admin.service;

import java.util.Set;

/**
 * 审计「操作类型」词表（与前端 `OperationType` / `TYPE_META` 一一对应）。
 *
 * <p>为什么要有这份清单：类型是**精确筛选项**，随便造一个新词，日志页的
 * 「操作类型」下拉里就没有它，前端只能把原始大写字母当标签显示，看着像乱码；
 * 按类型筛选也筛不到。所以新增动作时，这里和前端 `TYPE_META` 必须同时登记。
 *
 * <p>{@link AdminOperationLogger} 在写入时比对 {@link #ALL}，未登记只告警不拦截——
 * 审计宁可少一个漂亮标签，也不能因为校验把业务搞挂。
 */
public final class AuditActions {

    private AuditActions() {
    }

    // ---- 用户 / 账号治理 ----
    public static final String REQUEST_UNBAN = "REQUEST_UNBAN";
    public static final String BAN = "BAN";
    public static final String UNBAN = "UNBAN";
    public static final String REVIEW_UNBAN = "REVIEW_UNBAN";
    public static final String REJECT_CANCEL = "REJECT_CANCEL";
    public static final String DELETE_ACCOUNT = "DELETE_ACCOUNT";
    public static final String RESTORE_ACCOUNT = "RESTORE_ACCOUNT";
    public static final String SEND_MESSAGE = "SEND_MESSAGE";

    // ---- 企业 / 实名 ----
    public static final String REVIEW_ENTERPRISE = "REVIEW_ENTERPRISE";
    public static final String REVIEW_IDENTITY = "REVIEW_IDENTITY";

    // ---- 资产 ----
    public static final String SAVE_ASSET = "SAVE_ASSET";
    public static final String PUBLISH_ASSET = "PUBLISH_ASSET";
    public static final String CLOSE_ASSET = "CLOSE_ASSET";
    public static final String REVIEW_ASSET = "REVIEW_ASSET";
    public static final String OFFLINE_ASSET = "OFFLINE_ASSET";
    public static final String DELETE_ASSET = "DELETE_ASSET";
    public static final String RESTORE_ASSET = "RESTORE_ASSET";
    public static final String PURGE_ASSET = "PURGE_ASSET";
    public static final String BATCH_ASSET = "BATCH_ASSET";
    public static final String DEAL_ASSET = "DEAL_ASSET";
    public static final String LOCK_ASSET = "LOCK_ASSET";
    public static final String RELEASE_LOCK = "RELEASE_LOCK";
    public static final String REMIND_REVIEW = "REMIND_REVIEW";

    // ---- 线索 ----
    public static final String LEAD_STATUS = "LEAD_STATUS";
    public static final String LEAD_FOLLOW = "LEAD_FOLLOW";
    public static final String DEAL_LEAD = "DEAL_LEAD";
    public static final String DELETE_LEAD = "DELETE_LEAD";
    public static final String BATCH_LEAD = "BATCH_LEAD";

    // ---- 委托 ----
    public static final String CONSIGN_ACCEPT = "CONSIGN_ACCEPT";
    public static final String REVIEW_CONSIGNMENT = "REVIEW_CONSIGNMENT";

    // ---- 法拍 ----
    public static final String REVIEW_AUCTION_SIGNUP = "REVIEW_AUCTION_SIGNUP";
    public static final String AUCTION_RESULT = "AUCTION_RESULT";
    public static final String REOPEN_AUCTION = "REOPEN_AUCTION";
    public static final String DELETE_AUCTION = "DELETE_AUCTION";

    // ---- 管理员 / 权限 / 安全 ----
    public static final String CREATE_ADMIN = "CREATE_ADMIN";
    public static final String UPDATE_ADMIN = "UPDATE_ADMIN";
    public static final String TOGGLE_ADMIN = "TOGGLE_ADMIN";
    public static final String FORCE_DISABLE_ADMIN = "FORCE_DISABLE_ADMIN";
    public static final String RESET_ADMIN_PWD = "RESET_ADMIN_PWD";
    public static final String DELETE_ADMIN = "DELETE_ADMIN";
    public static final String SECURITY_POLICY = "SECURITY_POLICY";
    public static final String APPROVAL_REQUEST = "APPROVAL_REQUEST";
    public static final String APPROVAL_REVIEW = "APPROVAL_REVIEW";
    public static final String RECOVERY_CODE = "RECOVERY_CODE";
    public static final String RECOVER_SYSTEM = "RECOVER_SYSTEM";
    public static final String REVOKE_SESSION = "REVOKE_SESSION";
    public static final String MFA_BIND = "MFA_BIND";
    public static final String MFA_UNBIND = "MFA_UNBIND";
    public static final String MFA_RECOVERY_REGENERATE = "MFA_RECOVERY_REGENERATE";
    public static final String MFA_RECOVERY_USED = "MFA_RECOVERY_USED";
    public static final String MFA_TRUST_DEVICE = "MFA_TRUST_DEVICE";
    public static final String MFA_TRUST_REVOKE = "MFA_TRUST_REVOKE";
    public static final String MFA_DEVICE_IP_CHANGED = "MFA_DEVICE_IP_CHANGED";

    // ---- 邀请码 / 消息 / 系统维护 ----
    public static final String GENERATE_INVITE = "GENERATE_INVITE";
    public static final String VOID_INVITE = "VOID_INVITE";
    public static final String DELETE_INVITE = "DELETE_INVITE";
    public static final String ADMIN_NOTICE = "ADMIN_NOTICE";
    public static final String JOB_RUN = "JOB_RUN";
    public static final String REGION_IMPORT = "REGION_IMPORT";
    public static final String PURGE_LOGS = "PURGE_LOGS";
    public static final String VIEW_MATERIAL = "VIEW_MATERIAL";
    public static final String REVEAL = "REVEAL";
    // ---- 客服工单 ----
    public static final String CS_ASSIGN = "CS_ASSIGN";
    public static final String CS_REPLY = "CS_REPLY";
    public static final String CS_CLOSE = "CS_CLOSE";
    public static final String CS_REOPEN = "CS_REOPEN";
    // ---- 功能开关 ----
    public static final String FEATURE_TOGGLE = "FEATURE_TOGGLE";
    // ---- 密码找回 ----
    public static final String PASSWORD_RESET_APPROVE = "PASSWORD_RESET_APPROVE";
    public static final String PASSWORD_RESET_REJECT = "PASSWORD_RESET_REJECT";
    public static final String PASSWORD_RESET_DONE = "PASSWORD_RESET_DONE";

    /** 全部已登记类型（新增动作时必须同步这里与前端 TYPE_META） */
    public static final Set<String> ALL = Set.of(
            REQUEST_UNBAN, BAN, UNBAN, REVIEW_UNBAN, REJECT_CANCEL, DELETE_ACCOUNT, RESTORE_ACCOUNT, SEND_MESSAGE,
            REVIEW_ENTERPRISE, REVIEW_IDENTITY,
            SAVE_ASSET, PUBLISH_ASSET, CLOSE_ASSET, REVIEW_ASSET, OFFLINE_ASSET,
            DELETE_ASSET, RESTORE_ASSET, PURGE_ASSET, BATCH_ASSET,
            DEAL_ASSET, LOCK_ASSET, RELEASE_LOCK, REMIND_REVIEW,
            LEAD_STATUS, LEAD_FOLLOW, DEAL_LEAD, DELETE_LEAD, BATCH_LEAD,
            CONSIGN_ACCEPT, REVIEW_CONSIGNMENT,
            REVIEW_AUCTION_SIGNUP, AUCTION_RESULT, REOPEN_AUCTION, DELETE_AUCTION,
            CREATE_ADMIN, UPDATE_ADMIN, TOGGLE_ADMIN, FORCE_DISABLE_ADMIN, RESET_ADMIN_PWD, DELETE_ADMIN,
            SECURITY_POLICY, APPROVAL_REQUEST, APPROVAL_REVIEW, RECOVERY_CODE, RECOVER_SYSTEM,
            REVOKE_SESSION, MFA_BIND, MFA_UNBIND, MFA_RECOVERY_REGENERATE, MFA_RECOVERY_USED, MFA_TRUST_DEVICE, MFA_TRUST_REVOKE, MFA_DEVICE_IP_CHANGED,
            GENERATE_INVITE, VOID_INVITE, DELETE_INVITE, ADMIN_NOTICE,
            JOB_RUN, REGION_IMPORT, PURGE_LOGS, VIEW_MATERIAL, REVEAL,
            CS_ASSIGN, CS_REPLY, CS_CLOSE, CS_REOPEN, FEATURE_TOGGLE,
            PASSWORD_RESET_APPROVE, PASSWORD_RESET_REJECT, PASSWORD_RESET_DONE);
}
