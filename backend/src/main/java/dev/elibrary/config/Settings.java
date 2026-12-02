package dev.elibrary.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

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

  public int getLoanDays() {
    return loanDays;
  }

  public int getMaxLoans() {
    return maxLoans;
  }

  public int getRenewalDays() {
    return renewalDays;
  }

  public int getMaxRenewals() {
    return maxRenewals;
  }

  public int getReservationHours() {
    return reservationHours;
  }

  public long getFineRate() {
    return fineRate;
  }

  public long getFineCap() {
    return fineCap;
  }

  public String getPublicBaseUrl() {
    return publicBaseUrl;
  }

  public String getPublicBackupBaseUrl() {
    return publicBackupBaseUrl;
  }

  public String getMediaDirectory() {
    return mediaDirectory;
  }

  public boolean isMailEnabled() {
    return mailEnabled;
  }

  public String getMailFrom() {
    return mailFrom;
  }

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
