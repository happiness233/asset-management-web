package com.asset.module.cert.controller;

import com.asset.common.api.R;
import com.asset.common.exception.BusinessException;
import com.asset.module.auth.dto.AvailableVO;
import com.asset.module.cert.dto.CertDtos;
import com.asset.module.cert.service.CertificationService;
import com.asset.security.AdminPrincipal;
import com.asset.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证中心（用户端）。
 *
 * <p>覆盖两件事：个人实名（B1/B2）与企业资质（B3）。两者都是"提交 → 平台审核"，
 * 但**企业资质通过才具备发布权限**，实名通过才能提交意向，别混成一道门。
 */
@Tag(name = "前台-认证中心", description = "个人实名认证的查询、提交与预检")
@RestController
@RequestMapping("/api/portal/my/certification")
public class PortalCertificationController {

    private final CertificationService service;

    public PortalCertificationController(CertificationService service) {
        this.service = service;
    }

    @Operation(summary = "我的认证状态", description = "身份证号只返回脱敏值")
    @GetMapping
    public R<CertDtos.MyCertificationVO> mine() {
        return R.ok(service.myCertification(currentUserId()));
    }

    @Operation(summary = "提交个人实名", description = "两张证件照必传；身份证号加密存储，一证一号")
    @PostMapping("/identity")
    public R<Void> submitIdentity(@Valid @RequestBody CertDtos.IdentitySubmitRequest request) {
        service.submitIdentity(currentUserId(), request);
        return R.ok();
    }

    @Operation(summary = "身份证号是否可用", description = "表单失焦预检：格式 + 校验位 + 是否已被他人实名")
    @GetMapping("/identity/id-card-available")
    public R<AvailableVO> idCardAvailable(@RequestParam String idCard) {
        return R.ok(service.checkIdCard(idCard, currentUserId()));
    }

    @Operation(summary = "提交企业资质", description = "营业执照 + 授权委托书必传；一码一企；提交后等平台审核")
    @PostMapping("/enterprise")
    public R<Void> submitEnterprise(@Valid @RequestBody CertDtos.EnterpriseSubmitRequest request) {
        service.submitEnterprise(currentUserId(), request);
        return R.ok();
    }

    private Long currentUserId() {
        AdminPrincipal principal = AuthContext.get();
        if (principal == null) {
            throw BusinessException.unauthorized("请先登录");
        }
        return principal.accountId();
    }
}
