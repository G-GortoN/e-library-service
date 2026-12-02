package dev.elibrary.service;

import dev.elibrary.config.SecurityConfig;
import dev.elibrary.config.Settings;
import dev.elibrary.exception.ApiException;
import dev.elibrary.mapper.CatalogMapper;
import dev.elibrary.repository.WriterLock;
import dev.elibrary.support.QueryResults;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import org.apache.commons.csv.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/** 目录应用服务：组织检索、上下架、封面处理与导入规则，写入操作与借阅共享事务锁。 */
@Service
public class CatalogService {
  private final CatalogMapper catalog;
  private final WriterLock writerLock;
  private final Clock clock;
  private final IdentityService identity;
  private final Settings settings;
  private final NotificationService notices;

  /** 注入目录存储、业务规则及通知协作者。 */
  CatalogService(
      CatalogMapper catalog,
      WriterLock writerLock,
      Clock clock,
      IdentityService identity,
      Settings settings,
      NotificationService notices) {
    this.catalog = catalog;
    this.writerLock = writerLock;
    this.clock = clock;
    this.identity = identity;
    this.settings = settings;
    this.notices = notices;
  }

  /** 按关键字、分类及可借状态分页检索；普通读者仅能浏览已上架书目。 */
  public Map<String, Object> list(
      String q, String category, boolean availableOnly, int page, int size, boolean admin) {
    page = QueryResults.page(page);
    size = QueryResults.size(size);
    var user = SecurityConfig.optionalUser();
    long reader = user == null ? 0 : user.id();
    String pattern = null;
    if (q != null && !q.isBlank()) {
      if (q.length() > 200) throw ApiException.bad("Search is too long / 搜索内容过长");
      // LIKE 的通配符应按用户输入的字面值搜索；参数绑定负责 SQL 注入防护。
      pattern = "%" + q.strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }
    String filterCategory = category == null || category.isBlank() ? null : category;
    long total = catalog.countBooks(pattern, filterCategory, availableOnly, reader, admin);
    return QueryResults.page(
        catalog.findBooks(pattern, filterCategory, availableOnly, reader, admin, size, page * size),
        total,
        page,
        size);
  }

  /** 查看详情；已下架图书仍允许历史借阅者查阅。 */
  public Map<String, Object> detail(long id, boolean admin) {
    var book = catalog.findById(id).orElseThrow(ApiException::missing);
    var user = SecurityConfig.optionalUser();
    long reader = user == null ? 0 : user.id();
    if (!admin && !"PUBLISHED".equals(book.status()) && catalog.countBorrowings(id, reader) == 0)
      throw ApiException.missing();
    return raw(id);
  }

  /** 按当前访问者计算可借状态并读取完整目录投影。 */
  Map<String, Object> raw(long id) {
    var user = SecurityConfig.optionalUser();
    return catalog
        .findBookView(id, user == null ? 0 : user.id())
        .orElseThrow(ApiException::missing);
  }

  /** 列出已上架图书使用的分类。 */
  public List<String> categories() {
    return catalog.findCategories();
  }

  /** 结合读者借阅分类偏好和全站借阅量返回推荐书目。 */
  public List<Map<String, Object>> recommendations() {
    long user = SecurityConfig.optionalUser() == null ? 0 : SecurityConfig.optionalUser().id();
    return catalog.findRecommendations(user);
  }

  /** 新建或修改书目，并在同一事务内记录管理审计。 */
  @Transactional
  public Map<String, Object> save(
      Long id, String title, String author, String isbn, String description, String category) {
    // 与借阅共用写入锁，避免目录变更穿过借阅的可用性检查。
    writerLock.lock();
    validate(title, author, isbn, description, category);
    if (isbn != null) isbn = isbn.isBlank() ? null : isbn.strip();
    if (id == null)
      id =
          catalog.insertBook(
              title.strip(),
              author.strip(),
              isbn,
              description == null ? "" : description,
              category.strip());
    else {
      requireBook(id);
      catalog.updateBook(
          title.strip(),
          author.strip(),
          isbn,
          description == null ? "" : description,
          category.strip(),
          id);
    }
    identity.audit("BOOK_SAVE", id.toString(), title.strip());
    return raw(id);
  }

  /** 更新上下架状态；下架时取消有效预约并通知读者。 */
  @Transactional
  public Map<String, Object> status(long id, String status) {
    writerLock.lock();
    if (status == null || !Set.of("DRAFT", "PUBLISHED", "UNPUBLISHED", "ARCHIVED").contains(status))
      throw ApiException.bad("Invalid publication status / 上下架状态无效");
    requireBook(id);
    catalog.updateStatus(id, status, clock.instant());
    if (!status.equals("PUBLISHED")) {
      // 先读取接收人，再取消预约；通知与状态修改随当前事务一起提交。
      for (var r : catalog.findActiveReservations(id))
        notices.notify(
            ((Number) r.get("readerId")).longValue(),
            "reservation-cancelled:" + r.get("id"),
            "Reservation cancelled / 预约已取消",
            "The book was unpublished. / 图书已下架。",
            "RESERVATION_CANCELLED");
      catalog.cancelActiveReservations(id);
    }
    identity.audit("BOOK_STATUS", Long.toString(id), status);
    return raw(id);
  }

  /** 验证图片内容与尺寸，统一转为 PNG 后更新封面引用。 */
  @Transactional
  public Map<String, Object> cover(long id, MultipartFile file) {
    writerLock.lock();
    requireBook(id);
    if (file.isEmpty() || file.getSize() > 5 * 1024 * 1024)
      throw ApiException.bad("Upload a PNG/JPEG up to 5 MB / 请上传不超过 5 MB 的 PNG/JPEG");
    BufferedImage image;
    try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(file.getBytes()))) {
      Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
      if (!readers.hasNext()) throw ApiException.bad("Unsupported image / 图片格式无效");
      ImageReader reader = readers.next();
      try {
        String format = reader.getFormatName().toLowerCase(Locale.ROOT);
        if (!Set.of("png", "jpeg", "jpg").contains(format))
          throw ApiException.bad("Only PNG/JPEG images are supported / 仅支持 PNG/JPEG 图片");
        // 先读取头部尺寸，再解码像素，限制超大图片造成的内存消耗。
        reader.setInput(input);
        int w = reader.getWidth(0), h = reader.getHeight(0);
        if (w < 1 || h < 1 || w > 4096 || h > 4096)
          throw ApiException.bad("Image dimensions exceed 4096 pixels / 图片尺寸不能超过 4096 像素");
        image = reader.read(0);
      } finally {
        reader.dispose();
      }
    } catch (IOException e) {
      throw ApiException.bad("Image could not be processed / 无法处理图片");
    }
    // 使用服务端生成的文件名并重编码，避免信任扩展名、路径或图片附带内容。
    String name = UUID.randomUUID() + ".png";
    try {
      Path directory = Path.of(settings.getMediaDirectory()).toAbsolutePath().normalize();
      Files.createDirectories(directory);
      if (!ImageIO.write(image, "png", directory.resolve(name).toFile()))
        throw new IOException("No image encoder");
    } catch (IOException e) {
      throw new ApiException(
          org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
          "MEDIA_STORAGE_UNAVAILABLE",
          "Cover storage is not writable / 封面存储目录暂不可写");
    }
    catalog.updateCover(id, "/api/v1/media/" + name);
    identity.audit("BOOK_COVER", Long.toString(id), "Uploaded sanitized PNG");
    return raw(id);
  }

  /** 校验 UTF-8 CSV；预览不落库，正式导入要求所有行均有效。 */
  @Transactional
  public Map<String, Object> importBooks(MultipartFile file, boolean dryRun) {
    writerLock.lock();
    if (file.isEmpty() || file.getSize() > 1024 * 1024)
      throw ApiException.bad("CSV must be 1 MB or smaller / CSV 最大 1 MB");
    try {
      String text =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
              .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
              .decode(java.nio.ByteBuffer.wrap(file.getBytes()))
              .toString()
              .replaceFirst("^\\uFEFF", "");
      var csv =
          CSVParser.parse(
              text,
              CSVFormat.DEFAULT
                  .builder()
                  .setHeader()
                  .setSkipHeaderRecord(true)
                  .setIgnoreEmptyLines(true)
                  .get());
      if (!csv.getHeaderMap().keySet().containsAll(Set.of("title", "author", "category")))
        throw ApiException.bad("CSV headers: title,author,category[,isbn,description] / 缺少必要表头");
      List<Map<String, Object>> results = new ArrayList<>();
      List<String[]> valid = new ArrayList<>();
      Set<String> seen = new HashSet<>();
      for (CSVRecord row : csv) {
        if (results.size() >= 200) throw ApiException.bad("Import at most 200 rows / 每次最多导入 200 行");
        List<String> errors = new ArrayList<>();
        String title = row.get("title"),
            author = row.get("author"),
            category = row.get("category"),
            isbn = row.isMapped("isbn") ? row.get("isbn") : null,
            description = row.isMapped("description") ? row.get("description") : "";
        if (isbn != null) isbn = isbn.strip();
        try {
          validate(title, author, isbn, description, category);
        } catch (ApiException e) {
          errors.add(e.getMessage());
        }
        if (isbn != null && !isbn.isBlank()) {
          if (!seen.add("isbn:" + isbn) || catalog.countByIsbn(isbn) > 0)
            errors.add("Duplicate ISBN / ISBN 重复");
        } else {
          String key =
              "book:"
                  + title.strip().toLowerCase(Locale.ROOT)
                  + ":"
                  + author.strip().toLowerCase(Locale.ROOT);
          if (!seen.add(key)
              || catalog.countByTitleAndAuthor(
                      title.strip().toLowerCase(Locale.ROOT),
                      author.strip().toLowerCase(Locale.ROOT))
                  > 0) errors.add("Duplicate title and author without ISBN / 无 ISBN 的同名同作者书目已存在");
        }
        results.add(
            Map.of("row", row.getRecordNumber() + 1, "valid", errors.isEmpty(), "errors", errors));
        if (errors.isEmpty()) valid.add(new String[] {title, author, isbn, description, category});
      }
      // 全部行验证通过后才批量写入，避免一半成功一半失败。
      int imported = 0;
      if (!dryRun && valid.size() == results.size()) {
        for (String[] row : valid) {
          save(null, row[0], row[1], row[2], row[3], row[4]);
          imported++;
        }
        identity.audit("BOOK_IMPORT", Integer.toString(imported), "CSV import");
      }
      return Map.of("rows", results, "imported", imported);
    } catch (IOException | IllegalArgumentException e) {
      throw ApiException.bad("Invalid CSV / CSV 格式无效");
    }
  }

  /** 确认目标书目存在，统一转换为 API 的 404 错误。 */
  private void requireBook(long id) {
    catalog.findById(id).orElseThrow(ApiException::missing);
  }

  /** 校验目录字段长度与必填项，供单条编辑和批量导入共用。 */
  private void validate(
      String title, String author, String isbn, String description, String category) {
    if (title == null
        || title.isBlank()
        || title.length() > 200
        || author == null
        || author.isBlank()
        || author.length() > 150
        || category == null
        || category.isBlank()
        || category.length() > 80
        || isbn != null && isbn.length() > 32
        || description != null && description.length() > 6000)
      throw ApiException.bad("Invalid book fields / 书籍字段不完整或过长");
  }
}
