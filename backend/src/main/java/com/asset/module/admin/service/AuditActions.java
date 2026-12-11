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

    // ---- v5.107：只读账号越权尝试的精确类型 ----
    // 以前被拒时直接写权限码（ASSET / USER / ADMIN），日志页只能显示原始大写串；
    // 这里补上"到底试了什么"的类型，未登记动作再统一落到 DENIED_WRITE。
    public static final String CHANGE_ASSET_STATUS = "CHANGE_ASSET_STATUS";
    public static final String APPROVAL_CANCEL = "APPROVAL_CANCEL";
    public static final String DENIED_WRITE = "DENIED_WRITE";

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
            PASSWORD_RESET_APPROVE, PASSWORD_RESET_REJECT, PASSWORD_RESET_DONE,
            CHANGE_ASSET_STATUS, APPROVAL_CANCEL, DENIED_WRITE);

    /**
     * 把 {@code @RequirePermission(action = "...")} 的中文动作翻成日志类型。
     *
     * <p>只在"只读被拒"这条链路用：正常业务由各 Service 自己写精确类型，
     * 这里要做的是把拦截器的通用权限码补成与实际动作一致的类型，
     * 否则操作日志里会出现一串 ASSET / USER / ADMIN，既不能筛选也不像人话。
     */
    public static String typeOfAction(String action) {
        if (action == null || action.isBlank()) return DENIED_WRITE;
        return switch (action.trim()) {
            // 账号治理
            case "封禁账号" -> BAN;
            case "解封账号" -> UNBAN;
            case "申请解封" -> REQUEST_UNBAN;
            case "复核解封申请" -> REVIEW_UNBAN;
            case "处理注销申请" -> REJECT_CANCEL;
            case "删除账号" -> DELETE_ACCOUNT;
            case "恢复账号" -> RESTORE_ACCOUNT;
            case "发送站内信" -> SEND_MESSAGE;
            // 管理员 / 会话 / 安全
            case "新增管理员" -> CREATE_ADMIN;
            case "修改管理员" -> UPDATE_ADMIN;
            case "停用或启用管理员" -> TOGGLE_ADMIN;
            case "强制停用管理员" -> FORCE_DISABLE_ADMIN;
            case "重置管理员密码" -> RESET_ADMIN_PWD;
            case "删除管理员" -> DELETE_ADMIN;
            case "吊销管理员会话", "退出其他设备" -> REVOKE_SESSION;
            case "生成离线恢复码" -> RECOVERY_CODE;
            case "修改安全策略" -> SECURITY_POLICY;
            case "发起敏感操作复核" -> APPROVAL_REQUEST;
            case "复核敏感操作" -> APPROVAL_REVIEW;
            case "撤回敏感操作复核" -> APPROVAL_CANCEL;
            case "导入行政区划" -> REGION_IMPORT;
            case "手动执行定时任务" -> JOB_RUN;
            case "调整功能开关" -> FEATURE_TOGGLE;
            case "清理操作日志" -> PURGE_LOGS;
            // 审核 / 认证
            case "审核实名认证" -> REVIEW_IDENTITY;
            case "审核企业资质" -> REVIEW_ENTERPRISE;
            case "查看完整敏感信息", "查看证件明文 / 完整手机号" -> REVEAL;
            case "查看证件照 / 营业执照", "查看证件照 / 权属证明" -> VIEW_MATERIAL;
            // 资产
            case "发布或编辑资产" -> SAVE_ASSET;
            case "变更资产状态" -> CHANGE_ASSET_STATUS;
            case "审核资产上架" -> REVIEW_ASSET;
            case "删除资产" -> DELETE_ASSET;
            case "批量删除资产", "清理超期回收站" -> BATCH_ASSET;
            case "彻底删除资产", "批量彻底删除资产" -> PURGE_ASSET;
            case "督促提交审核" -> REMIND_REVIEW;
            case "恢复资产" -> RESTORE_ASSET;
            case "标记资产成交" -> DEAL_ASSET;
            case "释放资产锁定" -> RELEASE_LOCK;
            // 线索
            case "变更线索状态" -> LEAD_STATUS;
            case "跟进线索" -> LEAD_FOLLOW;
            case "标记线索成交" -> DEAL_LEAD;
            case "删除线索", "批量删除线索" -> DELETE_LEAD;
            case "分配线索" -> BATCH_LEAD;
            // 委托 / 法拍 / 邀请码 / 客服 / 密码找回
            case "受理委托申请" -> CONSIGN_ACCEPT;
            case "核验个人委托" -> REVIEW_CONSIGNMENT;
            case "审核法拍报名" -> REVIEW_AUCTION_SIGNUP;
            case "录入法拍结果" -> AUCTION_RESULT;
            case "重新开拍" -> REOPEN_AUCTION;
            case "删除法拍场次" -> DELETE_AUCTION;
            case "生成邀请码" -> GENERATE_INVITE;
            case "作废邀请码" -> VOID_INVITE;
            case "删除邀请码" -> DELETE_INVITE;
            case "认领客服工单" -> CS_ASSIGN;
            case "回复客服工单" -> CS_REPLY;
            case "关闭客服工单" -> CS_CLOSE;
            case "重开客服工单" -> CS_REOPEN;
            case "核实密码找回申请" -> PASSWORD_RESET_APPROVE;
            case "驳回密码找回申请" -> PASSWORD_RESET_REJECT;
            case "查看实名材料" -> VIEW_MATERIAL;
            default -> DENIED_WRITE;
        };
    }

    /** 对象类型也要跟着动作走；"接口 / PUT /api/..."对审计没有可读性。 */
    public static String targetTypeOfAction(String action) {
        if (action == null || action.isBlank()) return "系统";
        return switch (action.trim()) {
            case "封禁账号", "解封账号", "申请解封", "复核解封申请", "处理注销申请",
                    "删除账号", "恢复账号", "发送站内信", "审核实名认证" -> "账号";
            case "查看完整敏感信息", "查看实名材料", "查看证件明文 / 完整手机号",
                    "查看证件照 / 营业执照", "查看证件照 / 权属证明" -> "审核材料";
            case "新增管理员", "修改管理员", "停用或启用管理员", "强制停用管理员",
                    "重置管理员密码", "删除管理员", "吊销管理员会话", "退出其他设备",
                    "生成离线恢复码", "发起敏感操作复核", "复核敏感操作", "撤回敏感操作复核" -> "管理员";
            case "修改安全策略" -> "安全策略";
            case "导入行政区划" -> "行政区划";
            case "手动执行定时任务" -> "定时任务";
            case "调整功能开关" -> "功能开关";
            case "清理操作日志" -> "操作日志";
            case "审核企业资质" -> "企业";
            case "发布或编辑资产", "变更资产状态", "审核资产上架", "删除资产", "批量删除资产",
                    "彻底删除资产", "批量彻底删除资产", "清理超期回收站", "督促提交审核",
                    "恢复资产", "标记资产成交", "释放资产锁定" -> "资产";
            case "变更线索状态", "跟进线索", "标记线索成交", "删除线索", "批量删除线索",
                    "分配线索" -> "线索";
            case "受理委托申请", "核验个人委托" -> "委托";
            case "审核法拍报名" -> "法拍报名";
            case "录入法拍结果", "重新开拍", "删除法拍场次" -> "法拍场次";
            case "生成邀请码", "作废邀请码", "删除邀请码" -> "邀请码";
            case "认领客服工单", "回复客服工单", "关闭客服工单", "重开客服工单" -> "工单";
            case "核实密码找回申请", "驳回密码找回申请" -> "账号";
            default -> "系统";
        };
    }

    /** 是否是我们登记过的类型（历史日志归一化时用） */
    public static boolean contains(String type) {
        return type != null && ALL.contains(type);
    }
}
