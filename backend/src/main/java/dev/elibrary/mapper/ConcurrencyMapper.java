package dev.elibrary.mapper;

import org.apache.ibatis.annotations.Mapper;

/** PostgreSQL 并发控制语句；与其他 Mapper 共用 Spring 管理的事务连接。 */
@Mapper
public interface ConcurrencyMapper {
  /** 等待取得约定编号的事务级咨询锁，返回值仅用于消费 SELECT 的结果。 */
  int acquireWriterLock();
}
