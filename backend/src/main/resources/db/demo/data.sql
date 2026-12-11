-- ===================================================================
--  ⚠️ 仅用于演示 / 自动化测试环境，禁止在生产或正式库执行
--
--  本文件会写入演示账号（demo_viewer / demo / qiye / demo2…）、示例资产、线索、消息等。
--  当前本地库已按正式录入口径清空，只保留系统管理员账号（密码不在此公开）与演示只读账号；
--  执行本文件会把演示数据重新灌回库中。
--
--  正式环境只需要 schema.sql（建表）+ 国标全量行政区划导入（06 文档 R4），
--  其余业务数据必须由真实注册、发布、意向等业务流程产生。
--  执行顺序与编码注意事项见 docs/04 §五。
-- ===================================================================
-- ===================================================================
--  资产处置平台 · 初始化数据脚本（演示用）
--  执行时机：schema.sql 之后执行
--  幂等性：全部使用 INSERT IGNORE + 显式主键，重复执行不会报错、不会覆盖已有数据
--  默认账号：demo_viewer / Demo@123456（演示只读账号：可浏览后台，不能修改数据）
--            demo / user123（个人用户）  企业见下方 qiye*
--            系统管理员（admin）的初始密码不在此公开
--            ⚠️ 首次登录后请立即修改密码
-- ===================================================================

USE `asset_platform`;

-- -------------------------------------------------------------------
-- 1. 字典类型
-- -------------------------------------------------------------------
INSERT IGNORE INTO `sys_dict` (`id`, `dict_type`, `dict_name`, `remark`) VALUES
    (1, 'asset_category',   '资产类型',   '资产分类，业务办理时使用'),
    (2, 'region',           '所在地区',   '资产所在地域，可按实际业务范围增改'),
    (3, 'asset_status',     '资产状态',   '资产主数据状态'),
    (4, 'publish_type',     '发布形式',   '出售 / 招商 / 法拍'),
    (5, 'lead_status',      '线索状态',   '意向线索流转状态'),
    (6, 'lead_type',        '意向类型',   '客户提交意向的类型'),
    (7, 'follow_type',      '跟进方式',   '线索跟进方式'),
    (8, 'signup_status',    '报名状态',   '法拍报名审核状态');

-- -------------------------------------------------------------------
-- 2. 字典项 —— 资产类型
-- -------------------------------------------------------------------
INSERT IGNORE INTO `sys_dict_item` (`dict_type`, `item_code`, `item_label`, `sort_no`) VALUES
    ('asset_category', 'RESIDENTIAL', '住宅',      10),
    ('asset_category', 'SHOP',        '商铺',      20),
    ('asset_category', 'OFFICE',      '写字楼',    30),
    ('asset_category', 'FACTORY',     '厂房/仓库', 40),
    ('asset_category', 'LAND',        '土地',      50),
    ('asset_category', 'PARKING',     '车位',      60),
    ('asset_category', 'EQUITY',      '股权/债权', 70),
    ('asset_category', 'OTHER',       '其他',      99);

-- -------------------------------------------------------------------
-- 3. 字典项 —— 所在地区（示例数据，请按实际业务范围在后台增删改）
-- -------------------------------------------------------------------
INSERT IGNORE INTO `sys_dict_item` (`dict_type`, `item_code`, `item_label`, `sort_no`) VALUES
    ('region', 'BEIJING',   '北京市',   10),
    ('region', 'SHANGHAI',  '上海市',   20),
    ('region', 'GUANGZHOU', '广州市',   30),
    ('region', 'SHENZHEN',  '深圳市',   40),
    ('region', 'HANGZHOU',  '杭州市',   50),
    ('region', 'NANJING',   '南京市',   60),
    ('region', 'CHENGDU',   '成都市',   70),
    ('region', 'WUHAN',     '武汉市',   80),
    ('region', 'XIAN',      '西安市',   90),
    ('region', 'OTHER',     '其他地区', 99);

-- -------------------------------------------------------------------
-- 4. 字典项 —— 各类状态与类型
-- -------------------------------------------------------------------
INSERT IGNORE INTO `sys_dict_item` (`dict_type`, `item_code`, `item_label`, `sort_no`) VALUES
    ('asset_status',  'DRAFT',       '草稿',      10),
    ('asset_status',  'ONLINE',      '已上架',    20),
    ('asset_status',  'OFFLINE',     '已下架',    30),
    ('publish_type',  'SALE',        '出售',      10),
    ('publish_type',  'INVEST',      '招商',      20),
    ('publish_type',  'FORECLOSURE', '法拍',      30),
    ('lead_status',   'NEW',         '新线索',    10),
    ('lead_status',   'FOLLOWING',   '跟进中',    20),
    ('lead_status',   'VALID',       '有效',      30),
    ('lead_status',   'INVALID',     '无效',      40),
    ('lead_status',   'DEAL',        '已成交',    50),
    ('lead_type',     'PURCHASE',    '购买意向',  10),
    ('lead_type',     'RENT',        '承租意向',  20),
    ('lead_type',     'BID',         '参拍意向',  30),
    ('follow_type',   'PHONE',       '电话',      10),
    ('follow_type',   'WECHAT',      '微信',      20),
    ('follow_type',   'VISIT',       '到访',      30),
    ('follow_type',   'OTHER',       '其他',      40),
    ('signup_status', 'PENDING',     '待审核',    10),
    ('signup_status', 'APPROVED',    '已通过',    20),
    ('signup_status', 'REJECTED',    '已驳回',    30),
    ('signup_status', 'CANCELED',    '已取消',    40);

-- -------------------------------------------------------------------
-- 5. 默认账号（覆盖各角色与认证状态，便于演示）
--    demo_viewer / Demo@123456  只读演示账号（可浏览后台，不能修改数据；见文件末尾单独 INSERT）
--    demo   / user123   个人用户（已实名）
--    demo2  / user123   个人用户（未实名，演示认证中心）
--    qiye   / qiye123   企业用户（已认证 + 经办人已实名）
--    qiye2  / qiye123   企业用户（资质待审核）
--    qiye3  / qiye123   企业用户（资质已认证，经办人未实名）
--    admin：系统管理员（SYSTEM），密码只存 BCrypt 哈希、**不对外提供**，首次部署后请立即修改
--    ⚠️ BCrypt strength=10，首次登录后请立即修改密码
-- -------------------------------------------------------------------
INSERT IGNORE INTO `sys_user`
(`id`, `username`, `password`, `nickname`, `real_name`, `phone`, `role`, `user_type`,
 `enterprise_status`, `identity_status`, `id_card`, `credit_code`, `invite_code`, `status`) VALUES
    (1, 'admin', '$2a$10$Sil8B7.1JbdJcBLpB.hXqumRnbj.qFi2rkmHkGlAkbjzmS.CGi7j6', '超级管理员', '系统管理员', '13800000000',
     'ADMIN', 'PERSONAL', 'NONE', 'APPROVED', '330100199001011234', NULL, NULL, 1),
    (2, 'demo',  '$2a$10$xk7Zlm/6pCS/1BMBZA1c..AUpfHwb5SbTlH/HCTanC65Ty.7D2WcC', '演示用户',   '张演示',     '13900000000',
     'USER',  'PERSONAL', 'NONE', 'APPROVED', '330106199203051234', NULL, NULL, 1),
    (5, 'demo2', '$2a$10$xk7Zlm/6pCS/1BMBZA1c..AUpfHwb5SbTlH/HCTanC65Ty.7D2WcC', '李未认证',   NULL,        '13500000001',
     'USER',  'PERSONAL', 'NONE', 'NONE',     NULL, NULL, NULL, 1),
    (3, 'qiye',  '$2a$10$xk7Zlm/6pCS/1BMBZA1c..AUpfHwb5SbTlH/HCTanC65Ty.7D2WcC', '某资产经营有限公司', '李经理', '13700000000',
     'ENTERPRISE', 'ENTERPRISE', 'APPROVED', 'APPROVED', '330106198805121234', '91330100MA2GHJ789T', 'LEGACY-A01', 1),
    (4, 'qiye2', '$2a$10$xk7Zlm/6pCS/1BMBZA1c..AUpfHwb5SbTlH/HCTanC65Ty.7D2WcC', '某置业发展有限公司', '王总监', '13600000000',
     'ENTERPRISE', 'ENTERPRISE', 'PENDING',  'APPROVED', '320106199001151234', '91320100MA2DEF456W', 'LEGACY-H02', 1),
    (6, 'qiye3', '$2a$10$xk7Zlm/6pCS/1BMBZA1c..AUpfHwb5SbTlH/HCTanC65Ty.7D2WcC', '某商业运营有限公司', NULL,    '13300000002',
     'ENTERPRISE', 'ENTERPRISE', 'APPROVED', 'NONE',     NULL, '91330100MA2KLM321N', 'LEGACY-V03', 1);

-- 演示只读账号：首页「项目性质说明」弹窗给出的账号，用于**浏览**后台各模块。
-- read_only=1 → 所有写接口 403（AdminPermissionInterceptor），敏感读也 403（FeatureSwitchInterceptor）；
-- 权限覆盖 业务办理 + 账号治理（不含管理员/复核）+ 系统运维（日志/功能开关），
-- **刻意不给 ADMIN**：管理员列表、敏感复核、区划数据都挂在它上面，给了会暴露系统管理员账号。
INSERT IGNORE INTO `sys_user`
(`username`, `password`, `nickname`, `role`, `user_type`, `admin_role`,
 `permissions_json`, `status`, `mfa_enabled`, `read_only`)
VALUES ('demo_viewer', '$2a$10$.JPodBrWcOfTe5e2JHsN0O80oJUcEUuPXsngv5vZ/70QZw.hXOeoa',
        '演示只读账号', 'ADMIN', 'PERSONAL', 'ADMIN',
        '["REVIEW","ASSET","LEAD","SERVICE","AUCTION","USER","ENTERPRISE","INVITE","LOG","FEATURE"]', 1, 0, 1);

-- -------------------------------------------------------------------
-- 5.1 个人实名认证记录（与上方 identity_status 对应）
-- -------------------------------------------------------------------
INSERT IGNORE INTO `sys_identity_verify`
(`id`, `user_id`, `real_name`, `id_card`, `id_card_masked`, `status`, `reviewer_id`, `reviewed_at`) VALUES
    (1, 1, '系统管理员', '330100199001011234', '330100********1234', 'APPROVED', 1, NOW()),
    (2, 2, '张演示',   '330106199203051234', '330106********1234', 'APPROVED', 1, NOW()),
    (3, 3, '李经理',   '330106198805121234', '330106********1234', 'APPROVED', 1, NOW()),
    (4, 4, '王总监',   '320106199001151234', '320106********1234', 'APPROVED', 1, NOW());

-- -------------------------------------------------------------------
-- 5.2 平台邀请码（企业注册用，一码一企）
-- -------------------------------------------------------------------
--    说明：演示企业账号使用的是「历史邀请码」（LEGACY-*，已随入驻失效），
--          因此下面三个有效码仍可用于演示完整的注册流程
INSERT IGNORE INTO `sys_invite_code` (`id`, `code`, `company_hint`, `status`, `used_by`, `used_at`, `remark`, `created_by`) VALUES
    (1, 'LEGACY-A01', '某资产经营有限公司', 'EXPIRED', 3,    NOW(), '历史邀请码（已失效）', 1),
    (2, 'LEGACY-H02', '某置业发展有限公司', 'EXPIRED', 4,    NOW(), '历史邀请码（已失效）', 1),
    (3, 'LEGACY-V03', '某商业运营有限公司', 'EXPIRED', 6,    NOW(), '历史邀请码（已失效）', 1),
    (4, 'ASSET2026',  NULL,                'UNUSED',  NULL, NULL, '预留（可用于演示企业注册全流程）', 1),
    (5, 'HZ2026',     NULL,                'UNUSED',  NULL, NULL, '预留（可用于演示企业注册全流程）', 1),
    (6, 'VIP888',     NULL,                'UNUSED',  NULL, NULL, '预留（可用于演示企业注册全流程）', 1);

-- -------------------------------------------------------------------
-- 5.3 企业资质申请（与上方企业账号对应）
-- -------------------------------------------------------------------
INSERT IGNORE INTO `sys_enterprise_apply`
(`id`, `user_id`, `company`, `credit_code`, `contact_name`, `contact_title`, `contact_phone`,
 `invite_code`, `status`, `reviewer_id`, `reviewed_at`) VALUES
    (1, 3, '某资产经营有限公司', '91330100MA2GHJ789T', '李经理', '资产部经理', '13700000000',
     'LEGACY-A01', 'APPROVED', 1, NOW()),
    (2, 4, '某置业发展有限公司', '91320100MA2DEF456W', '王总监', '投资总监', '13600000000',
     'LEGACY-H02', 'PENDING', NULL, NULL),
    (3, 6, '某商业运营有限公司', '91330100MA2KLM321N', '招商经理', '招商经理', '13300000002',
     'LEGACY-V03', 'APPROVED', 1, NOW());

-- -------------------------------------------------------------------
-- 5.4 系统消息（按 user_id 归属：不同角色只看到自己的消息）
-- -------------------------------------------------------------------
INSERT IGNORE INTO `sys_message`
(`id`, `user_id`, `msg_type`, `title`, `content`, `link`, `is_read`, `created_at`) VALUES
    -- 个人用户 demo（已实名）
    (1, 2, 'LEAD',     '你的意向已被跟进',
     '「南京市鼓楼区中山北路商业楼司法拍卖」的参拍意向已由运营人员电话跟进，请保持手机畅通。', '/my/leads', 0, DATE_SUB(NOW(), INTERVAL 3 HOUR)),
    (2, 2, 'AUCTION',  '法拍场次开拍提醒',
     '你关注的「南京市鼓楼区中山北路商业楼司法拍卖」即将开拍，报名截止前请完成保证金缴纳。', '/foreclosure', 0, DATE_SUB(NOW(), INTERVAL 1 DAY)),
    (3, 2, 'SYSTEM',   '平台服务时间调整公告',
     '因系统维护，本周六 22:00-24:00 平台将短暂停止服务，期间无法提交意向，敬请谅解。', NULL, 1, DATE_SUB(NOW(), INTERVAL 3 DAY)),
    (4, 2, 'IDENTITY', '实名认证已通过',
     '你的个人实名认证已通过审核，现在可以进行意向对接与法拍报名。', '/my/certification', 1, DATE_SUB(NOW(), INTERVAL 8 DAY)),
    -- 未实名个人用户 demo2
    (5, 5, 'IDENTITY', '请完善实名认证',
     '为保障交易安全，提交意向与法拍报名前需完成实名认证。前往「认证中心」提交姓名与证件号即可。', '/my/certification', 0, DATE_SUB(NOW(), INTERVAL 1 DAY)),
    (6, 5, 'SYSTEM',   '欢迎加入资产处置平台',
     '账号已创建。你可以浏览资产大厅、关注感兴趣的资产，完成实名认证后即可提交意向。', NULL, 1, DATE_SUB(NOW(), INTERVAL 2 DAY)),
    -- 已认证企业 qiye
    (7, 3, 'ENTERPRISE', '企业资质审核通过',
     '恭喜！你提交的企业资质已通过审核，现在可以发布资产与法拍信息了。', '/my/certification', 1, DATE_SUB(NOW(), INTERVAL 6 DAY)),
    (8, 3, 'LEAD',       '你的资产收到新的意向',
     '你发布的「杭州市西湖区阳光花园 128㎡ 住宅出售」收到 1 条购买意向，请及时跟进。', '/my/listings', 0, DATE_SUB(NOW(), INTERVAL 4 HOUR)),
    (9, 3, 'SYSTEM',     '发布规范提醒',
     '发布法拍信息时请务必上传法院公告与处置依据，信息不实将影响企业信用评级。', NULL, 0, DATE_SUB(NOW(), INTERVAL 2 DAY)),
    -- 待审核企业 qiye2
    (10, 4, 'ENTERPRISE', '企业资质已提交，等待审核',
     '你提交的企业资质正在审核中，通常 1 个工作日内完成。审核通过后即可发布资产与法拍。', '/my/certification', 0, DATE_SUB(NOW(), INTERVAL 3 HOUR)),
    (11, 4, 'SYSTEM',     '审核期间可以做这些',
     '资质审核期间，你可以完善企业资料、浏览资产大厅、关注感兴趣的资产。', NULL, 1, DATE_SUB(NOW(), INTERVAL 3 HOUR)),
    -- 企业已认证但经办人未实名 qiye3
    (12, 6, 'IDENTITY',   '请完成经办人实名认证',
     '企业资质已认证，但经办人尚未实名。完成实名认证后，发布与对接流程会更顺畅。', '/my/certification', 0, DATE_SUB(NOW(), INTERVAL 5 HOUR)),
    (13, 6, 'ENTERPRISE', '企业资质审核通过',
     '你提交的企业资质已通过审核，现在可以发布资产与法拍信息了。', '/my/listings', 1, DATE_SUB(NOW(), INTERVAL 1 DAY));

-- -------------------------------------------------------------------
-- 5.5 浏览记录（个人中心「浏览记录」）
-- -------------------------------------------------------------------
INSERT IGNORE INTO `sys_view_history` (`id`, `user_id`, `listing_id`, `asset_id`, `viewed_at`) VALUES
    (1, 2, 5,  4, DATE_SUB(NOW(), INTERVAL 2 HOUR)),
    (2, 2, 1,  1, DATE_SUB(NOW(), INTERVAL 1 DAY)),
    (3, 2, 4,  5, DATE_SUB(NOW(), INTERVAL 2 DAY)),
    (4, 2, 9,  9, DATE_SUB(NOW(), INTERVAL 3 DAY));

-- -------------------------------------------------------------------
-- 6. 示例资产（5 条，覆盖 5 种资产类型；正式上线前请在后台删除）
-- -------------------------------------------------------------------
INSERT IGNORE INTO `asset`
(`id`, `asset_code`, `name`, `category`, `region`, `address`, `area`, `floor_info`, `year_built`, `orientation`,
 `structure`, `owner_name`, `cert_no`, `cover_url`, `images`, `description`, `status`, `created_by`) VALUES
(1, 'ZC2026001', '阳光花园 3室2厅住宅', 'RESIDENTIAL', 'HANGZHOU', '杭州市西湖区文一西路 128 号 5 幢 1201 室',
 128.50, '12/18层', 2015, '南', '钢筋混凝土', '某资产经营有限公司', '浙(2015)杭州市不动产权第0012345号',
 '/files/demo/house-1.jpg', '["/files/demo/house-1.jpg","/files/demo/house-2.jpg"]',
 '小区中间楼层，南北通透，采光好，紧邻地铁 5 号线，周边配套成熟。产权清晰，无抵押纠纷，可随时看房。',
 'ONLINE', 1),
(2, 'ZC2026002', '滨江核心商圈临街商铺', 'SHOP', 'HANGZHOU', '杭州市滨江区江南大道 588 号 1 层 A102',
 86.00, '1/3层', 2018, '东', '框架', '某商业管理有限公司', NULL,
 '/files/demo/shop-1.jpg', '["/files/demo/shop-1.jpg"]',
 '临街商铺，面宽 8 米，层高 4.5 米，带独立洗手间。周边写字楼密集，人流量大，适合餐饮、零售、便利店等业态。',
 'ONLINE', 1),
(3, 'ZC2026003', '高新区标准厂房整栋', 'FACTORY', 'CHENGDU', '成都市高新区西部园区天勤路 66 号',
 3200.00, '1-4层', 2012, '南', '钢结构', '某实业集团有限公司', NULL,
 '/files/demo/factory-1.jpg', '["/files/demo/factory-1.jpg"]',
 '独栋四层标准厂房，单层面积 800 ㎡，层高 6 米，配 2 部货梯，园区有独立变压器（容量 800KVA），适合生产制造、仓储物流。',
 'ONLINE', 1),
(4, 'ZC2026004', '临街商业楼司法处置', 'SHOP', 'NANJING', '南京市鼓楼区中山北路 305 号',
 1260.00, '1-3层', 2009, '南', '框架', '某置业发展有限公司', NULL,
 '/files/demo/court-1.jpg', '["/files/demo/court-1.jpg"]',
 '因金融借款合同纠纷被法院查封处置，产权清晰，已完成评估。标的物位于主干道旁，周边商业氛围浓厚，投资价值较高。',
 'ONLINE', 1),
(5, 'ZC2026005', '中央商务区甲级写字楼整层', 'OFFICE', 'SHANGHAI', '上海市浦东新区世纪大道 1500 号 28 层',
 1850.00, '28/45层', 2016, '东南', '框剪', '某投资控股有限公司', NULL,
 '/files/demo/office-1.jpg', '["/files/demo/office-1.jpg"]',
 '甲级写字楼整层出租，精装修带家具，层高 4.2 米，视野开阔可看江景。楼内配 12 部客梯，物业费 30 元/㎡/月。',
 'ONLINE', 1);

-- -------------------------------------------------------------------
-- 7. 示例发布信息（4 条：2 出售 + 1 招商 + 1 法拍）
-- -------------------------------------------------------------------
INSERT IGNORE INTO `listing`
(`id`, `asset_id`, `publish_type`, `title`, `summary`, `price`, `price_unit`, `negotiable`,
 `rent_price`, `rent_unit`, `lease_term`, `invest_condition`,
 `start_price`, `deposit`, `signup_start`, `signup_end`, `auction_time`, `court_name`, `case_no`,
 `status`, `published_at`, `view_count`, `is_top`, `sort_no`, `created_by`) VALUES
(1, 1, 'SALE', '杭州市西湖区阳光花园 128㎡ 住宅出售', '地铁口 / 南北通透 / 产权清晰',
 320.00, '万元', 0,
 NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL,
 'PUBLISHED', NOW(), 128, 1, 100, 1),
(2, 2, 'SALE', '杭州滨江核心商圈临街商铺转让', '面宽8米 / 层高4.5米 / 适合餐饮零售',
 NULL, NULL, 1,
 NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL,
 'PUBLISHED', NOW(), 76, 0, 90, 1),
(3, 5, 'INVEST', '上海浦东甲级写字楼整层招商', '整层1850㎡ / 精装带家具 / 可看江景',
 NULL, NULL, 1,
 6.50, '元/㎡/天', '3年起租，可谈', '整层承租优先，可接受 5 年以上长租；押三付一，物业费另计。',
 NULL, NULL, NULL, NULL, NULL, NULL, NULL,
 'PUBLISHED', NOW(), 54, 1, 95, 1),
(4, 4, 'FORECLOSURE', '南京市鼓楼区中山北路商业楼司法拍卖', '起拍价低于评估价30% / 法院处置 / 产权清晰',
 NULL, NULL, 0,
 NULL, NULL, NULL, NULL,
 2800.00, 280.00, DATE_SUB(NOW(), INTERVAL 5 DAY), DATE_ADD(NOW(), INTERVAL 20 DAY), DATE_ADD(NOW(), INTERVAL 25 DAY),
 '南京市鼓楼区人民法院', '(2026)苏0106执恢128号',
 'PUBLISHED', NOW(), 312, 1, 110, 1);

-- -------------------------------------------------------------------
-- 7.1 法拍条款（事实源）、场次与报名示例
--     与 listing(4) 的时间窗保持一致：报名已开始、未截止，开拍在未来
-- -------------------------------------------------------------------
INSERT IGNORE INTO `listing_foreclosure`
(`listing_id`, `start_price`, `deposit`, `evaluation_price`, `bid_increment`,
 `signup_start`, `signup_end`, `auction_time`, `court_name`, `case_no`, `round`) VALUES
(4, 2800.00, 280.00, 4000.00, 20.00,
 DATE_SUB(NOW(), INTERVAL 5 DAY), DATE_ADD(NOW(), INTERVAL 20 DAY), DATE_ADD(NOW(), INTERVAL 25 DAY),
 '南京市鼓楼区人民法院', '(2026)苏0106执恢128号', 1);

INSERT IGNORE INTO `auction_session`
(`id`, `listing_id`, `round`, `start_price`, `deposit`, `evaluation_price`, `bid_increment`,
 `signup_start`, `signup_end`, `auction_time`, `court_name`, `case_no`, `status`) VALUES
(1, 4, 1, 2800.00, 280.00, 4000.00, 20.00,
 DATE_SUB(NOW(), INTERVAL 5 DAY), DATE_ADD(NOW(), INTERVAL 20 DAY), DATE_ADD(NOW(), INTERVAL 25 DAY),
 '南京市鼓楼区人民法院', '(2026)苏0106执恢128号', 'SIGNUP_OPEN');

INSERT IGNORE INTO `auction_signup`
(`id`, `signup_no`, `listing_id`, `session_id`, `asset_id`, `user_id`, `real_name`, `phone`,
 `id_card`, `id_card_masked`, `deposit_paid`, `signup_status`, `remark`) VALUES
(1, 'BM202602010001', 4, 1, 4, 2, '张演示', '13900000000',
 '330106199203051234', '330106********1234', 0, 'PENDING', '示例报名，待运营审核');

-- 厂房那条先留作草稿，用于验证后台"草稿不显示在前台"的逻辑
INSERT IGNORE INTO `listing`
(`id`, `asset_id`, `publish_type`, `title`, `summary`, `price`, `price_unit`, `negotiable`,
 `status`, `view_count`, `sort_no`, `created_by`) VALUES
(5, 3, 'INVEST', '成都高新区独栋厂房整栋招商', '独栋3200㎡ / 层高6米 / 配800KVA变压器',
 18.00, '元/㎡/月', 1, 'DRAFT', 0, 80, 1);

-- -------------------------------------------------------------------
-- 8. 示例线索（2 条，便于验证后台线索管理）
-- -------------------------------------------------------------------
INSERT IGNORE INTO `lead`
(`id`, `lead_no`, `listing_id`, `asset_id`, `user_id`, `lead_type`, `contact_name`, `contact_phone`,
 `company`, `intent_price`, `remark`, `status`, `source`) VALUES
(1, 'LD20260201100001', 1, 1, 2, 'PURCHASE', '张演示', '13900000000',
 '杭州某某科技有限公司', 310.00, '想周末带家人看房，价格能否再谈？', 'NEW', 'WEB'),
(2, 'LD20260201100002', 4, 4, NULL, 'BID', '李投资', '13712345678',
 '个人', NULL, '想了解保证金缴纳方式和过户流程。', 'FOLLOWING', 'WEB');

INSERT IGNORE INTO `lead_follow`
(`id`, `lead_id`, `content`, `follow_type`, `next_time`, `status_after`, `operator_id`, `operator_name`) VALUES
(1, 2, '已电话沟通，客户为个人投资者，有法拍经验。已告知保证金需在报名截止前缴纳至法院指定账户。',
 'PHONE', DATE_ADD(NOW(), INTERVAL 3 DAY), 'FOLLOWING', 1, '系统管理员');

-- -------------------------------------------------------------------
-- 5.6 认证状态补正（幂等）
--     说明：上面用 INSERT IGNORE，若账号已存在则不会更新字段，
--           因此这里显式同步一次认证状态，保证演示数据始终一致。
--           ⚠️ 生产环境请勿执行本节（会覆盖真实认证状态）。
-- -------------------------------------------------------------------
UPDATE `sys_user` SET `identity_status` = 'APPROVED',
       `id_card` = COALESCE(`id_card`, '330100199001011234')
 WHERE `id` = 1 AND `identity_status` <> 'APPROVED';
UPDATE `sys_user` SET `real_name` = '张演示', `identity_status` = 'APPROVED',
       `id_card` = COALESCE(`id_card`, '330106199203051234')
 WHERE `id` = 2;
UPDATE `sys_user` SET `real_name` = '李经理', `identity_status` = 'APPROVED',
       `id_card` = COALESCE(`id_card`, '330106198805121234')
 WHERE `id` = 3;
UPDATE `sys_user` SET `real_name` = '王总监', `identity_status` = 'APPROVED',
       `id_card` = COALESCE(`id_card`, '320106199001151234')
 WHERE `id` = 4;
UPDATE `sys_user` SET `identity_status` = 'NONE', `id_card` = NULL
 WHERE `id` = 5;
UPDATE `sys_user` SET `identity_status` = 'NONE', `id_card` = NULL
 WHERE `id` = 6;

-- 实名认证记录同步（以 sys_user 的认证状态为准）
INSERT IGNORE INTO `sys_identity_verify`
(`user_id`, `real_name`, `id_card`, `id_card_masked`, `status`, `reviewer_id`, `reviewed_at`)
SELECT `id`, `real_name`, `id_card`,
       CONCAT(LEFT(`id_card`, 6), '********', RIGHT(`id_card`, 4)),
       `identity_status`, 1, NOW()
  FROM `sys_user`
 WHERE `identity_status` IN ('APPROVED', 'PENDING') AND `id_card` IS NOT NULL;

-- ===================================================================
--  初始化完成
-- ===================================================================
SELECT '初始化完成' AS result,
       (SELECT COUNT(*) FROM `sys_user`)            AS `用户数`,
       (SELECT COUNT(*) FROM `sys_dict_item`)       AS `字典项数`,
       (SELECT COUNT(*) FROM `asset`)               AS `资产数`,
       (SELECT COUNT(*) FROM `listing`)             AS `发布数`,
       (SELECT COUNT(*) FROM `lead`)                AS `线索数`,
       (SELECT COUNT(*) FROM `sys_message`)         AS `消息数`,
       (SELECT COUNT(*) FROM `sys_identity_verify`) AS `实名认证数`;

-- -------------------------------------------------------------------
-- 5.7 资产审核状态（幂等补正）
--     企业自主发布的资产必须审核通过后才在前台展示
-- -------------------------------------------------------------------
-- 演示企业账号（id=3）拥有发布 1~3 号资产
UPDATE `listing` SET `owner_account_id` = 3 WHERE `id` IN (1, 2, 3);
UPDATE `asset`  SET `owner_account_id` = 3 WHERE `id` IN (1, 2, 3);

-- 平台运营发布的资产：无需审核
UPDATE `listing` SET `review_status` = 'NONE' WHERE `owner_account_id` IS NULL;
-- 演示企业账号（id=3）已上架的资产：视为历史已审核通过
UPDATE `listing` SET `review_status` = 'APPROVED', `reviewed_at` = NOW(), `reviewer_id` = 1
 WHERE `owner_account_id` = 3 AND `status` = 'PUBLISHED';

-- 新增一条「待审核」演示数据（前台不可见，用于演示后台资产审核流程）
INSERT IGNORE INTO `listing`
(`id`, `asset_id`, `publish_type`, `title`, `summary`, `rent_price`, `rent_unit`, `lease_term`,
 `invest_condition`, `status`, `review_status`, `submitted_review_at`, `owner_account_id`,
 `view_count`, `lead_count`, `created_by`) VALUES
(17, 5, 'INVEST', '杭州钱江新城写字楼整层招租（企业发布待审核）', '整层 1200㎡ · 精装 · 近地铁 4 号线',
 5.80, '元/㎡/天', '3 年起租', '押二付一，物业费另计',
 'PENDING_REVIEW', 'PENDING', NOW(), 3, 0, 0, 3);

-- -------------------------------------------------------------------
-- 5.8 短信验证码表说明（无需初始化数据）
--     验证码由服务端实时生成与校验，此处不预置
-- -------------------------------------------------------------------

-- -------------------------------------------------------------------
-- 5.9 封禁演示账号（用于演示「用户管理 → 封禁/解封」）
-- -------------------------------------------------------------------
INSERT IGNORE INTO `sys_user`
(`id`, `username`, `password`, `nickname`, `real_name`, `phone`, `role`, `user_type`,
 `status`, `ban_reason`, `banned_at`, `identity_status`, `enterprise_status`, `created_at`)
VALUES
(7, 'demo3', '$2a$10$abcdefghijklmnopqrstuv', '某违规用户', '赵违规', '13500000003',
 'USER', 'PERSONAL', 0, '多次发布虚假求购信息，经核实后封禁', '2026-02-10 16:30:00',
 'APPROVED', 'NONE', '2026-01-20 09:30:00');

-- -------------------------------------------------------------------
-- 5.10 回收站演示资产（逻辑删除，可在后台回收站恢复或彻底删除）
-- -------------------------------------------------------------------
INSERT IGNORE INTO `listing`
(`id`, `asset_id`, `publish_type`, `title`, `summary`, `price`, `price_unit`, `negotiable`,
 `status`, `review_status`, `deleted`, `deleted_at`, `delete_reason`, `deleted_by`,
 `owner_account_id`, `view_count`, `lead_count`, `created_by`) VALUES
(18, 5, 'SALE', '（已删除）成都高新区某写字楼出售', '重复发布，已并入其他资产',
 1200.00, '万元', 0, 'CLOSED', 'NONE', 1, NOW(), '重复发布', 1, 1, 0, 0, 1);