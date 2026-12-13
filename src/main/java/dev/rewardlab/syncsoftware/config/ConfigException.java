package dev.rewardlab.syncsoftware.config;

/** The configuration file breaks one of the rules of SPEC section 3. */
public final class ConfigException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ConfigException(String message) {
        super(message);
    }

    public ConfigException(String message, Throwable cause) {
        super(message, cause);
    }
}
