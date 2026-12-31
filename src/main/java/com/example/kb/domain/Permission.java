package com.example.kb.domain;

public enum Permission {
    READ(1), WRITE(2), ADMIN(3);

    private final int rank;

    Permission(int rank) {
        this.rank = rank;
    }

    public int rank() {
        return rank;
    }

    public boolean atLeast(Permission other) {
        return this.rank >= other.rank;
    }
}
