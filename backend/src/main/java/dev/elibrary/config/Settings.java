package dev.elibrary.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 集中读取并校验借阅规则、邮件开关和部署配置，供业务服务使用。 */
@Component
public class Settings {
  @Value("${app.loan-days}")
  private int loanDays;

  @Value("${app.max-active-loans}")
  private int maxLoans;

  @Value("${app.renewal-days}")
  private int renewalDays;

  @Value("${app.max-renewals}")
  private int maxRenewals;

  @Value("${app.reservation-hours}")
  private int reservationHours;

  @Value("${app.fine-rate-minor}")
  private long fineRate;

  @Value("${app.fine-cap-minor}")
  private long fineCap;

  @Value("${app.public-base-url}")
  private String publicBaseUrl;

  @Value("${app.public-backup-base-url:}")
  private String publicBackupBaseUrl;

  @Value("${app.media-directory}")
  private String mediaDirectory;

  @Value("${app.mail-enabled}")
  private boolean mailEnabled;

  @Value("${app.mail-from}")
  private String mailFrom;

  /** 读取首次借阅天数。 */
  public int getLoanDays() {
    return loanDays;
  }

  /** 读取每位读者的在借上限。 */
  public int getMaxLoans() {
    return maxLoans;
  }

  /** 读取每次续借增加的天数。 */
  public int getRenewalDays() {
    return renewalDays;
  }

  /** 读取每次借阅允许续借的次数。 */
  public int getMaxRenewals() {
    return maxRenewals;
  }

  /** 读取预约可领取窗口的小时数。 */
  public int getReservationHours() {
    return reservationHours;
  }

  /** 读取每日罚款，单位为最小货币单位。 */
  public long getFineRate() {
    return fineRate;
  }

  /** 读取单次借阅的罚款上限。 */
  public long getFineCap() {
    return fineCap;
  }

  /** 读取邮件中的主要网页入口。 */
  public String getPublicBaseUrl() {
    return publicBaseUrl;
  }

  /** 读取邮件中的备用网页入口，未配置时为空。 */
  public String getPublicBackupBaseUrl() {
    return publicBackupBaseUrl;
  }

  /** 读取封面存储目录。 */
  public String getMediaDirectory() {
    return mediaDirectory;
  }

  /** 判断当前环境是否允许发送邮件。 */
  public boolean isMailEnabled() {
    return mailEnabled;
  }

  /** 读取邮件发件人。 */
  public String getMailFrom() {
    return mailFrom;
  }

  /** 启动时拒绝无效规则并规范化公网入口。 */
  @jakarta.annotation.PostConstruct
  void validate() {
    if (loanDays < 1
        || maxLoans < 1
        || renewalDays < 1
        || maxRenewals < 0
        || reservationHours < 1
        || fineRate < 0
        || fineCap < 0) {
      throw new IllegalStateException("Invalid lending rule configuration");
    }
    publicBaseUrl = publicBaseUrl.strip();
    publicBackupBaseUrl = publicBackupBaseUrl.strip();
    validatePublicBase(publicBaseUrl, "APP_PUBLIC_BASE_URL");
    if (!publicBackupBaseUrl.isEmpty()) {
      validatePublicBase(publicBackupBaseUrl, "APP_PUBLIC_BACKUP_BASE_URL");
    }
  }

  /** 校验公网入口必须为不含凭据或查询参数的 HTTP(S) 地址。 */
  private static void validatePublicBase(String value, String setting) {
    java.net.URI base = java.net.URI.create(value);
    if (!("http".equals(base.getScheme()) || "https".equals(base.getScheme()))
        || base.getHost() == null
        || base.getUserInfo() != null
        || base.getQuery() != null
        || base.getFragment() != null) {
      throw new IllegalStateException(
          setting + " must be an absolute HTTP(S) URL without credentials, query or" + " fragment");
    }
  }
}
