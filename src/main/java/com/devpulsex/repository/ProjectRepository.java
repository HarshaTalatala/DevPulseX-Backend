package com.devpulsex.repository;

import com.devpulsex.model.Project;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;

public interface ProjectRepository extends JpaRepository<Project, Long> {
    /** Just the columns the dashboard needs. */
    record ProjectRef(Long id, String name) {}

    List<Project> findByIdInOrderById(Collection<Long> ids);

    boolean existsByName(String name);

    boolean existsByTeam_Id(Long teamId);

    boolean existsByIdAndTeam_Members_Id(Long projectId, Long memberId);

    @Query("select new com.devpulsex.repository.ProjectRepository$ProjectRef(p.id, p.name) from Project p order by p.id")
    List<ProjectRef> findAllRefs();

    @Query("select new com.devpulsex.repository.ProjectRepository$ProjectRef(p.id, p.name) "
            + "from Project p join p.team t join t.members m where m.id = :userId order by p.id")
    List<ProjectRef> findRefsVisibleTo(Long userId);
}
