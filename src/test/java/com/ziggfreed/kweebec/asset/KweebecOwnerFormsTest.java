package com.ziggfreed.kweebec.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hypixel.hytale.assetstore.AssetExtraInfo;
import com.hypixel.hytale.assetstore.JsonAsset;
import com.hypixel.hytale.codec.util.RawJsonReader;
import com.ziggfreed.kweebec.round.RuleSet;

/**
 * The shape of this mod's owner forms and the leaf-by-leaf reading they rely on (CommonLib's
 * {@code ShippedOwnerFormsTest} checks only CommonLib's own): every form sits in this mod's menu section, its
 * {@code Order} is its own within the section, its {@code File} is one of the owner files this mod binds, and every
 * word it shows is a key of the en-US lang file; and an owner entry that writes one number keeps every other leaf of the
 * preset it sits over, so no leaf of a codec can be left out of the inheriting decode unseen.
 */
class KweebecOwnerFormsTest {

    private static final Path RESOURCES = Path.of("src", "main", "resources", "Server");
    private static final Path FORMS = RESOURCES.resolve(Path.of("ZiggfreedCommon", "OwnerForms", "KweebecNightmare"));
    private static final Path LANG = RESOURCES.resolve(Path.of("Languages", "en-US", "kweebecnightmare.lang"));

    private static final Set<String> BOUND = Set.of(
            KweebecOwnerMenu.FOLDER.bindingId("presets.json"),
            KweebecOwnerMenu.FOLDER.bindingId("hunters.json"),
            KweebecOwnerMenu.FOLDER.bindingId("mutators.json"),
            KweebecOwnerMenu.FOLDER.bindingId("throwables.json"));

    @Test
    void everyFormHasItsOwnPlaceInTheSectionAndNamesABoundFileAndRealWords() throws IOException {
        Set<String> keys = langKeys();
        Set<Integer> orders = new HashSet<>();
        List<String> seen = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(FORMS, "*.json")) {
            for (Path file : files) {
                JsonObject form = read(file);
                String name = file.getFileName().toString();
                seen.add(name);
                assertEquals(KweebecOwnerMenu.SECTION, form.get("Section").getAsString(), name + ": Section");
                assertTrue(orders.add(form.get("Order").getAsInt()),
                        name + ": Order " + form.get("Order") + " is already taken in the section");
                assertTrue(BOUND.contains(form.get("File").getAsString()),
                        name + ": File " + form.get("File") + " is not an owner file this mod binds");
                requireKey(keys, form, "Title", name);
                requireKey(keys, form, "Description", name);
                Set<String> paths = new HashSet<>();
                for (JsonElement sectionEl : form.getAsJsonArray("Sections")) {
                    JsonObject section = sectionEl.getAsJsonObject();
                    requireKey(keys, section, "Heading", name);
                    if (section.has("Note")) {
                        requireKey(keys, section, "Note", name);
                    }
                    for (JsonElement fieldEl : section.getAsJsonArray("Fields")) {
                        JsonObject field = fieldEl.getAsJsonObject();
                        String path = field.get("Path").getAsString();
                        assertTrue(paths.add(path), name + ": " + path + " is on the form twice");
                        requireKey(keys, field, "Label", name);
                        requireKey(keys, field, "Hint", name);
                        if (field.has("Choices")) {
                            JsonArray choices = field.getAsJsonArray("Choices");
                            assertFalse(choices.isEmpty(), name + ": " + path + " has no choices");
                            for (JsonElement choice : choices) {
                                requireKey(keys, choice.getAsJsonObject(), "Label", name);
                            }
                        }
                    }
                }
            }
        }
        assertFalse(seen.isEmpty(), "no owner form under " + FORMS.toAbsolutePath());
        assertTrue(keys.contains("owner.section"), "the section heading key");
    }

    @Test
    void anOwnerEntryThatWritesOneNumberKeepsTheRestOfThePreset() throws Exception {
        RoundPresetAsset below = decode("""
                { "HunterCount": 2, "RoundCapSeconds": 777, "ShrineBase": 5, "CleanseCost": 4,
                  "BossEnabled": true, "BossId": "Some_Pack_Boss_Script", "ParTimeSeconds": 321,
                  "ThrowableDamage": { "Some_Bloom": 9 }, "MoonbloomRespawnAtSeconds": [60, 120] }
                """, null);
        RoundPresetAsset over = decode("{ \"HunterCount\": 3 }", below);

        RuleSet rules = over.toRuleSet("fixture");
        assertEquals(3, rules.hunterCount(), "the leaf the owner wrote");
        assertEquals(777, rules.roundCapSeconds(), "a leaf the owner left alone");
        assertEquals(4, rules.cleanseCost());
        assertTrue(rules.bossEnabled());
        assertEquals("Some_Pack_Boss_Script", rules.bossId());
        assertEquals(321, rules.scoring().parTimeSeconds());
        assertEquals(Double.valueOf(9), rules.throwableDamage().get("Some_Bloom"));
        assertEquals(2, rules.moonbloomRespawnAtSeconds().length);
    }

    @Test
    void anOwnerEntryOverAHunterMutatorOrThrowableKeepsTheRest() throws Exception {
        HunterArchetypeAsset hunterBelow = HunterArchetypeAsset.CODEC.decodeAndInheritJsonAsset(
                RawJsonReader.fromJsonString("{ \"RoleName\": \"Some_Role\", \"Count\": 2, \"Weight\": 3.0 }"), null,
                data(HunterArchetypeAsset.class, "fixture"));
        HunterArchetypeAsset hunter = HunterArchetypeAsset.CODEC.decodeAndInheritJsonAsset(
                RawJsonReader.fromJsonString("{ \"Weight\": 5.0 }"), hunterBelow,
                data(HunterArchetypeAsset.class, "fixture"));
        assertEquals("Some_Role", hunter.roleName());
        assertEquals(2, hunter.count());
        assertEquals(5.0, hunter.weight());

        MutatorAsset mutatorBelow = MutatorAsset.CODEC.decodeAndInheritJsonAsset(
                RawJsonReader.fromJsonString("{ \"HunterCountDelta\": 2, \"RoundCapSecondsDelta\": -60 }"), null,
                data(MutatorAsset.class, "fixture"));
        MutatorAsset mutator = MutatorAsset.CODEC.decodeAndInheritJsonAsset(
                RawJsonReader.fromJsonString("{ \"HunterCountDelta\": 4 }"), mutatorBelow,
                data(MutatorAsset.class, "fixture"));
        assertEquals(4, mutator.hunterCountDelta());
        assertEquals(-60, mutator.roundCapSecondsDelta());

        GroveThrowableAsset throwableBelow = GroveThrowableAsset.CODEC.decodeAndInheritJsonAsset(
                RawJsonReader.fromJsonString("{ \"Enabled\": true, \"PrefabKey\": \"Some/Prefab\", \"ScatterCount\": 6 }"),
                null, data(GroveThrowableAsset.class, "fixture"));
        GroveThrowableAsset throwable = GroveThrowableAsset.CODEC.decodeAndInheritJsonAsset(
                RawJsonReader.fromJsonString("{ \"ScatterCount\": 9 }"), throwableBelow,
                data(GroveThrowableAsset.class, "fixture"));
        assertTrue(throwable.enabled());
        assertEquals("Some/Prefab", throwable.prefabKey());
        assertEquals(9, throwable.scatterCount());
    }

    @Test
    void anOwnerEntryThatWritesOneBloomKeepsTheOtherBlooms() throws Exception {
        RoundPresetAsset below = decode("{ \"ThrowableDamage\": { \"Bloom_A\": 12, \"Bloom_B\": 125 },"
                + " \"GatherHealthRestore\": { \"Bloom_A\": 5, \"Bloom_B\": 6 } }", null);
        RuleSet rules = decode("{ \"ThrowableDamage\": { \"Bloom_B\": 200 } }", below).toRuleSet("fixture");
        assertEquals(Double.valueOf(12), rules.throwableDamage().get("Bloom_A"), "the bloom the owner left alone");
        assertEquals(Double.valueOf(200), rules.throwableDamage().get("Bloom_B"));
        assertEquals(Double.valueOf(6), rules.gatherHealthRestore().get("Bloom_B"));
    }

    private static RoundPresetAsset decode(String json, RoundPresetAsset base) throws Exception {
        RoundPresetAsset asset = RoundPresetAsset.CODEC.decodeAndInheritJsonAsset(RawJsonReader.fromJsonString(json),
                base, data(RoundPresetAsset.class, "fixture"));
        assertNotNull(asset, "the fixture decodes");
        return asset;
    }

    private static AssetExtraInfo<String> data(Class<? extends JsonAsset<String>> type, String id) {
        return new AssetExtraInfo<>(new AssetExtraInfo.Data(type, id, null));
    }

    private static JsonObject read(Path file) throws IOException {
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private static void requireKey(Set<String> keys, JsonObject holder, String member, String form) {
        String full = holder.get(member).getAsString();
        assertTrue(full.startsWith("kweebecnightmare."), form + ": " + member + " " + full + " is not a kweebecnightmare key");
        assertTrue(keys.contains(full.substring("kweebecnightmare.".length())),
                form + ": " + member + " " + full + " is not in the en-US lang file");
    }

    private static Set<String> langKeys() throws IOException {
        Set<String> keys = new HashSet<>();
        for (String line : Files.readAllLines(LANG, StandardCharsets.UTF_8)) {
            int eq = line.indexOf(" = ");
            if (!line.startsWith("#") && eq > 0) {
                keys.add(line.substring(0, eq).trim());
            }
        }
        return keys;
    }
}
