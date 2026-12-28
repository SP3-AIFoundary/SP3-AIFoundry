package com.sp3.foundry.platform.conversation;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of chat (EPIC-09, decisions I-04, I-09, I-14). All optional.
 *
 * @param maxQuestionChars   longest question (default 4000). The retrieval step has its own limit (sp3.retrieval.max-query-chars,
 *                           default 2000); a question must satisfy both, so raise that one too to allow longer questions
 * @param maxMessages        most messages (questions and answers) in one conversation (default 200)
 * @param historyMessages    how many earlier messages the model sees (default 6)
 * @param passageChars       each passage is cut to this length before it is sent to the model (default 1500)
 * @param historyChars       each earlier message is cut to this length (default 1500)
 * @param maxPageSize        most conversations per page (default 50)
 * @param answerTimeoutSeconds an answer that stays in progress longer than this is treated as failed, so that a crash never
 *                           blocks a conversation for good (default 180)
 */
@ConfigurationProperties(prefix = "sp3.chat")
public record ConversationProperties(Integer maxQuestionChars, Integer maxMessages, Integer historyMessages, Integer passageChars,
                                     Integer historyChars, Integer maxPageSize, Integer answerTimeoutSeconds) {

    public ConversationProperties {
        maxQuestionChars = maxQuestionChars == null ? 4000 : maxQuestionChars;
        maxMessages = maxMessages == null ? 200 : maxMessages;
        historyMessages = historyMessages == null ? 6 : historyMessages;
        passageChars = passageChars == null ? 1500 : passageChars;
        historyChars = historyChars == null ? 1500 : historyChars;
        maxPageSize = maxPageSize == null ? 50 : maxPageSize;
        answerTimeoutSeconds = answerTimeoutSeconds == null ? 180 : answerTimeoutSeconds;
        check("max-question-chars", maxQuestionChars, 10, 20_000);
        check("max-messages", maxMessages, 2, 2_000);
        check("history-messages", historyMessages, 0, 20);
        check("passage-chars", passageChars, 200, 10_000);
        check("history-chars", historyChars, 200, 10_000);
        check("max-page-size", maxPageSize, 1, 100);
        check("answer-timeout-seconds", answerTimeoutSeconds, 30, 3_600);
    }

    private static void check(String name, int value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException("sp3.chat." + name + " must be between " + min + " and " + max);
        }
    }
}
