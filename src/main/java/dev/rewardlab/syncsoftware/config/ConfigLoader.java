package dev.rewardlab.syncsoftware.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import dev.rewardlab.syncsoftware.spec.Config;
import java.io.IOException;
import java.nio.file.Path;

/** Reads the YAML file and checks it. Nothing connects to a server here. */
public final class ConfigLoader {

    private ConfigLoader() {
    }

    /** Loads a configuration. Throws ConfigException when the file is not usable. */
    public static Config load(Path file) {
        JsonNode root;
        try {
            root = new ObjectMapper(new YAMLFactory()).readTree(file.toFile());
        } catch (IOException failure) {
            throw new ConfigException("the file is not readable YAML: " + file, failure);
        }
        return ConfigParser.parse(root);
    }
}
