package com.aissistant.app.data;

/** Storage contract required by provider/model configuration. */
public interface ModelStore {
    String providersJson();
    void saveProviders(String json);
    String modelsJson();
    void saveModels(String json);
    String activeModelId();
    void setActiveModelId(String id);
    String legacyBaseUrl();
    String legacyApiKey();
    String legacyModel();
    void clearLegacyEndpoint();
}
