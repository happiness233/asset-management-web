package com.asset.module.lead.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * 提交意向请求。
 *
 * <p>**没有 userId 字段**：提交人一律由服务端从 token 取。
 * 只要请求体能带 userId，就迟早有人传别人的 ID 把线索挂到他人名下。
 */
public record SubmitLeadRequest(
        @NotNull(message = "请选择要咨询的资产") Long listingId,

        @NotBlank(message = "请选择意向类型")
        @Pattern(regexp = "^(PURCHASE|RENT)$", message = "意向类型只能是购买或承租")
        String leadType,

        @NotBlank(message = "请填写联系人姓名")
        @Size(max = 64, message = "联系人姓名过长")
        String contactName,

        @NotBlank(message = "请填写联系电话")
        @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确")
        String contactPhone,

        @Size(max = 128, message = "公司名称过长")
        String company,

        /** 意向出价（万元），选填 */
        BigDecimal intentPrice,

        @Size(max = 1000, message = "留言过长")
        String remark
) {
}
