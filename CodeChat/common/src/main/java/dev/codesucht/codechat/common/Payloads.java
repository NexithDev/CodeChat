package dev.codesucht.codechat.common;

public final class Payloads {
    private Payloads() {}

    public record PrivateMessageSend(String from, String to, String content, boolean legacy) {}
    public record PrivateMessageDeliver(String to, String rendered) {}
    public record PrivateMessageEcho(String from, String rendered) {}
    public record PrivateMessageNotFound(String from, String target) {}
    public record Broadcast(String rendered) {}
    public record ChatClear(String who) {}
}
