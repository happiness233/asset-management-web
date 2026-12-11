package com.asset.module.admin.dto;

/**
 * 账号治理动作的请求体（封禁 / 注销复核 / 解封复核 / 发消息共用）。
 *
 * <p>全部字段可选：不同动作只用其中几个，没必要为每个动作造一个 DTO，
 * 但**校验放在 Service 里按动作分别做**（封禁必须有 reason、驳回必须有 remark），
 * 不靠前端按钮是否禁用。
 */
public record AccountActionRequest(
        /** 封禁 / 删除原因 */
        String reason,
        /** 是否连带下架其在售资产（默认 true） */
        Boolean offlineAssets,
        /** 复核结论：true 通过 / false 驳回 */
        Boolean approved,
        /** 复核意见（驳回原因） */
        String remark,
        /** 站内信标题 */
        String title,
        /** 站内信内容 */
        String content,
        /** 站内信分类：SYSTEM / ENTERPRISE / … */
        String type
) {
    public boolean offlineAssetsOrDefault() {
        return offlineAssets == null || offlineAssets;
    }
}
