package dev.elibrary.mapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 借阅与罚金的持久化接口；SQL、字段映射和金额计算集中在同名 XML。 */
@Mapper
public interface LendingMapper {
  /** 判断账号是否已启用并完成邮箱验证。 */
  long countAvailableReader(@Param("readerId") long readerId);

  /** 判断图书是否存在且已上架。 */
  long countPublishedBook(@Param("bookId") long bookId);

  /** 查询指定借阅；非管理员必须同时满足读者归属。 */
  Optional<Map<String, Object>> findOwnedLoan(
      @Param("loanId") long loanId,
      @Param("readerId") long readerId,
      @Param("admin") boolean admin);

  /** 统计读者尚未归还的借阅数量。 */
  long countActiveByReader(@Param("readerId") long readerId);

  /** 统计指定图书尚未归还的借阅数量。 */
  long countActiveByBook(@Param("bookId") long bookId);

  /** 判断读者是否已借阅这本图书且尚未归还。 */
  long countActiveByBookAndReader(@Param("bookId") long bookId, @Param("readerId") long readerId);

  /** 创建借阅，保存当前费率快照并返回数据库生成的编号。 */
  long insertLoan(
      @Param("bookId") long bookId,
      @Param("readerId") long readerId,
      @Param("borrowedAt") Instant borrowedAt,
      @Param("dueAt") Instant dueAt,
      @Param("fineRateMinor") long fineRateMinor,
      @Param("fineCapMinor") long fineCapMinor);

  /** 仅对未归还记录写入归还时间，支持重复归还请求。 */
  int markReturned(@Param("loanId") long loanId, @Param("returnedAt") Instant returnedAt);

  /** 更新到期时间，并将续借次数增加一次。 */
  int renewLoan(@Param("loanId") long loanId, @Param("dueAt") Instant dueAt);

  /** 查询借阅展示字段，按给定时刻计算尚未归还借阅的罚金。 */
  Optional<Map<String, Object>> findViewById(
      @Param("loanId") long loanId, @Param("now") Instant now);

  /** 查询读者在借或历史记录，返回与 HTTP API 一致的展示字段。 */
  List<Map<String, Object>> findViewsByReader(
      @Param("readerId") long readerId,
      @Param("history") boolean history,
      @Param("now") Instant now);

  /** 为定时任务列出所有尚未归还的借阅。 */
  List<Map<String, Object>> findActiveLoans();

  /** 为读者账单同步查询尚未归还的借阅编号。 */
  List<Long> findActiveLoanIdsByReader(@Param("readerId") long readerId);

  /** 创建罚金账单或更新开放账单，不覆盖已关闭的账单。 */
  int upsertFine(
      @Param("loanId") long loanId,
      @Param("amountMinor") long amountMinor,
      @Param("createdAt") Instant createdAt);

  /** 查询读者账单列表，不包含其他读者的身份信息。 */
  List<Map<String, Object>> findFineViewsByReader(@Param("readerId") long readerId);

  /** 查询账单和借阅归还时间，用于减免或结清校验。 */
  Optional<Map<String, Object>> findFineForAdjustment(@Param("fineId") long fineId);

  /** 将账单标为演示结清，不发起实际支付。 */
  int markFineSettled(@Param("fineId") long fineId);

  /** 保存减免金额、操作者和原因，形成不可省略的操作明细。 */
  int insertFineAdjustment(
      @Param("fineId") long fineId,
      @Param("actorId") long actorId,
      @Param("amountMinor") long amountMinor,
      @Param("reason") String reason,
      @Param("createdAt") Instant createdAt);

  /** 累加已减免金额，并按剩余余额设置账单状态。 */
  int waiveFine(
      @Param("fineId") long fineId,
      @Param("amountMinor") long amountMinor,
      @Param("status") String status);

  /** 查询单个账单的 API 展示字段。 */
  Optional<Map<String, Object>> findFineViewById(@Param("fineId") long fineId);
}
