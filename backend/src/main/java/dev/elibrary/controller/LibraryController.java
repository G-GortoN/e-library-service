package dev.elibrary.controller;

import dev.elibrary.config.SecurityConfig;
import dev.elibrary.config.Settings;
import dev.elibrary.exception.ApiException;
import dev.elibrary.service.AdminQueryService;
import dev.elibrary.service.CatalogService;
import dev.elibrary.service.IdentityService;
import dev.elibrary.service.LendingService;
import dev.elibrary.service.NotificationService;
import dev.elibrary.support.QueryResults;
import dev.elibrary.support.RateLimits;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.*;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** HTTP 接口入口：校验请求、读取会话身份并委派业务服务，不在控制器中编写 SQL。 */
@RestController
@RequestMapping("/api/v1")
@Validated
public class LibraryController {
  /** 登录凭据。 */
  record Login(@NotBlank String email, @NotBlank String password) {}

  /** 新读者注册资料。 */
  record Register(
      @NotBlank String email, @NotBlank String displayName, @NotBlank String password) {}

  /** 发起账号恢复时使用的邮箱。 */
  record Email(@NotBlank String email) {}

  /** 邮箱验证的一次性令牌。 */
  record Token(@NotBlank String token) {}

  /** 恢复令牌及用户选择的新密码。 */
  record Reset(@NotBlank String token, @NotBlank String password) {}

  /** 用户可编辑的个人资料。 */
  record Profile(@NotBlank String displayName) {}

  /** 修改密码所需的新旧密码。 */
  record Password(@NotBlank String currentPassword, @NotBlank String newPassword) {}

  /** 新增与编辑图书共用的基础字段。 */
  record BookInput(
      @NotBlank String title,
      @NotBlank String author,
      String isbn,
      String description,
      @NotBlank String category) {}

  /** 借阅和预约请求的图书编号。 */
  record BookId(@NotNull @Positive Long bookId) {}

  /** 图书目标状态。 */
  record Status(@NotBlank String status) {}

  /** 管理员创建账号的请求字段。 */
  record CreateUser(
      @NotBlank String email,
      @NotBlank String displayName,
      @NotBlank String password,
      @NotBlank String role) {}

  /** 管理员可修改的账号字段，null 表示不变。 */
  record UpdateUser(Boolean enabled, String role, String displayName) {}

  /** 账单减免金额，金额单位为最小货币单位。 */
  record Adjustment(@NotNull @Positive Long amountMinor, @NotBlank String reason) {}

  private final IdentityService identity;
  private final CatalogService catalog;
  private final LendingService lending;
  private final AdminQueryService adminQueries;
  private final NotificationService notices;
  private final RateLimits rate;
  private final Settings settings;
  private final HttpSessionSecurityContextRepository contexts;
  private final HttpSessionCsrfTokenRepository csrf;

  /** 注入身份、目录、借阅及管理查询服务和 Web 安全组件。 */
  LibraryController(
      IdentityService identity,
      CatalogService catalog,
      LendingService lending,
      AdminQueryService adminQueries,
      NotificationService notices,
      RateLimits rate,
      Settings settings,
      HttpSessionSecurityContextRepository contexts,
      HttpSessionCsrfTokenRepository csrf) {
    this.identity = identity;
    this.catalog = catalog;
    this.lending = lending;
    this.adminQueries = adminQueries;
    this.notices = notices;
    this.rate = rate;
    this.settings = settings;
    this.contexts = contexts;
    this.csrf = csrf;
  }

  /** 供反向代理和自动验收检查应用是否可响应。 */
  @GetMapping("/health")
  Map<String, Object> health() {
    return Map.of("status", "UP");
  }

  /** 返回当前会话的 CSRF 令牌，供前端后续写操作携带。 */
  @GetMapping("/auth/csrf")
  Map<String, Object> csrf(HttpServletRequest request) {
    var token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
    return Map.of("token", token.getToken(), "headerName", token.getHeaderName());
  }

  /** 返回当前登录用户的公开资料。 */
  @GetMapping("/auth/me")
  Map<String, Object> me() {
    return identity.me(SecurityConfig.user().id());
  }

  /** 校验凭据后建立会话，轮换会话编号并清除旧 CSRF 令牌。 */
  @PostMapping("/auth/login")
  Map<String, Object> login(
      @Valid @RequestBody Login input, HttpServletRequest req, HttpServletResponse res) {
    rate.check("login:" + req.getRemoteAddr(), 20);
    var row = identity.credentials(input.email(), input.password());
    var principal =
        new SecurityConfig.SessionUser(
            QueryResults.id(row),
            row.get("email").toString(),
            row.get("role").toString(),
            ((Number) row.get("sessionVersion")).longValue());
    var authentication =
        UsernamePasswordAuthenticationToken.authenticated(
            principal, null, List.of(new SimpleGrantedAuthority("ROLE_" + principal.role())));
    // 登录成功后轮换会话编号，防止攻击者复用登录前的会话。
    new ChangeSessionIdAuthenticationStrategy().onAuthentication(authentication, req, res);
    var context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(authentication);
    SecurityContextHolder.setContext(context);
    contexts.saveContext(context, req, res);
    // 身份变化后重新签发 CSRF 令牌，前端下一次写操作需重新获取。
    csrf.saveToken(null, req, res);
    return identity.me(principal.id());
  }

  /** 销毁当前会话及安全上下文，使浏览器退出登录。 */
  @PostMapping("/auth/logout")
  ResponseEntity<Void> logout(HttpServletRequest req, HttpServletResponse res) {
    var s = req.getSession(false);
    if (s != null) s.invalidate();
    SecurityContextHolder.clearContext();
    csrf.saveToken(null, req, res);
    return ResponseEntity.noContent().build();
  }

  /** 限制注册请求频率，并返回统一受理结果以避免泄露邮箱是否存在。 */
  @PostMapping("/auth/register")
  ResponseEntity<?> register(@Valid @RequestBody Register input, HttpServletRequest req) {
    rate.check("register:" + req.getRemoteAddr(), 5);
    identity.register(input.email(), input.displayName(), input.password());
    return ResponseEntity.accepted()
        .body(Map.of("message", "If eligible, follow the account setup email / 如可操作，请按账号设置邮件继续"));
  }

  /** 使用一次性令牌验证邮箱归属。 */
  @PostMapping("/auth/verify-email")
  Map<String, Object> verify(@Valid @RequestBody Token input, HttpServletRequest req) {
    rate.check("token:" + req.getRemoteAddr(), 20);
    identity.verify(input.token());
    return Map.of("message", "Email verified / 邮箱验证成功");
  }

  /** 受理找回密码请求，不向调用者透露账号是否存在。 */
  @PostMapping("/auth/password-reset-requests")
  ResponseEntity<?> resetRequest(@Valid @RequestBody Email input, HttpServletRequest req) {
    rate.check("reset:" + req.getRemoteAddr(), 5);
    identity.resetRequest(input.email());
    return ResponseEntity.accepted()
        .body(Map.of("message", "If eligible, a reset email will arrive / 如账号有效，将收到重置邮件"));
  }

  /** 用一次性恢复令牌更新密码；原有会话随版本变化失效。 */
  @PostMapping("/auth/password-resets")
  ResponseEntity<Void> reset(@Valid @RequestBody Reset input, HttpServletRequest req) {
    rate.check("token:" + req.getRemoteAddr(), 20);
    identity.reset(input.token(), input.password());
    return ResponseEntity.noContent().build();
  }

  /** 修改当前用户的显示名称。 */
  @PatchMapping("/me")
  Map<String, Object> profile(@Valid @RequestBody Profile input) {
    return identity.profile(SecurityConfig.user().id(), input.displayName());
  }

  /** 核验旧密码后修改当前用户的密码。 */
  @PostMapping("/me/password")
  ResponseEntity<Void> password(@Valid @RequestBody Password input) {
    identity.changePassword(
        SecurityConfig.user().id(), input.currentPassword(), input.newPassword());
    return ResponseEntity.noContent().build();
  }

  /** 分页查询读者可见的已上架图书，支持关键词、分类和可借筛选。 */
  @GetMapping("/books")
  Map<String, Object> books(
      @RequestParam(defaultValue = "") String q,
      @RequestParam(required = false) String category,
      @RequestParam(defaultValue = "false") boolean availableOnly,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "12") int size) {
    return catalog.list(q, category, availableOnly, page, size, false);
  }

  /** 读取图书详情，服务层负责检查未上架图书的可见权限。 */
  @GetMapping("/books/{id}")
  Map<String, Object> book(@PathVariable @Positive long id) {
    return catalog.detail(id, false);
  }

  /** 列出公开目录使用的图书分类。 */
  @GetMapping("/categories")
  List<String> categories() {
    return catalog.categories();
  }

  /** 读取热门和新上架图书推荐。 */
  @GetMapping("/recommendations")
  List<Map<String, Object>> recommendations() {
    return catalog.recommendations();
  }

  /** 为当前用户借书；并发控制及借阅规则由借阅服务在事务内处理。 */
  @PostMapping("/loans")
  ResponseEntity<?> borrow(@Valid @RequestBody BookId input) {
    var loan = lending.borrow(SecurityConfig.user().id(), input.bookId());
    return ResponseEntity.created(java.net.URI.create("/api/v1/me/loans")).body(loan);
  }

  /** 查询当前用户的在借记录或历史记录。 */
  @GetMapping("/me/loans")
  List<Map<String, Object>> loans(@RequestParam(defaultValue = "false") boolean history) {
    return lending.loans(SecurityConfig.user().id(), history);
  }

  /** 提供借阅历史的独立兼容接口。 */
  @GetMapping("/me/loans/history")
  List<Map<String, Object>> history() {
    return lending.loans(SecurityConfig.user().id(), true);
  }

  /** 归还当前用户拥有的借阅，并触发账单同步与预约推进。 */
  @PutMapping("/loans/{id}/return")
  ResponseEntity<Void> returnLoan(@PathVariable @Positive long id) {
    lending.returnLoan(id, SecurityConfig.user().id(), false);
    return ResponseEntity.noContent().build();
  }

  /** 对当前用户的借阅申请续借。 */
  @PostMapping("/loans/{id}/renewals")
  Map<String, Object> renew(@PathVariable @Positive long id) {
    return lending.renew(id, SecurityConfig.user().id());
  }

  /** 为当前用户加入指定图书的预约队列。 */
  @PostMapping("/reservations")
  ResponseEntity<?> reserve(@Valid @RequestBody BookId input) {
    var reservation = lending.reserve(SecurityConfig.user().id(), input.bookId());
    return ResponseEntity.status(201).body(reservation);
  }

  /** 取消当前用户自己的预约。 */
  @DeleteMapping("/reservations/{id}")
  ResponseEntity<Void> cancel(@PathVariable @Positive long id) {
    lending.cancelReservation(id, SecurityConfig.user().id());
    return ResponseEntity.noContent().build();
  }

  /** 查询当前用户的预约记录及队列位置。 */
  @GetMapping("/me/reservations")
  List<Map<String, Object>> reservations() {
    return lending.reservations(SecurityConfig.user().id());
  }

  /** 读取当前用户最近的一百条站内通知。 */
  @GetMapping("/me/notifications")
  List<Map<String, Object>> notifications() {
    return notices.listForReader(SecurityConfig.user().id());
  }

  /** 将当前用户拥有的通知标为已读，其他用户的通知视为不存在。 */
  @PutMapping("/notifications/{id}/read")
  ResponseEntity<Void> read(@PathVariable @Positive long id) {
    notices.markRead(id, SecurityConfig.user().id());
    return ResponseEntity.noContent().build();
  }

  /** 同步并读取当前用户的逾期账单。 */
  @GetMapping("/me/fines")
  List<Map<String, Object>> fines() {
    return lending.fines(SecurityConfig.user().id());
  }

  /** 读取后台总览统计；管理员权限由安全过滤链校验。 */
  @GetMapping("/admin/stats")
  Map<String, Object> stats() {
    return adminQueries.stats();
  }

  /** 分页查询后台图书目录，包含未上架图书。 */
  @GetMapping("/admin/books")
  Map<String, Object> adminBooks(
      @RequestParam(defaultValue = "") String q,
      @RequestParam(required = false) String category,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "20") int size) {
    return catalog.list(q, category, false, page, size, true);
  }

  /** 创建草稿图书，返回服务层保存后的详情。 */
  @PostMapping("/admin/books")
  @ResponseStatus(HttpStatus.CREATED)
  Map<String, Object> createBook(@Valid @RequestBody BookInput i) {
    return catalog.save(null, i.title(), i.author(), i.isbn(), i.description(), i.category());
  }

  /** 修改指定图书的基础资料。 */
  @PatchMapping("/admin/books/{id}")
  Map<String, Object> editBook(@PathVariable @Positive long id, @Valid @RequestBody BookInput i) {
    return catalog.save(id, i.title(), i.author(), i.isbn(), i.description(), i.category());
  }

  /** 执行图书上下架或归档等状态变更。 */
  @PutMapping("/admin/books/{id}/status")
  Map<String, Object> bookStatus(@PathVariable @Positive long id, @Valid @RequestBody Status i) {
    return catalog.status(id, i.status());
  }

  /** 上传并验证封面内容，返回受控的图片访问地址。 */
  @PostMapping(value = "/admin/books/{id}/cover", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  Map<String, Object> cover(@PathVariable @Positive long id, @RequestParam MultipartFile file) {
    return catalog.cover(id, file);
  }

  /** 校验 CSV 导入；默认只预览，不实际写入图书。 */
  @PostMapping(value = "/admin/books/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  Map<String, Object> importBooks(
      @RequestParam(defaultValue = "true") boolean dryRun, @RequestParam MultipartFile file) {
    return catalog.importBooks(file, dryRun);
  }

  /** 从配置目录读取已处理的 PNG 封面，限制文件名及路径边界。 */
  @GetMapping("/media/{name}")
  ResponseEntity<FileSystemResource> media(@PathVariable String name) throws IOException {
    if (!name.matches("[a-f0-9-]{36}\\.png")) throw ApiException.missing();
    Path root = Path.of(settings.getMediaDirectory()).toAbsolutePath().normalize();
    // 文件名白名单、规范化路径和符号链接检查共同限制访问范围。
    Path file = root.resolve(name).normalize();
    if (!file.startsWith(root) || !Files.isRegularFile(file) || Files.isSymbolicLink(file))
      throw ApiException.missing();
    return ResponseEntity.ok()
        .contentType(MediaType.IMAGE_PNG)
        .header("X-Content-Type-Options", "nosniff")
        .cacheControl(CacheControl.maxAge(java.time.Duration.ofDays(7)))
        .body(new FileSystemResource(file));
  }

  /** 分页搜索后台账号列表，响应不包含密码和会话内部字段。 */
  @GetMapping("/admin/users")
  Map<String, Object> users(
      @RequestParam(defaultValue = "") String q,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "20") int size) {
    return adminQueries.users(q, page, size);
  }

  /** 由管理员创建指定角色的账号。 */
  @PostMapping("/admin/users")
  @ResponseStatus(HttpStatus.CREATED)
  Map<String, Object> createUser(@Valid @RequestBody CreateUser i) {
    return identity.createUser(i.email(), i.displayName(), i.password(), i.role());
  }

  /** 由管理员调整账号状态、角色或名称，服务层保护最后一位管理员。 */
  @PatchMapping("/admin/users/{id}")
  Map<String, Object> updateUser(@PathVariable @Positive long id, @RequestBody UpdateUser i) {
    return identity.updateUser(id, i.enabled(), i.role(), i.displayName());
  }

  /** 由管理员触发账号恢复邮件，不直接分配新密码。 */
  @PostMapping("/admin/users/{id}/password-reset")
  ResponseEntity<?> adminReset(@PathVariable @Positive long id) {
    identity.resetRequest(identity.me(id).get("email").toString());
    return ResponseEntity.accepted().body(Map.of("message", "Reset requested / 已请求重置"));
  }

  /** 分页查询后台借阅记录，包含识别读者所需的管理字段。 */
  @GetMapping("/admin/loans")
  Map<String, Object> allLoans(
      @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
    return adminQueries.loans(page, size);
  }

  /** 由管理员代为归还图书，服务层同时记录审计事件。 */
  @PutMapping("/admin/loans/{id}/return")
  ResponseEntity<Void> adminReturn(@PathVariable @Positive long id) {
    lending.returnLoan(id, SecurityConfig.user().id(), true);
    return ResponseEntity.noContent().build();
  }

  /** 分页查询后台预约队列。 */
  @GetMapping("/admin/reservations")
  Map<String, Object> allReservations(
      @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
    return adminQueries.reservations(page, size);
  }

  /** 分页查询后台逾期账单。 */
  @GetMapping("/admin/fines")
  Map<String, Object> allFines(
      @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
    return adminQueries.fines(page, size);
  }

  /** 减免已归还借阅的账单，记录金额、原因和操作人。 */
  @PostMapping("/admin/fines/{id}/adjustments")
  Map<String, Object> adjustment(
      @PathVariable @Positive long id, @Valid @RequestBody Adjustment i) {
    return lending.adjust(id, i.amountMinor(), i.reason(), false);
  }

  /** 演示账单结清状态，不执行真实支付。 */
  @PostMapping("/admin/fines/{id}/settle")
  Map<String, Object> settle(@PathVariable @Positive long id) {
    return lending.adjust(id, 0, "", true);
  }

  /** 分页查询后台操作审计记录。 */
  @GetMapping("/admin/audit")
  Map<String, Object> audit(
      @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
    return adminQueries.audit(page, size);
  }
}
