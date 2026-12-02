package dev.elibrary.job;

import dev.elibrary.service.LendingService;
import dev.elibrary.service.NotificationService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 定时任务入口；只负责调度，事务与业务规则仍由服务层管理。 */
@Component
@ConditionalOnProperty(name = "app.scheduling-enabled", havingValue = "true", matchIfMissing = true)
public class LibraryJobs {
  private final LendingService lending;
  private final NotificationService notifications;

  /** 注入借阅维护和邮件投递服务。 */
  LibraryJobs(LendingService lending, NotificationService notifications) {
    this.lending = lending;
    this.notifications = notifications;
  }

  /** 定期处理到期提醒、逾期账单和预约队列。 */
  @Scheduled(fixedDelayString = "${app.maintenance-delay-ms:60000}", initialDelay = 5000)
  void maintain() {
    lending.tick();
  }

  /** 定期领取持久化邮件任务并尝试投递。 */
  @Scheduled(fixedDelayString = "${app.delivery-delay-ms:15000}", initialDelay = 10000)
  void deliver() {
    notifications.deliverPending();
  }
}
