package com.devpulsex.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * Remembers processed deliveries, because GitHub can send the same one again.
 * One event can reach two projects with the same delivery id, so the key includes the project.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "webhook_deliveries", indexes = {
        @Index(name = "ux_webhook_deliveries_project_delivery", columnList = "projectId, deliveryId", unique = true),
        @Index(name = "ix_webhook_deliveries_received", columnList = "receivedAt")})
public class WebhookDelivery {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long projectId;

    @Column(nullable = false, length = 100)
    private String deliveryId;

    @Column(nullable = false)
    private Instant receivedAt;

    public WebhookDelivery(Long projectId, String deliveryId, Instant receivedAt) {
        this.projectId = projectId;
        this.deliveryId = deliveryId;
        this.receivedAt = receivedAt;
    }
}
