package dev.codesucht.codechat.common;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

public final class Jsons {
    private static final Gson gson = new GsonBuilder().disableHtmlEscaping().create();
    private Jsons() {}
    public static String toJson(Object o) { return gson.toJson(o); }
    public static <T> T fromJson(String s, Class<T> t) { return gson.fromJson(s, t); }
}
