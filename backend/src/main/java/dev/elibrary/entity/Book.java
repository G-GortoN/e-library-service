package dev.elibrary.entity;

import java.time.Instant;

/**
 * 图书持久化快照。MyBatis 显式映射数据库列，数据库结构由 Flyway 迁移维护。
 *
 * <p>可借状态与借阅次数来自实时查询，不作为图书表字段保存。
 *
 * @param id 图书主键
 * @param title 书名
 * @param author 作者
 * @param isbn 可选 ISBN
 * @param description 简介
 * @param category 分类
 * @param coverUrl 封面资源地址
 * @param status DRAFT、PUBLISHED、UNPUBLISHED 或 ARCHIVED
 * @param publishedAt 首次上架时间
 * @param createdAt 创建时间
 */
public record Book(
    Long id,
    String title,
    String author,
    String isbn,
    String description,
    String category,
    String coverUrl,
    String status,
    Instant publishedAt,
    Instant createdAt) {}
