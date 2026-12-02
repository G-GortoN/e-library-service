package dev.elibrary.mapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 预约持久化接口，区分原始状态查询、队列选择和 API 展示投影。 */
@Mapper
public interface ReservationMapper {
  /** 查询指定图书已超过领取截止时间的 READY 预约。 */
  List<Map<String, Object>> findExpiredReady(
      @Param("bookId") long bookId, @Param("now") Instant now);

  /** 在领域服务完成校验后更新预约状态。 */
  int updateStatus(@Param("reservationId") long reservationId, @Param("status") String status);

  /** 统计图书当前有效的领取资格，最多应为一条。 */
  long countReadyByBook(@Param("bookId") long bookId);

  /** 查询图书当前的领取资格，借阅时用于校验队首读者。 */
  Optional<Map<String, Object>> findReadyByBook(@Param("bookId") long bookId);

  /** 按登记时间和编号选取最早的、账号有效的等待者。 */
  Optional<Map<String, Object>> findNextWaiting(@Param("bookId") long bookId);

  /** 将队首转为可领取状态并设置领取窗口。 */
  int markReady(
      @Param("reservationId") long reservationId,
      @Param("readyAt") Instant readyAt,
      @Param("expiresAt") Instant expiresAt);

  /** 统计其他读者对该书的有效预约，供续借规则检查。 */
  long countActiveByOtherReaders(@Param("bookId") long bookId, @Param("readerId") long readerId);

  /** 检查同一读者是否已经有该书的有效预约。 */
  long countActiveByBookAndReader(@Param("bookId") long bookId, @Param("readerId") long readerId);

  /** 将新预约加入等待队列并返回生成的编号。 */
  long insertWaiting(
      @Param("bookId") long bookId,
      @Param("readerId") long readerId,
      @Param("createdAt") Instant createdAt);

  /** 按编号与读者归属查询预约，防止取消其他人的预约。 */
  Optional<Map<String, Object>> findOwned(
      @Param("reservationId") long reservationId, @Param("readerId") long readerId);

  /** 查询单个预约的展示字段及当前排队位置。 */
  Optional<Map<String, Object>> findViewById(@Param("reservationId") long reservationId);

  /** 查询读者所有预约及当前排队位置。 */
  List<Map<String, Object>> findViewsByReader(@Param("readerId") long readerId);

  /** 查询仍有有效预约的图书编号，供定时任务推进队列。 */
  List<Long> findQueuedBookIds();
}
