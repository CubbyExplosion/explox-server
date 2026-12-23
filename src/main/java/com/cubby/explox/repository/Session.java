package com.cubby.explox.repository;

/**
 * One signed-in device.
 *
 * @param id    the fingerprint of the token; the token itself is never stored
 * @param realm which game's accounts the name belongs to
 */
public record Session(String id, String realm, String name, long createdAt, long expiresAt) {}
