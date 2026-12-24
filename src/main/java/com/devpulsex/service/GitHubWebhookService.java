package com.devpulsex.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.devpulsex.dto.webhook.ConnectWebhookRequest;
import com.devpulsex.dto.webhook.ConnectWebhookResponse;
import com.devpulsex.exception.InvalidWebhookSignatureException;
import com.devpulsex.exception.ResourceNotFoundException;
import com.devpulsex.integration.oauth.OAuthTokenEncryptor;
import com.devpulsex.model.Commit;
import com.devpulsex.model.Deployment;
import com.devpulsex.model.DeploymentStatus;
import com.devpulsex.model.Project;
import com.devpulsex.model.User;
import com.devpulsex.model.WebhookDelivery;
import com.devpulsex.repository.CommitRepository;
import com.devpulsex.repository.DeploymentRepository;
import com.devpulsex.repository.ProjectRepository;
import com.devpulsex.repository.UserRepository;
import com.devpulsex.repository.WebhookDeliveryRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Connects projects to GitHub repositories and turns their webhooks into commits and deployments. */
@Service
public class GitHubWebhookService {

    private static final Logger log = LoggerFactory.getLogger(GitHubWebhookService.class);
    private static final List<String> EVENTS = List.of("push", "deployment_status");
    /** GitHub allows redelivery for 3 days. */
    private static final Duration DELIVERY_RETENTION = Duration.ofDays(7);

    private final ProjectRepository projectRepository;
    private final CommitRepository commitRepository;
    private final DeploymentRepository deploymentRepository;
    private final UserRepository userRepository;
    private final WebhookDeliveryRepository deliveryRepository;
    private final AuthorizationScopeService authorizationScopeService;
    private final OAuthTokenEncryptor encryptor;
    private final ObjectMapper objectMapper;
    private final SecureRandom secureRandom = new SecureRandom();

    public GitHubWebhookService(ProjectRepository projectRepository, CommitRepository commitRepository,
            DeploymentRepository deploymentRepository, UserRepository userRepository,
            WebhookDeliveryRepository deliveryRepository, AuthorizationScopeService authorizationScopeService,
            OAuthTokenEncryptor encryptor, ObjectMapper objectMapper) {
        this.projectRepository = projectRepository;
        this.commitRepository = commitRepository;
        this.deploymentRepository = deploymentRepository;
        this.userRepository = userRepository;
        this.deliveryRepository = deliveryRepository;
        this.authorizationScopeService = authorizationScopeService;
        this.encryptor = encryptor;
        this.objectMapper = objectMapper;
    }

    /** Connecting again replaces the secret. */
    @Transactional
    public ConnectWebhookResponse connect(Long projectId, ConnectWebhookRequest request) {
        Project project = findAccessible(projectId);
        byte[] random = new byte[32];
        secureRandom.nextBytes(random);
        String secret = HexFormat.of().formatHex(random);

        String environment = request.productionEnvironment();
        project.setGithubRepo(request.repo());
        project.setProductionEnvironment(environment == null || environment.isBlank() ? null : environment.trim());
        project.setWebhookSecret(encryptor.encrypt(secret));
        project.setLastWebhookAt(null);
        log.info("GitHub webhook connected for project {}", projectId);
        return new ConnectWebhookResponse(request.repo(), "/api/webhooks/github/" + projectId, secret, EVENTS);
    }

    /** Stops accepting deliveries. Commits and deployments already received stay. */
    @Transactional
    public void disconnect(Long projectId) {
        Project project = findAccessible(projectId);
        project.setGithubRepo(null);
        project.setProductionEnvironment(null);
        project.setWebhookSecret(null);
        project.setLastWebhookAt(null);
        log.info("GitHub webhook disconnected for project {}", projectId);
    }

    /**
     * Handles one delivery. The delivery id is stored in the same transaction as the data,
     * so a failed delivery can be retried and a repeated one changes nothing.
     */
    @Transactional
    public String receive(Long projectId, String event, String deliveryId, String signature, byte[] body) {
        // Check the signature before taking the lock, so that unsigned requests cannot hold up real ones.
        projectRepository.findById(projectId)
                .filter(p -> p.getWebhookSecret() != null && signatureMatches(p, signature, body))
                .orElseThrow(InvalidWebhookSignatureException::new);
        Project project = projectRepository.findByIdForUpdate(projectId).orElseThrow(InvalidWebhookSignatureException::new);

        if (event == null || deliveryId == null || deliveryId.isBlank() || deliveryId.length() > 100) {
            throw new IllegalArgumentException("Missing GitHub webhook headers");
        }
        JsonNode payload = parse(body);
        String repo = payload.path("repository").path("full_name").asText();
        if (!repo.equalsIgnoreCase(project.getGithubRepo())) {
            throw new IllegalArgumentException("This project is connected to a different repository");
        }
        if (deliveryRepository.existsByProjectIdAndDeliveryId(projectId, deliveryId)) {
            return "duplicate";
        }
        Instant now = Instant.now();
        deliveryRepository.deleteReceivedBefore(now.minus(DELIVERY_RETENTION));
        deliveryRepository.save(new WebhookDelivery(projectId, deliveryId, now));
        // Set last: the bulk delete above does not flush or clear this entity.
        project.setLastWebhookAt(now);

        String result = switch (event) {
            case "ping" -> "pong";
            case "push" -> recordPush(project, payload);
            case "deployment_status" -> recordDeployment(project, payload);
            default -> "ignored";
        };
        log.info("GitHub webhook {} for project {}: {}", event, projectId, result);
        return result;
    }

    private String recordPush(Project project, JsonNode payload) {
        String defaultBranch = payload.path("repository").path("default_branch").asText();
        if (!payload.path("ref").asText().equals("refs/heads/" + defaultBranch)) {
            return "ignored: not the default branch";
        }
        Map<String, JsonNode> bySha = new LinkedHashMap<>();
        for (JsonNode commit : payload.path("commits")) {
            String sha = commit.path("id").asText();
            if (!sha.isBlank() && sha.length() <= 64) bySha.putIfAbsent(sha, commit);
        }
        if (bySha.isEmpty()) return "no commits";

        // A force push or a new delivery id can bring commits that are already stored.
        Set<String> known = commitRepository.findKnownShas(project.getId(), bySha.keySet());
        Map<String, User> members = teamMembersByUsername(project, bySha.values());
        List<Commit> added = new ArrayList<>();
        bySha.forEach((sha, node) -> {
            if (known.contains(sha)) return;
            JsonNode author = node.path("author");
            String message = node.path("message").asText();
            added.add(Commit.builder()
                    .project(project)
                    .user(members.get(username(node)))
                    .authorName(truncate(author.path("name").asText("Unknown"), 255))
                    .message(message.isBlank() ? "(no message)" : truncate(message, 1000))
                    .timestamp(parseTime(node.path("timestamp").asText()))
                    .sha(sha)
                    .build());
        });
        commitRepository.saveAll(added);
        return added.size() + " commits";
    }

    private Map<String, User> teamMembersByUsername(Project project, Collection<JsonNode> commits) {
        Set<String> usernames = commits.stream().map(GitHubWebhookService::username)
                .filter(name -> !name.isEmpty()).collect(Collectors.toSet());
        if (usernames.isEmpty()) return Map.of();
        return userRepository.findTeamMembersByGithubUsername(project.getTeam().getId(), usernames).stream()
                .collect(Collectors.toMap(u -> u.getGithubUsername().toLowerCase(), u -> u, (a, b) -> a));
    }

    private String recordDeployment(Project project, JsonNode payload) {
        JsonNode source = payload.path("deployment");
        JsonNode statusNode = payload.path("deployment_status");
        DeploymentStatus status = switch (statusNode.path("state").asText()) {
            case "queued", "pending" -> DeploymentStatus.PENDING;
            case "in_progress" -> DeploymentStatus.IN_PROGRESS;
            case "success" -> DeploymentStatus.SUCCESS;
            case "failure", "error" -> DeploymentStatus.FAILED;
            default -> null; // "inactive" only means that a newer deployment took over
        };
        long githubId = source.path("id").asLong();
        if (status == null || githubId == 0) return "ignored";

        Instant changedAt = parseTime(statusNode.path("created_at").asText());
        Deployment deployment = deploymentRepository.findByProject_IdAndGithubDeploymentId(project.getId(), githubId)
                .orElse(null);
        if (deployment != null && isStale(deployment, status, changedAt)) return "ignored: out of order";
        if (deployment == null) {
            deployment = new Deployment();
            deployment.setProject(project);
            deployment.setGithubDeploymentId(githubId);
        }
        String environment = truncate(source.path("environment").asText(""), 255);
        deployment.setSha(truncate(source.path("sha").asText(null), 64));
        deployment.setEnvironment(environment);
        deployment.setProduction(isProduction(project, source, environment));
        deployment.setStatus(status);
        deployment.setTimestamp(changedAt);
        deploymentRepository.save(deployment);
        return "deployment " + status.label();
    }

    /** GitHub does not guarantee order, and its timestamps only have whole seconds. */
    private static boolean isStale(Deployment current, DeploymentStatus next, Instant changedAt) {
        int order = changedAt.compareTo(current.getTimestamp());
        return order < 0 || (order == 0 && current.getStatus().isFinished() && !next.isFinished());
    }

    private static boolean isProduction(Project project, JsonNode deployment, String environment) {
        if (project.getProductionEnvironment() != null) {
            return project.getProductionEnvironment().equalsIgnoreCase(environment);
        }
        return deployment.path("production_environment").asBoolean(false) || environment.toLowerCase().startsWith("prod");
    }

    private boolean signatureMatches(Project project, String signature, byte[] body) {
        if (signature == null) return false;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(encryptor.decrypt(project.getWebhookSecret()).getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
            // Constant time, so response times do not reveal how much of a guess was right.
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), signature.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable", e);
        }
    }

    private JsonNode parse(byte[] body) {
        try {
            JsonNode payload = objectMapper.readTree(body);
            if (payload != null && payload.isObject()) return payload;
        } catch (IOException e) {
            log.debug("Webhook body is not JSON", e);
        }
        throw new IllegalArgumentException("Set the webhook's content type to application/json");
    }

    private Project findAccessible(Long projectId) {
        Project project = projectRepository.findById(projectId)
                .orElseThrow(() -> new ResourceNotFoundException("Project not found: " + projectId));
        authorizationScopeService.requireProjectAccess(project);
        return project;
    }

    private static String username(JsonNode commit) {
        return commit.path("author").path("username").asText("").toLowerCase();
    }

    private static Instant parseTime(String value) {
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException e) {
            return Instant.now();
        }
    }

    private static String truncate(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max);
    }
}
