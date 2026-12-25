package com.devpulsex.repository;

import java.time.Instant;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import com.devpulsex.model.WebhookDelivery;

public interface WebhookDeliveryRepository extends JpaRepository<WebhookDelivery, Long> {
    boolean existsByProjectIdAndDeliveryId(Long projectId, String deliveryId);

    @Modifying
    @Query("delete from WebhookDelivery d where d.receivedAt < :cutoff")
    void deleteReceivedBefore(Instant cutoff);
}
