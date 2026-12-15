package com.ai.assistant.service.support;

public record AssistantResponse(
    ResponseType type,
    String message,
    String draftId,
    IssueDraft draft
) {

    public enum ResponseType {
        ANSWER,
        CLARIFICATION,
        ISSUE_DRAFT,
        APPROVAL_REQUIRED,
        ISSUE_CREATED,
        CANCELLED
    }

    /**
     * A ticket draft. {@code userId} is mandatory before a ticket can be submitted; it is kept as
     * its own field so Java can check it rather than trusting the model's wording.
     */
    public record IssueDraft(
        String summary,
        String description,
        String userId
    ) {

        public IssueDraft(String summary, String description) {
            this(summary, description, null);
        }

        public boolean hasUserId() {
            return userId != null && !userId.isBlank();
        }
    }

    public record DraftActionResponse(
        DraftAction action,
        String message,
        IssueDraft updatedDraft
    ) {
    }

    public enum DraftAction {
        APPROVE,
        CANCEL,
        EDIT,
        ASK_QUESTION,
        KEEP_PENDING
    }
}