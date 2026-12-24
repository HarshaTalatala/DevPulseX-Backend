package com.devpulsex.repository;

import com.devpulsex.model.Team;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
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

    @Query("select count(t) > 0 from Team t join t.members a join t.members b where a.id = :userId and b.id = :otherId")
    boolean shareTeam(Long userId, Long otherId);
}
