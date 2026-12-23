package com.cubby.explox.domain;

/** Why a request was turned down. The web layer alone decides what HTTP status each one means. */
public enum Reason {
    INVALID, NOT_SIGNED_IN, FORBIDDEN, NOT_FOUND, CONFLICT, CHANGED, GONE, NOT_PAID, TOO_LARGE, TOO_MANY, FAILED, UPSTREAM, UNAVAILABLE,
    /** The request was understood and deliberately declined (old server answered 200 with ok:false). */
    REFUSED
}
