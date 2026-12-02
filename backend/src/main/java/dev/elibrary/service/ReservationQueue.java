package dev.elibrary.service;

import dev.elibrary.config.Settings;
import dev.elibrary.mapper.LendingMapper;
import dev.elibrary.mapper.ReservationMapper;
import dev.elibrary.support.QueryResults;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Component;

/** 预约队列推进器；调用方必须已开启事务并持有同一个领域写锁。 */
@Component
public class ReservationQueue {
  private final ReservationMapper reservations;
  private final LendingMapper loans;
  private final Clock clock;
  private final Settings settings;
  private final NotificationService notices;

  /** 注入预约、借阅查询和通知协作者，复用调用方的事务。 */
  ReservationQueue(
      ReservationMapper reservations,
      LendingMapper loans,
      Clock clock,
      Settings settings,
      NotificationService notices) {
    this.reservations = reservations;
    this.loans = loans;
    this.clock = clock;
    this.settings = settings;
    this.notices = notices;
  }

  /** 先让超时领取资格失效，再将可借图书保留给最早的有效预约。 */
  void advance(long book) {
    Instant now = clock.instant();
    // 先释放过期资格，后面的队首分配才能看见正确的图书可用状态。
    for (var reservation : reservations.findExpiredReady(book, now)) {
      long id = QueryResults.id(reservation);
      reservations.updateStatus(id, "EXPIRED");
      notices.notify(
          ((Number) reservation.get("readerId")).longValue(),
          "reservation-expired:" + id,
          "Reservation expired / 预约已过期",
          "Your collection window has ended. / 领取窗口已结束。",
          "RESERVATION_EXPIRED");
    }
    if (loans.countPublishedBook(book) == 0
        || loans.countActiveByBook(book) > 0
        || reservations.countReadyByBook(book) > 0) return;

    // 用创建时间和编号共同排序，避免同一时刻登记的预约出现不确定顺序。
    reservations
        .findNextWaiting(book)
        .ifPresent(
            reservation -> {
              long id = QueryResults.id(reservation);
              reservations.markReady(
                  id, now, now.plus(Duration.ofHours(settings.getReservationHours())));
              notices.notify(
                  ((Number) reservation.get("readerId")).longValue(),
                  "reservation-ready:" + id,
                  "Your book is ready / 预约图书可领取",
                  "Borrow within "
                      + settings.getReservationHours()
                      + " hours. / 请在 "
                      + settings.getReservationHours()
                      + " 小时内借阅。",
                  "RESERVATION_READY");
            });
  }
}
