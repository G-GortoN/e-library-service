package dev.elibrary.exception;

import jakarta.validation.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/** 将业务异常、参数错误和数据库约束冲突转换为统一 ProblemDetail 响应。 */
@RestControllerAdvice
public class ApiErrors {
  /** 保留业务异常中的 HTTP 状态、错误码和用户提示。 */
  @ExceptionHandler(ApiException.class)
  ProblemDetail business(ApiException e) {
    return problem(e.status, e.code, e.getMessage());
  }

  @ExceptionHandler({
    MethodArgumentNotValidException.class,
    ConstraintViolationException.class,
    IllegalArgumentException.class
  })
  /** 统一返回参数校验失败，避免暴露内部对象结构。 */
  ProblemDetail validation(Exception e) {
    return problem(
        HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Check the submitted fields / 请检查提交内容");
  }

  /** 将超出上传限制的请求映射为 HTTP 413。 */
  @ExceptionHandler(MaxUploadSizeExceededException.class)
  ProblemDetail tooLarge(Exception e) {
    return problem(
        HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "Maximum upload size is 5 MB / 文件最大 5 MB");
  }

  /** 仅将已识别的领域唯一约束映射为冲突，其余数据库错误返回通用失败。 */
  @ExceptionHandler(DataIntegrityViolationException.class)
  ProblemDetail integrity(DataIntegrityViolationException e) {
    // Only known domain constraints are exposed as conflicts. SQL and internal details remain
    // private.
    String text = e.getMostSpecificCause().getMessage();
    if (text != null
        && (text.contains("uq_loan_active_book")
            || text.contains("uq_reservation_active")
            || text.contains("app_user_email_key")
            || text.contains("book_isbn_key")))
      return problem(
          HttpStatus.CONFLICT,
          "RESOURCE_CONFLICT",
          "The resource has changed or already exists / 资源冲突，请刷新后重试");
    return problem(
        HttpStatus.INTERNAL_SERVER_ERROR,
        "INTERNAL_ERROR",
        "The request could not be completed / 请求未能完成");
  }

  @ExceptionHandler({
    org.springframework.http.converter.HttpMessageNotReadableException.class,
    org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
    org.springframework.web.bind.MissingServletRequestParameterException.class
  })
  /** 处理无法反序列化或参数类型不匹配的请求。 */
  ProblemDetail malformed(Exception e) {
    return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Malformed request / 请求格式无效");
  }

  /** 将不存在的静态资源映射为统一 404。 */
  @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
  ProblemDetail notFound(Exception e) {
    return problem(HttpStatus.NOT_FOUND, "NOT_FOUND", "Resource not found / 资源不存在");
  }

  /** 记录意外错误并返回不包含内部细节的失败响应。 */
  @ExceptionHandler(Exception.class)
  ProblemDetail unexpected(Exception e) {
    org.slf4j.LoggerFactory.getLogger(ApiErrors.class).error("Unexpected request failure", e);
    return problem(
        HttpStatus.INTERNAL_SERVER_ERROR,
        "INTERNAL_ERROR",
        "The request could not be completed / 请求未能完成");
  }

  /** 创建前端统一读取的状态、说明和业务错误码。 */
  static ProblemDetail problem(HttpStatus status, String code, String message) {
    ProblemDetail p = ProblemDetail.forStatusAndDetail(status, message);
    p.setProperty("code", code);
    return p;
  }
}
