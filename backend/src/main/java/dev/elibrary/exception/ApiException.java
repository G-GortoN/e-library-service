package dev.elibrary.exception;

import org.springframework.http.HttpStatus;

/** 携带 HTTP 状态和稳定业务错误码的运行时异常，交由统一异常处理器输出。 */
public class ApiException extends RuntimeException {
  final HttpStatus status;
  final String code;

  /** 构造可识别的业务失败，抛出后使当前 Spring 事务回滚。 */
  public ApiException(HttpStatus status, String code, String message) {
    super(message);
    this.status = status;
    this.code = code;
  }

  /** 读取该业务异常对应的 HTTP 状态。 */
  public HttpStatus getStatus() {
    return status;
  }

  /** 构造资源不存在错误。 */
  public static ApiException missing() {
    return new ApiException(
        HttpStatus.NOT_FOUND, "NOT_FOUND", "The resource was not found / 资源不存在");
  }

  /** 构造领域状态或并发冲突错误。 */
  public static ApiException conflict(String code, String message) {
    return new ApiException(HttpStatus.CONFLICT, code, message);
  }

  /** 构造无效请求错误。 */
  public static ApiException bad(String message) {
    return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", message);
  }
}
