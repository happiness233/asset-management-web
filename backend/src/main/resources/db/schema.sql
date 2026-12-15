-- ===================================================================
--  资产处置平台 · 数据库建表脚本
--  数据库：MySQL 8.x
--  执行方式：IDEA Database 工具窗口 → 选中连接 → 打开本文件 → 全选执行
--  说明：脚本可重复执行（IF NOT EXISTS 保护），不会删除已有数据
-- ===================================================================

CREATE DATABASE IF NOT EXISTS `asset_platform`
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_general_ci;

USE `asset_platform`;

-- -------------------------------------------------------------------
-- 1. 数据字典（资产类型 / 地区 / 各类状态，运营可自助维护）
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_dict`
(
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `dict_type`   VARCHAR(64)  NOT NULL COMMENT '字典类型编码，如 asset_category',
    `dict_name`   VARCHAR(64)  NOT NULL COMMENT '字典类型名称，如 资产类型',
    `remark`      VARCHAR(255) DEFAULT NULL COMMENT '备注',
    `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_dict_type` (`dict_type`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='数据字典类型';

CREATE TABLE IF NOT EXISTS `sys_dict_item`
(
    `id`         BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `dict_type`  VARCHAR(64)  NOT NULL COMMENT '所属字典类型编码',
    `item_code`  VARCHAR(64)  NOT NULL COMMENT '字典项编码（存库值）',
    `item_label` VARCHAR(128) NOT NULL COMMENT '字典项显示名称',
    `sort_no`    INT          NOT NULL DEFAULT 0 COMMENT '排序号，越小越靠前',
    `enabled`    TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '是否启用：1启用 0停用',
    `remark`     VARCHAR(255) DEFAULT NULL COMMENT '备注',
    `created_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_dict_item` (`dict_type`, `item_code`),
    KEY `idx_dict_type` (`dict_type`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='数据字典项';

-- -------------------------------------------------------------------
-- 2. 用户（MVP 用 role 字段区分角色，v1.5 升级为 RBAC 多表）
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_user`
(
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `username`      VARCHAR(64)  NOT NULL COMMENT '登录名',
    `password`      VARCHAR(128) NOT NULL COMMENT 'BCrypt 密码哈希',
    `nickname`      VARCHAR(64)  DEFAULT NULL COMMENT '昵称',
    `real_name`     VARCHAR(64)  DEFAULT NULL COMMENT '真实姓名',
    `phone`         VARCHAR(20)  DEFAULT NULL COMMENT '手机号',
    `email`         VARCHAR(128) DEFAULT NULL COMMENT '邮箱',
    `avatar`        VARCHAR(255) DEFAULT NULL COMMENT '头像地址',
    `role`          VARCHAR(32)  NOT NULL DEFAULT 'USER' COMMENT '角色：ADMIN 管理员 / USER 普通用户',
    `status`        TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '状态：1正常 0禁用',
    `last_login_at` DATETIME     DEFAULT NULL COMMENT '最后登录时间',
    `last_login_ip` VARCHAR(64)  DEFAULT NULL COMMENT '最后登录IP',
    `deleted`       TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '逻辑删除：0未删除 1已删除',
    `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_username` (`username`),
    KEY `idx_phone` (`phone`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='系统用户';

-- -------------------------------------------------------------------
-- 3. 资产主数据（一份事实，可被多次、多种形式发布）
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `asset`
(
    `id`           BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    `asset_code`   VARCHAR(64)   NOT NULL COMMENT '资产编号（业务唯一）',
    `name`         VARCHAR(200)  NOT NULL COMMENT '资产名称',
    `category`     VARCHAR(64)   NOT NULL COMMENT '资产类型（字典 asset_category）',
    `region`       VARCHAR(64)   DEFAULT NULL COMMENT '所在地区（字典 region）',
    `address`      VARCHAR(255)  DEFAULT NULL COMMENT '详细地址',
    `longitude`    DECIMAL(10, 6) DEFAULT NULL COMMENT '经度（地图展示用，可空）',
    `latitude`     DECIMAL(10, 6) DEFAULT NULL COMMENT '纬度（地图展示用，可空）',
    `area`         DECIMAL(12, 2) DEFAULT NULL COMMENT '建筑面积（㎡）',
    `floor_info`   VARCHAR(64)   DEFAULT NULL COMMENT '楼层信息，如 3/18层',
    `year_built`   INT           DEFAULT NULL COMMENT '建成年份',
    `orientation`  VARCHAR(32)   DEFAULT NULL COMMENT '朝向',
    `structure`    VARCHAR(64)   DEFAULT NULL COMMENT '建筑结构',
    `owner_name`   VARCHAR(128)  DEFAULT NULL COMMENT '权属人 / 产权单位（前台按规则脱敏展示）',
    `cert_no`      VARCHAR(128)  DEFAULT NULL COMMENT '产权证号（仅后台可见）',
    `cover_url`    VARCHAR(255)  DEFAULT NULL COMMENT '封面图地址',
    `images`       JSON          DEFAULT NULL COMMENT '图片地址数组，如 ["/files/a.jpg"]',
    `attachments`  JSON          DEFAULT NULL COMMENT '附件数组 [{name,url}]',
    `description`  TEXT          DEFAULT NULL COMMENT '资产描述',
    `remark`       VARCHAR(500)  DEFAULT NULL COMMENT '内部备注（不对前台展示）',
    `status`       VARCHAR(32)   NOT NULL DEFAULT 'DRAFT' COMMENT '状态：DRAFT草稿 ONLINE已上架 OFFLINE已下架',
    `created_by`   BIGINT        DEFAULT NULL COMMENT '创建人ID',
    `deleted`      TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '逻辑删除：0未删除 1已删除',
    `created_at`   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_asset_code` (`asset_code`),
    KEY `idx_category` (`category`),
    KEY `idx_region` (`region`),
    KEY `idx_status` (`status`),
    KEY `idx_created_at` (`created_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='资产主数据';

-- -------------------------------------------------------------------
-- 4. 发布信息（决定资产以出售 / 招商 / 法拍哪种身份出现）
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `listing`
(
    `id`             BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键',
    `asset_id`       BIGINT         NOT NULL COMMENT '关联资产ID',
    `publish_type`   VARCHAR(32)    NOT NULL COMMENT '发布形式：SALE出售 INVEST招商 FORECLOSURE法拍',
    `title`          VARCHAR(200)   NOT NULL COMMENT '发布标题',
    `summary`        VARCHAR(500)   DEFAULT NULL COMMENT '一句话卖点',
    -- 通用价格
    `price`          DECIMAL(14, 2) DEFAULT NULL COMMENT '价格（出售为售价，招商为月租金）',
    `price_unit`     VARCHAR(32)    DEFAULT NULL COMMENT '价格单位：万元 / 元/月',
    `negotiable`     TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '是否面议：1是 0否',
    -- 招商专用
    `rent_price`     DECIMAL(14, 2) DEFAULT NULL COMMENT '租金',
    `rent_unit`      VARCHAR(32)    DEFAULT NULL COMMENT '租金单位',
    `lease_term`     VARCHAR(64)    DEFAULT NULL COMMENT '租期要求',
    `invest_condition` VARCHAR(500) DEFAULT NULL COMMENT '招商条件说明',
    -- 法拍专用（兼容列；新代码以 7.1 节 listing_foreclosure 为事实源）
    `start_price`    DECIMAL(14, 2) DEFAULT NULL COMMENT '起拍价（万元）',
    `deposit`        DECIMAL(14, 2) DEFAULT NULL COMMENT '保证金（万元）',
    `signup_start`   DATETIME       DEFAULT NULL COMMENT '报名开始时间',
    `signup_end`     DATETIME       DEFAULT NULL COMMENT '报名截止时间',
    `auction_time`   DATETIME       DEFAULT NULL COMMENT '开拍时间',
    `court_name`     VARCHAR(128)   DEFAULT NULL COMMENT '处置法院 / 委托机构',
    `case_no`        VARCHAR(128)   DEFAULT NULL COMMENT '案号',
    -- 展示控制
    `status`         VARCHAR(32)    NOT NULL DEFAULT 'DRAFT' COMMENT '状态：DRAFT草稿 PUBLISHED已发布 CLOSED已关闭',
    `published_at`   DATETIME       DEFAULT NULL COMMENT '发布时间',
    `closed_at`      DATETIME       DEFAULT NULL COMMENT '关闭时间',
    `view_count`     INT            NOT NULL DEFAULT 0 COMMENT '浏览量',
    `lead_count`     INT            NOT NULL DEFAULT 0 COMMENT '意向数（冗余统计）',
    `is_top`         TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '是否置顶',
    `sort_no`        INT            NOT NULL DEFAULT 0 COMMENT '排序号',
    `created_by`     BIGINT         DEFAULT NULL COMMENT '创建人ID',
    `deleted`        TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '逻辑删除：0未删除 1已删除',
    `created_at`     DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`     DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_asset_id` (`asset_id`),
    KEY `idx_publish_type` (`publish_type`),
    KEY `idx_status` (`status`),
    KEY `idx_auction_time` (`auction_time`),
    KEY `idx_published_at` (`published_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='发布信息（出售/招商/法拍）';

-- -------------------------------------------------------------------
-- 5. 意向线索（核心业务产出）
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `lead`
(
    `id`            BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键',
    `lead_no`       VARCHAR(32)    NOT NULL COMMENT '线索编号，如 LD20260201120001',
    `listing_id`    BIGINT         NOT NULL COMMENT '关联发布ID',
    `asset_id`      BIGINT         NOT NULL COMMENT '关联资产ID（冗余，便于查询）',
    `user_id`       BIGINT         DEFAULT NULL COMMENT '提交用户ID（游客留资可为空）',
    `lead_type`     VARCHAR(32)    NOT NULL COMMENT '意向类型：PURCHASE购买 RENT承租（BID 已废弃，法拍报名走 auction_signup）',
    `contact_name`  VARCHAR(64)    NOT NULL COMMENT '联系人姓名',
    `contact_phone` VARCHAR(20)    NOT NULL COMMENT '联系电话',
    `contact_wechat` VARCHAR(64)   DEFAULT NULL COMMENT '微信（选填）',
    `company`       VARCHAR(128)   DEFAULT NULL COMMENT '公司名称（选填）',
    `intent_price`  DECIMAL(14, 2) DEFAULT NULL COMMENT '意向出价（万元）',
    `remark`        VARCHAR(1000)  DEFAULT NULL COMMENT '客户留言',
    `status`        VARCHAR(32)    NOT NULL DEFAULT 'NEW' COMMENT '状态：NEW新线索 FOLLOWING跟进中 VALID有效 INVALID无效 DEAL已成交',
    `handler_id`    BIGINT         DEFAULT NULL COMMENT '跟进人ID',
    `handled_at`    DATETIME       DEFAULT NULL COMMENT '最近跟进时间',
    `source`        VARCHAR(32)    DEFAULT 'WEB' COMMENT '线索来源：WEB网站',
    `deleted`       TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '逻辑删除：0未删除 1已删除',
    `created_at`    DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`    DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_lead_no` (`lead_no`),
    KEY `idx_listing_id` (`listing_id`),
    KEY `idx_asset_id` (`asset_id`),
    KEY `idx_user_id` (`user_id`),
    KEY `idx_status` (`status`),
    KEY `idx_created_at` (`created_at`),
    KEY `idx_phone` (`contact_phone`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='意向线索';

-- -------------------------------------------------------------------
-- 6. 跟进记录
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `lead_follow`
(
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `lead_id`     BIGINT       NOT NULL COMMENT '关联线索ID',
    `content`     VARCHAR(1000) NOT NULL COMMENT '跟进内容',
    `follow_type` VARCHAR(32)  NOT NULL DEFAULT 'PHONE' COMMENT '跟进方式：PHONE电话 WECHAT微信 VISIT到访 OTHER其他',
    `next_time`   DATETIME     DEFAULT NULL COMMENT '下次跟进时间',
    `status_after` VARCHAR(32) DEFAULT NULL COMMENT '本次跟进后线索状态',
    `operator_id` BIGINT       DEFAULT NULL COMMENT '操作人ID',
    `operator_name` VARCHAR(64) DEFAULT NULL COMMENT '操作人姓名（冗余）',
    `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_lead_id` (`lead_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='线索跟进记录';

-- -------------------------------------------------------------------
-- 7. 法拍报名
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `auction_signup`
(
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `signup_no`     VARCHAR(32)  NOT NULL COMMENT '报名编号',
    `listing_id`    BIGINT       NOT NULL COMMENT '关联发布ID（法拍场次）',
    `asset_id`      BIGINT       NOT NULL COMMENT '关联资产ID',
    `user_id`       BIGINT       DEFAULT NULL COMMENT '报名用户ID',
    `real_name`     VARCHAR(64)  NOT NULL COMMENT '真实姓名',
    `phone`         VARCHAR(20)  NOT NULL COMMENT '联系电话',
    `id_card`       VARCHAR(64)  DEFAULT NULL COMMENT '证件号（后台可见，前台脱敏）',
    `company`       VARCHAR(128) DEFAULT NULL COMMENT '单位名称',
    `deposit_paid`  TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '保证金是否已缴（线下确认）：1是 0否',
    `signup_status` VARCHAR(32)  NOT NULL DEFAULT 'PENDING' COMMENT '状态：PENDING待审核 APPROVED已通过 REJECTED已驳回 CANCELED已取消',
    `review_remark` VARCHAR(500) DEFAULT NULL COMMENT '审核备注',
    `reviewer_id`   BIGINT       DEFAULT NULL COMMENT '审核人ID',
    `reviewed_at`   DATETIME     DEFAULT NULL COMMENT '审核时间',
    `remark`        VARCHAR(500) DEFAULT NULL COMMENT '报名备注',
    `deleted`       TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '逻辑删除：0未删除 1已删除',
    `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_signup_no` (`signup_no`),
    KEY `idx_listing_id` (`listing_id`),
    KEY `idx_user_id` (`user_id`),
    KEY `idx_signup_status` (`signup_status`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='法拍报名';

-- -------------------------------------------------------------------
-- 7.1 法拍领域实体（v5.5 重构：报名不再写入 lead(lead_type=BID)）
--   · auction_session   一场拍卖，按报名/开拍时间窗流转；流拍后可开二拍
--   · auction_result    法院裁定结果，平台只做记录，不做在线成交
--   · listing_foreclosure 法拍条款事实源；listing 上的同名列仅作兼容保留
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `auction_session`
(
    `id`               BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键',
    `listing_id`       BIGINT         NOT NULL COMMENT '关联发布ID',
    `round`            SMALLINT       NOT NULL DEFAULT 1 COMMENT '轮次：1一拍 2二拍 3变卖',
    `start_price`      DECIMAL(14, 2) NOT NULL COMMENT '起拍价（万元）',
    `deposit`          DECIMAL(14, 2) NOT NULL COMMENT '保证金（万元）',
    `evaluation_price` DECIMAL(14, 2) DEFAULT NULL COMMENT '评估价（万元）',
    `bid_increment`    DECIMAL(14, 2) DEFAULT NULL COMMENT '加价幅度（万元）',
    `signup_start`     DATETIME       NOT NULL COMMENT '报名开始时间',
    `signup_end`       DATETIME       NOT NULL COMMENT '报名截止时间',
    `auction_time`     DATETIME       NOT NULL COMMENT '开拍时间',
    `court_name`       VARCHAR(128)   NOT NULL COMMENT '处置法院 / 委托机构',
    `case_no`          VARCHAR(128)   NOT NULL COMMENT '案号',
    `announcement_url` VARCHAR(500)   DEFAULT NULL COMMENT '法院公告（服务端地址，禁止 blob:/data:）',
    `ruling_url`       VARCHAR(500)   DEFAULT NULL COMMENT '执行裁定书地址',
    `status`           VARCHAR(32)    NOT NULL DEFAULT 'ANNOUNCED' COMMENT 'ANNOUNCED公告 SIGNUP_OPEN报名中 SIGNUP_CLOSED报名截止 AUCTION_ONGOING开拍 ENDED已结束',
    `created_at`       DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`       DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_listing_id` (`listing_id`),
    KEY `idx_status` (`status`),
    KEY `idx_auction_time` (`auction_time`),
    CONSTRAINT `chk_auction_window` CHECK (`signup_start` < `signup_end` AND `signup_end` <= `auction_time`),
    CONSTRAINT `chk_auction_deposit` CHECK (`deposit` > 0 AND `deposit` < `start_price`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='法拍场次';

CREATE TABLE IF NOT EXISTS `auction_result`
(
    `session_id`      BIGINT         NOT NULL COMMENT '场次ID',
    `outcome`         VARCHAR(32)    NOT NULL COMMENT 'SOLD成交 UNSOLD流拍 WITHDRAWN撤回',
    `deal_price`      DECIMAL(14, 2) DEFAULT NULL COMMENT '成交价（万元，SOLD 时必填）',
    `buyer_signup_id` BIGINT         DEFAULT NULL COMMENT '买受人报名ID',
    `ruling_url`      VARCHAR(500)   DEFAULT NULL COMMENT '成交裁定书地址',
    `confirmed_by`    BIGINT         DEFAULT NULL COMMENT '录入人ID',
    `confirmed_at`    DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`session_id`),
    KEY `idx_outcome` (`outcome`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='法拍结果（法院裁定）';

CREATE TABLE IF NOT EXISTS `listing_foreclosure`
(
    `listing_id`       BIGINT         NOT NULL COMMENT '关联发布ID（1:1）',
    `start_price`      DECIMAL(14, 2) NOT NULL COMMENT '起拍价（万元）',
    `deposit`          DECIMAL(14, 2) NOT NULL COMMENT '保证金（万元）',
    `evaluation_price` DECIMAL(14, 2) DEFAULT NULL COMMENT '评估价',
    `bid_increment`    DECIMAL(14, 2) DEFAULT NULL COMMENT '加价幅度',
    `signup_start`     DATETIME       NOT NULL,
    `signup_end`       DATETIME       NOT NULL,
    `auction_time`     DATETIME       NOT NULL,
    `court_name`       VARCHAR(128)   NOT NULL COMMENT '处置法院',
    `case_no`          VARCHAR(128)   NOT NULL COMMENT '案号',
    `announcement_url` VARCHAR(500)   DEFAULT NULL COMMENT '法院公告地址',
    `round`            SMALLINT       NOT NULL DEFAULT 1 COMMENT '轮次',
    PRIMARY KEY (`listing_id`),
    CONSTRAINT `chk_fc_window` CHECK (`signup_start` < `signup_end` AND `signup_end` <= `auction_time`),
    CONSTRAINT `chk_fc_deposit` CHECK (`deposit` > 0 AND `deposit` < `start_price`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='法拍条款（事实源）';

-- -------------------------------------------------------------------
-- 7.2 个人委托资产处置（v5.9）
--   自然人委托平台代为出售 / 招商；平台核验权属与授权后生成 listing。
--   与企业「自行发布」是两条独立链路，个人不得直接写 listing。
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `asset_consignment`
(
    `id`                 BIGINT         NOT NULL AUTO_INCREMENT COMMENT '主键',
    `consign_no`         VARCHAR(32)    NOT NULL COMMENT '委托编号 WT...',
    `user_id`            BIGINT         NOT NULL COMMENT '委托个人账号ID',
    `owner_name`         VARCHAR(64)    NOT NULL COMMENT '产权人姓名（须与实名一致）',
    `id_card_masked`     VARCHAR(32)    DEFAULT NULL COMMENT '证件号脱敏值（不存明文）',
    `type`               VARCHAR(16)    NOT NULL COMMENT 'SALE出售 INVEST招商',
    `title`              VARCHAR(200)   NOT NULL,
    `asset_code`         VARCHAR(64)    NOT NULL COMMENT '资产编号（一处资产只允许一条有效委托）',
    `category`           VARCHAR(32)    DEFAULT NULL,
    `region_path`        VARCHAR(128)   DEFAULT NULL,
    `address`            VARCHAR(300)   NOT NULL,
    `area`               DECIMAL(12, 2) DEFAULT NULL,
    `expected_price`     DECIMAL(14, 2) DEFAULT NULL COMMENT '期望售价（万元）',
    `expected_rent`      DECIMAL(14, 2) DEFAULT NULL COMMENT '期望租金',
    `ownership_docs`     TEXT           NOT NULL COMMENT '权属证明地址 JSON 数组',
    `authorization_doc`  VARCHAR(500)   NOT NULL COMMENT '委托授权书地址',
    `has_co_owner`       TINYINT(1)     NOT NULL DEFAULT 0 COMMENT '是否共有财产',
    `co_owner_consent`   VARCHAR(500)   DEFAULT NULL COMMENT '共有人同意材料地址',
    `consign_start`      DATETIME       NOT NULL,
    `consign_end`        DATETIME       NOT NULL,
    `status`             VARCHAR(32)    NOT NULL DEFAULT 'APPLIED' COMMENT 'APPLIED待受理 ACCEPTED待补材料 APPLY_REJECTED未受理 SUBMITTED REVIEWING APPROVED REJECTED PUBLISHED WITHDRAWN EXPIRED CLOSED',
    `listing_id`         BIGINT         DEFAULT NULL COMMENT '审核通过后由平台生成的发布ID',
    `review_remark`      VARCHAR(500)   DEFAULT NULL,
    `reviewer_id`        BIGINT         DEFAULT NULL,
    `reviewed_at`        DATETIME       DEFAULT NULL,
    `accepted_at`        DATETIME       DEFAULT NULL COMMENT '申请受理 / 不予受理时间',
    `apply_remark`       VARCHAR(500)   DEFAULT NULL COMMENT '不予受理理由',
    `submitted_at`       DATETIME       DEFAULT NULL,
    `published_at`       DATETIME       DEFAULT NULL,
    `withdrawn_at`       DATETIME       DEFAULT NULL COMMENT '撤回时间：3 天内未重新提交自动删除',
    `remark`             VARCHAR(500)   DEFAULT NULL,
    `deleted`            TINYINT(1)     NOT NULL DEFAULT 0,
    `deleted_at`         DATETIME       DEFAULT NULL COMMENT '自动 / 手动删除时间',
    `created_at`         DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`         DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_consign_no` (`consign_no`),
    KEY `idx_user_id` (`user_id`),
    KEY `idx_status` (`status`),
    KEY `idx_asset_code` (`asset_code`),
    KEY `idx_consign_end` (`consign_end`),
    KEY `idx_withdrawn_at` (`withdrawn_at`),
    CONSTRAINT `chk_consign_window` CHECK (`consign_start` < `consign_end`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='个人委托处置单';

-- -------------------------------------------------------------------
-- 8. 收藏（v0.5 启用，MVP 先建表，避免后续改库）
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_favorite`
(
    `id`         BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id`    BIGINT      NOT NULL COMMENT '用户ID',
    `asset_id`   BIGINT      NOT NULL COMMENT '资产ID',
    `listing_id` BIGINT      DEFAULT NULL COMMENT '发布ID',
    `created_at` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_asset` (`user_id`, `asset_id`),
    KEY `idx_user_id` (`user_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='用户收藏';

-- -------------------------------------------------------------------
-- 9. 操作日志
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_operation_log`
(
    `id`         BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id`    BIGINT       DEFAULT NULL COMMENT '操作人ID',
    `username`   VARCHAR(64)  DEFAULT NULL COMMENT '操作人登录名',
    `module`     VARCHAR(64)  DEFAULT NULL COMMENT '业务模块',
    `operation`  VARCHAR(128) DEFAULT NULL COMMENT '操作描述',
    `method`     VARCHAR(255) DEFAULT NULL COMMENT '请求方法',
    `request_uri` VARCHAR(500) DEFAULT NULL COMMENT '请求地址',
    `params`     TEXT         DEFAULT NULL COMMENT '请求参数',
    `ip`         VARCHAR(64)  DEFAULT NULL COMMENT '客户端IP',
    `success`    TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '是否成功：1成功 0失败',
    `error_msg`  VARCHAR(1000) DEFAULT NULL COMMENT '错误信息',
    `cost_ms`    BIGINT       DEFAULT NULL COMMENT '耗时（毫秒）',
    `created_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_user_id` (`user_id`),
    KEY `idx_created_at` (`created_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='操作日志';

-- -------------------------------------------------------------------
-- 10. 企业资质申请（企业用户注册后进入审核，通过才可发布资产）
--     角色与状态：sys_user.role = ENTERPRISE，enterprise_status 见下
--     NONE 未申请 / PENDING 待审核 / APPROVED 已认证 / REJECTED 已驳回
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_enterprise_apply`
(
    `id`             BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id`        BIGINT       NOT NULL COMMENT '关联用户ID（sys_user.id）',
    `company`        VARCHAR(128) NOT NULL COMMENT '单位名称（营业执照全称）',
    `credit_code`    VARCHAR(32)  NOT NULL COMMENT '统一社会信用代码（18位）',
    `contact_name`   VARCHAR(64)  DEFAULT NULL COMMENT '联系人姓名',
    `contact_title`  VARCHAR(64)  DEFAULT NULL COMMENT '联系人职务',
    `contact_phone`  VARCHAR(20)  NOT NULL COMMENT '联系电话',
    `invite_code`    VARCHAR(32)  DEFAULT NULL COMMENT '注册使用的平台邀请码',
    -- 资质材料（MVP 只存文件地址，接入对象存储后可扩展为多附件 JSON）
    `license_url`    VARCHAR(255) DEFAULT NULL COMMENT '营业执照扫描件地址',
    `legal_id_url`   VARCHAR(255) DEFAULT NULL COMMENT '法定代表人身份证地址',
    `auth_letter_url` VARCHAR(255) DEFAULT NULL COMMENT '经办人授权委托书地址',
    `status`         VARCHAR(32)  NOT NULL DEFAULT 'PENDING' COMMENT '状态：PENDING待审核 APPROVED已认证 REJECTED已驳回',
    `reject_reason`  VARCHAR(500) DEFAULT NULL COMMENT '驳回原因（驳回时必填）',
    `reviewer_id`    BIGINT       DEFAULT NULL COMMENT '审核人ID',
    `reviewed_at`    DATETIME     DEFAULT NULL COMMENT '审核时间',
    `deleted`        TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '逻辑删除：0未删除 1已删除',
    `created_at`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '申请时间',
    `updated_at`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_id` (`user_id`),
    KEY `idx_status` (`status`),
    KEY `idx_credit_code` (`credit_code`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='企业资质申请与审核';

-- -------------------------------------------------------------------
-- 11. 平台邀请码（企业注册用，一码一企）
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_invite_code`
(
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `code`        VARCHAR(32)  NOT NULL COMMENT '邀请码',
    `company_hint` VARCHAR(128) DEFAULT NULL COMMENT '预分配给的意向企业（备注用）',
    `status`      VARCHAR(32)  NOT NULL DEFAULT 'UNUSED' COMMENT '状态：UNUSED未使用 USED已使用 DISABLED已作废',
    `used_by`     BIGINT       DEFAULT NULL COMMENT '使用人ID',
    `used_at`     DATETIME     DEFAULT NULL COMMENT '使用时间',
    `expire_at`   DATETIME     DEFAULT NULL COMMENT '有效期至（为空表示长期有效）',
    `remark`      VARCHAR(255) DEFAULT NULL COMMENT '备注',
    `created_by`  BIGINT       DEFAULT NULL COMMENT '发放人ID',
    `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_code` (`code`),
    KEY `idx_status` (`status`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='平台邀请码（企业注册）';

-- -------------------------------------------------------------------
-- 12. 系统消息（个人中心「系统消息」）
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_message`
(
    `id`         BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id`    BIGINT       NOT NULL COMMENT '接收人ID',
    `msg_type`   VARCHAR(32)  NOT NULL DEFAULT 'SYSTEM' COMMENT '类型：SYSTEM系统 LEAD意向 AUCTION法拍 ENTERPRISE企业认证',
    `title`      VARCHAR(200) NOT NULL COMMENT '标题',
    `content`    VARCHAR(1000) DEFAULT NULL COMMENT '内容',
    `link`       VARCHAR(255) DEFAULT NULL COMMENT '关联跳转地址',
    `is_read`    TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '是否已读：0未读 1已读',
    `read_at`    DATETIME     DEFAULT NULL COMMENT '读取时间',
    `created_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_user_read` (`user_id`, `is_read`),
    KEY `idx_created_at` (`created_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='系统消息';

-- -------------------------------------------------------------------
-- 12. 个人实名认证（认证中心：所有用户都应完成）
--     与企业资质认证（sys_enterprise_apply）相互独立：
--       · 实名认证回答「这个人是谁」——意向对接、法拍报名的身份基础
--       · 企业认证回答「这家公司能否处置资产」——发布权限的依据
--     企业用户两者都需要：企业由公司完成，实名由经办人完成。
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_identity_verify`
(
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id`       BIGINT       NOT NULL COMMENT '关联用户ID（sys_user.id）',
    `real_name`     VARCHAR(64)  NOT NULL COMMENT '真实姓名（须与证件一致）',
    `id_card`       VARCHAR(32)  NOT NULL COMMENT '身份证号（18位，建议加密存储）',
    `id_card_masked` VARCHAR(32) DEFAULT NULL COMMENT '脱敏身份证号（列表展示用）',
    `status`        VARCHAR(32)  NOT NULL DEFAULT 'PENDING' COMMENT '状态：PENDING待审核 APPROVED已认证 REJECTED已驳回',
    `reject_reason` VARCHAR(500) DEFAULT NULL COMMENT '驳回原因（驳回时必填）',
    `reviewer_id`   BIGINT       DEFAULT NULL COMMENT '审核人ID',
    `reviewed_at`   DATETIME     DEFAULT NULL COMMENT '审核时间',
    `deleted`       TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '逻辑删除：0未删除 1已删除',
    `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '提交时间',
    `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_id` (`user_id`),
    KEY `idx_status` (`status`),
    KEY `idx_id_card` (`id_card`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='个人实名认证';

-- -------------------------------------------------------------------
-- 13. 浏览记录（个人中心「浏览记录」）
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_view_history`
(
    `id`         BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id`    BIGINT      NOT NULL COMMENT '用户ID',
    `listing_id` BIGINT      NOT NULL COMMENT '发布ID',
    `asset_id`   BIGINT      DEFAULT NULL COMMENT '资产ID',
    `viewed_at`  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '浏览时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_listing` (`user_id`, `listing_id`),
    KEY `idx_user_viewed` (`user_id`, `viewed_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='资产浏览记录';

-- -------------------------------------------------------------------
-- 14. 短信验证码（注册 / 登录 / 找回密码）
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_sms_code`
(
    `id`         BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `phone`      VARCHAR(20)  NOT NULL COMMENT '手机号',
    `code`       VARCHAR(64)  NOT NULL COMMENT '验证码 SHA-256(phone:scene:code)，明文不落库',
    `scene`      VARCHAR(32)  NOT NULL COMMENT '场景：REGISTER注册 LOGIN登录 RESET_PASSWORD找回密码 BIND_PHONE换绑手机',
    `used`       TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '是否已使用：0否 1是',
    `attempts`   INT          NOT NULL DEFAULT 0 COMMENT '校验失败次数（防暴力猜码）',
    `expire_at`  DATETIME     NOT NULL COMMENT '过期时间',
    `ip`         VARCHAR(64)  DEFAULT NULL COMMENT '请求IP',
    `created_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发送时间',
    PRIMARY KEY (`id`),
    KEY `idx_phone_scene` (`phone`, `scene`),
    KEY `idx_expire` (`expire_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='短信验证码';

-- -------------------------------------------------------------------
-- 15. 上传文件（统一记录上传，便于清理、审计与统计）
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_upload_file`
(
    `id`           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `file_name`    VARCHAR(255) NOT NULL COMMENT '原始文件名',
    `file_key`     VARCHAR(255) NOT NULL COMMENT '存储键 / 相对路径',
    `url`          VARCHAR(500) NOT NULL COMMENT '访问地址',
    `content_type` VARCHAR(100) DEFAULT NULL COMMENT 'MIME 类型',
    `size_bytes`   BIGINT       DEFAULT NULL COMMENT '文件大小（字节）',
    `biz_type`     VARCHAR(32)  DEFAULT NULL COMMENT '用途：ASSET_IMAGE资产图片 LICENSE营业执照 ID_CARD身份证 AUTH_LETTER授权委托书',
    `uploader_id`  BIGINT       DEFAULT NULL COMMENT '上传人ID',
    `created_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '上传时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_file_key` (`file_key`),
    KEY `idx_uploader` (`uploader_id`),
    KEY `idx_biz_type` (`biz_type`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='上传文件记录';

-- -------------------------------------------------------------------
-- 16. 行政区划（省 - 市/州 - 区县，GB/T 2260）
--
--     为什么单独建表而不放进 sys_dict_item：
--       · 数据量 3400+（字典是几十条量级）
--       · 来源是国标且每年调整，需要整批导入/覆盖，不适合手工维护
--       · 需要国标 6 位码、树形结构、撤并重定向（merged_to）
--     详细方案见《06-后端待实现清单》§8.10
--
--     种子数据：region-seed.sql（可选的历史子集，正式环境用 RegionImportService 导入国标全量）
--     生产环境：导入国标全量，见文件头说明
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_region`
(
    `code`        CHAR(6)      NOT NULL COMMENT '国标行政区划代码 GB/T 2260（330106 = 杭州西湖区）',
    `parent_code` CHAR(6)      DEFAULT NULL COMMENT '上级代码，省级为 NULL',
    `level`       TINYINT      NOT NULL COMMENT '层级：1省 2市/州 3区县',
    `name`        VARCHAR(64)  NOT NULL COMMENT '全称（杭州市 / 西湖区）',
    `short_name`  VARCHAR(32)  DEFAULT NULL COMMENT '简称（杭州 / 西湖），列表展示用',
    `pinyin`      VARCHAR(16)  DEFAULT NULL COMMENT '拼音首字母，用于快速定位（hz → 杭州）',
    `sort_no`     INT          NOT NULL DEFAULT 0 COMMENT '排序号',
    `enabled`     TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '是否启用：0否 1是（停用不删除，保历史数据可读）',
    `merged_to`   CHAR(6)      DEFAULT NULL COMMENT '撤并后指向的新代码（历史数据重定向，不物理删除）',
    `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`code`),
    KEY `idx_parent` (`parent_code`, `sort_no`),
    KEY `idx_level` (`level`),
    KEY `idx_name` (`name`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='行政区划（省/市/区县）';

-- -------------------------------------------------------------------
-- 17. 存量兼容：为 sys_user / asset / listing 补充字段
--     说明：MySQL 8 不支持 ADD COLUMN IF NOT EXISTS，
--           这里用 information_schema 判断后再执行，保证脚本可重复运行。
--           role 字段取值扩展为：USER 普通用户 / ENTERPRISE 企业用户 / ADMIN 管理员
-- -------------------------------------------------------------------
-- -------------------------------------------------------------------
-- 管理员动态口令的一次性备用恢复码（v5.72）
--
--     为什么需要：TOTP 绑定后手机丢了就彻底进不去，而"给他人重置动态口令"的接口
--     等于给绕过二次验证开后门。恢复码是行业通行解：绑定成功时一次性给出 8 个，
--     只存哈希，每个只能用一次；用掉一个就少一个，生成新的一批会作废旧的一批。
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_mfa_recovery_code`
(
    `id`         BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    `account_id` BIGINT      NOT NULL COMMENT '管理员账号 ID',
    `code_hash`  CHAR(64)    NOT NULL COMMENT 'sha256(accountId:code)；明文只在生成时展示一次',
    `created_at` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '生成时间',
    `used_at`    DATETIME    DEFAULT NULL COMMENT '使用时间，非空即已作废',
    `used_ip`    VARCHAR(64) DEFAULT NULL COMMENT '使用来源 IP（事后追溯）',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_mfa_recovery_hash` (`code_hash`),
    KEY `idx_mfa_recovery_account` (`account_id`, `used_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='管理员动态口令备用恢复码（一次性、只存哈希）';

DROP PROCEDURE IF EXISTS `sp_add_column_if_absent`;

DELIMITER $$
CREATE PROCEDURE `sp_add_column_if_absent`(
    IN p_table VARCHAR(64),
    IN p_column VARCHAR(64),
    IN p_definition VARCHAR(500)
)
BEGIN
    IF NOT EXISTS(SELECT 1
                  FROM information_schema.COLUMNS
                  WHERE TABLE_SCHEMA = DATABASE()
                    AND TABLE_NAME = p_table
                    AND COLUMN_NAME = p_column) THEN
        SET @ddl = CONCAT('ALTER TABLE `', p_table, '` ADD COLUMN `', p_column, '` ', p_definition);
        PREPARE stmt FROM @ddl;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END$$
DELIMITER ;

CALL sp_add_column_if_absent('sys_user', 'user_type',
    "VARCHAR(32) NOT NULL DEFAULT 'PERSONAL' COMMENT '账号类型：PERSONAL个人 ENTERPRISE企业' AFTER `role`");
CALL sp_add_column_if_absent('sys_user', 'enterprise_status',
    "VARCHAR(32) NOT NULL DEFAULT 'NONE' COMMENT '企业资质状态：NONE未申请 PENDING待审核 APPROVED已认证 REJECTED已驳回' AFTER `user_type`");
CALL sp_add_column_if_absent('sys_user', 'identity_status',
    "VARCHAR(32) NOT NULL DEFAULT 'NONE' COMMENT '个人实名认证状态：NONE/PENDING/APPROVED/REJECTED' AFTER `enterprise_status`");
CALL sp_add_column_if_absent('sys_user', 'id_card',
    "VARCHAR(32) DEFAULT NULL COMMENT '身份证号（实名认证后写入，生产必须加密存储）' AFTER `identity_status`");
CALL sp_add_column_if_absent('sys_user', 'id_card_key',
    "VARCHAR(64) DEFAULT NULL COMMENT '实名唯一键：审核中/已通过时写入，驳回时置 NULL 以便本人重新提交' AFTER `id_card`");
CALL sp_add_column_if_absent('sys_user', 'credit_code',
    "VARCHAR(32) DEFAULT NULL COMMENT '统一社会信用代码（企业认证时提交，注册阶段不采集）' AFTER `id_card_key`");
CALL sp_add_column_if_absent('sys_user', 'invite_code',
    "VARCHAR(32) DEFAULT NULL COMMENT '注册使用的平台邀请码（企业）' AFTER `credit_code`");
CALL sp_add_column_if_absent('asset', 'owner_account_id',
    "BIGINT DEFAULT NULL COMMENT '发布方账号ID（企业自主发布时记录，NULL 表示平台运营发布）' AFTER `status`");

-- 资产的三级行政区划（地址：省 / 市 / 区县 + 详细门牌）
-- 说明：只存字符串会导致筛选走 LIKE、聚合口径混乱，因此存国标代码 + 冗余展示名
CALL sp_add_column_if_absent('asset', 'province_code',
    "CHAR(6) DEFAULT NULL COMMENT '省代码（sys_region.code）' AFTER `region`");
CALL sp_add_column_if_absent('asset', 'city_code',
    "CHAR(6) DEFAULT NULL COMMENT '市代码（主要筛选维度）' AFTER `province_code`");
CALL sp_add_column_if_absent('asset', 'district_code',
    "CHAR(6) DEFAULT NULL COMMENT '区县代码' AFTER `city_code`");
CALL sp_add_column_if_absent('asset', 'region_path',
    "VARCHAR(128) DEFAULT NULL COMMENT '冗余展示：浙江省 / 杭州市 / 西湖区' AFTER `district_code`");
CALL sp_add_column_if_absent('listing', 'owner_account_id',
    "BIGINT DEFAULT NULL COMMENT '发布方账号ID，用于「我发布的资产」归属' AFTER `created_by`");

-- 资产审核（企业自主发布必须审核后才能上架）
CALL sp_add_column_if_absent('listing', 'review_status',
    "VARCHAR(32) NOT NULL DEFAULT 'NONE' COMMENT '审核状态：NONE无需审核(平台发布) PENDING待审核 APPROVED已通过 REJECTED已驳回' AFTER `owner_account_id`");
CALL sp_add_column_if_absent('listing', 'review_remark',
    "VARCHAR(500) DEFAULT NULL COMMENT '审核意见（驳回原因）' AFTER `review_status`");
CALL sp_add_column_if_absent('listing', 'reviewer_id',
    "BIGINT DEFAULT NULL COMMENT '审核人ID' AFTER `review_remark`");
CALL sp_add_column_if_absent('listing', 'reviewed_at',
    "DATETIME DEFAULT NULL COMMENT '审核时间' AFTER `reviewer_id`");
CALL sp_add_column_if_absent('listing', 'submitted_review_at',
    "DATETIME DEFAULT NULL COMMENT '提交审核时间' AFTER `reviewed_at`");

-- 资产逻辑删除（回收站）：deleted 字段已存在，这里补充删除时间与原因
CALL sp_add_column_if_absent('listing', 'deleted_at',
    "DATETIME DEFAULT NULL COMMENT '删除时间（逻辑删除，进回收站）' AFTER `deleted`");
CALL sp_add_column_if_absent('listing', 'delete_reason',
    "VARCHAR(200) DEFAULT NULL COMMENT '删除原因' AFTER `deleted_at`");
CALL sp_add_column_if_absent('listing', 'deleted_by',
    "BIGINT DEFAULT NULL COMMENT '删除操作人ID' AFTER `delete_reason`");
-- 督促提交审核：24 小时防重（同一标的不要被反复催办刷屏）
CALL sp_add_column_if_absent('listing', 'last_review_reminder_at',
    "DATETIME DEFAULT NULL COMMENT '最近一次督促提交审核时间（24 小时防重）' AFTER `submitted_review_at`");

-- 会话版本号：改密 / 重置密码 / 封禁 / 注销时 +1，旧 token 立即失效
-- 无状态 JWT 没有服务端会话表，靠这个整数做「吊销」；token 里带签发时的版本，对不上即视为未登录
CALL sp_add_column_if_absent('sys_user', 'token_version',
    "INT NOT NULL DEFAULT 0 COMMENT '会话版本号：+1 后该账号已签发的 token 全部失效' AFTER `locked_until`");
-- 动态口令（TOTP）：密钥 AES 加密存储，mfa_bound_at 为空表示「已生成但未完成绑定」
CALL sp_add_column_if_absent('sys_user', 'mfa_secret',
    "VARCHAR(255) DEFAULT NULL COMMENT 'TOTP 密钥（AES 密文）' AFTER `mfa_enabled`");
CALL sp_add_column_if_absent('sys_user', 'mfa_bound_at',
    "DATETIME DEFAULT NULL COMMENT 'TOTP 绑定时间（为空=未绑定）' AFTER `mfa_secret`");
-- 密码最近修改时间：密码轮换策略（password_max_age_days）的起算点
-- 为空时回退到 created_at（老库升级后才不会把所有人一次性判成"密码已过期"）
CALL sp_add_column_if_absent('sys_user', 'password_changed_at',
    "DATETIME DEFAULT NULL COMMENT '最近一次修改密码时间（为空回退 created_at）' AFTER `mfa_bound_at`");

-- 账号封禁信息（status 字段已存在：1 正常 / 0 封禁）
CALL sp_add_column_if_absent('sys_user', 'ban_reason',
    "VARCHAR(300) DEFAULT NULL COMMENT '封禁原因（status=0 时有效）' AFTER `status`");
CALL sp_add_column_if_absent('sys_user', 'banned_at',
    "DATETIME DEFAULT NULL COMMENT '封禁时间' AFTER `ban_reason`");
CALL sp_add_column_if_absent('sys_user', 'banned_by',
    "BIGINT DEFAULT NULL COMMENT '封禁操作人ID' AFTER `banned_at`");

-- 法拍报名：挂到场次、补证件脱敏 / 竞买号 / 保证金凭证（兼容已存在的库）
CALL sp_add_column_if_absent('auction_signup', 'session_id',
    "BIGINT DEFAULT NULL COMMENT '关联场次ID（新链路事实源；历史数据为 NULL）' AFTER `listing_id`");
CALL sp_add_column_if_absent('auction_signup', 'round',
    "SMALLINT NOT NULL DEFAULT 1 COMMENT '报名轮次' AFTER `session_id`");
CALL sp_add_column_if_absent('auction_signup', 'id_card_masked',
    "VARCHAR(32) DEFAULT NULL COMMENT '证件号脱敏值（列表一律不返回明文）' AFTER `id_card`");
CALL sp_add_column_if_absent('auction_signup', 'bidder_no',
    "VARCHAR(32) DEFAULT NULL COMMENT '竞买号（审核通过后分配）' AFTER `deposit_paid`");
CALL sp_add_column_if_absent('auction_signup', 'deposit_voucher_url',
    "VARCHAR(500) DEFAULT NULL COMMENT '保证金线下凭证地址' AFTER `bidder_no`");

-- 司法拍卖辅助机构：委托依据、公告来源与资格初核留痕（v5.6）
CALL sp_add_column_if_absent('auction_session', 'entrust_no',
    "VARCHAR(128) DEFAULT NULL COMMENT '法院/处置机构委托编号' AFTER `case_no`");
CALL sp_add_column_if_absent('auction_session', 'announcement_source',
    "VARCHAR(200) DEFAULT NULL COMMENT '法院公告来源渠道' AFTER `entrust_no`");
CALL sp_add_column_if_absent('listing_foreclosure', 'entrust_no',
    "VARCHAR(128) DEFAULT NULL COMMENT '委托编号' AFTER `case_no`");
CALL sp_add_column_if_absent('listing_foreclosure', 'announcement_source',
    "VARCHAR(200) DEFAULT NULL COMMENT '公告来源' AFTER `entrust_no`");
CALL sp_add_column_if_absent('listing', 'entrust_no',
    "VARCHAR(128) DEFAULT NULL COMMENT '法拍委托编号（辅助机构受托依据）' AFTER `case_no`");
CALL sp_add_column_if_absent('listing', 'announcement_source',
    "VARCHAR(200) DEFAULT NULL COMMENT '法拍公告来源' AFTER `entrust_no`");
CALL sp_add_column_if_absent('auction_signup', 'pre_check_by',
    "VARCHAR(64) DEFAULT NULL COMMENT '资格初核经办人（辅助机构）' AFTER `reviewer_id`");

-- 个人委托：标记发布来源与关联委托单
CALL sp_add_column_if_absent('listing', 'consignment_id',
    "BIGINT DEFAULT NULL COMMENT '关联委托单ID（平台受托发布）' AFTER `owner_account_id`");
CALL sp_add_column_if_absent('listing', 'publish_source',
    "VARCHAR(32) NOT NULL DEFAULT 'SELF' COMMENT 'SELF自行发布 CONSIGNMENT平台受托发布' AFTER `consignment_id`");

-- 账号注销（逻辑删除）
-- 说明：不复用 status —— 「封禁」可解封、「注销」需保留用户名/手机号占用并支持恢复，
--       两者生命周期不同，用独立标记更安全（登录校验时 deleted=1 优先拦截）
CALL sp_add_column_if_absent('sys_user', 'deleted',
    "TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否已注销（逻辑删除）：0否 1是' AFTER `banned_by`");
CALL sp_add_column_if_absent('sys_user', 'deleted_at',
    "DATETIME DEFAULT NULL COMMENT '注销时间' AFTER `deleted`");
CALL sp_add_column_if_absent('sys_user', 'delete_reason',
    "VARCHAR(300) DEFAULT NULL COMMENT '注销原因' AFTER `deleted_at`");
CALL sp_add_column_if_absent('sys_user', 'deleted_by',
    "BIGINT DEFAULT NULL COMMENT '注销操作人ID' AFTER `delete_reason`");

-- 邀请码作废信息（status 取值：UNUSED 未使用 / USED 已使用 / VOID 已作废 / EXPIRED 已过期）
CALL sp_add_column_if_absent('sys_invite_code', 'void_reason',
    "VARCHAR(200) DEFAULT NULL COMMENT '作废原因（status=VOID 时有效）' AFTER `remark`");
CALL sp_add_column_if_absent('sys_invite_code', 'voided_at',
    "DATETIME DEFAULT NULL COMMENT '作废时间' AFTER `void_reason`");
CALL sp_add_column_if_absent('sys_invite_code', 'voided_by',
    "BIGINT DEFAULT NULL COMMENT '作废操作人ID' AFTER `voided_at`");

-- 实名唯一索引（id_card_key 为 NULL 时不参与唯一约束，故驳回后可重新提交）
CALL sp_add_column_if_absent('sys_identity_verify', 'id_card_key',
    "VARCHAR(64) DEFAULT NULL COMMENT '实名唯一键（哈希），REJECTED 时置 NULL' AFTER `id_card`");

DROP PROCEDURE IF EXISTS `sp_add_index_if_absent`;

DELIMITER $$
CREATE PROCEDURE `sp_add_index_if_absent`(
    IN p_table VARCHAR(64),
    IN p_index VARCHAR(64),
    IN p_columns VARCHAR(200)
)
BEGIN
    IF NOT EXISTS(SELECT 1
                  FROM information_schema.STATISTICS
                  WHERE TABLE_SCHEMA = DATABASE()
                    AND TABLE_NAME = p_table
                    AND INDEX_NAME = p_index) THEN
        SET @ddl = CONCAT('ALTER TABLE `', p_table, '` ADD ', p_columns);
        PREPARE stmt FROM @ddl;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END$$
DELIMITER ;

CALL sp_add_index_if_absent('sys_user', 'uk_id_card_key',
    'UNIQUE KEY `uk_id_card_key` (`id_card_key`)');
CALL sp_add_index_if_absent('sys_identity_verify', 'uk_id_card_key',
    'UNIQUE KEY `uk_id_card_key` (`id_card_key`)');
CALL sp_add_index_if_absent('listing', 'idx_review_status',
    'KEY `idx_review_status` (`review_status`)');

DROP PROCEDURE IF EXISTS `sp_add_index_if_absent`;
DROP PROCEDURE IF EXISTS `sp_add_column_if_absent`;

-- ===================================================================
--  建表完成
-- ===================================================================
SELECT '建表完成：基础 18 张表（含企业认证、实名认证、邀请码、消息、浏览记录、短信验证码、上传文件、行政区划）' AS result;

-- ===================================================================
--  18. 功能对齐补充（2026-02）
--     背景：前端迭代新增了「管理员分级 / 注销申请 / 解封复核 / 成交锁定 /
--           线索删除 / 站内信删除 / 邀请码删除 / 法拍提醒」等能力，
--           本节把对应字段与表补齐，保持「功能 ↔ 数据库」一致。
--     说明：沿用 information_schema 判断，脚本可重复执行。
-- ===================================================================
DROP PROCEDURE IF EXISTS `sp_add_column_if_absent`;

DELIMITER $$
CREATE PROCEDURE `sp_add_column_if_absent`(
    IN p_table VARCHAR(64),
    IN p_column VARCHAR(64),
    IN p_definition VARCHAR(600)
)
BEGIN
    IF NOT EXISTS(SELECT 1
                  FROM information_schema.COLUMNS
                  WHERE TABLE_SCHEMA = DATABASE()
                    AND TABLE_NAME = p_table
                    AND COLUMN_NAME = p_column) THEN
        SET @ddl = CONCAT('ALTER TABLE `', p_table, '` ADD COLUMN `', p_column, '` ', p_definition);
        PREPARE stmt FROM @ddl;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END$$
DELIMITER ;

-- ---------------------------------------------------------------
-- 18.1 管理员分级（系统管理 → 管理员）
--      role 仍为 ADMIN；admin_role 区分 SYSTEM 系统管理员 / SUPER 超级管理员 / ADMIN 运营管理员
--      SYSTEM 唯一且受保护（不可停用/删除/降级）；SUPER 只能管理 ADMIN，同级互斥
--      服务端必须按 token 判定层级，不接受请求体传入的 admin_role
-- ---------------------------------------------------------------
CALL sp_add_column_if_absent('sys_user', 'admin_role',
    "VARCHAR(32) DEFAULT NULL COMMENT '管理员层级：SYSTEM系统管理员 SUPER超级管理员 ADMIN运营管理员（role=ADMIN 时有值）' AFTER `user_type`");

-- ---------------------------------------------------------------
-- 18.1.1 企业账号的注册信息（v5.38 注册接口落库时补齐）
--        注册阶段只采集单位名称与经办人职务；信用代码与资质材料在「认证中心」提交，
--        审核通过后才写入 sys_enterprise_apply 与 credit_code
-- ---------------------------------------------------------------
CALL sp_add_column_if_absent('sys_user', 'company',
    "VARCHAR(128) DEFAULT NULL COMMENT '企业单位名称（营业执照全称，仅企业账号有值）' AFTER `user_type`");
CALL sp_add_column_if_absent('sys_user', 'contact_title',
    "VARCHAR(64) DEFAULT NULL COMMENT '企业经办人职务（选填，仅企业账号有值）' AFTER `company`");

-- ---------------------------------------------------------------
-- 18.2 认证材料与提交时间（审核页需要看到"提交了什么"）
-- ---------------------------------------------------------------
CALL sp_add_column_if_absent('sys_user', 'id_card_front_url',
    "VARCHAR(255) DEFAULT NULL COMMENT '身份证人像面地址（实名认证材料）' AFTER `id_card_key`");
CALL sp_add_column_if_absent('sys_user', 'id_card_back_url',
    "VARCHAR(255) DEFAULT NULL COMMENT '身份证国徽面地址（实名认证材料，与人像面同时必传）' AFTER `id_card_front_url`");
CALL sp_add_column_if_absent('sys_user', 'license_url',
    "VARCHAR(255) DEFAULT NULL COMMENT '营业执照地址（企业资质材料）' AFTER `credit_code`");
CALL sp_add_column_if_absent('sys_user', 'auth_letter_url',
    "VARCHAR(255) DEFAULT NULL COMMENT '经办人授权委托书地址（企业资质材料）' AFTER `license_url`");
-- v5.41：证件材料历史上曾是前端压缩后的 data URL（可达 1MB+），
-- VARCHAR(255) 存不下会直接报 Data too long。文件服务（C1/C3）落地后
-- 这里应改回 VARCHAR(255) 只存 URL —— 那时由后端真正落盘。
ALTER TABLE `sys_user` MODIFY COLUMN `id_card_front_url`
    MEDIUMTEXT DEFAULT NULL COMMENT '身份证人像面（兼容历史 data URL，正式环境存文件 URL）';
ALTER TABLE `sys_user` MODIFY COLUMN `id_card_back_url`
    MEDIUMTEXT DEFAULT NULL COMMENT '身份证国徽面（同上）';

-- v5.42：下架独立状态需要记录原因与时间（v5.15 口径：下架必须填原因并告知发布主体）
CALL sp_add_column_if_absent('listing', 'offline_reason',
    "VARCHAR(300) DEFAULT NULL COMMENT '下架原因（status=OFFLINE 时必填，需告知发布主体）' AFTER \`deal_remark\`");
CALL sp_add_column_if_absent('listing', 'offline_at',
    "DATETIME DEFAULT NULL COMMENT '下架时间' AFTER \`offline_reason\`");

-- v5.41：身份证号改为 AES-GCM 密文存储（base64 约 64~100 字符），
-- 原来按明文 18 位设计的 VARCHAR(32) 放不下，插入会报 Data too long。
-- MODIFY 本身幂等，重复执行无副作用。
ALTER TABLE `sys_user` MODIFY COLUMN `id_card`
    VARCHAR(255) DEFAULT NULL COMMENT '身份证号（AES-GCM 密文，禁止明文，v5.41 起扩容）';
ALTER TABLE `sys_identity_verify` MODIFY COLUMN `id_card`
    VARCHAR(255) NOT NULL COMMENT '身份证号（AES-GCM 密文，v5.41 起扩容）';

CALL sp_add_column_if_absent('sys_user', 'identity_submitted_at',
    "DATETIME DEFAULT NULL COMMENT '实名认证提交时间' AFTER `identity_status`");
CALL sp_add_column_if_absent('sys_user', 'enterprise_submitted_at',
    "DATETIME DEFAULT NULL COMMENT '企业资质提交时间' AFTER `enterprise_status`");

-- ---------------------------------------------------------------
-- 18.3 注销申请（用户/企业自助申请 + 冷静期 + 平台确认）
--      独立于 status：申请后账号仍可用，确认后才置 deleted=1
-- ---------------------------------------------------------------
CALL sp_add_column_if_absent('sys_user', 'cancel_status',
    "VARCHAR(32) NOT NULL DEFAULT 'NONE' COMMENT '注销申请状态：NONE/PENDING/APPROVED/REJECTED' AFTER `deleted_by`");
CALL sp_add_column_if_absent('sys_user', 'cancel_reason',
    "VARCHAR(300) DEFAULT NULL COMMENT '用户填写的注销原因' AFTER `cancel_status`");
CALL sp_add_column_if_absent('sys_user', 'cancel_requested_at',
    "DATETIME DEFAULT NULL COMMENT '注销申请时间（用于 7 天冷静期计算）' AFTER `cancel_reason`");
CALL sp_add_column_if_absent('sys_user', 'cancel_review_remark',
    "VARCHAR(300) DEFAULT NULL COMMENT '注销审核意见（驳回原因）' AFTER `cancel_requested_at`");
CALL sp_add_column_if_absent('sys_user', 'cancel_handled_at',
    "DATETIME DEFAULT NULL COMMENT '注销审核处理时间' AFTER `cancel_review_remark`");

-- ---------------------------------------------------------------
-- 18.4 解封复核（运营管理员申请，超级管理员复核）
-- ---------------------------------------------------------------
CALL sp_add_column_if_absent('sys_user', 'unban_status',
    "VARCHAR(32) NOT NULL DEFAULT 'NONE' COMMENT '解封申请状态：NONE/PENDING/APPROVED/REJECTED' AFTER `cancel_handled_at`");
CALL sp_add_column_if_absent('sys_user', 'unban_reason',
    "VARCHAR(300) DEFAULT NULL COMMENT '申请解封的理由' AFTER `unban_status`");
CALL sp_add_column_if_absent('sys_user', 'unban_requested_at',
    "DATETIME DEFAULT NULL COMMENT '解封申请时间' AFTER `unban_reason`");
CALL sp_add_column_if_absent('sys_user', 'unban_requested_by',
    "VARCHAR(64) DEFAULT NULL COMMENT '解封申请的操作人（运营管理员）' AFTER `unban_requested_at`");
CALL sp_add_column_if_absent('sys_user', 'unban_review_remark',
    "VARCHAR(300) DEFAULT NULL COMMENT '解封复核意见' AFTER `unban_requested_by`");
CALL sp_add_column_if_absent('sys_user', 'unban_handled_at',
    "DATETIME DEFAULT NULL COMMENT '解封复核时间' AFTER `unban_review_remark`");

-- ---------------------------------------------------------------
-- 18.5 成交与抢先锁定
--      PUBLISHED →(用户锁定,24h)→ LOCKED →(运营确认)→ DEALT
--      运营管理员确认成交必须填 deal_remark（可追溯依据）
-- ---------------------------------------------------------------
CALL sp_add_column_if_absent('listing', 'dealt_at',
    "DATETIME DEFAULT NULL COMMENT '成交时间' AFTER `submitted_review_at`");
CALL sp_add_column_if_absent('listing', 'deal_source',
    "VARCHAR(32) DEFAULT NULL COMMENT '成交来源：ADMIN运营标记 USER_FIRST用户抢先锁定' AFTER `dealt_at`");
CALL sp_add_column_if_absent('listing', 'deal_remark',
    "VARCHAR(500) DEFAULT NULL COMMENT '成交备注（成交方式/买受人/依据，运营管理员必填）' AFTER `deal_source`");
CALL sp_add_column_if_absent('listing', 'locked_by_user_id',
    "BIGINT DEFAULT NULL COMMENT '抢先锁定人ID（status=LOCKED 时有效）' AFTER `deal_remark`");
CALL sp_add_column_if_absent('listing', 'locked_at',
    "DATETIME DEFAULT NULL COMMENT '锁定时间' AFTER `locked_by_user_id`");
CALL sp_add_column_if_absent('listing', 'lock_expires_at',
    "DATETIME DEFAULT NULL COMMENT '锁定到期时间（超时由定时任务释放）' AFTER `locked_at`");

-- ---------------------------------------------------------------
-- 18.6 线索删除（后台删除 / 用户删除自己的意向）
-- ---------------------------------------------------------------
CALL sp_add_column_if_absent('lead', 'deleted',
    "TINYINT(1) NOT NULL DEFAULT 0 COMMENT '逻辑删除：0否 1是' AFTER `status`");
CALL sp_add_column_if_absent('lead', 'deleted_at',
    "DATETIME DEFAULT NULL COMMENT '删除时间' AFTER `deleted`");
CALL sp_add_column_if_absent('lead', 'delete_reason',
    "VARCHAR(200) DEFAULT NULL COMMENT '删除原因' AFTER `deleted_at`");

-- ---------------------------------------------------------------
-- 18.7 站内信删除
-- ---------------------------------------------------------------
CALL sp_add_column_if_absent('sys_message', 'deleted',
    "TINYINT(1) NOT NULL DEFAULT 0 COMMENT '逻辑删除：0否 1是（用户删除后不再展示）' AFTER `is_read`");
CALL sp_add_column_if_absent('sys_message', 'deleted_at',
    "DATETIME DEFAULT NULL COMMENT '删除时间' AFTER `deleted`");

-- ---------------------------------------------------------------
-- 18.8 邀请码删除（与作废区分：作废保留记录，删除从列表移除）
-- ---------------------------------------------------------------
CALL sp_add_column_if_absent('sys_invite_code', 'deleted',
    "TINYINT(1) NOT NULL DEFAULT 0 COMMENT '逻辑删除：0否 1是（仅超级管理员可删）' AFTER `voided_by`");
CALL sp_add_column_if_absent('sys_invite_code', 'deleted_at',
    "DATETIME DEFAULT NULL COMMENT '删除时间' AFTER `deleted`");

-- ---------------------------------------------------------------
-- 18.9 新增表：法拍开拍提醒订阅
--      与 auction_signup（报名参拍）是两件事：
--      报名 = 参与竞拍资格；提醒 = 只在开拍前通知，不需要报名
--      uk_user_listing 保证同一用户同一场次只订阅一次；
--      (user_id, listing_id, auction_time) 用于推送去重
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_auction_reminder`
(
    `id`            BIGINT   NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id`       BIGINT   NOT NULL COMMENT '订阅人ID',
    `listing_id`    BIGINT   NOT NULL COMMENT '法拍场次（listing.id）',
    `auction_time`  DATETIME DEFAULT NULL COMMENT '订阅时的开拍时间（用于推送去重）',
    `notified`      TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否已推送提醒：0否 1是',
    `notified_at`   DATETIME DEFAULT NULL COMMENT '推送时间',
    `created_at`    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '订阅时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_listing` (`user_id`, `listing_id`),
    KEY `idx_listing` (`listing_id`),
    KEY `idx_auction_time` (`auction_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='法拍开拍提醒订阅';


-- ---------------------------------------------------------------
-- 18.10 委托申请受理制 + 撤回 3 天自动删除（v5.10）
--      申请阶段不要求权属材料：ownership_docs / authorization_doc 以
--      空数组 / 空串落库，受理通过后再补齐；撤回满 72 小时未重提由
--      定时任务（或读取时惰性清理）软删除，并写入站内信告知用户。
-- ---------------------------------------------------------------
CALL sp_add_column_if_absent('asset_consignment', 'accepted_at',
    "DATETIME DEFAULT NULL COMMENT '申请受理 / 不予受理时间' AFTER `reviewed_at`");
CALL sp_add_column_if_absent('asset_consignment', 'apply_remark',
    "VARCHAR(500) DEFAULT NULL COMMENT '不予受理理由' AFTER `accepted_at`");
CALL sp_add_column_if_absent('asset_consignment', 'withdrawn_at',
    "DATETIME DEFAULT NULL COMMENT '撤回时间：3 天内未重新提交自动删除' AFTER `published_at`");
CALL sp_add_column_if_absent('asset_consignment', 'deleted_at',
    "DATETIME DEFAULT NULL COMMENT '自动 / 手动删除时间' AFTER `deleted`");

-- ---------------------------------------------------------------
-- 18.10.1 法拍场次软删除（v5.20）
--        仅「法院裁定撤回」的场次允许删除；成交 / 流拍必须保留。
--        删除时同步软删除报名并下架关联公告，避免"没有场次却还能报名"。
-- ---------------------------------------------------------------
CALL sp_add_column_if_absent('auction_session', 'deleted',
    "TINYINT(1) NOT NULL DEFAULT 0 COMMENT '软删除：法院撤回后场次作废' AFTER `status`");
CALL sp_add_column_if_absent('auction_session', 'deleted_at',
    "DATETIME DEFAULT NULL COMMENT '删除时间' AFTER `deleted`");
CALL sp_add_column_if_absent('auction_session', 'delete_reason',
    "VARCHAR(500) DEFAULT NULL COMMENT '删除原因（法院撤回说明）' AFTER `deleted_at`");

-- ---------------------------------------------------------------
-- 18.11 权限治理（v5.18）：会话 / 细粒度授权 / 双人复核 / 安全策略
--
-- 设计口径（与 docs/06 §9.7 一致）：
--   · 身份只认 token：所有后台接口按 sys_admin_session 反查账号与层级，
--     绝不信任请求体里的 role / adminRole / permissions
--   · 模块级授权 + 到期自动回收 + 只读账号 + 数据范围（负责区域）
--   · 关键操作（停用/删除超管、重置密码、清空数据）走双人复核 + MFA
--   · 审计日志只追加：不提供 UPDATE / DELETE 接口，应用账号也不授予该权限
-- ---------------------------------------------------------------
CALL sp_add_column_if_absent('sys_user', 'permissions_json',
    "JSON DEFAULT NULL COMMENT '模块权限数组：REVIEW/ASSET/LEAD/AUCTION/USER/ENTERPRISE/CONSIGN/INVITE/LOG/ADMIN' AFTER `admin_role`");
CALL sp_add_column_if_absent('sys_user', 'permission_expire_at',
    "DATETIME DEFAULT NULL COMMENT '临时授权到期时间，到期自动回收（NULL=长期）' AFTER `permissions_json`");
CALL sp_add_column_if_absent('sys_user', 'read_only',
    "TINYINT(1) NOT NULL DEFAULT 0 COMMENT '只读账号：可查看不能写' AFTER `permission_expire_at`");
CALL sp_add_column_if_absent('sys_user', 'scope_regions',
    "JSON DEFAULT NULL COMMENT '数据范围：负责区域枚举数组，空=全部' AFTER `read_only`");
CALL sp_add_column_if_absent('sys_user', 'last_login_at',
    "DATETIME DEFAULT NULL COMMENT '最近登录时间（长期未登录体检用）' AFTER `scope_regions`");
CALL sp_add_column_if_absent('sys_user', 'last_login_ip',
    "VARCHAR(64) DEFAULT NULL COMMENT '最近登录 IP（异地登录提醒）' AFTER `last_login_at`");
CALL sp_add_column_if_absent('sys_user', 'last_login_ua',
    "VARCHAR(500) DEFAULT NULL COMMENT '最近登录设备 UA' AFTER `last_login_ip`");
CALL sp_add_column_if_absent('sys_user', 'failed_attempts',
    "INT NOT NULL DEFAULT 0 COMMENT '连续登录失败次数' AFTER `last_login_ua`");
CALL sp_add_column_if_absent('sys_user', 'locked_until',
    "DATETIME DEFAULT NULL COMMENT '登录锁定截止时间' AFTER `failed_attempts`");
CALL sp_add_column_if_absent('sys_user', 'mfa_enabled',
    "TINYINT(1) NOT NULL DEFAULT 1 COMMENT '是否启用动态口令（关键操作）' AFTER `locked_until`");

-- 18.11.1 服务端会话表：token 只存哈希，登出/停用/改密即吊销
CREATE TABLE IF NOT EXISTS `sys_admin_session`
(
    `id`             BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `token_hash`     CHAR(64)     NOT NULL COMMENT 'token 的 SHA-256（库中不存明文 token）',
    `account_id`     BIGINT       NOT NULL COMMENT 'sys_user.id',
    `admin_role`     VARCHAR(16)  NOT NULL COMMENT 'SYSTEM / SUPER / ADMIN（签发时快照）',
    `issued_at`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '签发时间',
    `last_active_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '最后活跃时间（空闲超时）',
    `ip`             VARCHAR(64)  DEFAULT NULL COMMENT '登录 IP',
    `user_agent`     VARCHAR(500) DEFAULT NULL COMMENT '登录设备 UA',
    `revoked_at`     DATETIME     DEFAULT NULL COMMENT '吊销时间（登出/停用/改密/删除）',
    `revoked_reason` VARCHAR(100) DEFAULT NULL COMMENT '吊销原因',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_token_hash` (`token_hash`),
    KEY `idx_account` (`account_id`),
    KEY `idx_active` (`revoked_at`, `last_active_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='管理员会话（token 哈希 + 最后活跃时间）';

-- 18.11.2 敏感操作复核单：双人复核 + MFA
CREATE TABLE IF NOT EXISTS `sys_sensitive_approval`
(
    `id`             BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `action`         VARCHAR(32)  NOT NULL COMMENT 'DELETE_ADMIN / TOGGLE_ADMIN / RESET_ADMIN_PWD / CLEAR_DATA',
    `target_id`      BIGINT       DEFAULT NULL COMMENT '目标账号 ID',
    `target_name`    VARCHAR(200) DEFAULT NULL COMMENT '目标展示名（快照）',
    `summary`        VARCHAR(500) DEFAULT NULL COMMENT '操作说明',
    `payload_json`   TEXT         DEFAULT NULL COMMENT '执行参数（密码须加密或一次性令牌，禁止明文落库）',
    `requested_by`   VARCHAR(100) NOT NULL COMMENT '发起人昵称',
    `requested_by_id` BIGINT      NOT NULL COMMENT '发起人账号 ID',
    `requested_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发起时间',
    `expires_at`     DATETIME     NOT NULL COMMENT '过期时间（默认 30 分钟）',
    `status`         VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / EXECUTED / REJECTED / EXPIRED',
    `reviewed_by`    VARCHAR(100) DEFAULT NULL COMMENT '复核人昵称',
    `reviewed_by_id` BIGINT       DEFAULT NULL COMMENT '复核人账号 ID',
    `reviewed_at`    DATETIME     DEFAULT NULL COMMENT '复核时间',
    `remark`         VARCHAR(500) DEFAULT NULL COMMENT '复核意见 / 驳回原因',
    `result`         VARCHAR(500) DEFAULT NULL COMMENT '执行结果',
    `mfa_verified`   TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '发起时是否校验动态口令',
    PRIMARY KEY (`id`),
    KEY `idx_status` (`status`, `expires_at`),
    KEY `idx_requester` (`requested_by_id`),
    CONSTRAINT `ck_approval_status` CHECK (`status` IN ('PENDING', 'APPROVED', 'EXECUTED', 'REJECTED', 'EXPIRED', 'FAILED'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='敏感操作双人复核单';

-- v5.54：复核状态扩为 PENDING / APPROVED（已批准待执行）/ EXECUTED / FAILED / REJECTED / EXPIRED
-- 老库的 CHECK 约束只允许四种，批准后执行失败会直接 500（约束冲突），这里幂等重建
SET @ck := (SELECT COUNT(*) FROM information_schema.check_constraints
            WHERE constraint_schema = DATABASE() AND constraint_name = 'ck_approval_status');
SET @sql := IF(@ck > 0, 'ALTER TABLE `sys_sensitive_approval` DROP CHECK `ck_approval_status`', 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
ALTER TABLE `sys_sensitive_approval`
    ADD CONSTRAINT `ck_approval_status`
        CHECK (`status` IN ('PENDING', 'APPROVED', 'EXECUTED', 'REJECTED', 'EXPIRED', 'FAILED'));

-- 18.11.3 安全策略（单行配置）
CREATE TABLE IF NOT EXISTS `sys_security_policy`
(
    `id`                  BIGINT   NOT NULL AUTO_INCREMENT COMMENT '主键（固定 1 行）',
    `idle_minutes`        INT      NOT NULL DEFAULT 30 COMMENT '空闲超时分钟，0=不超时',
    `max_failed_attempts` INT      NOT NULL DEFAULT 5 COMMENT '连续失败锁定次数',
    `lock_minutes`        INT      NOT NULL DEFAULT 10 COMMENT '锁定时长（分钟）',
    `password_min_length` INT      NOT NULL DEFAULT 8 COMMENT '密码最小长度',
    `require_complexity`  TINYINT(1) NOT NULL DEFAULT 1 COMMENT '是否要求特殊字符',
    `mfa_for_sensitive`   TINYINT(1) NOT NULL DEFAULT 1 COMMENT '关键操作是否校验动态口令',
    `dual_approval`       TINYINT(1) NOT NULL DEFAULT 1 COMMENT '关键操作是否双人复核',
    `updated_by`          VARCHAR(100) DEFAULT NULL COMMENT '最后修改人',
    `updated_at`          DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    PRIMARY KEY (`id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='安全策略（空闲超时/失败锁定/密码强度/MFA/双人复核）';

INSERT INTO `sys_security_policy` (`id`)
SELECT 1 WHERE NOT EXISTS (SELECT 1 FROM `sys_security_policy` WHERE `id` = 1);

-- ---------------------------------------------------------------
-- 18.12 强制停用额度 + 审计日志分域（v5.29）
--   · 超级管理员每天 5 次强制停用（免复核、必须留日志）；
--     系统管理员停用/删除直接执行、只记日志；额度按自然日重置。
--   · 审计日志按 ADMIN（系统管理员）/ USER（用户）分域，
--     后台默认展示 ADMIN 域，导出时带日志域列。
-- ---------------------------------------------------------------
CALL sp_add_column_if_absent('sys_operation_log', 'domain',
    "VARCHAR(16) NOT NULL DEFAULT 'ADMIN' COMMENT '日志域：ADMIN系统管理员 USER用户' AFTER `module`");
CALL sp_add_column_if_absent('sys_operation_log', 'operator_role',
    "VARCHAR(16) DEFAULT NULL COMMENT '操作人层级：SYSTEM/SUPER/ADMIN' AFTER `username`");
CALL sp_add_column_if_absent('sys_operation_log', 'user_agent',
    "VARCHAR(500) DEFAULT NULL COMMENT '客户端 UA' AFTER `ip`");
CALL sp_add_column_if_absent('sys_operation_log', 'before_value',
    "VARCHAR(1000) DEFAULT NULL COMMENT '操作前值' AFTER `params`");
CALL sp_add_column_if_absent('sys_operation_log', 'after_value',
    "VARCHAR(1000) DEFAULT NULL COMMENT '操作后值' AFTER `before_value`");

CREATE TABLE IF NOT EXISTS `sys_force_disable_usage`
(
    `account_id` BIGINT   NOT NULL COMMENT '执行强制停用的管理员账号ID',
    `usage_date` DATE     NOT NULL COMMENT '自然日',
    `used_count` INT      NOT NULL DEFAULT 0 COMMENT '当日已用次数',
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`account_id`, `usage_date`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='超级管理员强制停用额度（每日 5 次）';

-- ---------------------------------------------------------------
-- 18.13 前后端对齐补漏（v5.34 评审）
--   · 协同消息与用户站内信分表：此前 E14 只在文档写了表名，DDL 从未落地；
--   · 系统管理员治理 / 管理双模式：模式必须落在服务端会话，不能信前端 localStorage；
--   · 操作日志：前端按 operation_type / target_* 精确筛选，原表只有自由文本 operation；
--   · 安全策略：密码轮换周期与每日强制停用额度改为库配置，不在代码里硬编码；
--   · 应急恢复码：只存哈希、一次性，不得落明文。
-- ---------------------------------------------------------------
CALL sp_add_column_if_absent('sys_operation_log', 'operation_type',
    "VARCHAR(48) DEFAULT NULL COMMENT '操作类型枚举（对应前端 OperationType，按此列筛选）' AFTER `module`");
CALL sp_add_column_if_absent('sys_operation_log', 'target_type',
    "VARCHAR(32) DEFAULT NULL COMMENT '操作对象类型：用户/企业/资产/管理员' AFTER `operation_type`");
CALL sp_add_column_if_absent('sys_operation_log', 'target_name',
    "VARCHAR(200) DEFAULT NULL COMMENT '操作对象展示名' AFTER `target_type`");
CALL sp_add_column_if_absent('sys_admin_session', 'view_mode',
    "VARCHAR(16) NOT NULL DEFAULT 'GOVERNANCE' COMMENT 'GOVERNANCE治理模式 / MANAGEMENT管理模式，以服务端会话为准' AFTER `admin_role`");
-- 服务端会话表启用（v5.61）：以 SHA-256(token) 作会话标识，无需改 JWT 结构
CALL sp_add_column_if_absent('sys_admin_session', 'expires_at',
    "DATETIME DEFAULT NULL COMMENT '会话到期时间（与 JWT exp 对齐）' AFTER `last_active_at`");
CALL sp_add_column_if_absent('sys_admin_session', 'token_version',
    "INT NOT NULL DEFAULT 0 COMMENT '签发时的会话版本；与 sys_user.token_version 不符即已失效' AFTER `expires_at`");
CALL sp_add_column_if_absent('sys_security_policy', 'password_max_age_days',
    "INT NOT NULL DEFAULT 90 COMMENT '密码最长使用天数（到期提醒轮换），0=不限制' AFTER `require_complexity`");
CALL sp_add_column_if_absent('sys_security_policy', 'force_disable_daily_limit',
    "INT NOT NULL DEFAULT 5 COMMENT 'SUPER 每日强制停用额度（免复核但必须留日志）' AFTER `dual_approval`");

-- 离线恢复码启用（v5.61）：只存哈希、7 天有效、一次性
CALL sp_add_column_if_absent('sys_recovery_code', 'expires_at',
    "DATETIME DEFAULT NULL COMMENT '恢复码到期时间（生成后 7 天）' AFTER `created_at`");
CALL sp_add_column_if_absent('sys_recovery_code', 'used_by',
    "BIGINT DEFAULT NULL COMMENT '执行恢复的复核管理员 ID' AFTER `used_at`");

CALL sp_add_column_if_absent('sys_upload_file', 'thumb_key',
    "VARCHAR(255) DEFAULT NULL COMMENT '缩略图存储键 yyyy/MM/uuid.jpg；空=未生成' AFTER `url`");

-- 上传文件内容扫描结论（v5.65）：材料是审核证据，"当初扫过没有"必须可追溯
CALL sp_add_column_if_absent('sys_upload_file', 'scan_status',
    "VARCHAR(16) DEFAULT NULL COMMENT '内容扫描结论：CLEAN/INFECTED/UNAVAILABLE' AFTER `uploader_id`");
CALL sp_add_column_if_absent('sys_upload_file', 'scan_engine',
    "VARCHAR(32) DEFAULT NULL COMMENT '扫描引擎：heuristic/clamav/none' AFTER `scan_status`");
CALL sp_add_column_if_absent('sys_upload_file', 'scan_at',
    "DATETIME DEFAULT NULL COMMENT '扫描时间' AFTER `scan_engine`");

-- 线索跟进人展示名（冗余存储）：分配后账号可能被停用/删除，历史线索仍要能看清当时是谁跟的。
-- 只存展示名、不做外键，避免删号后线索列表出现「待分配」。
CALL sp_add_column_if_absent('lead', 'handler_name',
    "VARCHAR(64) DEFAULT NULL COMMENT '跟进人展示名（冗余；账号停用/删除后仍可追溯）' AFTER `handler_id`");

-- 密码找回增加来源（v5.100）：人工核实与手机验证码自助共用一张表，
-- 后台"密码找回"页据此区分，短信自助的记录无人值守也要可查。
CALL sp_add_column_if_absent('sys_password_reset_request', 'source',
    "VARCHAR(16) NOT NULL DEFAULT 'MANUAL' COMMENT '来源：MANUAL 人工核实 / SMS 手机验证码自助' AFTER `identity_tail`");

-- 18.13.1 后台协同消息主表（与用户站内信 sys_message 物理隔离）
CREATE TABLE IF NOT EXISTS `sys_admin_notice`
(
    `id`             BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    `kind`           VARCHAR(24)   NOT NULL COMMENT 'UNBAN/ASSET_REVIEW/CANCEL/LOCK/CONSIGNMENT/MANUAL/SECURITY',
    `title`          VARCHAR(200)  NOT NULL COMMENT '标题',
    `content`        VARCHAR(1000) NOT NULL COMMENT '正文',
    `link`           VARCHAR(300)  DEFAULT NULL COMMENT '后台管理路由深链（/admin/**）；不得指向前台用户页，跳转前校验目标路由权限',
    `sender_name`    VARCHAR(64)   NOT NULL DEFAULT '系统' COMMENT '系统事件为「系统」，手动发送为操作人昵称',
    `sender_role`    VARCHAR(16)   DEFAULT NULL COMMENT '发送人层级 SYSTEM/SUPER/ADMIN',
    `target_role`    VARCHAR(16)   NOT NULL DEFAULT 'ALL' COMMENT '广播范围 SYSTEM/SUPER/ADMIN/ALL',
    `to_account_ids` JSON          DEFAULT NULL COMMENT '定向接收人账号 ID；非空时优先于 target_role',
    `created_by`     BIGINT        DEFAULT NULL COMMENT '手动发送人账号 ID；系统自动事件为空',
    `created_at`     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_kind` (`kind`, `created_at`),
    KEY `idx_created` (`created_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='后台协同消息（管理员待办 / 层级沟通，与用户站内信分表）';

-- 18.13.2 已读状态按管理员账号分别记录，点击消息即已读（幂等）
-- cleared=1 表示该管理员主动「清空已读」：消息本体保留（其他未读管理员仍可见），
-- 只对本人从列表隐藏；自动清理 job 会按保留期物理删除本体与本表的全部关联记录。
CREATE TABLE IF NOT EXISTS `sys_admin_notice_read`
(
    `notice_id`  BIGINT   NOT NULL,
    `account_id` BIGINT   NOT NULL COMMENT '管理员账号 ID',
    `read_at`    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `cleared`    TINYINT(1) NOT NULL DEFAULT 0 COMMENT '本人是否已清空：1=从自己列表隐藏',
    PRIMARY KEY (`notice_id`, `account_id`),
    KEY `idx_account` (`account_id`, `read_at`),
    KEY `idx_cleared` (`cleared`, `read_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='协同消息已读记录（一人一条，重复点击不报错）';

-- 已有库升级：补 cleared 列（CREATE TABLE IF NOT EXISTS 对现存表不生效）
CALL sp_add_column_if_absent('sys_admin_notice_read', 'cleared',
    "TINYINT(1) NOT NULL DEFAULT 0 COMMENT '本人是否已清空：1=从自己列表隐藏' AFTER `read_at`");

-- 18.13.3 应急恢复码：仅 SYSTEM 可签发，库中只存哈希、用完即失效
CREATE TABLE IF NOT EXISTS `sys_recovery_code`
(
    `id`         BIGINT      NOT NULL AUTO_INCREMENT,
    `account_id` BIGINT      NOT NULL COMMENT 'SYSTEM 账号 ID',
    `code_hash`  CHAR(64)    NOT NULL COMMENT '恢复码 SHA-256；明文只在生成时展示一次',
    `created_at` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `used_at`    DATETIME    DEFAULT NULL COMMENT '使用后立即置时间，且不得复用',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_code_hash` (`code_hash`),
    KEY `idx_account` (`account_id`, `used_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='系统管理员应急恢复码（签发时先作废旧码，同事务行锁）';

DROP PROCEDURE IF EXISTS `sp_add_column_if_absent`;

-- ===================================================================
--  附：与功能不一致 / 暂未使用的对象（供后续清理决策，不影响运行）
--    · sys_dict / sys_dict_item ：数据字典管理页已取消（资产类型硬编码、
--      行政区划独立成 sys_region），当前无功能使用，保留待定
--    · auction_signup           ：v5.5 起已启用，法拍报名不再写入 lead(BID)；
--      历史 lead(lead_type=BID) 仅作兼容保留，接入后端时需迁移到 auction_signup
--    · listing 的出售/招商/法拍专用列：兼容旧数据与种子脚本保留，
--      新代码以 listing_foreclosure 等扩展表为事实源（见 7.1 节）
--    · sys_enterprise_apply / sys_identity_verify ：前端认证数据直接存 sys_user，
--      这两张表暂未写入；建议保留用于「多次提交/驳回历史」审计
--    · asset.longitude / latitude ：暂未使用（预留地图展示）
--    · listing.closed_at / sort_no ：暂未使用（预留）
--    · asset.attachments        ：权属证明材料可复用该字段（[{name,url}]），
--      无需再加 ownership_docs，避免同类字段重复
-- ===================================================================
-- ===================================================================
-- v5.45：用户登录日志（账号详情从此可看多条登录记录，不再只有"最近一次"）
--   成功 / 失败都记，失败原因只写分类（不写密码等敏感信息）
-- ===================================================================
CREATE TABLE IF NOT EXISTS `sys_user_login_log`
(
    `id`          BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id`     BIGINT      DEFAULT NULL COMMENT '账号ID（用户名不存在时为 NULL）',
    `username`    VARCHAR(64) NOT NULL COMMENT '尝试登录的账号名',
    `login_at`    DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '登录时间',
    `ip`          VARCHAR(64) DEFAULT NULL COMMENT '来源 IP',
    `device`      VARCHAR(500) DEFAULT NULL COMMENT 'User-Agent',
    `success`     TINYINT(1)  NOT NULL DEFAULT 0 COMMENT '是否成功',
    `fail_reason` VARCHAR(64) DEFAULT NULL COMMENT '失败分类：BAD_CREDENTIALS / DISABLED / LOCKED',
    PRIMARY KEY (`id`),
    KEY `idx_user_time` (`user_id`, `login_at`),
    KEY `idx_login_at` (`login_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT = '用户登录日志（账号治理详情用）';

-- v5.45 说明：auction_session 的软删除列、auction_signup 的 session_id/bidder_no/pre_check_by
-- 已在上方补列区定义（幂等），这里不重复声明；此前在过程 DROP 之后重复 CALL 会报
-- ERROR 1305 PROCEDURE ... does not exist。

-- ===================================================================
-- v5.75：操作日志按期清理（应用账号没有 DELETE 权限，删除只能走这里）
--
--   为什么不是直接 GRANT DELETE：审计表一旦能被应用删任意行，
--   "谁删的、删了哪段"就无从谈起——出事时账本和被审计者是同一把钥匙。
--   这里用 DEFINER 权限封一个**只会删旧数据**的过程：
--     · 只删 created_at < p_before 的行，没有"清空全表"的用法；
--     · PURGE_LOGS 类型（清理记录本身）永不删除，形成自证链；
--     · 应用账号只拿到 EXECUTE，拿不到 DELETE。
-- ===================================================================
DROP PROCEDURE IF EXISTS `sp_purge_operation_log`;

DELIMITER $$
CREATE PROCEDURE `sp_purge_operation_log`(IN p_before DATETIME, IN p_type VARCHAR(64))
    SQL SECURITY DEFINER
BEGIN
    IF p_before IS NULL THEN
        -- 兜底：调用方漏传截止时间时宁可报错，也不要变成全表删除
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'p_before is required: 日志清理必须指定截止时间';
    END IF;

    DELETE
    FROM `sys_operation_log`
    WHERE `created_at` < p_before
      AND (`operation_type` IS NULL OR `operation_type` COLLATE utf8mb4_general_ci <> 'PURGE_LOGS')
      AND (CHAR_LENGTH(p_type) = 0
           OR `operation_type` COLLATE utf8mb4_general_ci = p_type COLLATE utf8mb4_general_ci
           OR `operation` COLLATE utf8mb4_general_ci = p_type COLLATE utf8mb4_general_ci);

    SELECT ROW_COUNT() AS `deleted`;
END$$
DELIMITER ;

-- ===================================================================
-- v5.80：客服工单（用户咨询与坐席回复）
--
--   为什么不用 sys_message 存会话：那是单向通知，没有状态、认领人、
--   会话线程和内部备注，拿它当会话存储等于把"谁在什么时候回了什么"丢掉。
--   sys_message 只负责在坐席回复时通知用户"你有新回复"。
-- ===================================================================
CREATE TABLE IF NOT EXISTS `cs_ticket`
(
    `id`             BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    `ticket_no`      VARCHAR(32) NOT NULL COMMENT '工单号 CSyyyyMMdd-xxxx',
    `user_id`        BIGINT      NOT NULL COMMENT '提交人账号 ID（归属只认 token）',
    `user_name`      VARCHAR(64) DEFAULT NULL COMMENT '提交人展示名（冗余）',
    `category`       VARCHAR(32) NOT NULL COMMENT '分类：ASSET/QUALIFICATION/AUCTION/CONSIGN/OTHER',
    `subject`        VARCHAR(200) NOT NULL COMMENT '咨询标题',
    `status`         VARCHAR(16) NOT NULL DEFAULT 'NEW' COMMENT 'NEW/FOLLOWING/RESOLVED/CLOSED',
    `handler_id`     BIGINT      DEFAULT NULL COMMENT '认领坐席账号 ID',
    `handler_name`   VARCHAR(64) DEFAULT NULL COMMENT '认领坐席展示名（冗余）',
    `listing_id`     BIGINT      DEFAULT NULL COMMENT '关联挂牌 ID',
    `session_id`     BIGINT      DEFAULT NULL COMMENT '关联法拍场次 ID',
    `priority`       VARCHAR(16) NOT NULL DEFAULT 'NORMAL' COMMENT 'NORMAL/URGENT',
    `sla_due_at`     DATETIME    DEFAULT NULL COMMENT '首次响应截止点（超时由定时任务提醒）',
    `unread_user`    INT         NOT NULL DEFAULT 0 COMMENT '用户未读条数（坐席回复时 +1）',
    `unread_admin`   INT         NOT NULL DEFAULT 0 COMMENT '坐席未读条数（用户回复时 +1）',
    `last_message_at` DATETIME   DEFAULT NULL COMMENT '最后一条消息时间（列表排序用）',
    `created_at`     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`     DATETIME    DEFAULT NULL COMMENT '最后变更时间',
    `closed_at`      DATETIME    DEFAULT NULL COMMENT '关闭时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_cs_ticket_no` (`ticket_no`),
    KEY `idx_cs_ticket_user` (`user_id`, `status`),
    KEY `idx_cs_ticket_status` (`status`, `handler_id`),
    KEY `idx_cs_ticket_updated` (`last_message_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='客服工单（用户咨询）';

CREATE TABLE IF NOT EXISTS `cs_ticket_message`
(
    `id`           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `ticket_id`    BIGINT       NOT NULL COMMENT '工单 ID',
    `sender_type`  VARCHAR(16)  NOT NULL COMMENT 'USER/ADMIN/SYSTEM',
    `sender_id`    BIGINT       DEFAULT NULL COMMENT '发送人账号 ID',
    `sender_name`  VARCHAR(64)  DEFAULT NULL COMMENT '发送人展示名（冗余）',
    `content`      TEXT         NOT NULL COMMENT '消息正文（敏感信息需脱敏）',
    `internal_only` TINYINT(1)  NOT NULL DEFAULT 0 COMMENT '1=内部备注，用户不可见',
    `read_at`      DATETIME     DEFAULT NULL COMMENT '对侧阅读时间',
    `created_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发送时间',
    PRIMARY KEY (`id`),
    KEY `idx_cs_msg_ticket` (`ticket_id`, `id`),
    KEY `idx_cs_msg_unread` (`ticket_id`, `sender_type`, `read_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='客服工单回复流水（只追加不改）';


-- ---------------------------------------------------------------
-- 20. 功能开关（v5.87）
--   · 迭代期间需要停用某个功能时，后台点一下即可，不必改代码重启；
--   · 只存**状态**：名称/父子/覆盖范围在 com.asset.module.feature.service.FeatureCatalog 登记，
--     功能码跟着接口走，放库里必然两处不一致；
--   · ON 启用 / READONLY 只读（只放 GET）/ OFF 停用（全拦）；父级停用则子功能一并失效。
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_feature_switch`
(
    `code`       VARCHAR(48)  NOT NULL COMMENT '功能码（与 FeatureCatalog 一致）',
    `state`      VARCHAR(16)  NOT NULL DEFAULT 'ON' COMMENT 'ON启用/READONLY只读/OFF停用',
    `reason`     VARCHAR(200) DEFAULT NULL COMMENT '原因：前台维护页原样展示',
    `eta`        DATE         DEFAULT NULL COMMENT '预计恢复日期',
    `window_start` DATETIME   DEFAULT NULL COMMENT '维护时段开始（仅 SITE_MAINTENANCE 行使用，到点自动开启）',
    `window_end`   DATETIME   DEFAULT NULL COMMENT '维护时段结束（仅 SITE_MAINTENANCE 行使用，到点自动关闭）',
    `updated_by` VARCHAR(100) DEFAULT NULL COMMENT '最后操作人',
    `updated_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`code`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='功能开关（迭代期间停用某个功能）；站点维护复用此表 SITE_MAINTENANCE 行';

INSERT IGNORE INTO `sys_feature_switch` (`code`, `state`) VALUES
    ('ASSET_ZONE', 'ON'), ('PORTAL_HALL', 'ON'), ('PORTAL_SALE', 'ON'), ('PORTAL_INVEST', 'ON'),
    ('FORECLOSURE', 'ON'), ('LEAD_INTENT', 'ON'),
    ('ENTERPRISE_PUBLISH', 'ON'), ('CONSIGNMENT', 'ON'), ('CS', 'ON'),
    ('INTENT_SUBMIT', 'ON'), ('ASSET_LOCK', 'ON'), ('AUCTION_SIGNUP', 'ON'),
    ('ENTERPRISE_APPLY', 'ON'), ('CONSIGNMENT_APPLY', 'ON'),
    ('ADMIN_LISTING_EDIT', 'ON'), ('ADMIN_REVIEW', 'ON'), ('ADMIN_BATCH', 'ON'),
    ('ADMIN_DEAL', 'ON'), ('ADMIN_REVEAL', 'ON');


-- ---------------------------------------------------------------
-- 21. 信任设备（v5.90）
--   · 绑定动态口令后，可把"当前浏览器"设为信任 N 天，期间敏感操作免输口令；
--   · 只存令牌的 SHA-256，明文只在签发时返回一次；到期/解绑/改密/手动撤销即失效。
-- ---------------------------------------------------------------
CALL sp_add_column_if_absent('sys_security_policy', 'trusted_device_days',
    "INT NOT NULL DEFAULT 30 COMMENT '信任设备天数：0=关闭，默认 30' AFTER `mfa_for_sensitive`");

CREATE TABLE IF NOT EXISTS `sys_mfa_trusted_device`
(
    `id`             BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `account_id`     BIGINT       NOT NULL COMMENT '账号 ID',
    `token_hash`     CHAR(64)     NOT NULL COMMENT '设备令牌的 SHA-256（不存明文）',
    `device_label`   VARCHAR(120) DEFAULT NULL COMMENT '设备名（浏览器/系统，仅展示）',
    `ip`             VARCHAR(64)  DEFAULT NULL COMMENT '签发时 IP',
    `user_agent`     VARCHAR(300) DEFAULT NULL COMMENT '签发时 UA',
    `created_at`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '签发时间',
    `last_used_at`   DATETIME     DEFAULT NULL COMMENT '最近一次免密使用时间',
    `expires_at`     DATETIME     NOT NULL COMMENT '到期时间',
    `revoked_at`     DATETIME     DEFAULT NULL COMMENT '撤销时间',
    `revoked_reason` VARCHAR(64)  DEFAULT NULL COMMENT '撤销原因：解绑口令/手动撤销/改密',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_mfa_device_token` (`token_hash`),
    KEY `idx_mfa_device_account` (`account_id`, `revoked_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='动态口令的信任设备（免二次验证令牌）';


-- ---------------------------------------------------------------
-- 22. 密码找回申请（v5.98）
--   · 短信本期不接，所以不走"验证码自助重置"，走**人工核实 + 一次性重置码**：
--     用户提交申请 → 后台核对注册手机号/证件 → 批准后生成 6 位重置码（客服电话告知）
--     → 用户在页面输入重置码设置新密码。
--   · 重置码只存 SHA-256(request_no + code)，明文只在批准那一刻返回给后台，不落库。
--   · 信息不匹配的也落一条 INVALID：便于后台解释"为什么没收到"，展示层不区分（避免探测账号）。
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_password_reset_request`
(
    `id`                BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `request_no`        VARCHAR(24)  NOT NULL COMMENT '申请编号（用户凭它查进度）',
    `user_id`           BIGINT       DEFAULT NULL COMMENT '匹配到的账号；信息不匹配时为空',
    `username`          VARCHAR(50)  NOT NULL COMMENT '用户填写的账号',
    `user_type`         VARCHAR(16)  DEFAULT NULL COMMENT 'USER / ENTERPRISE',
    `contact_phone`     VARCHAR(11)  NOT NULL COMMENT '填写的注册手机号',
    `identity_tail`     VARCHAR(8)   DEFAULT NULL COMMENT '证件后 4 位（身份证 / 统一社会信用代码）',
    `source`            VARCHAR(16)  NOT NULL DEFAULT 'MANUAL'
        COMMENT '来源：MANUAL 人工核实 / SMS 手机验证码自助',
    `note`              VARCHAR(200) DEFAULT NULL COMMENT '补充说明',
    `status`            VARCHAR(16)  NOT NULL DEFAULT 'PENDING'
        COMMENT 'INVALID未匹配/PENDING待核实/APPROVED已批准/REJECTED已驳回/USED已完成',
    `invalid_reason`    VARCHAR(100) DEFAULT NULL COMMENT '未匹配原因（仅后台可见）',
    `review_remark`     VARCHAR(200) DEFAULT NULL COMMENT '核实备注 / 驳回原因（驳回时展示给用户）',
    `reset_code_hash`   CHAR(64)     DEFAULT NULL COMMENT '重置码哈希：sha256(request_no + code)',
    `reset_expires_at`  DATETIME     DEFAULT NULL COMMENT '重置码到期时间',
    `reset_attempts`    INT          NOT NULL DEFAULT 0 COMMENT '重置码错误次数，超过 5 次作废',
    `reviewed_by`       VARCHAR(100) DEFAULT NULL COMMENT '核实人',
    `reviewed_at`       DATETIME     DEFAULT NULL COMMENT '核实时间',
    `used_at`           DATETIME     DEFAULT NULL COMMENT '完成重置时间',
    `ip`                VARCHAR(64)  DEFAULT NULL COMMENT '提交来源 IP',
    `created_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '提交时间',
    `updated_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_prr_no` (`request_no`),
    KEY `idx_prr_status` (`status`, `created_at`),
    KEY `idx_prr_user` (`user_id`, `created_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='密码找回申请（人工核实 + 一次性重置码）';

-- -------------------------------------------------------------------
-- 账号类型能力标签：个人账号 / 企业账号各自展示哪些能力，后台可增删改。
-- 为什么单独建表而不写死在代码里：平台功能会不断扩展，运营需要自己在后台
-- 调整标签，不必改代码发版。这里只存展示标签，不改变 role / user_type 内部码。
-- -------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_account_capability` (
    `id`           BIGINT       NOT NULL AUTO_INCREMENT,
    `account_code` VARCHAR(16)  NOT NULL COMMENT '账号类型：PERSONAL / ENTERPRISE',
    `label`        VARCHAR(32)  NOT NULL COMMENT '能力标签，如 资产委托',
    `sort_no`      INT          NOT NULL DEFAULT 0 COMMENT '展示顺序，越小越靠前',
    `enabled`      TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '是否展示：1 展示 / 0 隐藏',
    `created_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_ac_code_label` (`account_code`, `label`),
    KEY `idx_ac_code_sort` (`account_code`, `enabled`, `sort_no`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='账号类型能力标签（后台可配置）';

-- 默认能力标签：只插入还不存在的，不覆盖运营在后台的改动
INSERT IGNORE INTO `sys_account_capability` (`account_code`, `label`, `sort_no`) VALUES
('PERSONAL', '资产委托', 10), ('PERSONAL', '意向对接', 20), ('PERSONAL', '法拍报名', 30),
('ENTERPRISE', '资产发布', 10), ('ENTERPRISE', '机构处置', 20), ('ENTERPRISE', '资质审核', 30);

SELECT 'schema 完成：35 张表；法拍报名已启用，个人委托支持申请受理与撤回 3 天自动删除；账号类型能力标签后台可配置' AS result;
