package dev.elibrary.service;

import dev.elibrary.config.SecurityConfig;
import dev.elibrary.config.Settings;
import dev.elibrary.exception.ApiException;
import dev.elibrary.mapper.LendingMapper;
import dev.elibrary.mapper.ReservationMapper;
import dev.elibrary.repository.WriterLock;
import dev.elibrary.support.QueryResults;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 借阅领域服务，负责借还、续借、预约和逾期账单的事务编排。
 *
 * <p>业务规则在此表达，SQL 由领域 Mapper 执行；写操作统一在 Spring 事务中持有数据库咨询锁。
 */
@Service
public class LendingService {
  private final LendingMapper loans;
  private final ReservationMapper reservations;
  private final WriterLock writerLock;
  private final Clock clock;
  private final Settings settings;
  private final NotificationService notices;
  private final IdentityService identity;
  private final ReservationQueue queue;

  /** 通过构造器显式注入借阅与预约持久化接口及领域协作者。 */
  LendingService(
      LendingMapper loans,
      ReservationMapper reservations,
      WriterLock writerLock,
      Clock clock,
      Settings settings,
      NotificationService notices,
      IdentityService identity,
      ReservationQueue queue) {
    this.loans = loans;
    this.reservations = reservations;
    this.writerLock = writerLock;
    this.clock = clock;
    this.settings = settings;
    this.notices = notices;
    this.identity = identity;
    this.queue = queue;
  }

  /** 借阅和预约仅允许已启用且完成邮箱验证的账号。 */
  private void requireEnabled(long readerId) {
    if (loans.countAvailableReader(readerId) != 1)
      throw ApiException.conflict("ACCOUNT_DISABLED", "Account is unavailable / 账号不可用");
  }

  /** 只有上架图书可以产生新的借阅、续借或预约。 */
  private void requirePublished(long bookId) {
    if (loans.countPublishedBook(bookId) != 1)
      throw ApiException.conflict("BOOK_UNAVAILABLE", "The book is not published / 该书尚未上架");
  }

  /** 按归属查询借阅；管理员代还可查询其他读者的记录。 */
  private Map<String, Object> owned(long loanId, long readerId, boolean admin) {
    return loans.findOwnedLoan(loanId, readerId, admin).orElseThrow(ApiException::missing);
  }

  /** 在同一事务内完成可借校验、借阅登记、预约认领和通知入库。 */
  @Transactional
  public Map<String, Object> borrow(long reader, long bookId) {
    // 先持有事务级写锁，再检查库存与读者额度，防止并发请求同时通过校验。
    writerLock.lock();
    requireEnabled(reader);
    requirePublished(bookId);
    expireAndAllocate(bookId);
    if (loans.countActiveByReader(reader) >= settings.getMaxLoans())
      throw ApiException.conflict("LOAN_LIMIT", "Active loan limit reached / 已达到借阅上限");
    if (loans.countActiveByBook(bookId) > 0)
      throw ApiException.conflict("BORROW_CONFLICT", "Book already borrowed / 图书已被借阅");

    // READY 表示图书已为队首读者保留，其他人不能绕过预约队列直接借走。
    var ready = reservations.findReadyByBook(bookId);
    if (ready.isPresent() && ((Number) ready.get().get("readerId")).longValue() != reader)
      throw ApiException.conflict(
          "RESERVED_FOR_ANOTHER_READER", "Reserved for the queue head / 已为队首读者保留");
    Instant now = clock.instant();
    long id =
        loans.insertLoan(
            bookId,
            reader,
            now,
            now.plus(Duration.ofDays(settings.getLoanDays())),
            settings.getFineRate(),
            settings.getFineCap());
    ready.ifPresent(r -> reservations.updateStatus(QueryResults.id(r), "CLAIMED"));

    // 此处只写站内通知及邮件发件箱；SMTP 由后台任务在借阅提交后异步处理。
    notices.notify(
        reader,
        "borrowed:" + id,
        "Book borrowed / 借阅成功",
        "Your loan is due in "
            + settings.getLoanDays()
            + " days. / 借期为 "
            + settings.getLoanDays()
            + " 天。",
        "BORROWED");
    return loan(id);
  }

  /** 幂等归还借阅，冻结逾期金额并将图书分配给下一位预约读者。 */
  @Transactional
  public void returnLoan(long id, long user, boolean admin) {
    writerLock.lock();
    var row = owned(id, user, admin);
    if (row.get("returnedAt") != null) return;
    loans.markReturned(id, clock.instant());
    // 归还时间写入后再计算罚金，使金额以实际归还时刻为准，之后不再增长。
    syncFine(id);
    long reader = ((Number) row.get("readerId")).longValue();
    notices.notify(
        reader,
        "returned:" + id,
        "Book returned / 归还成功",
        "Your loan has been returned. / 借阅已归还。",
        "RETURNED");
    expireAndAllocate(((Number) row.get("bookId")).longValue());
    if (admin) identity.audit("LOAN_RETURN", Long.toString(id), "Administrative return");
  }

  /** 校验续借次数和预约队列后，从原到期时间延长借期。 */
  @Transactional
  public Map<String, Object> renew(long id, long user) {
    writerLock.lock();
    var row = owned(id, user, false);
    requireEnabled(user);
    long book = ((Number) row.get("bookId")).longValue();
    requirePublished(book);
    expireAndAllocate(book);
    if (row.get("returnedAt") != null
        || !QueryResults.instant(row, "dueAt").isAfter(clock.instant()))
      throw ApiException.conflict(
          "RENEWAL_NOT_ALLOWED", "Returned or overdue loans cannot renew / 已归还或逾期借阅不可续借");
    if (((Number) row.get("renewalCount")).intValue() >= settings.getMaxRenewals()
        || reservations.countActiveByOtherReaders(book, user) > 0)
      throw ApiException.conflict(
          "RENEWAL_NOT_ALLOWED", "Renewal limit reached or readers are waiting / 已达续借上限或有人预约");
    loans.renewLoan(
        id, QueryResults.instant(row, "dueAt").plus(Duration.ofDays(settings.getRenewalDays())));
    return loan(id);
  }

  /** 为暂不可借的图书登记预约，拒绝重复预约和本人已持有的图书。 */
  @Transactional
  public Map<String, Object> reserve(long reader, long book) {
    writerLock.lock();
    requireEnabled(reader);
    requirePublished(book);
    expireAndAllocate(book);
    if (loans.countActiveByBookAndReader(book, reader) > 0)
      throw ApiException.conflict("ALREADY_BORROWED", "You already borrowed this book / 已借阅此书");
    if (reservations.countActiveByBookAndReader(book, reader) > 0)
      throw ApiException.conflict("ALREADY_RESERVED", "You already reserved this book / 已预约此书");
    if (loans.countActiveByBook(book) == 0 && reservations.countReadyByBook(book) == 0)
      throw ApiException.conflict(
          "BORROW_INSTEAD", "The book can be borrowed immediately / 图书可直接借阅");
    long id = reservations.insertWaiting(book, reader, clock.instant());
    return reservations.findViewById(id).orElseThrow(ApiException::missing);
  }

  /** 取消本人的有效预约，并立即尝试唤醒下一位排队者。 */
  @Transactional
  public void cancelReservation(long id, long reader) {
    writerLock.lock();
    var row = reservations.findOwned(id, reader).orElseThrow(ApiException::missing);
    if (Set.of("WAITING", "READY").contains(row.get("status")))
      reservations.updateStatus(id, "CANCELLED");
    expireAndAllocate(((Number) row.get("bookId")).longValue());
  }

  /** 在调用方的事务和写锁内推进指定图书的预约队列。 */
  void expireAndAllocate(long book) {
    queue.advance(book);
  }

  /** 返回借阅展示投影，同时按当前时刻计算尚未归还借阅的逾期金额。 */
  Map<String, Object> loan(long id) {
    return loans.findViewById(id, clock.instant()).orElseThrow(ApiException::missing);
  }

  /** 分别列出读者的在借记录或历史记录。 */
  public List<Map<String, Object>> loans(long reader, boolean history) {
    return loans.findViewsByReader(reader, history, clock.instant());
  }

  /** 列出读者预约及其在当前有效队列中的位置。 */
  public List<Map<String, Object>> reservations(long reader) {
    return reservations.findViewsByReader(reader);
  }

  /** 按借阅快照费率同步开放账单；已结清或已减免的账单不会被重新覆盖。 */
  private void syncFine(long loanId) {
    var row = loan(loanId);
    long amount = ((Number) row.get("fineAmountMinor")).longValue();
    if (amount > 0) loans.upsertFine(loanId, amount, clock.instant());
  }

  /** 定时推进预约队列、更新开放账单，并发送可去重的到期提醒。 */
  @Transactional
  public void tick() {
    writerLock.lock();
    for (long bookId : reservations.findQueuedBookIds()) expireAndAllocate(bookId);
    for (var row : loans.findActiveLoans()) {
      long id = QueryResults.id(row);
      Instant due = QueryResults.instant(row, "dueAt");
      long reader = ((Number) row.get("readerId")).longValue();
      // 事件键包含借阅编号和到期时间，重复调度不会重复插入同一到期提醒。
      if (!due.isAfter(clock.instant())) {
        syncFine(id);
        notices.notify(
            reader,
            "overdue:" + id + ":" + due,
            "Loan overdue / 借阅已逾期",
            "Please return your book. / 请及时归还图书。",
            "OVERDUE");
      } else if (due.isBefore(clock.instant().plus(Duration.ofDays(1))))
        notices.notify(
            reader,
            "due:" + id + ":" + due,
            "Book due soon / 图书即将到期",
            "Your book is due within one day. / 图书将在一天内到期。",
            "DUE_SOON");
    }
  }

  /** 先同步未归还借阅的逾期金额，再列出读者的账单。 */
  @Transactional
  public List<Map<String, Object>> fines(long reader) {
    writerLock.lock();
    for (long loanId : loans.findActiveLoanIdsByReader(reader)) syncFine(loanId);
    return loans.findFineViewsByReader(reader);
  }

  /** 对已归还借阅执行账单减免或演示结清，同时保留审计记录。 */
  @Transactional
  public Map<String, Object> adjust(long fine, long amount, String reason, boolean settle) {
    writerLock.lock();
    var row = loans.findFineForAdjustment(fine).orElseThrow(ApiException::missing);
    if (row.get("returnedAt") == null)
      throw ApiException.conflict("RETURN_FIRST", "Return the book before settling / 请先归还图书再处理账单");
    if (!"OPEN".equals(row.get("status")))
      throw ApiException.conflict("FINE_CLOSED", "Bill is already closed / 账单已关闭");
    long balance =
        ((Number) row.get("amountMinor")).longValue()
            - ((Number) row.get("waivedMinor")).longValue();
    if (settle) {
      loans.markFineSettled(fine);
      identity.audit(
          "FINE_DEMO_SETTLE", Long.toString(fine), "Demonstration only; no payment processed");
    } else {
      if (amount < 1
          || amount > balance
          || reason == null
          || reason.isBlank()
          || reason.length() > 500) throw ApiException.bad("Invalid adjustment / 减免金额或原因无效");
      // 明细、余额和审计共用当前事务，避免出现已减余额却没有操作依据的情况。
      loans.insertFineAdjustment(fine, SecurityConfig.user().id(), amount, reason, clock.instant());
      loans.waiveFine(fine, amount, amount == balance ? "WAIVED" : "OPEN");
      identity.audit("FINE_WAIVE", Long.toString(fine), reason);
    }
    return loans.findFineViewById(fine).orElseThrow(ApiException::missing);
  }
}
