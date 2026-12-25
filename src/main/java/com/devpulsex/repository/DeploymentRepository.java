package com.devpulsex.repository;

import com.devpulsex.model.Deployment;
import com.devpulsex.model.DeploymentStatus;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface DeploymentRepository extends JpaRepository<Deployment, Long> {
    List<Deployment> findByProject_IdInOrderByTimestampDescIdDesc(Collection<Long> projectIds, Limit limit);

    record DeploymentCount(Long projectId, DeploymentStatus status, Long total) {}

    record FinishedDeployment(Long projectId, String sha, DeploymentStatus status, Instant timestamp) {}

    /** Production deployments that ended, oldest first. Hand-entered ones have no environment and count as production. */
    @Query("select new com.devpulsex.repository.DeploymentRepository$FinishedDeployment(d.project.id, d.sha, d.status, d.timestamp) "
            + "from Deployment d where d.project.id in :projectIds and (d.production is null or d.production = true) "
            + "and d.status in (com.devpulsex.model.DeploymentStatus.SUCCESS, com.devpulsex.model.DeploymentStatus.FAILED) "
            + "order by d.timestamp, d.id")
    List<FinishedDeployment> findFinishedInProduction(Collection<Long> projectIds);

    Optional<Deployment> findByProject_IdAndGithubDeploymentId(Long projectId, Long githubDeploymentId);

    record LatestDeployment(Long projectId, DeploymentStatus status, Instant timestamp) {}

    @Query("select new com.devpulsex.repository.DeploymentRepository$DeploymentCount(d.project.id, d.status, count(d)) "
            + "from Deployment d where d.project.id in :projectIds group by d.project.id, d.status")
    List<DeploymentCount> countGrouped(Collection<Long> projectIds);

    /** Deployments sharing the latest timestamp are all returned, newest id last. */
    @Query("select new com.devpulsex.repository.DeploymentRepository$LatestDeployment(d.project.id, d.status, d.timestamp) "
            + "from Deployment d where d.project.id in :projectIds and d.timestamp = "
            + "(select max(d2.timestamp) from Deployment d2 where d2.project.id = d.project.id) order by d.id")
    List<LatestDeployment> findLatest(Collection<Long> projectIds);
}
