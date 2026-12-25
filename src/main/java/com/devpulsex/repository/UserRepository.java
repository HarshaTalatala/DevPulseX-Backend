package com.devpulsex.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.devpulsex.model.User;

public interface UserRepository extends JpaRepository<User, Long> {
    record UserRef(Long id, String name, String email) {}

    Optional<User> findByEmail(String email);
    boolean existsByEmail(String email);

    Optional<User> findByGithubId(Long githubId);
    Optional<User> findByGithubUsername(String githubUsername);
    
    Optional<User> findByGoogleId(String googleId);
    
    Optional<User> findByTrelloId(String trelloId);

    @Query("select u from User u join u.teams t where t.id = :teamId and lower(u.githubUsername) in :usernames")
    List<User> findTeamMembersByGithubUsername(Long teamId, Collection<String> usernames);

    @Query("select u from User u where u.id = :userId or exists (select 1 from Team t join t.members a join t.members b "
            + "where a.id = :userId and b.id = u.id) order by u.id")
    List<User> findVisibleTo(Long userId);

    @Query("select new com.devpulsex.repository.UserRepository$UserRef(u.id, u.name, u.email) from User u order by u.id")
    List<UserRef> findAllRefs();

    /** The user plus everyone who shares a team with them. */
    @Query("select new com.devpulsex.repository.UserRepository$UserRef(u.id, u.name, u.email) from User u "
            + "where u.id = :userId or exists (select 1 from Team t join t.members a join t.members b "
            + "where a.id = :userId and b.id = u.id) order by u.id")
    List<UserRef> findRefsVisibleTo(Long userId);
}
