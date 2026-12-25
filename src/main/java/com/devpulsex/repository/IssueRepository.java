package com.devpulsex.repository;

import com.devpulsex.model.Issue;
import com.devpulsex.model.IssueStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;

public interface IssueRepository extends JpaRepository<Issue, Long> {
    List<Issue> findByProject_IdInOrderById(Collection<Long> projectIds);

    record IssueCount(Long projectId, Long userId, IssueStatus status, Long total) {}

    boolean existsByUser_Id(Long userId);

    @Query("select new com.devpulsex.repository.IssueRepository$IssueCount(i.project.id, i.user.id, i.status, count(i)) "
            + "from Issue i where i.project.id in :projectIds group by i.project.id, i.user.id, i.status")
    List<IssueCount> countGrouped(Collection<Long> projectIds);
}
