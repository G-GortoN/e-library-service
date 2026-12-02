package dev.elibrary.config;

import dev.elibrary.exception.ApiException;
import dev.elibrary.mapper.IdentityMapper;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.io.Serializable;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.web.filter.OncePerRequestFilter;

/** 配置会话认证、CSRF 与角色授权，并在每次请求时重新核对会话有效性。 */
@Configuration
public class SecurityConfig {
  /** 会话中保存的最小身份快照；版本号用于密码或权限变更后撤销旧会话。 */
  public record SessionUser(long id, String email, String role, long version)
      implements Serializable {}

  /** 使用 BCrypt 成本因子 12 保存密码摘要。 */
  @Bean
  PasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder(12);
  }

  /** 将认证上下文保存到服务器端 HTTP Session。 */
  @Bean
  HttpSessionSecurityContextRepository contextRepository() {
    return new HttpSessionSecurityContextRepository();
  }

  /** 将 CSRF 令牌绑定到当前会话。 */
  @Bean
  HttpSessionCsrfTokenRepository csrfRepository() {
    return new HttpSessionCsrfTokenRepository();
  }

  /** 建立公共接口、登录接口与管理员接口的访问规则及统一安全错误响应。 */
  @Bean
  SecurityFilterChain filterChain(
      HttpSecurity http,
      IdentityMapper identities,
      HttpSessionSecurityContextRepository contexts,
      HttpSessionCsrfTokenRepository csrf)
      throws Exception {
    http.securityContext(c -> c.securityContextRepository(contexts))
        .csrf(
            c ->
                c.csrfTokenRepository(csrf)
                    .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
        .authorizeHttpRequests(
            a ->
                a.requestMatchers(
                        "/actuator/health",
                        "/api/v1/health",
                        "/api/v1/auth/**",
                        "/api/v1/books/**",
                        "/api/v1/categories",
                        "/api/v1/recommendations",
                        "/api/v1/media/**",
                        "/api/docs",
                        "/api/docs-ui.js",
                        "/api/docs-internal/**",
                        "/api/swagger-ui/**",
                        "/api/docs/**",
                        "/api/openapi/**",
                        "/v3/api-docs/**",
                        "/swagger-ui/**",
                        "/swagger-ui.html")
                    .permitAll()
                    .requestMatchers("/api/v1/admin/**")
                    .hasRole("ADMIN")
                    .anyRequest()
                    .authenticated())
        .exceptionHandling(
            e ->
                e.authenticationEntryPoint(
                        (req, res, ex) ->
                            writeError(res, 401, "UNAUTHENTICATED", "Sign in to continue / 请先登录"))
                    .accessDeniedHandler(
                        (req, res, ex) ->
                            writeError(
                                res,
                                403,
                                "ACCESS_DENIED",
                                "Access denied or CSRF token missing / 无权限或缺少 CSRF 令牌")))
        .logout(l -> l.disable())
        .formLogin(f -> f.disable())
        .httpBasic(b -> b.disable())
        .addFilterAfter(new FreshSessionFilter(identities), SecurityContextHolderFilter.class);
    return http.build();
  }

  /** 获取已登录用户；没有会话时抛出统一的未认证错误。 */
  public static SessionUser user() {
    var auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth == null || !(auth.getPrincipal() instanceof SessionUser user))
      throw new ApiException(
          HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Sign in to continue / 请先登录");
    return user;
  }

  /** 获取可选用户身份，允许公开目录接口处理匿名访问。 */
  public static SessionUser optionalUser() {
    var auth = SecurityContextHolder.getContext().getAuthentication();
    return auth != null && auth.getPrincipal() instanceof SessionUser user ? user : null;
  }

  /** 在请求尚未进入控制器时输出一致的 Problem JSON 安全错误。 */
  static void writeError(HttpServletResponse res, int status, String code, String message)
      throws IOException {
    res.setStatus(status);
    res.setContentType("application/problem+json;charset=UTF-8");
    res.getWriter()
        .write(
            "{\"status\":"
                + status
                + ",\"title\":\""
                + code
                + "\",\"code\":\""
                + code
                + "\",\"detail\":\""
                + message
                + "\"}");
  }

  /** 每次请求核对数据库中的启用状态和会话版本，及时撤销旧登录。 */
  static class FreshSessionFilter extends OncePerRequestFilter {
    private final IdentityMapper identities;

    /** 注入轻量账号状态查询。 */
    FreshSessionFilter(IdentityMapper identities) {
      this.identities = identities;
    }

    /** 状态失效时清理认证和 Session，再交由后续过滤器执行授权。 */
    @Override
    protected void doFilterInternal(
        HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
      var user = optionalUser();
      if (user != null) {
        // 读取当前数据库状态，不信任会话里可能已经过时的启用状态或权限快照。
        var row = identities.findSessionState(user.id());
        if (row.isEmpty()
            || !Boolean.TRUE.equals(row.get().get("enabled"))
            || ((Number) row.get().get("sessionVersion")).longValue() != user.version()) {
          SecurityContextHolder.clearContext();
          var session = request.getSession(false);
          if (session != null) session.invalidate();
        }
      }
      chain.doFilter(request, response);
    }
  }
}
