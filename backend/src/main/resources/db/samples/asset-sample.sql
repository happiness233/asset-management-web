-- ===================================================================
--  资产大厅联调示例数据（可选脚本，**不是**演示种子）
--
--  用途：刚接后端时库里没有资产，大厅会是空的，无法确认列表 / 详情 / 筛选是否正常。
--        本脚本插入 5 个资产 + 7 条发布（其中 1 条草稿，用于验证"大厅看不到未发布内容"）。
--
--  与 db/demo/data.sql 的区别：
--    · 这里只有资产与发布，没有账号、没有字典、没有邀请码，不会把演示环境"复活"；
--    · 全部 INSERT IGNORE + 显式主键，可反复执行，不会重复插入、不会覆盖已有数据。
--
--  执行：
--    mysql -h 127.0.0.1 -u root --default-character-set=utf8mb4 < db/samples/asset-sample.sql
--  （禁止用 PowerShell 管道导入，会把中文按 GBK 转码成乱码，见 docs/04 §五）
--
--  删除：见文件末尾的 DELETE 语句（按 id >= 9001 精确删除，不碰真实数据）。
-- ===================================================================
USE `asset_platform`;

-- 资产 id 从 9001 起、发布 id 从 9001 起：与任何真实录入的数据错开，便于一键清理
INSERT IGNORE INTO `asset`
(`id`, `asset_code`, `name`, `category`, `region`, `province_code`, `city_code`, `district_code`, `region_path`,
 `address`, `area`, `floor_info`, `year_built`, `orientation`, `structure`, `owner_name`, `cover_url`, `images`,
 `description`, `status`, `deleted`)
VALUES
(9001, 'HZ-XH-2026-001', '阳光花园 3室2厅住宅', 'RESIDENTIAL', 'HANGZHOU', '330000', '330100', '330106',
 '浙江省 / 杭州市 / 西湖区', '杭州市西湖区文一西路 88 号阳光花园 6 幢 2 单元 1102 室',
 128.50, '11/18层', 2008, '南北', '框架', '张国强', '/img/house-1.svg',
 '["/img/house-1.svg","/img/house-2.svg"]',
 '小区中心位置，满五唯一，学区房，业主置换诚意出售。房屋结构完好，采光通透，配套成熟。',
 'ONLINE', 0),
(9002, 'HZ-XH-2026-002', '西湖印象临街商铺', 'SHOP', 'HANGZHOU', '330000', '330100', '330106',
 '浙江省 / 杭州市 / 西湖区', '杭州市西湖区丰潭路 168 号西湖印象 1 层',
 86.00, '1/2层', 2012, '东', '框架', '杭州西湖印象置业有限公司', '/img/shop-1.svg',
 '["/img/shop-1.svg","/img/shop-2.svg"]',
 '临街旺铺，周边小区密集，适合餐饮、便利店等业态，现处于空置状态，可直接进场。',
 'ONLINE', 0),
(9003, 'HZ-YH-2026-003', '临平新城写字楼整层', 'OFFICE', 'HANGZHOU', '330000', '330100', '330110',
 '浙江省 / 杭州市 / 余杭区', '杭州市余杭区南苑街道临平新城金融中心 A 座 12 层',
 986.00, '12/26层', 2019, '南', '钢混', '杭州临平金融中心开发有限公司', '/img/office-1.svg',
 '["/img/office-1.svg"]',
 '整层办公，南北通透，含 15 个车位，适合区域总部或研发中心办公，物业费另计。',
 'ONLINE', 0),
(9004, 'SH-PD-2026-004', '川沙锦园两居室', 'RESIDENTIAL', 'SHANGHAI', '310000', '310100', '310115',
 '上海市 / 上海市 / 浦东新区', '上海市浦东新区川沙新镇锦园路 25 号 3 幢 502 室',
 89.20, '5/6层', 2003, '南北', '砖混', '李敏', '/img/house-2.svg',
 '["/img/house-2.svg"]',
 '两居室户型方正，地铁 2 号线川沙站步行 900 米，周边学校、商超配套齐全。',
 'ONLINE', 0),
(9005, 'SH-PD-2026-005', '外高桥保税区标准厂房', 'FACTORY', 'SHANGHAI', '310000', '310100', '310115',
 '上海市 / 上海市 / 浦东新区', '上海市浦东新区外高桥保税区富特北路 261 号 B 栋',
 3200.00, '1-3层', 2010, '东西', '轻钢', '上海外高桥保税区开发股份有限公司', '/img/factory-1.svg',
 '["/img/factory-1.svg"]',
 '标准厂房三层，货梯两部，含 500KVA 配电，保税区内可享受相关政策，适合仓储与轻加工。',
 'ONLINE', 0),
(9006, 'HZ-SC-2026-006', '清泰街 88㎡ 住宅（法拍）', 'RESIDENTIAL', 'HANGZHOU', '330000', '330100', '330102',
 '浙江省 / 杭州市 / 上城区', '杭州市上城区清泰街 128 号 2 幢 601 室',
 88.00, '6/7层', 1998, '南', '砖混', '王建华', '/img/court-1.svg',
 '["/img/court-1.svg"]',
 '司法拍卖资产，法院已查封，现状交付。竞买人须自行核实限购、税费与腾退情况。',
 'ONLINE', 0);

INSERT IGNORE INTO `listing`
(`id`, `asset_id`, `publish_type`, `title`, `summary`, `price`, `price_unit`, `negotiable`,
 `rent_price`, `rent_unit`, `lease_term`, `invest_condition`,
 `start_price`, `deposit`, `signup_start`, `signup_end`, `auction_time`, `court_name`, `case_no`,
 `status`, `published_at`, `view_count`, `lead_count`, `is_top`, `sort_no`, `review_status`, `publish_source`, `deleted`)
VALUES
(9001, 9001, 'SALE', '杭州西湖区 128.5㎡ 三居室，满五唯一', '学区房，南北通透，业主诚意出售', 680.0000, '万元', 0,
 NULL, NULL, NULL, NULL,
 NULL, NULL, NULL, NULL, NULL, NULL, NULL,
 'PUBLISHED', '2026-11-01 09:30:00', 128, 3, 1, 0, 'NONE', 'SELF', 0),
(9002, 9002, 'INVEST', '西湖区临街商铺 86㎡ 招租', '临街旺铺，适合餐饮与便利店', 85.0000, '元/㎡/月', 0,
 85.0000, '元/㎡/月', '3 年起租', '押三付三，可协商免租期',
 NULL, NULL, NULL, NULL, NULL, NULL, NULL,
 'PUBLISHED', '2026-11-03 10:00:00', 96, 2, 0, 0, 'NONE', 'SELF', 0),
(9003, 9003, 'SALE', '临平新城金融中心 986㎡ 整层写字楼', '含 15 个车位，适合区域总部', 1250.0000, '万元', 1,
 NULL, NULL, NULL, NULL,
 NULL, NULL, NULL, NULL, NULL, NULL, NULL,
 'PUBLISHED', '2026-11-05 14:20:00', 210, 5, 1, 0, 'NONE', 'SELF', 0),
(9004, 9004, 'SALE', '浦东川沙 89.2㎡ 两居室', '地铁 2 号线 900 米，户型方正', 950.0000, '万元', 0,
 NULL, NULL, NULL, NULL,
 NULL, NULL, NULL, NULL, NULL, NULL, NULL,
 'PUBLISHED', '2026-11-07 08:45:00', 74, 1, 0, 0, 'NONE', 'SELF', 0),
(9005, 9005, 'INVEST', '外高桥保税区 3200㎡ 标准厂房招租', '三层厂房，含 500KVA 配电', 45.0000, '元/㎡/月', 0,
 45.0000, '元/㎡/月', '5 年起租', '押二付六，含物业管理费',
 NULL, NULL, NULL, NULL, NULL, NULL, NULL,
 'PUBLISHED', '2026-11-08 16:10:00', 58, 0, 0, 0, 'NONE', 'SELF', 0),
(9006, 9006, 'FORECLOSURE', '杭州上城区 88㎡ 住宅司法拍卖（一拍）', '法院委托，起拍价 420 万元', NULL, NULL, 0,
 NULL, NULL, NULL, NULL,
 420.0000, 42.0000, '2026-11-10 09:00:00', '2026-12-05 17:00:00', '2026-12-12 10:00:00',
 '杭州市上城区人民法院', '（2026）浙0102执1234号',
 'PUBLISHED', '2026-11-10 09:00:00', 42, 0, 0, 0, 'NONE', 'SELF', 0),
-- 草稿：用于验证"大厅看不到未发布内容"，也不要把它改成 PUBLISHED
(9007, 9003, 'SALE', '（草稿）临平新城写字楼分层出售', '尚未定稿，仅后台可见', 620.0000, '万元', 0,
 NULL, NULL, NULL, NULL,
 NULL, NULL, NULL, NULL, NULL, NULL, NULL,
 'DRAFT', NULL, 0, 0, 0, 0, 'NONE', 'SELF', 0);

-- -------------------------------------------------------------------
--  需要清空这批示例数据时执行（只删 id >= 9001 的记录，不碰真实数据）：
--
--  DELETE FROM `listing` WHERE `id` >= 9001;
--  DELETE FROM `asset`   WHERE `id` >= 9001;
-- -------------------------------------------------------------------
SELECT CONCAT('示例资产 ', (SELECT COUNT(*) FROM `asset` WHERE `id` >= 9001),
              ' 条，示例发布 ', (SELECT COUNT(*) FROM `listing` WHERE `id` >= 9001), ' 条') AS result;
