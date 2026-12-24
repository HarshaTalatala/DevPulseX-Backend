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
@Table(name = "deployments", indexes = @Index(name = "ux_deployments_project_github_id",
        columnList = "project_id, githubDeploymentId", unique = true))
public class Deployment {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(optional = false, fetch = FetchType.LAZY)
    private Project project;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private DeploymentStatus status;

    @Column(nullable = false)
    private Instant timestamp;

    // The fields below are set only for deployments that arrived from GitHub.

    private Long githubDeploymentId;

    @Column(length = 64)
    private String sha;

    private String environment;

    /** Null for deployments entered by hand, which count as production. */
    private Boolean production;
}
