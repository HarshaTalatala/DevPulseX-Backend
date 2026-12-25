package com.devpulsex.repository;

import com.devpulsex.model.Team;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface TeamRepository extends JpaRepository<Team, Long> {
    boolean existsByName(String name);

    boolean existsByIdAndMembers_Id(Long teamId, Long memberId);

    long countByMembers_Id(Long memberId);

    // Members are lazy and open-in-view is off, so load them with the team.
    @Override
    @EntityGraph(attributePaths = "members")
    List<Team> findAll();

    @Override
    @EntityGraph(attributePaths = "members")
    Optional<Team> findById(Long id);

    // Filtering in a subquery keeps the fetched member list complete.
    @EntityGraph(attributePaths = "members")
    @Query("select t from Team t where exists (select 1 from Team own join own.members m where own = t and m.id = :userId) "
            + "order by t.id")
    List<Team> findVisibleTo(Long userId);

    @Modifying
    @Query(value = "delete from team_members where user_id = :userId", nativeQuery = true)
    void removeFromAllTeams(Long userId);

    @Query("select count(t) > 0 from Team t join t.members a join t.members b where a.id = :userId and b.id = :otherId")
    boolean shareTeam(Long userId, Long otherId);
}
