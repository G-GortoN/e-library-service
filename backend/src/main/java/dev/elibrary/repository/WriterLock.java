package dev.elibrary.repository;

import dev.elibrary.mapper.ConcurrencyMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 业务写入的并发边界：以单个事务级咨询锁保护借阅上限、图书占用和预约顺序等跨记录规则。 适用于当前 NAS 的低并发规模；只约束使用同一锁协议的写入，不阻止普通查询。 */
@Component
public class WriterLock {
  private final ConcurrencyMapper mapper;

  /** 注入执行数据库锁语句的 Mapper。 */
  public WriterLock(ConcurrencyMapper mapper) {
    this.mapper = mapper;
  }

  /** 必须在 Spring 事务内调用，使锁的生命周期覆盖后续检查及状态变更。 */
  public void lock() {
    // 自动提交模式会在锁语句结束时释放锁，无法保护后续业务，因此提前拒绝误用。
    if (!TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("Writer lock requires an active Spring transaction");
    }
    mapper.acquireWriterLock();
  }
}
