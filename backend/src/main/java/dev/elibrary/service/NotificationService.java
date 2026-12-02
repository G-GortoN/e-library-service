package dev.elibrary.service;

import dev.elibrary.config.Settings;
import dev.elibrary.exception.ApiException;
import dev.elibrary.mapper.NotificationMapper;
import dev.elibrary.support.QueryResults;
import java.time.*;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 站内通知与持久化邮件任务服务，邮件在业务提交后由定时任务投递。 */
@Service
public class NotificationService {
  private final NotificationMapper notifications;
  private final Clock clock;
  private final Settings settings;
  private final JavaMailSender mail;

  /** 注入通知存储、统一时钟、发信配置和邮件客户端。 */
  NotificationService(
      NotificationMapper notifications, Clock clock, Settings settings, JavaMailSender mail) {
    this.notifications = notifications;
    this.clock = clock;
    this.settings = settings;
    this.mail = mail;
  }

  /** 用稳定事件键去重站内通知，并按发信开关创建对应邮件任务。 */
  void notify(long readerId, String key, String title, String body, String type) {
    int inserted =
        notifications.insertNotification(readerId, key, title, body, type, clock.instant());
    if (inserted > 0 && settings.isMailEnabled()) {
      var recipient =
          Optional.ofNullable(notifications.findReaderEmail(readerId))
              .orElseThrow(ApiException::missing);
      email(recipient, title, body, "notice:" + key);
    }
  }

  /** 仅持久化待发邮件，调用时不向 SMTP 服务发起网络请求。 */
  void email(String recipient, String subject, String body, String key) {
    Instant now = clock.instant();
    notifications.insertEmail(recipient, subject, body, key, now);
  }

  /** 列出当前读者最近的通知，读取范围由服务端身份决定。 */
  public List<Map<String, Object>> listForReader(long reader) {
    return notifications.findByReader(reader);
  }

  /** 将当前读者拥有的通知标记为已读，越权或不存在均返回统一的未找到错误。 */
  @Transactional
  public void markRead(long id, long reader) {
    if (notifications.markRead(id, reader) != 1) throw ApiException.missing();
  }

  /** 在事务内认领待发任务，发送成功后清理正文，失败则延迟重试。 */
  @Transactional
  public void deliverPending() {
    if (!settings.isMailEnabled()) return;
    // 行锁保持到批次提交；SKIP LOCKED 让并行工作线程领取不同任务。
    for (var row : notifications.claimPendingEmails(clock.instant())) {
      try {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(settings.getMailFrom());
        message.setTo(row.get("recipient").toString());
        message.setSubject(row.get("subject").toString());
        message.setText(row.get("body").toString());
        // SMTP 接受后到状态提交前若进程崩溃，重试仍可能重复投递；这里保证可重试而非恰好一次。
        mail.send(message);
        notifications.markEmailSent(QueryResults.id(row), clock.instant());
      } catch (org.springframework.mail.MailException ex) {
        int attempts = ((Number) row.get("attempts")).intValue() + 1;
        // 指数退避并限制最多五次失败，避免持续打满 SMTP；失败状态保留便于排查。
        notifications.scheduleEmailRetry(
            QueryResults.id(row),
            attempts,
            attempts >= 5 ? "FAILED" : "PENDING",
            clock.instant().plusSeconds(Math.min(1800, 60L * (1L << attempts))));
      }
    }
    notifications.redactExpiredTokenEmails(clock.instant().minus(Duration.ofDays(1)));
  }
}
