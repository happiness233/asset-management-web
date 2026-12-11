package com.asset.module.portal.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.auth.entity.SysUser;
import com.asset.module.auth.mapper.SysUserMapper;
import com.asset.module.portal.dto.AdminListingVO;
import com.asset.module.portal.dto.ListingSaveRequest;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 企业 / 委托主体的自助发布（D8~D11）。
 *
 * <p>三条门禁在这一层判定，不指望页面：
 * <ol>
 *   <li><b>企业资质未通过不能发布</b>——没核实过营业执照的账号发出来的资产，平台要替它背书；</li>
 *   <li><b>主体只能动自己的</b>——归属一律取自 token，请求体里的 ownerAccountId 被忽略；</li>
 *   <li><b>不能自助上架未审核的资产</b>——上架前必须 {@code reviewStatus = APPROVED}。</li>
 * </ol>
 */
@Service
public class MyListingService {

    private final AdminListingService listingService;
    private final SysUserMapper userMapper;

    public MyListingService(AdminListingService listingService, SysUserMapper userMapper) {
        this.listingService = listingService;
        this.userMapper = userMapper;
    }

    public List<AdminListingVO> mine(Long userId) {
        return listingService.listMine(userId);
    }

    public AdminListingVO save(Long userId, ListingSaveRequest req) {
        return save(userId, req.id(), req);
    }

    /**
     * 保存（新建 / 编辑）。
     *
     * <p>编辑走 {@code PUT /{id}} 时 id 由路径决定、请求体里的 id 一律忽略；
     * 这样"新建"与"编辑"在路径上就分开了——功能开关才能做到
     * "只停新发布、已有资产仍可编辑"（两者若共用 POST 基路径就分不开）。
     */
    public AdminListingVO save(Long userId, Long id, ListingSaveRequest req) {
        SysUser user = requireUser(userId);
        assertCanPublish(user);
        // 即使请求体里塞了别人的 id，也按 token 覆盖归属
        ListingSaveRequest owned = new ListingSaveRequest(
                id, userId, req.publishType(), req.title(), req.summary(),
                req.price(), req.priceUnit(), req.negotiable(),
                req.rentPrice(), req.rentUnit(), req.leaseTerm(), req.investCondition(),
                req.startPrice(), req.deposit(),
                req.signupStart(), req.signupEnd(), req.auctionTime(),
                req.courtName(), req.caseNo(), req.entrustNo(), req.announcementSource(),
                req.status(), req.asset());
        return listingService.saveOwned(owned, userId);
    }

    public void submitReview(Long userId, Long id) {
        assertCanPublish(requireUser(userId));
        listingService.submitReview(id, userId);
    }

    public void withdrawReview(Long userId, Long id) {
        listingService.withdrawReview(id, userId);
    }

    public void changeStatus(Long userId, Long id, String status, String reason) {
        listingService.changeStatusOwned(id, status, reason, userId);
    }

    private SysUser requireUser(Long userId) {
        SysUser user = userId == null ? null : userMapper.selectById(userId);
        if (user == null) throw BusinessException.unauthorized("登录状态已失效，请重新登录");
        return user;
    }

    /** 发布权限只看企业资质，不看是不是"看起来像企业" */
    private void assertCanPublish(SysUser user) {
        if (!"APPROVED".equals(user.getEnterpriseStatus())) {
            throw BusinessException.forbidden("企业资质认证通过后才能发布资产，请先到「认证中心」提交资质");
        }
    }
}
