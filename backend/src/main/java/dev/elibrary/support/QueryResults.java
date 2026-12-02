package dev.elibrary.support;

import dev.elibrary.exception.ApiException;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** 查询结果及分页参数的公共工具；只处理内存中的数据，不访问数据库。 */
public final class QueryResults {
  /** 工具类不需要实例化。 */
  private QueryResults() {}

  /** 从查询投影中读取数据库生成的主键，统一 JDBC 数值类型的差异。 */
  public static long id(Map<String, Object> row) {
    return ((Number) row.get("id")).longValue();
  }

  /** 读取由 MyBatis resultMap 显式映射为 Instant 的时间字段。 */
  public static Instant instant(Map<String, Object> row, String key) {
    return (Instant) row.get(key);
  }

  /** 组装前端使用的统一分页结构；页码从零开始。 */
  public static Map<String, Object> page(
      List<Map<String, Object>> items, long total, int page, int size) {
    return Map.of("items", items, "total", total, "page", page, "size", size);
  }

  /** 限制页码范围，避免不合理的 OFFSET 和整数乘法溢出。 */
  public static int page(int page) {
    if (page < 0 || page > 100000) throw ApiException.bad("Invalid page / 页码无效");
    return page;
  }

  /** 限制单页最多返回一百条记录。 */
  public static int size(int size) {
    if (size < 1 || size > 100) throw ApiException.bad("Size must be 1–100 / 每页数量须为 1–100");
    return size;
  }
}
