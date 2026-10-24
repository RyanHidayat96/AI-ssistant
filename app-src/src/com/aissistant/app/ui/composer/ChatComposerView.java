package com.aissistant.app.ui.composer;

import com.aissistant.app.ui.theme.AppTheme;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * State coordinator for the smart input composer:
 * Dynamic multi-line height bounds, send-button enablement,
 * model selector chip, attachments tray, and mention autocomplete context.
 */
public final class ChatComposerView {

    public static final int MIN_COMPOSER_HEIGHT_DP = 46;
    public static final int MAX_COMPOSER_HEIGHT_DP = 128;

    public static final class AttachmentItem {
        public final String path;
        public final String name;
        public final long sizeBytes;
        public final boolean isImage;

        public AttachmentItem(String path, String name, long sizeBytes, boolean isImage) {
            this.path = path == null ? "" : path;
            this.name = name == null ? "" : name;
            this.sizeBytes = Math.max(0, sizeBytes);
            this.isImage = isImage;
        }
    }

    private String inputText = "";
    private int cursorPosition = 0;
    private ModelSelectorChip activeChip;
    private final List<AttachmentItem> attachments = new ArrayList<>();
    private MentionAutocompletePopup.QueryContext mentionQuery;

    public ChatComposerView(ModelSelectorChip initialModelChip) {
        this.activeChip = initialModelChip != null ? initialModelChip : new ModelSelectorChip("", "Default Model", "", false, false, false);
        this.mentionQuery = new MentionAutocompletePopup.QueryContext(false, "", -1, 0);
    }

    public synchronized void updateText(String text, int cursor) {
        this.inputText = text == null ? "" : text;
        this.cursorPosition = Math.max(0, Math.min(cursor, this.inputText.length()));
        this.mentionQuery = MentionAutocompletePopup.detectQuery(this.inputText, this.cursorPosition);
    }

    public synchronized String inputText() {
        return inputText;
    }

    public synchronized int cursorPosition() {
        return cursorPosition;
    }

    public synchronized ModelSelectorChip activeChip() {
        return activeChip;
    }

    public synchronized void setActiveChip(ModelSelectorChip chip) {
        if (chip != null) this.activeChip = chip;
    }

    public synchronized MentionAutocompletePopup.QueryContext mentionQuery() {
        return mentionQuery;
    }

    public synchronized void addAttachment(String path, String name, long sizeBytes, boolean isImage) {
        attachments.add(new AttachmentItem(path, name, sizeBytes, isImage));
    }

    public synchronized void removeAttachment(int index) {
        if (index >= 0 && index < attachments.size()) {
            attachments.remove(index);
        }
    }

    public synchronized void clearAttachments() {
        attachments.clear();
    }

    public synchronized List<AttachmentItem> attachments() {
        return Collections.unmodifiableList(new ArrayList<>(attachments));
    }

    /**
     * Checks whether the user can trigger send (non-empty text or active attachment).
     */
    public synchronized boolean canSend() {
        return !inputText.trim().isEmpty() || !attachments.isEmpty();
    }

    /**
     * Clears composer text, mention query, and attachments after submit.
     */
    public synchronized void resetAfterSend() {
        this.inputText = "";
        this.cursorPosition = 0;
        this.mentionQuery = new MentionAutocompletePopup.QueryContext(false, "", -1, 0);
        this.attachments.clear();
    }
}
