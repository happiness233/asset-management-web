package com.asset.security;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 管理员的模块级权限点（与前端 constants/adminPermissions.ts 一一对应）。
 *
 * <p>为什么是「模块级」而不是「按钮级」：
 * 运营的实际分工是按模块切的（谁审资质、谁跟线索），按钮级授权维护成本高、
 * 一旦新增按钮就要同步改权限表，反而容易出现漏授权。
 *
 * <p>SYSTEM / SUPER 不走这张表：SYSTEM 只做账号治理与审计（见
 * {@link AdminPermissionInterceptor} 的职责分离校验），SUPER 拥有全部模块。
 */
public enum AdminPermission {
    REVIEW("审核中心"),
    ASSET("资产与发布"),
    LEAD("线索管理"),
    AUCTION("法拍场次"),
    USER("用户管理"),
    ENTERPRISE("企业管理"),
    CONSIGN("委托审核"),
    INVITE("邀请码管理"),
    LOG("操作日志"),
    SERVICE("客服工作台"),
    ADMIN("管理员治理"),
    /** 功能开关：迭代期间停用某个功能，一人失误就可能全站停摆，默认只给 SYSTEM */
    FEATURE("功能开关");

    private final String label;

    AdminPermission(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** 运营管理员默认权限：除账号治理与功能开关外的全部业务模块 */
    public static Set<AdminPermission> defaultForAdmin() {
        Set<AdminPermission> set = new LinkedHashSet<>(Arrays.asList(values()));
        set.remove(ADMIN);
        set.remove(FEATURE);
        return set;
    }
}
