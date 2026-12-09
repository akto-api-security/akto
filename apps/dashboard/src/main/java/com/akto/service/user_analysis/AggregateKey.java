package com.akto.service.user_analysis;

import java.util.Objects;

/** One (app, device) pair: the unit UserAnalysisCron aggregates a user's activity under. */
public final class AggregateKey {
    public final String serviceId;
    public final String deviceId;

    public AggregateKey(String serviceId, String deviceId) {
        this.serviceId = serviceId;
        this.deviceId = deviceId;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof AggregateKey)) return false;
        AggregateKey that = (AggregateKey) o;
        return Objects.equals(serviceId, that.serviceId) && Objects.equals(deviceId, that.deviceId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(serviceId, deviceId);
    }
}
