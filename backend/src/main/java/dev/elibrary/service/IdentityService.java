package dev.elibrary.service;

import dev.elibrary.config.SecurityConfig;
import dev.elibrary.config.Settings;
import dev.elibrary.exception.ApiException;
import dev.elibrary.mapper.IdentityMapper;
import dev.elibrary.repository.WriterLock;
import dev.elibrary.support.QueryResults;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 账号领域服务：协调身份校验、一次性令牌、会话失效和管理员账号变更。 */
@Service
public class IdentityService {
  private final IdentityMapper identities;
  private final WriterLock writerLock;
  private final PasswordEncoder passwords;
  private final Clock clock;
  private final NotificationService notices;
  private final Settings settings;
  private final ReservationQueue queue;

  /** 注入账号存储、密码编码器、时钟和通知、预约协作服务。 */
  IdentityService(
      IdentityMapper identities,
      WriterLock writerLock,
      PasswordEncoder passwords,
      Clock clock,
      NotificationService notices,
      Settings settings,
      ReservationQueue queue) {
    this.identities = identities;
    this.writerLock = writerLock;
    this.passwords = passwords;
    this.clock = clock;
    this.notices = notices;
    this.settings = settings;
    this.queue = queue;
  }

  /** 返回可公开给当前用户的资料，排除密码摘要和令牌。 */
  public Map<String, Object> me(long id) {
    return Optional.ofNullable(identities.findPublicUser(id)).orElseThrow(ApiException::missing);
  }

  /** 核对登录凭据及账号状态，返回建立会话所需的内部资料。 */
  public Map<String, Object> credentials(String email, String password) {
    var row = identities.findCredentialsByEmail(normalizeEmail(email));
    // 不存在的邮箱也执行 BCrypt 比对，降低通过响应耗时枚举账号的风险。
    String hash =
        row.map(r -> r.get("passwordHash").toString())
            .orElse("$2a$12$2DySoU7B4i5xFj3i/SZ0neJ2Kaqb2xbmUfjJ0t8oNcGnkWTw2GttS");
    boolean matches = passwords.matches(password, hash);
    if (row.isEmpty() || !matches || !Boolean.TRUE.equals(row.get().get("enabled")))
      throw new ApiException(
          HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid email or password / 邮箱或密码错误");
    if (!Boolean.TRUE.equals(row.get().get("emailVerified")))
      throw new ApiException(
          HttpStatus.FORBIDDEN, "EMAIL_NOT_VERIFIED", "Verify your email first / 请先验证邮箱");
    return row.get();
  }

  /** 创建待验证读者；重复请求使用相同响应，避免泄露邮箱是否存在。 */
  @Transactional
  public void register(String email, String name, String password) {
    writerLock.lock();
    ensureMail();
    email = normalizeEmail(email);
    validateName(name);
    validatePassword(password);
    // 已注册和未注册的邮箱对外使用相同响应，避免枚举账号。
    var existing = identities.findRegistrationByEmail(email);
    if (existing.isPresent()) {
      if (Boolean.TRUE.equals(existing.get().get("enabled"))
          && !Boolean.TRUE.equals(existing.get().get("emailVerified"))) {
        long userId = QueryResults.id(existing.get());
        // 防止他人预注册邮箱后，由真正邮箱持有者误激活攻击者设置的旧密码。
        // 重复申请改走找回流程，邮箱持有者验证所有权后必须自行设置新密码。
        identities.invalidateTokens(userId, "VERIFY", clock.instant());
        issueToken(userId, "RESET");
      }
      return;
    }
    long id =
        identities.insertUser(email, name.strip(), passwords.encode(password), "READER", false);
    issueToken(id, "VERIFY");
  }

  /** 为有效账号申请找回密码链接，外部响应不暴露账号是否存在。 */
  @Transactional
  public void resetRequest(String email) {
    writerLock.lock();
    ensureMail();
    identities
        .findEnabledUserIdByEmail(normalizeEmail(email))
        .ifPresent(userId -> issueToken(userId, "RESET"));
  }

  /** 使同用途旧令牌失效，再保存新令牌摘要和待发送邮件。 */
  private void issueToken(long userId, String purpose) {
    byte[] random = new byte[32];
    new SecureRandom().nextBytes(random);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    Instant now = clock.instant();
    // 旧令牌失效、新摘要和邮件任务在调用方事务中一起提交。原始令牌只进入邮件正文。
    identities.invalidateTokens(userId, purpose, now);
    identities.insertToken(
        userId,
        hash(token),
        purpose,
        now.plus(purpose.equals("VERIFY") ? Duration.ofHours(24) : Duration.ofMinutes(30)));
    String path = purpose.equals("VERIFY") ? "/verify-email" : "/reset-password";
    String base = settings.getPublicBaseUrl().replaceAll("/+$", "");
    String link = base + path + "?token=" + token;
    String backup = settings.getPublicBackupBaseUrl().replaceAll("/+$", "");
    String backupLink =
        !backup.isBlank()
                && !java.net
                    .URI
                    .create(base)
                    .normalize()
                    .equals(java.net.URI.create(backup).normalize())
            ? "\n\nBackup link (if the primary is unreachable) / 主链接无法访问时使用备用链接：\n"
                + backup
                + path
                + "?token="
                + token
            : "";
    String subject =
        purpose.equals("VERIFY") ? "Verify your email / 验证邮箱" : "Reset your password / 重置密码";
    notices.email(
        me(userId).get("email").toString(),
        subject,
        subject
            + "\n\n"
            + link
            + backupLink
            + "\n\nIf you did not request this, ignore this email. / 如非本人操作，请忽略。",
        "token:" + hash(token));
  }

  /** 一次性消费验证链接并标记邮箱所有权已确认。 */
  @Transactional
  public void verify(String token) {
    writerLock.lock();
    var row = consumeToken(token, "VERIFY");
    identities.verifyEmail(((Number) row.get("userId")).longValue());
  }

  /** 消费找回链接，替换密码并使已有会话失效。 */
  @Transactional
  public void reset(String token, String password) {
    writerLock.lock();
    validatePassword(password);
    var row = consumeToken(token, "RESET");
    // 会话版本递增后，过滤器会拒绝密码重置前建立的会话。
    identities.resetPasswordAndVerify(
        ((Number) row.get("userId")).longValue(), passwords.encode(password));
  }

  /** 只接受用途匹配、尚未消费且未过期的令牌；调用方须持有事务写锁。 */
  private Map<String, Object> consumeToken(String token, String purpose) {
    if (token == null || token.length() > 200)
      throw ApiException.bad("Invalid or expired link / 链接无效或已过期");
    var row =
        identities
            .findUsableToken(hash(token), purpose, clock.instant())
            .orElseThrow(() -> ApiException.bad("Invalid or expired link / 链接无效或已过期"));
    identities.markTokenUsed(QueryResults.id(row), clock.instant());
    return row;
  }

  /** 校验并修改当前用户的显示名。 */
  @Transactional
  public Map<String, Object> profile(long id, String name) {
    writerLock.lock();
    validateName(name);
    identities.updateDisplayName(id, name.strip());
    return me(id);
  }

  /** 先验证旧密码，再更新摘要并递增会话版本。 */
  @Transactional
  public void changePassword(long id, String current, String replacement) {
    writerLock.lock();
    validatePassword(replacement);
    String passwordHash =
        Optional.ofNullable(identities.findPasswordHash(id)).orElseThrow(ApiException::missing);
    if (!passwords.matches(current, passwordHash))
      throw ApiException.bad("Current password is incorrect / 当前密码错误");
    identities.changePassword(id, passwords.encode(replacement));
  }

  /** 管理员创建已验证账号，并记录审计事件。 */
  @Transactional
  public Map<String, Object> createUser(String email, String name, String password, String role) {
    writerLock.lock();
    email = normalizeEmail(email);
    validateName(name);
    validatePassword(password);
    validateRole(role);
    if (identities.countByEmail(email) > 0)
      throw ApiException.conflict("EMAIL_EXISTS", "Email is already registered / 邮箱已注册");
    long id = identities.insertUser(email, name.strip(), passwords.encode(password), role, true);
    audit("USER_CREATE", Long.toString(id), role);
    return me(id);
  }

  /** 管理员修改账号；保护最后一名管理员并处理停用后的预约。 */
  @Transactional
  public Map<String, Object> updateUser(long id, Boolean enabled, String role, String name) {
    writerLock.lock();
    var old = me(id);
    if (role != null) validateRole(role);
    if (name != null) validateName(name);
    boolean nextEnabled = enabled == null ? (Boolean) old.get("enabled") : enabled;
    String nextRole = role == null ? old.get("role").toString() : role;
    if ("ADMIN".equals(old.get("role"))
        && Boolean.TRUE.equals(old.get("enabled"))
        && (!nextEnabled || !"ADMIN".equals(nextRole))
        && identities.countEnabledAdmins() <= 1)
      throw ApiException.conflict(
          "LAST_ADMIN", "Keep at least one enabled administrator / 至少保留一位有效管理员");
    // 角色和启用状态的校验、更新由同一个事务写锁保护，避免并发移除最后一名管理员。
    identities.updateUser(
        id, nextEnabled, nextRole, name == null ? old.get("displayName").toString() : name.strip());
    if (!nextEnabled) {
      var reservations = identities.findActiveReservationsByReader(id);
      identities.cancelActiveReservationsByReader(id);
      reservations.forEach(
          r ->
              notices.notify(
                  id,
                  "reservation-cancelled:" + r.get("id"),
                  "Reservation cancelled / 预约已取消",
                  "Your account was disabled / 账号已停用",
                  "RESERVATION_CANCELLED"));
      // 停用账号不能占用领取名额，立刻推动涉及图书的下一位有效读者。
      reservations.stream()
          .map(r -> ((Number) r.get("bookId")).longValue())
          .distinct()
          .forEach(queue::advance);
    }
    audit("USER_UPDATE", Long.toString(id), "enabled=" + nextEnabled + ",role=" + nextRole);
    return me(id);
  }

  /** 将当前操作者与业务事件写入同一业务事务的审计记录。 */
  void audit(String action, String target, String detail) {
    var user = SecurityConfig.optionalUser();
    identities.insertAudit(
        user == null ? null : user.id(), action, target, detail, clock.instant());
  }

  /** 在生成依赖邮件的注册、找回链接前检查发信开关。 */
  private void ensureMail() {
    if (!settings.isMailEnabled())
      throw new ApiException(
          HttpStatus.SERVICE_UNAVAILABLE,
          "MAIL_NOT_CONFIGURED",
          "Email delivery is not configured / 尚未配置邮件投递");
  }

  /** 校验邮箱格式并按统一小写形式存储、检索。 */
  public static String normalizeEmail(String email) {
    if (email == null || email.length() > 254 || !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+"))
      throw ApiException.bad("Invalid email / 邮箱格式无效");
    return email.strip().toLowerCase(Locale.ROOT);
  }

  /** 限制密码字符数及 UTF-8 字节数，避免 BCrypt 超过 72 字节截断。 */
  public static void validatePassword(String password) {
    if (password == null
        || password.length() < 10
        || password.length() > 72
        || password.getBytes(StandardCharsets.UTF_8).length > 72)
      throw ApiException.bad("Password must be 10–72 bytes / 密码长度须为 10–72 字节");
  }

  /** 校验可展示的用户姓名。 */
  static void validateName(String name) {
    if (name == null || name.isBlank() || name.length() > 80)
      throw ApiException.bad("Name is required (maximum 80 characters) / 请填写姓名，最多 80 字符");
  }

  /** 限制角色为系统支持的管理员或读者。 */
  static void validateRole(String role) {
    if (!Set.of("ADMIN", "READER").contains(role)) throw ApiException.bad("Invalid role / 角色无效");
  }

  /** 计算令牌的 SHA-256 摘要；数据库不保存可直接兑换的原始令牌。 */
  static String hash(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
