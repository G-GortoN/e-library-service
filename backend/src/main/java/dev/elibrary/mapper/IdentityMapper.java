package dev.elibrary.mapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 账号、账号令牌及审计记录的持久化接口；SQL 与字段白名单定义在同名 XML。 */
@Mapper
public interface IdentityMapper {
  /** 按主键读取可公开的账号资料，不读取密码摘要。 */
  Map<String, Object> findPublicUser(@Param("id") long id);

  /** 按规范化邮箱读取登录所需的凭据与会话版本，仅供身份服务使用。 */
  Optional<Map<String, Object>> findCredentialsByEmail(@Param("email") String email);

  /** 查找重复注册账号的验证、启用状态。 */
  Optional<Map<String, Object>> findRegistrationByEmail(@Param("email") String email);

  /** 仅为已启用账号返回用户编号，供找回密码请求使用。 */
  Optional<Long> findEnabledUserIdByEmail(@Param("email") String email);

  /** 新建用户并直接返回数据库生成的编号。 */
  long insertUser(
      @Param("email") String email,
      @Param("name") String name,
      @Param("passwordHash") String passwordHash,
      @Param("role") String role,
      @Param("verified") boolean verified);

  /** 使账号同用途的所有未使用令牌失效。 */
  int invalidateTokens(
      @Param("userId") long userId,
      @Param("purpose") String purpose,
      @Param("usedAt") Instant usedAt);

  /** 保存可兑换令牌的摘要与到期时间，不保存原始令牌。 */
  int insertToken(
      @Param("userId") long userId,
      @Param("tokenHash") String tokenHash,
      @Param("purpose") String purpose,
      @Param("expiresAt") Instant expiresAt);

  /** 查询用途匹配、尚未消费且没有过期的令牌归属。 */
  Optional<Map<String, Object>> findUsableToken(
      @Param("tokenHash") String tokenHash,
      @Param("purpose") String purpose,
      @Param("now") Instant now);

  /** 标记令牌已消费；由持有业务事务写锁的服务调用。 */
  int markTokenUsed(@Param("id") long id, @Param("usedAt") Instant usedAt);

  /** 标记邮箱所有权已验证。 */
  int verifyEmail(@Param("userId") long userId);

  /** 找回密码后确认邮箱并递增会话版本，使旧登录失效。 */
  int resetPasswordAndVerify(
      @Param("userId") long userId, @Param("passwordHash") String passwordHash);

  /** 修改用户显示名。 */
  int updateDisplayName(@Param("id") long id, @Param("name") String name);

  /** 读取核对当前密码所需的摘要。 */
  String findPasswordHash(@Param("id") long id);

  /** 更新密码摘要并递增会话版本。 */
  int changePassword(@Param("id") long id, @Param("passwordHash") String passwordHash);

  /** 统计指定邮箱的占用情况。 */
  long countByEmail(@Param("email") String email);

  /** 统计仍可管理系统的账号数量，用于保护最后一名管理员。 */
  long countEnabledAdmins();

  /** 更新账号资料、角色和启用状态，同时撤销此前登录。 */
  int updateUser(
      @Param("id") long id,
      @Param("enabled") boolean enabled,
      @Param("role") String role,
      @Param("name") String name);

  /** 查询停用账号受影响的有效预约，只读取通知与队列推进所需的字段。 */
  List<Map<String, Object>> findActiveReservationsByReader(@Param("readerId") long readerId);

  /** 取消账号的有效预约。 */
  int cancelActiveReservationsByReader(@Param("readerId") long readerId);

  /** 记录操作者与业务操作；匿名或初始化操作允许操作者为空。 */
  int insertAudit(
      @Param("actorId") Long actorId,
      @Param("action") String action,
      @Param("target") String target,
      @Param("detail") String detail,
      @Param("createdAt") Instant createdAt);

  /** 读取每次请求需要核对的最小会话状态。 */
  Optional<Map<String, Object>> findSessionState(@Param("id") long id);
}
