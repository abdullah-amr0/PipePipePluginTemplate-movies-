package com.abdullah.movies.provider;

import org.schabi.newpipe.extractor.plugin.PluginPreferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Builds the enabled provider list from the plugin settings. */
public final class Providers {

    public static final String MOVIESHUB = "movieshub";
    public static final String NETFLIX = "netflix";
    public static final String PRIME_VIDEO = "primevideo";
    public static final String HOTSTAR = "hotstar";
    public static final String CIMACLUB = "cimaclub";

    public static final List<String> ALL = Collections.unmodifiableList(Arrays.asList(
            MOVIESHUB, NETFLIX, PRIME_VIDEO, HOTSTAR, CIMACLUB));

    private Providers() {
    }

    public static List<Provider> create(final PluginPreferences preferences,
                                        final String workerBaseUrl,
                                        final String cimaClubUrl) {
        Set<String> enabled = preferences == null
                ? new LinkedHashSet<String>() : preferences.getStringSet("sources");
        if (enabled == null || enabled.isEmpty()) {
            enabled = new LinkedHashSet<>(ALL);
        }

        final List<Provider> providers = new ArrayList<>();
        if (enabled.contains(MOVIESHUB)) {
            providers.add(new MoviesHubProvider(workerBaseUrl));
        }
        if (enabled.contains(NETFLIX)) {
            providers.add(new NetMirrorProvider(NETFLIX, "Netflix", "nf"));
        }
        if (enabled.contains(PRIME_VIDEO)) {
            providers.add(new NetMirrorProvider(PRIME_VIDEO, "Prime Video", "pv"));
        }
        if (enabled.contains(HOTSTAR)) {
            providers.add(new NetMirrorProvider(HOTSTAR, "Hotstar", "hs"));
        }
        if (enabled.contains(CIMACLUB)) {
            providers.add(new CimaClubProvider(cimaClubUrl));
        }

        // A search screen with no source is useless; fall back to the always available one.
        if (providers.isEmpty()) {
            providers.add(new MoviesHubProvider(workerBaseUrl));
        }
        return Collections.unmodifiableList(providers);
    }

    public static Provider find(final List<Provider> providers, final String id) {
        if (providers == null || id == null) {
            return null;
        }
        for (final Provider provider : providers) {
            if (id.equals(provider.id())) {
                return provider;
            }
        }
        return null;
    }
}
