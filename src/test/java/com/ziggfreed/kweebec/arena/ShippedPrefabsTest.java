package com.ziggfreed.kweebec.arena;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import javax.annotation.Nonnull;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The engine refuses a whole prefab file whose version is under 8 or that lists one block cell twice, and a
 * runtime load of a key that names a folder finds no file. Either way the round only logs a warning and runs
 * on without the shrine that prefab carries, so both are checked here, over the files alone.
 */
class ShippedPrefabsTest {

    private static final Path PREFABS = Path.of("src", "main", "resources", "Server", "Prefabs");
    private static final Path ARENA = Path.of("src", "main", "java", "com", "ziggfreed", "kweebec", "arena");
    private static final String SUFFIX = ".prefab.json";
    private static final int OLDEST_VERSION = 8;
    private static final Pattern PREFAB_KEY = Pattern.compile("\"(KweebecNightmare/[^\"]+)\"");

    @Test
    void everyPrefabHasAVersionTheEngineReadsAndNoCellListedTwice() throws IOException {
        List<String> findings = new ArrayList<>();
        List<Path> prefabs = filesUnder(PREFABS, SUFFIX);
        for (Path file : prefabs) {
            JsonObject prefab = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            String name = PREFABS.relativize(file).toString();
            int version = prefab.has("version") ? prefab.get("version").getAsInt() : -1;
            if (version < OLDEST_VERSION) {
                findings.add(name + ": version " + version);
            }
            if (!prefab.has("blocks")) {
                continue;
            }
            Set<List<Integer>> cells = new HashSet<>();
            for (JsonElement element : prefab.getAsJsonArray("blocks")) {
                JsonObject block = element.getAsJsonObject();
                List<Integer> cell = List.of(
                        block.get("x").getAsInt(), block.get("y").getAsInt(), block.get("z").getAsInt());
                if (!cells.add(cell)) {
                    findings.add(name + ": cell " + cell + " listed again as " + block.get("name").getAsString());
                }
            }
        }
        assertTrue(!prefabs.isEmpty(), "no prefab under " + PREFABS.toAbsolutePath());
        assertTrue(findings.isEmpty(), "The engine refuses to load:\n" + String.join("\n", findings));
    }

    @Test
    void everyPrefabKeyTheArenaNamesIsAFile() throws IOException {
        List<String> findings = new ArrayList<>();
        int keys = 0;
        for (Path source : filesUnder(ARENA, ".java")) {
            Matcher key = PREFAB_KEY.matcher(Files.readString(source, StandardCharsets.UTF_8));
            while (key.find()) {
                keys++;
                if (!Files.isRegularFile(PREFABS.resolve(key.group(1) + SUFFIX))) {
                    findings.add(source.getFileName() + ": " + key.group(1));
                }
            }
        }
        assertTrue(keys > 0, "no prefab key found under " + ARENA.toAbsolutePath());
        assertTrue(findings.isEmpty(), "No " + SUFFIX + " file under " + PREFABS + " for:\n"
                + String.join("\n", findings));
    }

    @Nonnull
    private static List<Path> filesUnder(@Nonnull Path root, @Nonnull String suffix) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(f -> f.getFileName().toString().endsWith(suffix)).sorted().toList();
        }
    }
}
