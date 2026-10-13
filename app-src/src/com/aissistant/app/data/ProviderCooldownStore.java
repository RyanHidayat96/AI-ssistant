package com.aissistant.app.data;

/** Durable provider throttling state, keyed by a digest of endpoint and credential. */
public interface ProviderCooldownStore {
    long providerRateLimitUntil(String key);
    int providerRateLimitStreak(String key);
    void setProviderRateLimitCooldown(String key, long untilMs, int streak);
    void clearProviderRateLimitCooldown(String key);
}
