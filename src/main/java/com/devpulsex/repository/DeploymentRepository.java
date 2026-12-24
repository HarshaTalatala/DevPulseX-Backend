package com.devpulsex.repository;

import com.devpulsex.model.Deployment;
import com.devpulsex.model.DeploymentStatus;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface DeploymentRepository extends JpaRepository<Deployment, Long> {
    List<Deployment> findByProject_IdInOrderByTimestampDescIdDesc(Collection<Long> projectIds, Limit limit);

    record DeploymentCount(Long projectId, DeploymentStatus status, Long total) {}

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
