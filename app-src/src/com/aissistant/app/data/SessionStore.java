package com.aissistant.app.data;

/** Storage contract required by durable chat-session metadata. */
public interface SessionStore {
    String sessionsJson();
    void saveSessions(String json);
    String activeId();
    void setActiveId(String id);
    String legacyHistory();
    void clearLegacyHistory();
}
