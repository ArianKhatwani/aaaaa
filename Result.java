package ru.diamondsmp.clans.model;

/** Результат операции: успех либо ключ сообщения об ошибке из messages.yml. */
public record Result(boolean success, String key, String[] args) {
    public static Result ok() { return new Result(true, null, new String[0]); }
    public static Result fail(String key, String... args) { return new Result(false, key, args); }
}
