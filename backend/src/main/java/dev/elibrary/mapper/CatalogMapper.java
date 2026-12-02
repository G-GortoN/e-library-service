package dev.elibrary.mapper;

import dev.elibrary.entity.Book;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 图书目录的数据访问契约；检索条件、关联投影与写入 SQL 集中在 CatalogMapper.xml。 */
@Mapper
public interface CatalogMapper {
  /** 统计符合检索条件的书目，与分页查询复用同一组过滤规则。 */
  long countBooks(
      @Param("pattern") String pattern,
      @Param("category") String category,
      @Param("availableOnly") boolean availableOnly,
      @Param("readerId") long readerId,
      @Param("admin") boolean admin);

  /** 按首次上架时间及主键稳定分页，并计算当前读者的实时可借状态。 */
  List<Map<String, Object>> findBooks(
      @Param("pattern") String pattern,
      @Param("category") String category,
      @Param("availableOnly") boolean availableOnly,
      @Param("readerId") long readerId,
      @Param("admin") boolean admin,
      @Param("limit") int limit,
      @Param("offset") int offset);

  /** 按主键读取图书表快照；不存在时返回空 Optional。 */
  Optional<Book> findById(@Param("id") long id);

  /** 读取面向 API 的目录投影，字段中不包含内部创建时间。 */
  Optional<Map<String, Object>> findBookView(
      @Param("id") long id, @Param("readerId") long readerId);

  /** 统计某读者对该书的历史借阅，用于下架后的详情访问判断。 */
  long countBorrowings(@Param("bookId") long bookId, @Param("readerId") long readerId);

  /** 查询已上架书目的去重分类。 */
  List<String> findCategories();

  /** 按分类偏好、全站热度和上架时间推荐，排除读者当前已借书目。 */
  List<Map<String, Object>> findRecommendations(@Param("readerId") long readerId);

  /** 新建草稿书目，使用 PostgreSQL RETURNING 原子获取主键。 */
  long insertBook(
      @Param("title") String title,
      @Param("author") String author,
      @Param("isbn") String isbn,
      @Param("description") String description,
      @Param("category") String category);

  /** 更新可编辑的目录字段，保留借阅关系及上下架状态。 */
  int updateBook(
      @Param("title") String title,
      @Param("author") String author,
      @Param("isbn") String isbn,
      @Param("description") String description,
      @Param("category") String category,
      @Param("id") long id);

  /** 修改上下架状态，仅首次上架时设置 published_at。 */
  int updateStatus(@Param("id") long id, @Param("status") String status, @Param("now") Instant now);

  /** 查找待取消预约的接收人，供服务层生成去重通知。 */
  List<Map<String, Object>> findActiveReservations(@Param("bookId") long bookId);

  /** 下架时取消等待或已分配的预约，历史状态保持不变。 */
  int cancelActiveReservations(@Param("bookId") long bookId);

  /** 替换已验证封面的资源引用。 */
  int updateCover(@Param("id") long id, @Param("coverUrl") String coverUrl);

  /** 校验 CSV 中的 ISBN 是否已存在。 */
  long countByIsbn(@Param("isbn") String isbn);

  /** 对无 ISBN 的书目，按调用方规范化后的书名与作者检查重复。 */
  long countByTitleAndAuthor(@Param("title") String title, @Param("author") String author);
}
