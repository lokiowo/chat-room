-- 实时聊天室 · 跨端即时通讯系统 建表脚本
-- 目标：MySQL 8.0.44，utf8mb4
-- 本方案不使用外键，关系由应用层维护

CREATE DATABASE IF NOT EXISTS chatroom
  DEFAULT CHARACTER SET utf8mb4
  COLLATE utf8mb4_0900_ai_ci;

USE chatroom;

SET FOREIGN_KEY_CHECKS = 0;

DROP TABLE IF EXISTS t_message_read;
DROP TABLE IF EXISTS t_offline_message;
DROP TABLE IF EXISTS t_message;
DROP TABLE IF EXISTS t_anonymous_identity;
DROP TABLE IF EXISTS t_game;
DROP TABLE IF EXISTS t_group_member;
DROP TABLE IF EXISTS t_group;
DROP TABLE IF EXISTS t_friend;
DROP TABLE IF EXISTS t_login_log;
DROP TABLE IF EXISTS t_user;

CREATE TABLE t_user (
  id            BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
  username      VARCHAR(32)  NOT NULL COMMENT '登录名',
  password_hash CHAR(64)     NOT NULL COMMENT 'PBKDF2-HMAC-SHA256, 120000 iterations',
  salt          CHAR(32)     NOT NULL COMMENT '16 字节随机盐的十六进制',
  nickname      VARCHAR(32)  NOT NULL COMMENT '显示昵称',
  avatar_path   VARCHAR(255) NULL     COMMENT '头像相对路径',
  signature     VARCHAR(128) NULL     COMMENT '个性签名',
  status        TINYINT      NOT NULL DEFAULT 0 COMMENT '0离线 1在线 2忙碌',
  created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  last_login_at DATETIME     NULL,
  UNIQUE KEY uk_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE t_friend (
  id         BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
  user_id    BIGINT UNSIGNED NOT NULL COMMENT '发起方',
  friend_id  BIGINT UNSIGNED NOT NULL COMMENT '对方',
  remark     VARCHAR(32)     NULL     COMMENT '备注名',
  status     TINYINT         NOT NULL DEFAULT 0 COMMENT '0申请中 1已通过 2已拉黑',
  created_at DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_pair (user_id, friend_id),
  KEY idx_friend_status (friend_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE t_group (
  id                BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
  name              VARCHAR(64)  NOT NULL,
  owner_id          BIGINT UNSIGNED NOT NULL,
  avatar_path       VARCHAR(255) NULL,
  notice            VARCHAR(255) NULL,
  anonymous_enabled TINYINT(1)   NOT NULL DEFAULT 0,
  created_at        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_owner (owner_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE t_group_member (
  id             BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
  group_id       BIGINT UNSIGNED NOT NULL,
  user_id        BIGINT UNSIGNED NOT NULL,
  role           TINYINT         NOT NULL DEFAULT 0 COMMENT '0成员 1管理员 2群主',
  group_nickname VARCHAR(32)     NULL,
  joined_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_member (group_id, user_id),
  KEY idx_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE t_message (
  id               BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
  conv_key         VARCHAR(48)  NOT NULL COMMENT '私聊 min:max，群聊 g:群ID',
  scope            TINYINT      NOT NULL COMMENT '1私聊 2群聊',
  sender_id        BIGINT UNSIGNED NOT NULL,
  receiver_id      BIGINT UNSIGNED NULL,
  group_id         BIGINT UNSIGNED NULL,
  kind             VARCHAR(16)  NOT NULL COMMENT 'text/image/doodle/sticker/voice/file/game/system',
  content          TEXT         NULL     COMMENT '文本内容或游戏载荷',
  media_path       VARCHAR(255) NULL,
  media_size       INT          NULL,
  media_name       VARCHAR(128) NULL     COMMENT '展示用原始文件名',
  duration_ms      INT          NULL     COMMENT '语音时长',
  anon_identity_id BIGINT UNSIGNED NULL COMMENT '非空表示匿名消息',
  recalled         TINYINT(1)   NOT NULL DEFAULT 0,
  created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  KEY idx_conv (conv_key, id),
  KEY idx_sender (sender_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE t_message_read (
  id                   BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
  user_id              BIGINT UNSIGNED NOT NULL,
  conv_key             VARCHAR(48)  NOT NULL,
  last_read_message_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
  updated_at           DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_read (user_id, conv_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE t_offline_message (
  id         BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
  user_id    BIGINT UNSIGNED NOT NULL COMMENT '接收者',
  message_id BIGINT UNSIGNED NOT NULL,
  delivered  TINYINT(1)      NOT NULL DEFAULT 0,
  created_at DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_user_msg (user_id, message_id),
  KEY idx_pending (user_id, delivered, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE t_anonymous_identity (
  id          BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
  group_id    BIGINT UNSIGNED NOT NULL,
  user_id     BIGINT UNSIGNED NOT NULL,
  anon_name   VARCHAR(32)  NOT NULL COMMENT '如 火锅·07',
  avatar_seed INT          NOT NULL COMMENT '决定色板与形状',
  reroll_used TINYINT(1)   NOT NULL DEFAULT 0,
  created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  revoked_at  DATETIME     NULL,
  active_slot TINYINT UNSIGNED GENERATED ALWAYS AS (IF(revoked_at IS NULL, 1, NULL)) STORED
              COMMENT '仅用于唯一约束：有效身份为 1，作废后为 NULL',
  UNIQUE KEY uk_group_name (group_id, anon_name),
  UNIQUE KEY uk_active_user (group_id, user_id, active_slot),
  KEY idx_active (group_id, user_id, revoked_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE t_game (
  id           BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
  conv_key     VARCHAR(48)  NOT NULL,
  black_id     BIGINT UNSIGNED NOT NULL,
  white_id     BIGINT UNSIGNED NULL,
  moves        JSON         NOT NULL COMMENT '[{"u":1,"x":7,"y":7},...]',
  state        TINYINT      NOT NULL DEFAULT 0 COMMENT '0邀请中 1进行中 2黑胜 3白胜 4平 5流局 6认输',
  turn_user_id BIGINT UNSIGNED NULL,
  created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  finished_at  DATETIME     NULL,
  KEY idx_conv (conv_key, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE t_login_log (
  id         BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
  user_id    BIGINT UNSIGNED NOT NULL,
  ip         VARCHAR(45)     NULL,
  client     VARCHAR(16)     NULL COMMENT 'desktop/web',
  success    TINYINT(1)      NOT NULL DEFAULT 1,
  created_at DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_user_time (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

SET FOREIGN_KEY_CHECKS = 1;
