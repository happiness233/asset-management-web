package com.asset.module.admin.service;

/**
 * 审计「对象类型」词表。
 *
 * <p>这个字段以前是随手写的中文（"用户"/"账号"/"资产"），同一类对象在不同服务里
 * 叫法不一样，日志页按对象筛的时候会漏。这里收成固定几个词，新代码一律引用常量。
 *
 * <p>词表只放**业务对象**：不要把动作写进来（"封禁"不是对象），也不要再造同义词
 * （"会员""用户""账号"三者混用会让统计失真）。
 */
public final class AuditTarget {

    private AuditTarget() {
    }

    /** 前台注册账号（个人 / 企业主体） */
    public static final String ACCOUNT = "账号";
    /** 后台管理员 */
    public static final String ADMIN = "管理员";
    /** 企业资质 */
    public static final String ENTERPRISE = "企业";
    /** 挂牌资产 */
    public static final String ASSET = "资产";
    /** 意向线索 */
    public static final String LEAD = "线索";
    /** 个人委托单 */
    public static final String CONSIGNMENT = "委托";
    /** 法拍场次 */
    public static final String AUCTION_SESSION = "法拍场次";
    /** 法拍报名 */
    public static final String AUCTION_SIGNUP = "法拍报名";
    /** 邀请码 */
    public static final String INVITE = "邀请码";
    /** 站内信（发给用户） */
    public static final String MESSAGE = "站内信";
    /** 后台协同消息 */
    public static final String NOTICE = "协同消息";
    /** 登录会话 */
    public static final String SESSION = "会话";
    /** 安全策略 */
    public static final String POLICY = "安全策略";
    /** 操作日志本身 */
    public static final String LOG = "操作日志";
    /** 行政区划 */
    public static final String REGION = "行政区划";
    /** 定时任务 */
    public static final String JOB = "定时任务";
    /** 客服工单 */
    public static final String TICKET = "工单";
    /** 审核材料（查看留痕用） */
    public static final String MATERIAL = "审核材料";
    /** 功能开关 */
    public static final String FEATURE = "功能开关";

    /** 密码找回申请 */
    public static final String RESET = "密码找回";
    /** 跨对象的系统级动作（恢复、策略等） */
    public static final String SYSTEM = "系统";
}
