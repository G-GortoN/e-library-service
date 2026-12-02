package dev.elibrary.support;

import dev.elibrary.exception.ApiException;
import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 单实例内存限流器，按请求维度限制一分钟内的尝试次数，适合当前 NAS 部署规模。 */
@Component
public class RateLimits {
  /** 单个限流键的窗口起点和已尝试次数。 */
  record Window(long start, int count) {}

  private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
  private final Clock clock;

  /** 注入可替换时钟，便于精确验证窗口边界。 */
  public RateLimits(Clock clock) {
    this.clock = clock;
  }

  /** 原子更新指定键的计数，超过限额时返回 HTTP 429。 */
  public void check(String key, int limit) {
    long now = clock.millis();
    if (windows.size() > 10000)
      windows.entrySet().removeIf(e -> now - e.getValue().start() > 3600000);
    Window w =
        windows.compute(
            key,
            (k, old) ->
                old == null || now - old.start() > 60000
                    ? new Window(now, 1)
                    : new Window(old.start(), old.count() + 1));
    if (w.count() > limit)
      throw new ApiException(
          HttpStatus.TOO_MANY_REQUESTS,
          "RATE_LIMITED",
          "Too many attempts; try again later / 请求过于频繁，请稍后再试");
  }
}
