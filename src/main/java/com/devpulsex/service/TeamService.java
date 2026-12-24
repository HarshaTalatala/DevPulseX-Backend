package com.devpulsex.service;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.devpulsex.dto.team.TeamDto;
import com.devpulsex.exception.ConflictException;
import com.devpulsex.exception.ResourceNotFoundException;
import com.devpulsex.model.Team;
import com.devpulsex.model.User;
import com.devpulsex.repository.ProjectRepository;
import com.devpulsex.repository.TeamRepository;
import com.devpulsex.repository.UserRepository;

@Service
public class TeamService {
    private final TeamRepository teamRepository;
    private final UserRepository userRepository;
    private final ProjectRepository projectRepository;
    private final AuthorizationScopeService authorizationScopeService;

    public TeamService(TeamRepository teamRepository, UserRepository userRepository, ProjectRepository projectRepository,
            AuthorizationScopeService authorizationScopeService) {
        this.teamRepository = teamRepository;
        this.userRepository = userRepository;
        this.projectRepository = projectRepository;
        this.authorizationScopeService = authorizationScopeService;
    }

    /** Admins see every team; everyone else sees the teams they belong to. */
    public List<TeamDto> getAll() {
        User user = authorizationScopeService.getCurrentUser();
        List<Team> teams = authorizationScopeService.isAdmin(user)
                ? teamRepository.findAll()
                : teamRepository.findVisibleTo(user.getId());
        return teams.stream().map(this::toDto).toList();
    }

    @SuppressWarnings("null")
    public TeamDto getById(Long id) {
        return toDto(findAccessible(id));
    }

    public TeamDto create(TeamDto dto) {
        requireFreeName(dto.getName());
        Team team = new Team();
        team.setName(dto.getName());
        team.setMembers(resolveMembers(dto.getMemberIds()));
        // Without this a manager could not open the team they just created.
        User creator = authorizationScopeService.getCurrentUser();
        if (!authorizationScopeService.isAdmin(creator)
                && team.getMembers().stream().noneMatch(m -> m.getId().equals(creator.getId()))) {
            team.getMembers().add(creator);
        }
        return toDto(teamRepository.save(team));
    }

    @SuppressWarnings("null")
    public TeamDto update(Long id, TeamDto dto) {
        Team team = findAccessible(id);
        if (!team.getName().equals(dto.getName())) {
            requireFreeName(dto.getName());
        }
        team.setName(dto.getName());
        team.setMembers(resolveMembers(dto.getMemberIds()));
        return toDto(teamRepository.save(team));
    }

    @SuppressWarnings("null")
    public void delete(Long id) {
        if (!teamRepository.existsById(id)) {
            throw new ResourceNotFoundException("Team not found: " + id);
        }
        if (projectRepository.existsByTeam_Id(id)) {
            throw new ConflictException("Move or delete this team's projects before deleting it");
        }
        teamRepository.deleteById(id);
    }

    private Team findAccessible(Long id) {
        Team team = teamRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Team not found: " + id));
        authorizationScopeService.requireTeamAccess(team);
        return team;
    }

    private void requireFreeName(String name) {
        if (teamRepository.existsByName(name)) {
            throw new ConflictException("A team with this name already exists");
        }
    }

    private Set<User> resolveMembers(Set<Long> memberIds) {
        if (memberIds == null || memberIds.isEmpty()) return new HashSet<>();
        List<User> users = userRepository.findAllById(memberIds);
        if (users.size() != memberIds.size()) {
            throw new IllegalArgumentException("One or more team members do not exist");
        }
        return new HashSet<>(users);
    }

    private TeamDto toDto(Team t) {
        Set<Long> memberIds = t.getMembers() == null ? Set.of() : t.getMembers().stream().map(User::getId).collect(java.util.stream.Collectors.toSet());
        return TeamDto.builder()
                .id(t.getId())
                .name(t.getName())
                .memberIds(memberIds)
                .build();
    }
}
