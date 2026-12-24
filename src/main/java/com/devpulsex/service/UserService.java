package com.devpulsex.service;

import java.util.List;

import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.devpulsex.dto.user.CreateUserRequest;
import com.devpulsex.dto.user.UpdateUserRequest;
import com.devpulsex.dto.user.UserDto;
import com.devpulsex.exception.ConflictException;
import com.devpulsex.exception.ResourceNotFoundException;
import com.devpulsex.model.Role;
import com.devpulsex.model.User;
import com.devpulsex.repository.CommitRepository;
import com.devpulsex.repository.IssueRepository;
import com.devpulsex.repository.TaskRepository;
import com.devpulsex.repository.TeamRepository;
import com.devpulsex.repository.UserRepository;

@Service
public class UserService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthorizationScopeService authorizationScopeService;
    private final TeamRepository teamRepository;
    private final TaskRepository taskRepository;
    private final CommitRepository commitRepository;
    private final IssueRepository issueRepository;

    public UserService(UserRepository userRepository, PasswordEncoder passwordEncoder,
            AuthorizationScopeService authorizationScopeService, TeamRepository teamRepository, TaskRepository taskRepository,
            CommitRepository commitRepository, IssueRepository issueRepository) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.authorizationScopeService = authorizationScopeService;
        this.teamRepository = teamRepository;
        this.taskRepository = taskRepository;
        this.commitRepository = commitRepository;
        this.issueRepository = issueRepository;
    }

    /** Admins and managers need everyone to build teams; developers get themselves and their teammates. */
    public List<UserDto> getAll() {
        User currentUser = authorizationScopeService.getCurrentUser();
        List<User> users = currentUser.getRole() == Role.DEVELOPER
                ? userRepository.findVisibleTo(currentUser.getId())
                : userRepository.findAll(Sort.by("id"));
        return users.stream().map(this::toDto).toList();
    }

    @SuppressWarnings("null")
    public UserDto getById(Long id) {
        authorizationScopeService.requireUserAccess(id);
        return userRepository.findById(id).map(this::toDto)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + id));
    }

    public UserDto findByEmail(String email) {
        return userRepository.findByEmail(email)
                .map(this::toDto)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with email: " + email));
    }

    @SuppressWarnings("null")
    public UserDto create(CreateUserRequest req) {
        if (userRepository.existsByEmail(req.getEmail())) {
            throw new IllegalArgumentException("Email already in use");
        }
        User user = User.builder()
                .name(req.getName())
                .email(req.getEmail())
                .password(passwordEncoder.encode(req.getPassword()))
                .role(req.getRole())
                .build();
        return toDto(userRepository.save(user));
    }

    @SuppressWarnings("null")
    public UserDto update(Long id, UpdateUserRequest req) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + id));
        if (!user.getEmail().equalsIgnoreCase(req.getEmail()) && userRepository.existsByEmail(req.getEmail())) {
            throw new IllegalArgumentException("Email already in use");
        }

        if (!authorizationScopeService.isAdmin(authorizationScopeService.getCurrentUser())) {
            if (user.getRole() == Role.ADMIN) {
                throw new AccessDeniedException("Only admins can edit an admin");
            }
            if (user.getRole() != req.getRole()) {
                throw new AccessDeniedException("Only admins can change roles");
            }
            // Google and GitHub sign-in match accounts by email, so whoever sets it can take the account over.
            if (!user.getEmail().equals(req.getEmail())) {
                throw new AccessDeniedException("Only admins can change email addresses");
            }
        }

        user.setName(req.getName());
        user.setEmail(req.getEmail());
        user.setRole(req.getRole());
        return toDto(userRepository.save(user));
    }

    @SuppressWarnings("null")
    @Transactional
    public void delete(Long id) {
        if (!userRepository.existsById(id)) {
            throw new ResourceNotFoundException("User not found: " + id);
        }
        if (authorizationScopeService.getCurrentUser().getId().equals(id)) {
            throw new IllegalArgumentException("You cannot delete your own account");
        }
        if (commitRepository.existsByUser_Id(id) || issueRepository.existsByUser_Id(id)) {
            throw new ConflictException("This user has recorded commits or issues and cannot be deleted");
        }
        teamRepository.removeFromAllTeams(id);
        taskRepository.unassignAll(id);
        userRepository.deleteById(id);
    }

    // Public method for auth controllers to build complete UserDto
    public UserDto toDto(User u) {
        return buildUserDto(u);
    }

    private UserDto buildUserDto(User u) {
        return UserDto.builder()
                .id(u.getId())
                .name(u.getName())
                .email(u.getEmail())
                .role(u.getRole())
                .githubId(u.getGithubId())
                .githubUsername(u.getGithubUsername())
                .githubAvatarUrl(u.getGithubAvatarUrl())
                .googleId(u.getGoogleId())
                .googleEmail(u.getGoogleEmail())
                .googleName(u.getGoogleName())
                .googlePictureUrl(u.getGooglePictureUrl())
                .trelloId(u.getTrelloId())
                .trelloUsername(u.getTrelloUsername())
                .build();
    }
}
