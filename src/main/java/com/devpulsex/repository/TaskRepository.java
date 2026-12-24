package com.devpulsex.repository;

import com.devpulsex.model.Task;
import com.devpulsex.model.TaskStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;

public interface TaskRepository extends JpaRepository<Task, Long> {
    /** userId is null for unassigned tasks. */
    record TaskCount(Long projectId, Long userId, TaskStatus status, Long total) {}

    List<Task> findByStatus(TaskStatus status);
    List<Task> findByProject_Id(Long projectId);

    @Query("select new com.devpulsex.repository.TaskRepository$TaskCount(t.project.id, t.assignedUser.id, t.status, count(t)) "
            + "from Task t where t.project.id in :projectIds group by t.project.id, t.assignedUser.id, t.status")
    List<TaskCount> countGrouped(Collection<Long> projectIds);
}
