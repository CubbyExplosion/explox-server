package com.cubby.explox.infra.crypto;

import com.cubby.explox.domain.PasswordHasher;
import com.cubby.explox.domain.Reason;
import com.cubby.explox.domain.Rejected;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

/** Argon2id with OWASP's recommended settings, stored in the usual {@code $argon2id$v=19$m=..,t=..,p=..$salt$hash} form. */
public final class Argon2Hasher implements PasswordHasher {
    private static final String PREFIX = "$argon2id$";
    private static final Pattern FORMAT = Pattern.compile(
            "\\$argon2id\\$v=19\\$m=(\\d{1,7}),t=(\\d{1,2}),p=(\\d)\\$([A-Za-z0-9+/]+)\\$([A-Za-z0-9+/]+)");
    private static final int MEMORY_KB = 19_456;
    private static final int PASSES = 2;
    private static final int LANES = 1;
    private static final int SALT_BYTES = 16;
    private static final int HASH_BYTES = 32;

    private final SecureRandom random = new SecureRandom();
    // Each hash needs 19 MB, so a crowd signing in at once must queue instead of filling a small server's memory.
    private final Semaphore turns = new Semaphore(2, true);

    @Override
    public String hash(String password) {
        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        Base64.Encoder b64 = Base64.getEncoder().withoutPadding();
        return PREFIX + "v=19$m=" + MEMORY_KB + ",t=" + PASSES + ",p=" + LANES + "$" + b64.encodeToString(salt) + "$"
                + b64.encodeToString(derive(password, salt, MEMORY_KB, PASSES, LANES, HASH_BYTES));
    }

    @Override
    public boolean matches(String hash, String password) {
        Matcher m = FORMAT.matcher(hash);
        if (!m.matches()) return false;
        byte[] expected = Base64.getDecoder().decode(m.group(5));
        byte[] actual = derive(password, Base64.getDecoder().decode(m.group(4)), Integer.parseInt(m.group(1)),
                Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)), expected.length);
        return MessageDigest.isEqual(expected, actual);
    }

    @Override
    public boolean made(String stored) {
        return stored.startsWith(PREFIX);
    }

    private byte[] derive(String password, byte[] salt, int memoryKb, int passes, int lanes, int length) {
        takeTurn();
        try {
            Argon2BytesGenerator argon = new Argon2BytesGenerator();
            argon.init(new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                    .withVersion(Argon2Parameters.ARGON2_VERSION_13).withMemoryAsKB(memoryKb).withIterations(passes)
                    .withParallelism(lanes).withSalt(salt).build());
            byte[] out = new byte[length];
            argon.generateBytes(password.getBytes(StandardCharsets.UTF_8), out);
            return out;
        } finally {
            turns.release();
        }
    }

    private void takeTurn() {
        try {
            Rejected.unless(turns.tryAcquire(20, TimeUnit.SECONDS), Reason.UNAVAILABLE, "busy");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Rejected(Reason.UNAVAILABLE, "busy");
        }
    }
}
