package dev.elibrary.mapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 后台只读查询：显式列出管理页面需要的字段，避免返回密码、令牌等内部数据。 */
@Mapper
public interface AdminQueryMapper {
  /** 在同一条 SQL 中读取总览统计，使用业务时钟判断逾期。 */
  Map<String, Object> selectStats(@Param("now") Instant now);

  /** 按邮箱或名称搜索用户，返回一页公开账号资料。 */
  List<Map<String, Object>> selectUsers(
      @Param("match") String match, @Param("limit") int limit, @Param("offset") int offset);

  /** 统计与用户列表相同筛选条件的总数。 */
  long countUsers(@Param("match") String match);

  /** 查询借阅列表，额外附带管理员识别读者所需的字段。 */
  List<Map<String, Object>> selectLoans(
      @Param("now") Instant now, @Param("limit") int limit, @Param("offset") int offset);

  /** 统计全部借阅记录。 */
  long countLoans();

  /** 查询预约记录及当前有效队列中的位置。 */
  List<Map<String, Object>> selectReservations(
      @Param("limit") int limit, @Param("offset") int offset);

  /** 统计全部预约记录，包括已结束的预约。 */
  long countReservations();

  /** 查询账单及其关联的图书和读者。 */
  List<Map<String, Object>> selectFines(@Param("limit") int limit, @Param("offset") int offset);

  /** 统计全部账单。 */
  long countFines();

  /** 按时间倒序查询操作审计记录。 */
  List<Map<String, Object>> selectAudit(@Param("limit") int limit, @Param("offset") int offset);

  /** 统计全部审计记录。 */
  long countAudit();
}
