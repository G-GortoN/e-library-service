package dev.elibrary.mapper;

import java.time.Instant;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 启动初始化专用查询；幂等写入不覆盖已有密码或业务数据。 */
@Mapper
public interface SeedMapper {
  /** 查明邮箱所属角色，防止将已有读者直接提升为初始管理员。 */
  Optional<String> findRoleByEmail(@Param("email") String email);

  /** 创建已由部署者配置的初始管理员。 */
  int insertAdministrator(
      @Param("email") String email,
      @Param("displayName") String displayName,
      @Param("passwordHash") String passwordHash);

  /** 创建演示读者；邮箱已存在时不修改账号。 */
  int insertDemoReader(
      @Param("email") String email,
      @Param("displayName") String displayName,
      @Param("passwordHash") String passwordHash);

  /** 创建已上架演示书目；固定演示 ISBN 使重复启动保持幂等。 */
  int insertDemoBook(
      @Param("title") String title,
      @Param("author") String author,
      @Param("category") String category,
      @Param("description") String description,
      @Param("isbn") String isbn,
      @Param("publishedAt") Instant publishedAt);
}
