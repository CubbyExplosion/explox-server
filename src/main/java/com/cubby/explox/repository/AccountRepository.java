package com.cubby.explox.repository;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Consumer;

/** One document per player. Every write touches only that player. */
public interface AccountRepository {
    Optional<Account> find(String name);

    /** The exact name if it exists, otherwise a name that differs only in capital letters. */
    Optional<String> findName(String name);

    /** An account without its save, which can be large. */
    Optional<Account> findWithoutSave(String name);

    List<String> names();

    /** Hands over every account, without passwords, one at a time: together the saves may not fit in memory. */
    void forEach(Consumer<Account> reader);

    /** False when the name is taken. */
    boolean create(String name, String password, long now);

    /** Replaces the save, creating a password-less account if there is none. */
    void saveData(String name, JsonNode data, long now);

    /**
     * Replaces the save, as one step, only if nobody wrote it since {@code expected}; answers its new version, or
     * empty when somebody did or there is no such account.
     */
    OptionalLong saveDataIf(String name, JsonNode data, long expected, long now);

    /** Changes the password only if it is still {@code expected} (null: none). False if it was not. */
    boolean replacePassword(String name, String expected, String next);
}
