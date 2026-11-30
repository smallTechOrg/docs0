package com.tools0.source.linear;

/** A Linear team: {@code key} is the short prefix of its issue identifiers, e.g. ENG. */
public record LinearTeam(String id, String key, String name) {}
