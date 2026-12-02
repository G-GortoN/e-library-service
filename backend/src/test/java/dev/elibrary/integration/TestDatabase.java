package dev.elibrary.integration;

import dev.elibrary.exception.ApiException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** 集成测试专用 SQL 工具；独立准备夹具和核对状态，不参与生产数据访问。 */
class TestDatabase {
  private final JdbcTemplate jdbc;

  TestDatabase(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public List<Map<String, Object>> rows(String sql, Object... args) {
    return jdbc.query(
        sql,
        (rs, n) -> {
          Map<String, Object> row = new LinkedHashMap<>();
          for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
            String key = rs.getMetaData().getColumnLabel(i);
            StringBuilder camel = new StringBuilder();
            boolean upper = false;
            for (char c : key.toCharArray()) {
              if (c == '_') upper = true;
              else {
                camel.append(upper ? Character.toUpperCase(c) : c);
                upper = false;
              }
            }
            Object value = rs.getObject(i);
            if (value instanceof Timestamp t) value = t.toInstant();
            row.put(camel.toString(), value);
          }
          return row;
        },
        parameters(args));
  }

  public Map<String, Object> one(String sql, Object... args) {
    var all = rows(sql, args);
    if (all.isEmpty()) throw ApiException.missing();
    return all.getFirst();
  }

  public Optional<Map<String, Object>> optional(String sql, Object... args) {
    return rows(sql, args).stream().findFirst();
  }

  public long count(String sql, Object... args) {
    return Objects.requireNonNull(jdbc.queryForObject(sql, Long.class, parameters(args)));
  }

  public int update(String sql, Object... args) {
    return jdbc.update(sql, parameters(args));
  }

  public long insert(String sql, Object... args) {
    return Objects.requireNonNull(jdbc.queryForObject(sql, Long.class, parameters(args)));
  }

  private static Object[] parameters(Object[] args) {
    return Arrays.stream(args).map(v -> v instanceof Instant t ? Timestamp.from(t) : v).toArray();
  }
}
