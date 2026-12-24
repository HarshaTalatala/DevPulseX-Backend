package com.devpulsex.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Entity
@Table(name = "commits", indexes = @Index(name = "ux_commits_project_sha", columnList = "project_id, sha", unique = true))
public class Commit {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(optional = false, fetch = FetchType.LAZY)
    private Project project;

    /** Null when a commit from GitHub has an author who is not on the project's team. */
    @ManyToOne(fetch = FetchType.LAZY)
    private User user;

    @Column(nullable = false, length = 1000)
    private String message;

    @Column(nullable = false)
    private Instant timestamp;

    /** Set only for commits that arrived from GitHub. */
    @Column(length = 64)
    private String sha;

    private String authorName;
}
