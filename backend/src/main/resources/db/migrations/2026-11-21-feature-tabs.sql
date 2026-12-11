-- ===================================================================
--  功能开关：客服拆分为三个开关 + 个人/企业中心分码（2026-11-21）
--
--  背景：原「客服工单」是一个共用开关（CS，覆盖 /api/cs/** 与 /api/admin/cs/**），
--        管理页只能挂在前台分组里带「共用」标签。现在客服独立成一个分组，
--        并拆为用户客服 / 企业客服 / 后台工作台三个开关，便于后续接在线对话时分别控制。
--
--  同时「个人委托」「企业自助发布」升级为用户 / 企业两个模块，
--  认证中心、我的客服、账号资料在个人与企业下各自独立（不再共用一个码）。
--
--  本脚本幂等，可重复执行：
--    1. 把旧 CS 的状态复制到 USER_CS / ENT_CS / CS_ADMIN（已存在的不覆盖）；
--    2. 删掉旧 CS 记录（新代码已不再引用）。
--
--  执行：
--    mysql -uroot --default-character-set=utf8mb4 asset_platform < backend/src/main/resources/db/migrations/2026-11-21-feature-tabs.sql
-- ===================================================================
USE `asset_platform`;

-- 1. 复制旧状态（INSERT IGNORE：新码已有记录时保留现状，不覆盖运营刚设的值）
INSERT IGNORE INTO `sys_feature_switch` (`code`, `state`, `reason`, `eta`, `updated_by`)
SELECT 'USER_CS', `state`, `reason`, `eta`, 'feature-tabs 迁移'
FROM `sys_feature_switch` WHERE `code` = 'CS';

INSERT IGNORE INTO `sys_feature_switch` (`code`, `state`, `reason`, `eta`, `updated_by`)
SELECT 'ENT_CS', `state`, `reason`, `eta`, 'feature-tabs 迁移'
FROM `sys_feature_switch` WHERE `code` = 'CS';

INSERT IGNORE INTO `sys_feature_switch` (`code`, `state`, `reason`, `eta`, `updated_by`)
SELECT 'CS_ADMIN', `state`, `reason`, `eta`, 'feature-tabs 迁移'
FROM `sys_feature_switch` WHERE `code` = 'CS';

-- 2. 清掉旧码，避免出现"清单里没有、库里还留着"的孤儿记录
DELETE FROM `sys_feature_switch` WHERE `code` = 'CS';

-- 3. 「企业资质申请」并入「认证中心」：该页面除提交外没有别的写操作，
--    父级设只读即可做到"能看不能交"，单独一个开关属冗余，代码里已删除。
DELETE FROM `sys_feature_switch` WHERE `code` = 'ENTERPRISE_APPLY';
