package io.minepilot.mod;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Runtime configuration for MinePilot AI.
 * Loads from config/minepilot.properties, with overrides via JVM properties
 * (-Dminepilot.port=25590) or environment variables (MINEPILOT_PORT, MINEPILOT_TOKEN).
 */
public final class BotConfig {
    public static final String VERSION = "1.0.0";

    public final String host;
    public final int port;
    public final String authToken;
    public final int baseNoDigRadius;
    public final int chatMaxLength;
    public final boolean enableSprintJump;
    public final boolean enableNightRetreat;
    public final List<String> stopWords;
    public final Set<String> protectedNamespaces;

    private BotConfig(
            String host,
            int port,
            String authToken,
            int baseNoDigRadius,
            int chatMaxLength,
            boolean enableSprintJump,
            boolean enableNightRetreat,
            List<String> stopWords,
            Set<String> protectedNamespaces
    ) {
        this.host = host;
        this.port = port;
        this.authToken = authToken;
        this.baseNoDigRadius = baseNoDigRadius;
        this.chatMaxLength = chatMaxLength;
        this.enableSprintJump = enableSprintJump;
        this.enableNightRetreat = enableNightRetreat;
        this.stopWords = Collections.unmodifiableList(stopWords);
        this.protectedNamespaces = Collections.unmodifiableSet(protectedNamespaces);
    }

    public static BotConfig load(Path gameDir) {
        Path cfgPath = gameDir.resolve("config").resolve("minepilot.properties");
        Properties props = new Properties();

        if (!Files.exists(cfgPath)) {
            writeDefaultConfig(cfgPath);
        }
        if (Files.exists(cfgPath)) {
            try (InputStream in = Files.newInputStream(cfgPath)) {
                props.load(in);
            } catch (IOException e) {
                System.err.println("[MinePilot] Could not read " + cfgPath + ": " + e.getMessage());
            }
        }

        String host = resolve("minepilot.host", "MINEPILOT_HOST", props, "host", "127.0.0.1");
        int port = parseInt(resolve("minepilot.port", "MINEPILOT_PORT", props, "port", "25590"), 25590);
        String token = resolve("minepilot.token", "MINEPILOT_TOKEN", props, "auth_token", "");
        int noDig = parseInt(resolve("minepilot.baseNoDigRadius", "MINEPILOT_BASE_NO_DIG_RADIUS", props, "base_no_dig_radius", "20"), 20);
        int maxChat = Math.min(250, Math.max(64, parseInt(props.getProperty("chat_max_length", "240"), 240)));
        boolean sprintJump = Boolean.parseBoolean(props.getProperty("enable_sprint_jump", "true"));
        boolean nightRetreat = Boolean.parseBoolean(props.getProperty("enable_night_retreat", "true"));

        String rawStop = props.getProperty(
                "stop_words",
                "stop,halt,freeze,стоп,стой,остановись,хватит,не ломай,не трогай"
        );
        List<String> stopList = new ArrayList<>();
        for (String s : rawStop.split(",")) {
            String t = s.trim().toLowerCase(Locale.ROOT);
            if (!t.isEmpty()) stopList.add(t);
        }

        String rawNs = props.getProperty(
                "protected_namespaces",
                "create,perfectblocks,mekanism,ae2,appliedenergistics2,thermal,immersiveengineering,farmersdelight,botania,refinedstorage"
        );
        Set<String> nsSet = new HashSet<>();
        for (String s : rawNs.split(",")) {
            String t = s.trim().toLowerCase(Locale.ROOT);
            if (!t.isEmpty()) nsSet.add(t);
        }

        return new BotConfig(host, port, token, noDig, maxChat, sprintJump, nightRetreat, stopList, nsSet);
    }

    private static String resolve(String sysProp, String envKey, Properties props, String propKey, String fallback) {
        String v = System.getProperty(sysProp);
        if (v != null && !v.isBlank()) return v.trim();
        v = System.getenv(envKey);
        if (v != null && !v.isBlank()) return v.trim();
        v = props.getProperty(propKey);
        if (v != null && !v.isBlank()) return v.trim();
        return fallback;
    }

    private static int parseInt(String s, int fallback) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return fallback; }
    }

    private static void writeDefaultConfig(Path cfgPath) {
        String content = """
                # MinePilot AI Configuration
                # Bind address and port for the local HTTP bridge (default: 127.0.0.1:25590)
                host=127.0.0.1
                port=25590

                # Optional shared secret token (leave blank for localhost-only access without auth)
                auth_token=

                # Safety & gameplay tuning
                base_no_dig_radius=20
                chat_max_length=240
                enable_sprint_jump=true
                enable_night_retreat=true

                # Comma-separated 0ms emergency stop words watched in multiplayer chat
                stop_words=stop,halt,freeze,стоп,стой,остановись,хватит,не ломай,не трогай

                # Mod namespaces whose blocks are always treated as protected player structures
                protected_namespaces=create,perfectblocks,mekanism,ae2,appliedenergistics2,thermal,immersiveengineering,farmersdelight,botania,refinedstorage
                """;
        try {
            Files.createDirectories(cfgPath.getParent());
            Files.writeString(cfgPath, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("[MinePilot] Could not write default config: " + e.getMessage());
        }
    }
}
