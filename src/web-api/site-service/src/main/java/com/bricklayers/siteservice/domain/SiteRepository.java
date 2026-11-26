package com.bricklayers.siteservice.domain;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.UUID;

public interface SiteRepository extends JpaRepository<ConstructionSite, UUID> {
    List<ConstructionSite> findByCompanyIdOrderByCreatedAtDesc(UUID companyId, Pageable page);

    List<ConstructionSite> findAllByOrderByCreatedAtDesc(Pageable page);

    @Query("select s.status, count(s) from ConstructionSite s group by s.status")
    List<Object[]> countByStatus();
}
