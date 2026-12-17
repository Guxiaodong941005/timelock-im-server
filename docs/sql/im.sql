-- =========================================================
-- 自研 IM 数据库表结构 (MySQL 5.7 / 8.0)
-- 包含：消息明细表、会话及未读数表
-- =========================================================

-- 1. IM 消息明细表
CREATE TABLE IF NOT EXISTS `t_im_message` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `msg_id` VARCHAR(64) NOT NULL COMMENT '服务端全局消息ID',
  `client_msg_id` VARCHAR(64) NOT NULL COMMENT '客户端防重指纹ID',
  `conversation_id` VARCHAR(128) NOT NULL COMMENT '会话ID (例如 1001_1002)',
  `sender_id` VARCHAR(64) NOT NULL COMMENT '发送方用户ID',
  `receiver_id` VARCHAR(64) NOT NULL COMMENT '接收方用户ID',
  `msg_type` TINYINT NOT NULL DEFAULT 1 COMMENT '1文本 2图片 3语音 4视频 5锁计划卡片 6系统 7撤回',
  `content` TEXT COMMENT '消息文本内容/摘要',
  `media_url` VARCHAR(512) DEFAULT NULL COMMENT '媒体资源URL',
  `media_duration` INT DEFAULT 0 COMMENT '语音时长(秒)',
  `media_width` FLOAT DEFAULT 0 COMMENT '图片宽度',
  `media_height` FLOAT DEFAULT 0 COMMENT '图片高度',
  `plan_id` VARCHAR(64) DEFAULT NULL COMMENT '关联锁计划ID',
  `plan_title` VARCHAR(128) DEFAULT NULL COMMENT '锁计划标题',
  `plan_type` VARCHAR(64) DEFAULT NULL COMMENT '锁计划类型',
  `plan_status_desc` VARCHAR(64) DEFAULT NULL COMMENT '锁计划状态描述',
  `ext_json` TEXT DEFAULT NULL COMMENT '受控消息扩展 JSON (服务端规范化后落库)',
  `server_seq` BIGINT UNSIGNED NOT NULL COMMENT '会话内全局单调递增序号',
  `created_at` BIGINT NOT NULL COMMENT '创建时间戳(毫秒)',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_client_msg` (`sender_id`, `client_msg_id`),
  UNIQUE KEY `uk_conv_seq` (`conversation_id`, `server_seq`),
  KEY `idx_conv_time` (`conversation_id`, `created_at`),
  KEY `idx_msg_id` (`msg_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='IM聊天消息明细表';

-- 2. 会话状态与未读数表
CREATE TABLE IF NOT EXISTS `t_im_conversation` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `user_id` VARCHAR(64) NOT NULL COMMENT '归属用户ID',
  `conversation_id` VARCHAR(128) NOT NULL COMMENT '会话ID (小ID_大ID)',
  `peer_user_id` VARCHAR(64) NOT NULL COMMENT '对方用户ID',
  `last_msg_id` VARCHAR(64) DEFAULT NULL COMMENT '最后一条消息ID',
  `last_msg_content` VARCHAR(255) DEFAULT NULL COMMENT '最后消息内容摘要',
  `last_msg_time` BIGINT DEFAULT 0 COMMENT '最后消息时间(毫秒)',
  `unread_count` INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '未读数',
  `is_top` TINYINT NOT NULL DEFAULT 0 COMMENT '置顶状态 0否 1是',
  `read_seq` BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '当前用户已读的最大Seq',
  `cleared_before_seq` BIGINT NOT NULL DEFAULT 0 COMMENT '该用户已清空到的会话序号（含），服务器拉取时丢弃 server_seq 小于等于此值的消息',
  `updated_at` TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_conv` (`user_id`, `conversation_id`),
  KEY `idx_user_sort` (`user_id`, `is_top`, `last_msg_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户会话列表';

-- =========================================================
-- ALTER 升级脚本 (针对已有旧表环境升级索引约束)
-- =========================================================
-- ALTER TABLE `t_im_message` DROP INDEX `idx_conv_seq`;
-- ALTER TABLE `t_im_message` ADD UNIQUE KEY `uk_conv_seq` (`conversation_id`, `server_seq`);
-- ALTER TABLE `t_im_message` ADD UNIQUE KEY `uk_client_msg` (`sender_id`, `client_msg_id`);
-- ALTER TABLE `t_im_conversation` ADD UNIQUE KEY `uk_user_conv` (`user_id`, `conversation_id`);

-- =========================================================
-- DDL 增量迁移脚本 (生产发布前必须优先执行的增量变更)
-- 上线顺序: 先执行以下两条 DDL，再发布 Java 新包，最后灰度 iOS
-- =========================================================

-- 1. 为 t_im_message 增加 ext_json (受控消息扩展字段，用于存储服务端重签后的引用快照及媒体元数据)
ALTER TABLE `t_im_message`
  ADD COLUMN `ext_json` TEXT DEFAULT NULL COMMENT '受控消息扩展 JSON (服务端规范化后落库)';

-- 2. 为 t_im_conversation 增加 cleared_before_seq (单向清空历史消息墓碑序号边界)
ALTER TABLE `t_im_conversation`
  ADD COLUMN `cleared_before_seq` BIGINT NOT NULL DEFAULT 0 COMMENT '该用户已清空到的会话序号（含），服务器拉取时丢弃 server_seq 小于等于此值的消息';

