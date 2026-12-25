package com.devpulsex.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.devpulsex.dto.dashboard.DeliveryMetricsDto;
import com.devpulsex.exception.ResourceNotFoundException;
import com.devpulsex.model.DeploymentStatus;
import com.devpulsex.repository.CommitRepository;
import com.devpulsex.repository.CommitRepository.PushedCommit;
import com.devpulsex.repository.DeploymentRepository;
import com.devpulsex.repository.DeploymentRepository.FinishedDeployment;
import com.devpulsex.repository.ProjectRepository;

/**
 * DORA metrics for production deployments that finished in the last N days.
 *
 * <ul>
 *   <li>Deployment frequency: successful deployments per week.</li>
 *   <li>Lead time: median time from commit to the first successful deployment that contains it.
 *       Pushed commits are stored in branch order, so a deployment ships every commit after the
 *       previously deployed one, up to its own.</li>
 *   <li>Change failure rate: failed deployments divided by finished ones. Incidents caused by a
 *       deployment that itself succeeded are not known here.</li>
 *   <li>Recovery time: median time from the first failure to the next successful deployment.</li>
 * </ul>
 */
@Service
public class DeliveryMetricsService {

    private final DeploymentRepository deploymentRepository;
    private final CommitRepository commitRepository;
    private final ProjectRepository projectRepository;
    private final AuthorizationScopeService authorizationScopeService;

    public DeliveryMetricsService(DeploymentRepository deploymentRepository, CommitRepository commitRepository,
            ProjectRepository projectRepository, AuthorizationScopeService authorizationScopeService) {
        this.deploymentRepository = deploymentRepository;
        this.commitRepository = commitRepository;
        this.projectRepository = projectRepository;
        this.authorizationScopeService = authorizationScopeService;
    }

    /** Metrics for one project, or for all visible projects together when projectId is null. */
    @Transactional(readOnly = true)
    public DeliveryMetricsDto getMetrics(Long projectId, int days) {
        if (days < 1 || days > 365) {
            throw new IllegalArgumentException("days must be between 1 and 365");
        }
        List<Long> projectIds;
        if (projectId == null) {
            projectIds = authorizationScopeService.visibleProjectIds();
        } else {
            authorizationScopeService.requireProjectAccess(projectRepository.findById(projectId)
                    .orElseThrow(() -> new ResourceNotFoundException("Project not found: " + projectId)));
            projectIds = List.of(projectId);
        }

        Tally tally = new Tally();
        if (!projectIds.isEmpty()) {
            Instant since = Instant.now().minus(Duration.ofDays(days));
            Map<Long, List<PushedCommit>> commits = commitRepository.findPushed(projectIds).stream()
                    .collect(Collectors.groupingBy(PushedCommit::projectId));
            deploymentRepository.findFinishedInProduction(projectIds).stream()
                    .collect(Collectors.groupingBy(FinishedDeployment::projectId))
                    .forEach((id, deployments) -> tally.add(deployments, commits.getOrDefault(id, List.of()), since));
        }

        int finished = tally.succeeded + tally.failed;
        return new DeliveryMetricsDto(
                days,
                tally.succeeded,
                tally.failed,
                round(tally.succeeded * 7.0 / days),
                medianHours(tally.leadTimes),
                finished == 0 ? null : round(tally.failed * 100.0 / finished),
                medianHours(tally.recoveries));
    }

    private static final class Tally {
        private int succeeded;
        private int failed;
        private final List<Duration> leadTimes = new ArrayList<>();
        private final List<Duration> recoveries = new ArrayList<>();

        /** Walks one project's whole history, because what a deployment ships depends on earlier ones. */
        private void add(List<FinishedDeployment> deployments, List<PushedCommit> commits, Instant since) {
            Map<String, Integer> positions = new HashMap<>();
            for (int i = 0; i < commits.size(); i++) positions.put(commits.get(i).sha(), i);

            int shipped = 0; // commits before this position are already in production
            Instant brokenSince = null;
            for (FinishedDeployment deployment : deployments) {
                boolean counted = !deployment.timestamp().isBefore(since);
                if (deployment.status() == DeploymentStatus.FAILED) {
                    if (counted) failed++;
                    if (brokenSince == null) brokenSince = deployment.timestamp();
                    continue;
                }
                if (counted) succeeded++;
                if (brokenSince != null) {
                    if (counted) recoveries.add(Duration.between(brokenSince, deployment.timestamp()));
                    brokenSince = null;
                }
                // Unknown for a deployment of another branch, or from before the repository was connected.
                Integer position = positions.get(deployment.sha());
                if (position == null) continue;
                for (; shipped <= position; shipped++) {
                    Duration lead = Duration.between(commits.get(shipped).timestamp(), deployment.timestamp());
                    if (counted) leadTimes.add(lead.isNegative() ? Duration.ZERO : lead);
                }
            }
        }
    }

    private static Double medianHours(List<Duration> values) {
        if (values.isEmpty()) return null;
        List<Duration> sorted = values.stream().sorted().toList();
        int middle = sorted.size() / 2;
        Duration median = sorted.size() % 2 == 1
                ? sorted.get(middle)
                : sorted.get(middle - 1).plus(sorted.get(middle)).dividedBy(2);
        return round(median.toSeconds() / 3600.0);
    }

    private static double round(double value) {
        return Math.round(value * 100) / 100.0;
    }
}
