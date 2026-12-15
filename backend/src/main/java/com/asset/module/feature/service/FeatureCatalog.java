package com.asset.module.feature.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 功能开关清单与路径映射（**唯一事实源**）。
 *
 * <p>为什么写在代码里而不是做一张"功能表"：功能码只在有接口时才有意义，
 * 新功能必然伴随新接口与新代码。放到库里就得两边维护，最后一定不一致。
 * 库里只存状态（{@code sys_feature_switch}），名称/父子/分组都以这里为准。
 *
 * <p>四条约定：
 * <ol>
 *   <li><b>父级短路</b>：父功能停用时子功能一并失效，不需要逐个改；</li>
 *   <li><b>子功能只在有独立接口时才拆</b>——同一接口靠参数区分的"子功能"，
 *       开关会随代码漂移，不加；</li>
 *   <li><b>规则按顺序匹配，先匹配先生效</b>：更具体的路径要写在前面；</li>
 *   <li><b>角色相关功能用 {@link #forRole}</b>：个人与企业各自有独立开关，
 *       规则里统一写"个人码"，企业账号请求时自动换成企业码，
 *       这样停用个人认证中心不会连带停掉企业的。</li>
 * </ol>
 */
public final class FeatureCatalog {

    public static final String ON = "ON";
    public static final String READONLY = "READONLY";
    public static final String OFF = "OFF";

    /** scope：前台可见 / 后台 / 两边 —— 决定把状态下发给谁 */
    public static final String SCOPE_PORTAL = "PORTAL";
    public static final String SCOPE_ADMIN = "ADMIN";
    public static final String SCOPE_BOTH = "BOTH";

    /** 管理页的分组（Tab）。一个功能可以同时出现在多个分组里，但父级链只有一条 */
    public static final String TAB_PORTAL = "PORTAL";
    public static final String TAB_ADMIN = "ADMIN";
    public static final String TAB_CS = "CS";

    private static final Set<String> TABS_PORTAL = Set.of(TAB_PORTAL);
    private static final Set<String> TABS_ADMIN = Set.of(TAB_ADMIN);
    /** 客服能力：既在前台/后台各自的页面上出现，也汇总到「客服」分组统一管理 */
    private static final Set<String> TABS_PORTAL_CS = Set.of(TAB_PORTAL, TAB_CS);
    private static final Set<String> TABS_ADMIN_CS = Set.of(TAB_ADMIN, TAB_CS);

    /** 个人 / 企业：用于角色相关功能的码选择 */
    public static final String ROLE_PERSONAL = "PERSONAL";
    public static final String ROLE_ENTERPRISE = "ENTERPRISE";

    /** 一个功能：code、展示名、父功能码（可空）、作用范围、一句话说明、管理页分组 */
    public record Def(String code, String name, String parent, String scope, String desc,
                      Set<String> tabs) {}

    /** 一条拦截规则：HTTP 方法（* = 全部）+ Ant 路径 + 功能码 */
    public record Rule(String method, String pattern, String code) {}

    /**
     * 「敏感读」功能：接口虽然是 GET，但语义是"读取敏感数据"，不是"浏览页面"。
     *
     * <p>对它们"只读"没有意义——`READONLY` 只放 GET，设成只读等于没停。
     * 这类功能只能启用/停用，置为 READONLY 时按 OFF 处理。
     */
    public static final Set<String> SENSITIVE_READ = Set.of("ADMIN_REVEAL");

    /**
     * 「下发敏感材料」的 GET 接口（v5.106）：证件照、营业执照、授权委托书、权属证明的图片地址。
     *
     * <p>与 {@link #SENSITIVE_READ} 的区别：那一组按**功能码**识别（命中规则即敏感），
     * 这一组按**路径**识别——因为这些接口本来的开关是审核 / 用户管理，跟「查看明文」不是一回事。
     * 只读账号不该借"审核"之名拿到证件照；这些路径单独收口，不影响原开关语义。
     *
     * <p>顺序有关：先用 GET 精确匹配，避免 `/api/admin/listings/review` 被通配规则误判。
     */
    public static final String[][] SENSITIVE_MATERIAL_GETS = {
            {"GET", "/api/admin/identities/*"}           // 实名审核抽屉：证件正反面（唯一入口，整个接口就是取材料）
    };

    // 说明：账号详情 / 资产审核队列也带材料，但还返回业务数据（意向、收藏、资产状态），
    // 只读账号仍需要看。这几处**不整体 403**，而是在 Service 层把材料字段置空，
    // 判断依据是 AuthContext.get().readOnly()，无需在 FeatureCatalog 登记路径。

    /**
     * 角色相关功能：同一批页面个人与企业都进，但**各自有独立开关**。
     *
     * <p>为什么不做成"一个开关共用"：共用一个的话，运营想只停企业认证中心时做不到，
     * 停了个人也一起停——这正是要避免的耦合。
     *
     * <p>结构：组 → (角色 → 功能码)。判定时按当前账号的 `user_type` 换码。
     */
    public static final Map<String, Map<String, String>> ROLE_VARIANTS = Map.of(
            "CERT", Map.of(ROLE_PERSONAL, "USER_CERT", ROLE_ENTERPRISE, "ENT_CERT"),
            "CS", Map.of(ROLE_PERSONAL, "USER_CS", ROLE_ENTERPRISE, "ENT_CS"),
            "PROFILE", Map.of(ROLE_PERSONAL, "USER_PROFILE", ROLE_ENTERPRISE, "ENT_PROFILE")
    );

    /**
     * 关联约束：某些功能的可用性还取决于**另一个**开关。
     *
     * <p>「提交意向」「抢先锁定」都发生在资产详情页上——资产专区只读时，
     * 详情页还能看，但"再提交一条意向"没有意义，也不该绕开：
     * 运营把资产专区设成只读，本意就是"资产相关的一切先停写"。
     *
     * <p>只约束两个**写动作**，不约束它们的父级 `LEAD_INTENT`：
     * 「我的意向」属于个人中心，只读期间用户仍应能查看与取消自己的意向。
     *
     * <p>判定时取本码链与关联码链中**最严重**的一档。
     */
    public static final Map<String, Set<String>> RELATED = Map.of(
            "INTENT_SUBMIT", Set.of("ASSET_ZONE"),
            "ASSET_LOCK", Set.of("ASSET_ZONE")
    );

    /** 该功能额外依赖的开关（可能为空） */
    public static Set<String> relatedOf(String code) {
        return RELATED.getOrDefault(code, Set.of());
    }

    public static final List<Def> ALL = List.of(
            // ================= 前台 =================
            // ---- 资产专区：一个父级 + 三种发布形式 ----
            // 前台导航把它们收在「资产专区」下拉里，开关也按同一层级组织，
            // 否则运营在后台看到的是"资产大厅"、在前台看到的是"资产专区"，对不上。
            new Def("ASSET_ZONE", "资产专区", null, SCOPE_PORTAL,
                    "资产大厅 / 出售 / 招商的父级；停用后整块入口一并失效", TABS_PORTAL),
            new Def("PORTAL_HALL", "资产大厅", "ASSET_ZONE", SCOPE_PORTAL,
                    "前台资产列表与详情；停用后整站看不到在售资产", TABS_PORTAL),
            new Def("PORTAL_SALE", "出售", "ASSET_ZONE", SCOPE_PORTAL,
                    "出售类资产；停用后列表与推荐里不再出现出售资产，详情仍可直达", TABS_PORTAL),
            new Def("PORTAL_INVEST", "招商", "ASSET_ZONE", SCOPE_PORTAL,
                    "招商类资产；停用后列表与推荐里不再出现招商资产，详情仍可直达", TABS_PORTAL),

            new Def("FORECLOSURE", "法拍专区", null, SCOPE_PORTAL,
                    "法拍场次、报名与结果公示", TABS_PORTAL),
            new Def("AUCTION_SIGNUP", "法拍报名", "FORECLOSURE", SCOPE_PORTAL,
                    "报名与资格提交；场次与结果仍然可看", TABS_PORTAL),

            new Def("LEAD_INTENT", "意向与锁定", null, SCOPE_PORTAL,
                    "提交意向、我的意向；锁定是它的子功能", TABS_PORTAL),
            new Def("INTENT_SUBMIT", "提交意向", "LEAD_INTENT", SCOPE_PORTAL,
                    "资料留资入口；停用后详情页不能提交意向", TABS_PORTAL),
            new Def("ASSET_LOCK", "抢先锁定", "LEAD_INTENT", SCOPE_PORTAL,
                    "排他锁定与取消；风控规则调整时最先停", TABS_PORTAL),

            // ---- 站点准入：所有"能不能进站点"的入口控制都挂这里 ----
            // 父级管总闸：停用时下辖全部入口一并失效；子项可单独停一类。
            // 目前下辖注册（个人/企业）；维护页、登录等入口将来也归这一组——
            // 所以名字取大一点，避免以后再改码。注意登录开关一旦加进来，
            // 必须保留 SYSTEM 穿透或应急入口，否则关掉后管理员也进不来改。
            new Def("SITE_ACCESS", "站点准入", null, SCOPE_PORTAL,
                    "站点入口总闸：注册与登录的父级；停用后入口一并失效。站点维护是独立配置，不在此列", TABS_PORTAL),
            new Def("REGISTER_CONTROL", "注册停用", "SITE_ACCESS", SCOPE_PORTAL,
                    "注册入口的分组总闸：下辖个人 / 企业注册，停用时两类注册一并关闭", TABS_PORTAL),
            new Def("REGISTER_PERSONAL", "用户注册", "REGISTER_CONTROL", SCOPE_PORTAL,
                    "个人账号注册入口；停用后个人不能注册，登录与已有账号不受影响", TABS_PORTAL),
            new Def("REGISTER_ENTERPRISE", "企业注册", "REGISTER_CONTROL", SCOPE_PORTAL,
                    "企业账号注册入口；停用后企业不能注册，登录与已有企业账号不受影响", TABS_PORTAL),
            // 登录停用后 SYSTEM 仍可登录（进后台改开关），匿名应急恢复通道照常可用。
            new Def("SITE_LOGIN", "登录", "SITE_ACCESS", SCOPE_PORTAL,
                    "账号登录入口；停用后普通账号不能登录，SYSTEM 管理员与应急恢复通道不受影响", TABS_PORTAL),

            // ---- 用户中心（个人）：委托 / 认证 / 客服 / 资料 ----
            new Def("USER_CENTER", "用户", null, SCOPE_PORTAL,
                    "个人中心整体入口：我的委托、认证中心、我的客服、账号资料", TABS_PORTAL),
            new Def("CONSIGNMENT", "我的委托", "USER_CENTER", SCOPE_PORTAL,
                    "个人委托申请与委托单管理", TABS_PORTAL),
            new Def("CONSIGNMENT_APPLY", "提交委托申请", "CONSIGNMENT", SCOPE_PORTAL,
                    "只停新提交；已有委托单仍可查看、撤回与删除", TABS_PORTAL),
            new Def("USER_CERT", "认证中心", "USER_CENTER", SCOPE_PORTAL,
                    "个人实名认证；停用后未实名用户无法留资（实名是留资/锁定/报名的前置）", TABS_PORTAL),
            new Def("USER_CS", "我的客服", "USER_CENTER", SCOPE_PORTAL,
                    "个人与客服的对话入口", TABS_PORTAL_CS),
            new Def("USER_PROFILE", "账号资料", "USER_CENTER", SCOPE_PORTAL,
                    "改昵称、改密码、注销申请、安全设置", TABS_PORTAL),

            // ---- 企业中心：我发布的资产 / 认证 / 客服 / 资料 ----
            new Def("ENTERPRISE_CENTER", "企业", null, SCOPE_PORTAL,
                    "企业中心整体入口：我发布的资产、认证中心、我的客服、账号资料", TABS_PORTAL),
            new Def("ENTERPRISE_PUBLISH", "我发布的资产", "ENTERPRISE_CENTER", SCOPE_PORTAL,
                    "企业自己发布与管理资产", TABS_PORTAL),
            new Def("ENTERPRISE_PUBLISH_APPLY", "发布新资产", "ENTERPRISE_PUBLISH", SCOPE_PORTAL,
                    "只停新建；已有资产仍可查看、编辑、提交审核与上下架", TABS_PORTAL),
            new Def("ENT_CERT", "认证中心", "ENTERPRISE_CENTER", SCOPE_PORTAL,
                    "企业资质认证：看状态与提交资质；停用后未通过资质的企业不能发布", TABS_PORTAL),
            new Def("ENT_CS", "我的客服", "ENTERPRISE_CENTER", SCOPE_PORTAL,
                    "企业与客服的对话入口", TABS_PORTAL_CS),
            new Def("ENT_PROFILE", "账号资料", "ENTERPRISE_CENTER", SCOPE_PORTAL,
                    "改昵称、改密码、注销申请、安全设置", TABS_PORTAL),

            // ================= 后台 =================
            new Def("ADMIN_LISTING_EDIT", "资产新建/编辑", null, SCOPE_ADMIN,
                    "后台发布表单写入、上下架与删除；审核与成交另有开关", TABS_ADMIN),
            new Def("ADMIN_REVIEW", "资产审核", null, SCOPE_ADMIN,
                    "审核通过/驳回与督促审核；停用后审核队列只读", TABS_ADMIN),
            new Def("ADMIN_BATCH", "批量操作", null, SCOPE_ADMIN,
                    "批量上下架/删除/彻底删除/线索批量分配", TABS_ADMIN),
            new Def("ADMIN_DEAL", "标记成交", null, SCOPE_ADMIN,
                    "成交会联动锁定与线索，改链路时单独停", TABS_ADMIN),
            new Def("ADMIN_REVEAL", "查看证件明文", null, SCOPE_ADMIN,
                    "查看完整手机号/身份证；合规收紧时先关", TABS_ADMIN),

            // ================= 客服（跨前后台统一管理） =================
            new Def("CS_ADMIN", "客服工作台", null, SCOPE_ADMIN,
                    "后台坐席的认领、回复与关闭；用户端客服另有独立开关", TABS_ADMIN_CS)
    );

    /**
     * 路径映射。顺序即优先级：先把更具体的规则写在前面。
     *
     * <p>{@code *} 是 Ant 的单段通配，{@code **} 是多段。
     *
     * <p>认证中心 / 我的客服 / 账号资料 三处写的是**个人码**：企业账号请求时
     * 由 {@link #forRole(String, String)} 换成企业码，两边的开关互不影响。
     */
    public static final List<Rule> RULES = List.of(
            // ---- 前台：子功能优先 ----
            new Rule("POST", "/api/portal/leads", "INTENT_SUBMIT"),
            new Rule("*", "/api/portal/listings/*/lock", "ASSET_LOCK"),
            new Rule("*", "/api/portal/listings/*/lock/**", "ASSET_LOCK"),
            new Rule("*", "/api/portal/my/locks/**", "ASSET_LOCK"),
            new Rule("POST", "/api/portal/auction-signups", "AUCTION_SIGNUP"),
            // 认证中心：个人码；企业账号自动换 ENT_CERT（父级是 ENTERPRISE_CENTER）。
            // 企业资质提交（POST /certification/enterprise）也走这条：
            // 该页面除"提交"外没有别的写操作，父级设只读就能做到"能看不能交"，
            // 不需要再单独拆一个"资质申请"开关。
            // 认证中心：个人码；企业账号自动换 ENT_CERT（父级是 ENTERPRISE_CENTER）
            new Rule("*", "/api/portal/my/certification/**", "USER_CERT"),
            // 账号资料：改密、注销都归这里。停用后这些写操作一律 423。
            // 不会因此永久失去改密能力——忘记密码是独立通道（人工核实 + 一次性重置码），
            // 不受功能开关约束。早期只拦注销、放行改密，结果是"停用后照样能改密"，
            // 与运营"维护中"的预期不符，已改正。
            new Rule("PUT", "/api/portal/my/password", "USER_PROFILE"),
            new Rule("POST", "/api/portal/my/password/code", "USER_PROFILE"),
            new Rule("PUT", "/api/portal/my/profile", "USER_PROFILE"),
            new Rule("POST", "/api/portal/my/phone/code", "USER_PROFILE"),
            new Rule("PUT", "/api/portal/my/phone", "USER_PROFILE"),
            new Rule("POST", "/api/portal/my/cancel-request", "USER_PROFILE"),
            new Rule("POST", "/api/portal/my/cancel-withdraw", "USER_PROFILE"),
            new Rule("*", "/api/portal/my/leads/**", "LEAD_INTENT"),
            new Rule("*", "/api/portal/auction-sessions/**", "FORECLOSURE"),
            new Rule("*", "/api/portal/my/auction-signups/**", "FORECLOSURE"),
            // 接口总开关挂在父级「资产专区」上：资产大厅/出售/招商共用同一列表接口，
            // 只有整块停用时才 423；单独停某个子项由服务层过滤（见 PortalListingService）
            new Rule("*", "/api/portal/listings/**", "ASSET_ZONE"),
            // 新发布单独一档：POST 基路径 = 新建；编辑走 PUT /{id}，提交审核/上下架走子路径，
            // 都归父级 ENTERPRISE_PUBLISH，所以"停新发布"不影响已有资产的维护
            new Rule("POST", "/api/portal/my/listings", "ENTERPRISE_PUBLISH_APPLY"),
            new Rule("*", "/api/portal/my/listings/**", "ENTERPRISE_PUBLISH"),
            new Rule("*", "/api/portal/my/consignments/**", "CONSIGNMENT"),
            // 客服：用户侧按角色换码（个人 USER_CS / 企业 ENT_CS），后台工作台独立
            new Rule("*", "/api/cs/**", "USER_CS"),
            new Rule("*", "/api/admin/cs/**", "CS_ADMIN"),

            // ---- 后台 ----
            // 顺序要紧：先具体后笼统。`*` 是单段，所以 /{id}/status 这类两段路径
            // 不会被 DELETE /listings/* 或 PUT /listings/* 命中——早期只写了单段规则，
            // 上架/下架/审核/删除都没被任何开关覆盖
            new Rule("*", "/api/admin/listings/batch-*", "ADMIN_BATCH"),
            new Rule("*", "/api/admin/leads/batch-*", "ADMIN_BATCH"),
            new Rule("POST", "/api/admin/listings/purge-expired", "ADMIN_BATCH"),
            new Rule("*", "/api/admin/listings/*/purge", "ADMIN_BATCH"),
            new Rule("*", "/api/admin/listings/*/deal", "ADMIN_DEAL"),
            // 释放锁定会让资产重新对外开放，属成交链路，跟着成交开关一起停
            new Rule("*", "/api/admin/listings/*/release-lock", "ADMIN_DEAL"),
            new Rule("*", "/api/admin/listings/*/status", "ADMIN_LISTING_EDIT"),
            new Rule("*", "/api/admin/listings/*/restore", "ADMIN_LISTING_EDIT"),
            new Rule("*", "/api/admin/listings/*/review", "ADMIN_REVIEW"),
            new Rule("*", "/api/admin/listings/*/remind-review", "ADMIN_REVIEW"),
            new Rule("GET", "/api/admin/listings/review", "ADMIN_REVIEW"),
            new Rule("POST", "/api/admin/listings", "ADMIN_LISTING_EDIT"),
            new Rule("PUT", "/api/admin/listings/*", "ADMIN_LISTING_EDIT"),
            new Rule("DELETE", "/api/admin/listings/*", "ADMIN_LISTING_EDIT"),
            new Rule("GET", "/api/admin/identities/*/sensitive", "ADMIN_REVEAL")
    );

    private FeatureCatalog() {
    }

    public static Optional<Def> find(String code) {
        return ALL.stream().filter(d -> d.code().equals(code)).findFirst();
    }

    /**
     * 按账号类型换用对应的功能码。
     *
     * <p>例：规则命中 `USER_CERT`，来的是企业账号 → 返回 `ENT_CERT`。
     * 不在任何角色组里的码原样返回；userType 为空（未登录 / 管理员）也原样返回。
     */
    public static String forRole(String code, String userType) {
        if (code == null || userType == null) return code;
        for (Map<String, String> group : ROLE_VARIANTS.values()) {
            if (group.containsValue(code)) {
                String mapped = group.get(userType);
                return mapped == null ? code : mapped;
            }
        }
        return code;
    }

    /** 自身 + 所有祖先（父 → 子顺序），用于"父级停用则子级失效" */
    public static List<String> chain(String code) {
        List<String> chain = new ArrayList<>();
        String cursor = code;
        int guard = 0;
        while (cursor != null && guard++ < 8) {
            chain.add(cursor);
            cursor = find(cursor).map(Def::parent).orElse(null);
        }
        return chain;
    }

    /** 严重程度：OFF > READONLY > ON，取整条链上最严重的一档 */
    public static int severity(String state) {
        if (OFF.equals(state)) return 2;
        if (READONLY.equals(state)) return 1;
        return 0;
    }

    public static boolean validState(String state) {
        return ON.equals(state) || READONLY.equals(state) || OFF.equals(state);
    }
}
