package dev.elibrary.service;

import dev.elibrary.mapper.AdminQueryMapper;
import dev.elibrary.support.QueryResults;
import java.time.Clock;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 后台查询用例：集中校验分页参数、组装查询条件和响应，控制器只负责 HTTP。 */
@Service
@Transactional(readOnly = true)
public class AdminQueryService {
  private final AdminQueryMapper mapper;
  private final Clock clock;

  /** 注入查询 Mapper 及可替换的业务时钟。 */
  public AdminQueryService(AdminQueryMapper mapper, Clock clock) {
    this.mapper = mapper;
    this.clock = clock;
  }

  /** 读取后台首页统计。 */
  public Map<String, Object> stats() {
    return mapper.selectStats(clock.instant());
  }

  /** 按关键词分页搜索用户；密码和内部会话版本不属于返回字段。 */
  public Map<String, Object> users(String query, int page, int size) {
    page = QueryResults.page(page);
    size = QueryResults.size(size);
    // 关键词作为绑定参数传入 SQL，不拼接为 SQL 语法。
    String match = "%" + query.toLowerCase(Locale.ROOT) + "%";
    return QueryResults.page(
        mapper.selectUsers(match, size, page * size), mapper.countUsers(match), page, size);
  }

  /** 分页读取全部借阅，罚款预览统一使用当前业务时间。 */
  public Map<String, Object> loans(int page, int size) {
    page = QueryResults.page(page);
    size = QueryResults.size(size);
    return QueryResults.page(
        mapper.selectLoans(clock.instant(), size, page * size), mapper.countLoans(), page, size);
  }

  /** 分页读取预约管理记录。 */
  public Map<String, Object> reservations(int page, int size) {
    page = QueryResults.page(page);
    size = QueryResults.size(size);
    return QueryResults.page(
        mapper.selectReservations(size, page * size), mapper.countReservations(), page, size);
  }

  /** 分页读取账单管理记录。 */
  public Map<String, Object> fines(int page, int size) {
    page = QueryResults.page(page);
    size = QueryResults.size(size);
    return QueryResults.page(
        mapper.selectFines(size, page * size), mapper.countFines(), page, size);
  }

  /** 分页读取操作审计记录。 */
  public Map<String, Object> audit(int page, int size) {
    page = QueryResults.page(page);
    size = QueryResults.size(size);
    return QueryResults.page(
        mapper.selectAudit(size, page * size), mapper.countAudit(), page, size);
  }
}
