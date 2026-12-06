package com.ziggfreed.kweebec.asset;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.Nonnull;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.ziggfreed.common.owner.OwnerLift;
import com.ziggfreed.common.owner.OwnerLifts;

/**
 * A leaf that is a list of whole numbers (a preset's {@code MoonbloomRespawnAtSeconds}), read by an owner form as one
 * list of words at a path of its own and written back as the list of numbers the file spells: an owner form's list
 * field is words, and a word list written as it stands would put text where the codec wants numbers.
 */
final class NumberListLift {

    private NumberListLift() {
    }

    /**
     * @param formPath the path the form names ({@code MoonbloomRespawnAtSecondsWords})
     * @param leaf     the file's own leaf, a list of whole numbers
     */
    @Nonnull
    static OwnerLift whole(@Nonnull String formPath, @Nonnull String leaf) {
        return OwnerLifts.words(formPath,
                entry -> {
                    JsonElement found = OwnerLifts.elementAt(entry, leaf);
                    if (found == null || !found.isJsonArray()) {
                        return null;
                    }
                    JsonArray array = found.getAsJsonArray();
                    List<String> out = new ArrayList<>();
                    for (JsonElement item : array) {
                        String text = OwnerLifts.text(item);
                        if (text != null) {
                            out.add(text);
                        }
                    }
                    return out;
                },
                (words, entry) -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    if (words == null || words.isEmpty()) {
                        out.put(leaf, null);
                        return out;
                    }
                    List<Integer> numbers = new ArrayList<>();
                    for (String word : words) {
                        try {
                            numbers.add(Integer.parseInt(word.trim()));
                        } catch (NumberFormatException e) {
                            throw new IllegalArgumentException("'" + word + "' is not a whole number");
                        }
                    }
                    out.put(leaf, numbers);
                    return out;
                });
    }
}
