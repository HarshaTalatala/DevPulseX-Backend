package com.devpulsex.dto.dashboard;

/** The four DORA metrics. A value is null when the period holds nothing to measure it from. */
public record DeliveryMetricsDto(
        int days,
        int deployments,
        int failedDeployments,
        double deploymentsPerWeek,
        Double leadTimeHours,
        Double changeFailureRatePercent,
        Double recoveryTimeHours) {}
