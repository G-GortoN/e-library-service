package dev.elibrary.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "book")
public class Book {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(nullable = false, length = 200)
  private String title;

  @Column(nullable = false, length = 150)
  private String author;

  @Column(length = 32)
  private String isbn;

  @Column(nullable = false, length = 6000)
  private String description;

  @Column(nullable = false, length = 80)
  private String category;

  @Column(name = "cover_url", length = 300)
  private String coverUrl;

  @Column(nullable = false, length = 20)
  private String status;

  @Column(name = "published_at")
  private Instant publishedAt;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  protected Book() {}

  public String getStatus() {
    return status;
  }
}
