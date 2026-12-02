package dev.elibrary.mapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 站内通知与邮件发件箱的持久化接口，认领、去重和状态更新均在 XML 中声明。 */
@Mapper
public interface NotificationMapper {
  /** 通过唯一事件键插入通知，返回 0 表示该事件已经处理。 */
  int insertNotification(
      @Param("readerId") long readerId,
      @Param("eventKey") String eventKey,
      @Param("title") String title,
      @Param("body") String body,
      @Param("type") String type,
      @Param("createdAt") Instant createdAt);

  /** 读取通知接收人的邮箱。 */
  String findReaderEmail(@Param("readerId") long readerId);

  /** 将邮件写入持久化发件箱，重复事件键不产生第二封任务。 */
  int insertEmail(
      @Param("recipient") String recipient,
      @Param("subject") String subject,
      @Param("body") String body,
      @Param("eventKey") String eventKey,
      @Param("now") Instant now);

  /** 在当前事务中锁定最多 10 个到期待发任务，跳过其他工作线程已锁定的记录。 */
  List<Map<String, Object>> claimPendingEmails(@Param("now") Instant now);

  /** 记录发送成功并清理已投递的正文。 */
  int markEmailSent(@Param("id") long id, @Param("sentAt") Instant sentAt);

  /** 保存失败次数、最终状态与下一次可重试的时刻。 */
  int scheduleEmailRetry(
      @Param("id") long id,
      @Param("attempts") int attempts,
      @Param("status") String status,
      @Param("nextAttemptAt") Instant nextAttemptAt);

  /** 清理超过保留期且尚未清理的账号令牌邮件正文。 */
  int redactExpiredTokenEmails(@Param("before") Instant before);

  /** 读取当前读者最近的 100 条站内通知，不返回内部事件键。 */
  List<Map<String, Object>> findByReader(@Param("readerId") long readerId);

  /** 只将指定读者拥有的通知标为已读。 */
  int markRead(@Param("id") long id, @Param("readerId") long readerId);
}
