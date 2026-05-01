package com.aurorawarmup.config;

public final class Validation {
    private Validation() {}

    public static void inRange(String name, int value, int min, int max) {
        if (value < min || value > max)
            throw new ConfigException(name + "=" + value + " outside [" + min + "," + max + "]");
    }

    public static void requireNonNull(String name, Object value) {
        if (value == null) throw new ConfigException(name + " is required");
    }

    public static void check(boolean condition, String msg) {
        if (!condition) throw new ConfigException(msg);
    }
}
