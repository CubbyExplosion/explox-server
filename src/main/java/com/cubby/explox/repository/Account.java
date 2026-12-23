package com.cubby.explox.repository;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * A stored player. Any object but the name may be null: older accounts predate some of them.
 *
 * @param saveVersion how often the save was written; 0 for a new account and for saves from before there were versions
 */
public record Account(String name, String password, JsonNode data, long saveVersion, Long signupAt, Long lastPlayedAt) {}
