package com.devpulsex.repository;

import com.devpulsex.model.Commit;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface CommitRepository extends JpaRepository<Commit, Long> {
    List<Commit> findByProject_IdInOrderByTimestampDescIdDesc(Collection<Long> projectIds, Limit limit);

    record CommitCount(Long projectId, Long userId, Long total) {}

    record CommitTime(Long projectId, Instant timestamp) {}

    boolean existsByUser_Id(Long userId);

    @Query("select new com.devpulsex.repository.CommitRepository$CommitCount(c.project.id, c.user.id, count(c)) "
            + "from Commit c where c.project.id in :projectIds group by c.project.id, c.user.id")
    List<CommitCount> countGrouped(Collection<Long> projectIds);

    @Query("select new com.devpulsex.repository.CommitRepository$CommitTime(c.project.id, c.timestamp) "
            + "from Commit c where c.project.id in :projectIds and c.timestamp between :from and :to")
    List<CommitTime> findTimes(Collection<Long> projectIds, Instant from, Instant to);
}
