package dev.codesucht.codechat.common;

public final class Bridge {
    public static final String CHANNEL = "codesucht:bridge";

    private Bridge() {}

    public enum MessageType {
        PM_SEND,
        PM_DELIVER,
        PM_ECHO,
        PM_NOT_FOUND,
    BROADCAST,
    CHATCLEAR
    }
}
