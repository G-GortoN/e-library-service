package dev.elibrary;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Spring Boot 应用入口；统一启用定时任务并提供 UTC 业务时钟。 */
@SpringBootApplication
@EnableScheduling
public class LibraryApplication {
  /** 启动 Web 应用并加载配置。 */
  public static void main(String[] args) {
    SpringApplication.run(LibraryApplication.class, args);
  }

  /** 提供统一的业务时钟，测试可以替换为可推进的时钟。 */
  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }
}
