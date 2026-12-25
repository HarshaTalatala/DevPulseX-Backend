package com.devpulsex.service;

import com.devpulsex.dto.deployment.DeploymentDto;
import com.devpulsex.exception.ResourceNotFoundException;
import com.devpulsex.model.Deployment;
import com.devpulsex.model.DeploymentStatus;
import com.devpulsex.model.Project;
import com.devpulsex.repository.DeploymentRepository;
import com.devpulsex.repository.ProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

@Service
public class DeploymentService {
    private static final Logger log = LoggerFactory.getLogger(DeploymentService.class);

    private static final int MAX_LISTED = 500;

    private final DeploymentRepository deploymentRepository;
    private final ProjectRepository projectRepository;
    private final AuthorizationScopeService authorizationScopeService;

    public DeploymentService(DeploymentRepository deploymentRepository, ProjectRepository projectRepository,
            AuthorizationScopeService authorizationScopeService) {
        this.deploymentRepository = deploymentRepository;
        this.projectRepository = projectRepository;
        this.authorizationScopeService = authorizationScopeService;
    }

    /** The newest deployments in visible projects. */
    public List<DeploymentDto> getAll() {
        return deploymentRepository.findByProject_IdInOrderByTimestampDescIdDesc(
                authorizationScopeService.visibleProjectIds(), Limit.of(MAX_LISTED)).stream()
                .map(this::toDto)
                .toList();
    }

    @SuppressWarnings("null")
    public DeploymentDto getById(Long id) {
        Deployment deployment = deploymentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Deployment not found: " + id));
        authorizationScopeService.requireProjectAccess(deployment.getProject());
        return toDto(deployment);
    }

    public DeploymentDto create(DeploymentDto dto) {
        Deployment d = new Deployment();
        apply(dto, d);
        if (d.getTimestamp() == null) d.setTimestamp(Instant.now());
        return toDto(deploymentRepository.save(d));
    }

    @SuppressWarnings("null")
    public DeploymentDto update(Long id, DeploymentDto dto) {
        Deployment d = deploymentRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Deployment not found: " + id));
        authorizationScopeService.requireProjectAccess(d.getProject());
        apply(dto, d);
        return toDto(deploymentRepository.save(d));
    }

    @SuppressWarnings("null")
    public void delete(Long id) {
        Deployment deployment = deploymentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Deployment not found: " + id));
        authorizationScopeService.requireProjectAccess(deployment.getProject());
        deploymentRepository.delete(deployment);
    }

    // New: enforce deployment status transitions with logging
    @SuppressWarnings("null")
    public DeploymentDto transitionStatus(Long id, DeploymentStatus newStatus) {
        Deployment d = deploymentRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Deployment not found: " + id));
        authorizationScopeService.requireProjectAccess(d.getProject());
        DeploymentStatus current = d.getStatus();
        if (current == newStatus) {
            log.debug("Deployment {} already in status {}", id, newStatus);
            return toDto(d);
        }
        boolean allowed = false;
        // Allowed transitions: PENDING -> IN_PROGRESS, IN_PROGRESS -> SUCCESS/FAILED
        if (current == DeploymentStatus.PENDING && newStatus == DeploymentStatus.IN_PROGRESS) allowed = true;
        if (current == DeploymentStatus.IN_PROGRESS && (newStatus == DeploymentStatus.SUCCESS || newStatus == DeploymentStatus.FAILED)) allowed = true;
        // Allow rollback from PENDING to FAILED in exceptional flows
        if (current == DeploymentStatus.PENDING && newStatus == DeploymentStatus.FAILED) allowed = true;
        if (!allowed) {
            throw new IllegalArgumentException("Invalid deployment status transition: " + current + " -> " + newStatus);
        }
        d.setStatus(newStatus);
        d.setTimestamp(Instant.now());
        Deployment saved = deploymentRepository.save(d);
        log.info("Deployment {} transitioned from {} to {}", id, current, newStatus);
        return toDto(saved);
    }

    @SuppressWarnings("null")
    private void apply(DeploymentDto dto, Deployment d) {
        Project project = projectRepository.findById(dto.getProjectId()).orElseThrow(() -> new ResourceNotFoundException("Project not found: " + dto.getProjectId()));
        authorizationScopeService.requireProjectAccess(project);
        d.setProject(project);
        d.setStatus(dto.getStatus());
        d.setTimestamp(dto.getTimestamp() == null ? Instant.now() : dto.getTimestamp());
    }

    private DeploymentDto toDto(Deployment d) {
        return DeploymentDto.builder()
                .id(d.getId())
                .projectId(d.getProject() == null ? null : d.getProject().getId())
                .status(d.getStatus())
                .timestamp(d.getTimestamp())
                .sha(d.getSha())
                .environment(d.getEnvironment())
                .build();
    }
}
