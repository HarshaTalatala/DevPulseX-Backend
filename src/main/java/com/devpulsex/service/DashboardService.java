package com.devpulsex.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.devpulsex.dto.dashboard.DashboardDto;
import com.devpulsex.dto.dashboard.ProjectMetricsDto;
import com.devpulsex.dto.dashboard.UserMetricsDto;
import com.devpulsex.exception.ResourceNotFoundException;
import com.devpulsex.model.DeploymentStatus;
import com.devpulsex.model.IssueStatus;
import com.devpulsex.model.Project;
import com.devpulsex.model.TaskStatus;
import com.devpulsex.model.User;
import com.devpulsex.repository.CommitRepository;
import com.devpulsex.repository.CommitRepository.CommitCount;
import com.devpulsex.repository.CommitRepository.CommitTime;
import com.devpulsex.repository.DeploymentRepository;
import com.devpulsex.repository.DeploymentRepository.DeploymentCount;
import com.devpulsex.repository.DeploymentRepository.LatestDeployment;
import com.devpulsex.repository.IssueRepository;
import com.devpulsex.repository.IssueRepository.IssueCount;
import com.devpulsex.repository.ProjectRepository;
import com.devpulsex.repository.ProjectRepository.ProjectRef;
import com.devpulsex.repository.TaskRepository;
import com.devpulsex.repository.TaskRepository.TaskCount;
import com.devpulsex.repository.TeamRepository;
import com.devpulsex.repository.UserRepository;
import com.devpulsex.repository.UserRepository.UserRef;

@Service
public class DashboardService {

    private static final int COMMIT_HISTORY_DAYS = 30;

    private final ProjectRepository projectRepository;
    private final UserRepository userRepository;
    private final TaskRepository taskRepository;
    private final CommitRepository commitRepository;
    private final IssueRepository issueRepository;
    private final DeploymentRepository deploymentRepository;
    private final TeamRepository teamRepository;
    private final TrelloService trelloService;
    private final AuthorizationScopeService authorizationScopeService;

    public DashboardService(ProjectRepository projectRepository,
                             UserRepository userRepository,
                             TaskRepository taskRepository,
                             CommitRepository commitRepository,
                             IssueRepository issueRepository,
                             DeploymentRepository deploymentRepository,
                             TeamRepository teamRepository,
                             TrelloService trelloService,
                             AuthorizationScopeService authorizationScopeService) {
        this.projectRepository = projectRepository;
        this.userRepository = userRepository;
        this.taskRepository = taskRepository;
        this.commitRepository = commitRepository;
        this.issueRepository = issueRepository;
        this.deploymentRepository = deploymentRepository;
        this.teamRepository = teamRepository;
        this.trelloService = trelloService;
        this.authorizationScopeService = authorizationScopeService;
    }

    /**
     * Counts for every visible project, loaded with one grouped query per table so
     * the number of queries does not depend on how many projects or users exist.
     */
    private record Aggregates(
            List<TaskCount> tasks,
            List<IssueCount> issues,
            List<CommitCount> commits,
            List<CommitTime> commitTimes,
            List<DeploymentCount> deployments,
            List<LatestDeployment> latestDeployments,
            LocalDate from,
            LocalDate to) {}

    /** Metrics for the projects the current user can access. */
    @Transactional(readOnly = true)
    public List<ProjectMetricsDto> getProjectMetrics() {
        List<ProjectRef> projects = visibleProjects(authorizationScopeService.getCurrentUser());
        return buildProjectMetrics(projects, loadAggregates(projects));
    }

    /** Metrics for the current user and teammates, counting only work in visible projects. */
    @Transactional(readOnly = true)
    public List<UserMetricsDto> getUserMetrics() {
        User currentUser = authorizationScopeService.getCurrentUser();
        return buildUserMetrics(visibleUsers(currentUser), loadAggregates(visibleProjects(currentUser)));
    }

    private List<ProjectRef> visibleProjects(User user) {
        return authorizationScopeService.isAdmin(user)
                ? projectRepository.findAllRefs()
                : projectRepository.findRefsVisibleTo(user.getId());
    }

    private List<UserRef> visibleUsers(User user) {
        return authorizationScopeService.isAdmin(user)
                ? userRepository.findAllRefs()
                : userRepository.findRefsVisibleTo(user.getId());
    }

    private Aggregates loadAggregates(List<ProjectRef> projects) {
        LocalDate today = LocalDate.now();
        LocalDate from = today.minusDays(COMMIT_HISTORY_DAYS - 1);
        if (projects.isEmpty()) {
            return new Aggregates(List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), from, today);
        }
        List<Long> ids = projects.stream().map(ProjectRef::id).toList();
        return new Aggregates(
                taskRepository.countGrouped(ids),
                issueRepository.countGrouped(ids),
                commitRepository.countGrouped(ids),
                commitRepository.findTimes(ids, from.atStartOfDay(ZoneId.systemDefault()).toInstant(), Instant.now()),
                deploymentRepository.countGrouped(ids),
                deploymentRepository.findLatest(ids),
                from,
                today);
    }

    private List<ProjectMetricsDto> buildProjectMetrics(List<ProjectRef> projects, Aggregates data) {
        Map<Long, ProjectMetricsDto> byId = new LinkedHashMap<>();
        for (ProjectRef project : projects) {
            Map<LocalDate, Long> commitsOverTime = new LinkedHashMap<>();
            data.from().datesUntil(data.to().plusDays(1)).forEach(day -> commitsOverTime.put(day, 0L));
            byId.put(project.id(), ProjectMetricsDto.builder()
                    .projectId(project.id())
                    .projectName(project.name())
                    .tasksByStatus(zeroCounts(TaskStatus.values()))
                    .commitsOverTime(commitsOverTime)
                    .commitsPerUser(new HashMap<>())
                    .issuesByStatus(zeroCounts(IssueStatus.values()))
                    .issuesAssignedPerUser(new HashMap<>())
                    .deploymentsByStatus(zeroCounts(DeploymentStatus.values()))
                    .build());
        }
        for (TaskCount row : data.tasks()) {
            ProjectMetricsDto metrics = byId.get(row.projectId());
            metrics.setTotalTasks(metrics.getTotalTasks() + row.total());
            metrics.getTasksByStatus().merge(row.status().name(), row.total(), Long::sum);
        }
        for (IssueCount row : data.issues()) {
            ProjectMetricsDto metrics = byId.get(row.projectId());
            metrics.setTotalIssues(metrics.getTotalIssues() + row.total());
            metrics.getIssuesByStatus().merge(row.status().name(), row.total(), Long::sum);
            metrics.getIssuesAssignedPerUser().merge(row.userId(), row.total(), Long::sum);
        }
        for (CommitCount row : data.commits()) {
            ProjectMetricsDto metrics = byId.get(row.projectId());
            metrics.setTotalCommits(metrics.getTotalCommits() + row.total());
            if (row.userId() != null) metrics.getCommitsPerUser().merge(row.userId(), row.total(), Long::sum);
        }
        for (CommitTime row : data.commitTimes()) {
            LocalDate day = row.timestamp().atZone(ZoneId.systemDefault()).toLocalDate();
            byId.get(row.projectId()).getCommitsOverTime().merge(day, 1L, Long::sum);
        }
        for (DeploymentCount row : data.deployments()) {
            ProjectMetricsDto metrics = byId.get(row.projectId());
            metrics.setTotalDeployments(metrics.getTotalDeployments() + row.total());
            metrics.getDeploymentsByStatus().merge(row.status().name(), row.total(), Long::sum);
        }
        for (LatestDeployment row : data.latestDeployments()) {
            ProjectMetricsDto metrics = byId.get(row.projectId());
            metrics.setLastDeploymentStatus(row.status().name());
            metrics.setLastDeploymentTimestamp(row.timestamp().toString());
        }
        return new ArrayList<>(byId.values());
    }

    private List<UserMetricsDto> buildUserMetrics(List<UserRef> users, Aggregates data) {
        Map<Long, UserMetricsDto> byId = new LinkedHashMap<>();
        for (UserRef user : users) {
            byId.put(user.id(), UserMetricsDto.builder()
                    .userId(user.id())
                    .userName(user.name())
                    .userEmail(user.email())
                    .tasksByStatus(zeroCounts(TaskStatus.values()))
                    .issuesByStatus(zeroCounts(IssueStatus.values()))
                    .build());
        }
        // Rows can belong to nobody (unassigned) or to someone who has since left the team.
        for (TaskCount row : data.tasks()) {
            UserMetricsDto metrics = byId.get(row.userId());
            if (metrics == null) continue;
            metrics.setTotalTasks(metrics.getTotalTasks() + row.total());
            metrics.getTasksByStatus().merge(row.status().name(), row.total(), Long::sum);
        }
        for (IssueCount row : data.issues()) {
            UserMetricsDto metrics = byId.get(row.userId());
            if (metrics == null) continue;
            metrics.setTotalIssuesAssigned(metrics.getTotalIssuesAssigned() + row.total());
            metrics.getIssuesByStatus().merge(row.status().name(), row.total(), Long::sum);
        }
        for (CommitCount row : data.commits()) {
            UserMetricsDto metrics = byId.get(row.userId());
            if (metrics == null) continue;
            metrics.setTotalCommits(metrics.getTotalCommits() + row.total());
        }
        return new ArrayList<>(byId.values());
    }

    private static Map<String, Long> zeroCounts(Enum<?>[] statuses) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Enum<?> status : statuses) counts.put(status.name(), 0L);
        return counts;
    }

    @Transactional(readOnly = true)
    public DashboardDto getDashboardSummary() {
        User currentUser = authorizationScopeService.getCurrentUser();
        List<ProjectRef> projects = visibleProjects(currentUser);
        Aggregates data = loadAggregates(projects);
        List<ProjectMetricsDto> projectMetrics = buildProjectMetrics(projects, data);
        List<UserMetricsDto> userMetrics = buildUserMetrics(visibleUsers(currentUser), data);
        long totalTeams = authorizationScopeService.isAdmin(currentUser)
                ? teamRepository.count()
                : teamRepository.countByMembers_Id(currentUser.getId());

        long totalTasks = 0;
        long totalCommits = 0;
        long totalIssues = 0;
        long totalDeployments = 0;
        Map<String, Long> tasksByStatus = zeroCounts(TaskStatus.values());
        Map<String, Long> issuesByStatus = zeroCounts(IssueStatus.values());
        Map<String, Long> deploymentsByStatus = zeroCounts(DeploymentStatus.values());

        for (ProjectMetricsDto pm : projectMetrics) {
            totalTasks += pm.getTotalTasks();
            totalCommits += pm.getTotalCommits();
            totalIssues += pm.getTotalIssues();
            totalDeployments += pm.getTotalDeployments();
            pm.getTasksByStatus().forEach((k, v) -> tasksByStatus.merge(k, v, Long::sum));
            pm.getIssuesByStatus().forEach((k, v) -> issuesByStatus.merge(k, v, Long::sum));
            pm.getDeploymentsByStatus().forEach((k, v) -> deploymentsByStatus.merge(k, v, Long::sum));
        }

        return DashboardDto.builder()
                .totalProjects(projectMetrics.size())
                .totalUsers(userMetrics.size())
                .totalTeams(totalTeams)
                .totalTasks(totalTasks)
                .tasksByStatus(tasksByStatus)
                .totalCommits(totalCommits)
                .totalIssues(totalIssues)
                .issuesByStatus(issuesByStatus)
                .totalDeployments(totalDeployments)
                .deploymentsByStatus(deploymentsByStatus)
                .projects(projectMetrics)
                .users(userMetrics)
                .build();
    }

    // Trello aggregation for a board id. Returns { lists: [ { listId, listName, cards: [...] } ] }
    public Map<String, Object> getTrelloDashboardForBoard(String boardId, org.springframework.security.core.Authentication authentication) {
        if (boardId == null || boardId.isBlank()) {
            throw new IllegalArgumentException("boardId must not be blank");
        }
        return trelloService.buildBoardAggregate(boardId, authentication);
    }

    // Convenience by project id (pull boardId from project)
    @SuppressWarnings("null")
    public Map<String, Object> getTrelloDashboardForProject(Long projectId, org.springframework.security.core.Authentication authentication) {
        Project project = projectRepository.findById(projectId)
                .orElseThrow(() -> new ResourceNotFoundException("Project not found: " + projectId));
        authorizationScopeService.requireProjectAccess(project);
        String boardId = project.getTrelloBoardId();
        if (boardId == null || boardId.isBlank()) {
            throw new IllegalArgumentException("Project does not have a trelloBoardId configured");
        }
        return trelloService.buildBoardAggregate(boardId, authentication);
    }
}
