package tn.esprit.campride.user.security;

import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** Strict parsing: {@link UUID#fromString} alone also accepts shortened forms such as {@code 1-2-3-4-5}. */
public final class Uuids {

    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private Uuids() {
    }

    public static Optional<UUID> parse(String value) {
        return value != null && UUID_TEXT.matcher(value).matches()
                ? Optional.of(UUID.fromString(value)) : Optional.empty();
    }
}
