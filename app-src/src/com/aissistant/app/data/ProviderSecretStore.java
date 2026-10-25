package com.aissistant.app.data;

/**
 * Owns provider credentials separately from model/provider metadata.
 * References are safe to persist, export, and audit; values are not.
 */
public interface ProviderSecretStore {
    /** Stores a value and returns an opaque durable reference, or an empty value on failure. */
    String putProviderSecret(String providerId, String secret);

    /** Resolves an opaque reference only at request-dispatch time. */
    String readProviderSecret(String reference);

    /** Removes a previously stored secret reference. */
    void deleteProviderSecret(String reference);
}
