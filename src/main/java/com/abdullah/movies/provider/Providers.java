package com.abdullah.movies.provider;

import org.schabi.newpipe.extractor.plugin.PluginPreferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Builds the enabled provider list from the plugin settings. */
public final class Providers {

    public static final String MOVIESHUB = "movieshub";
    public static final String NETFLIX = "netflix";
    public static final String PRIME_VIDEO = "primevideo";
    public static final String HOTSTAR = "hotstar";
    public static final String CIMACLUB = "cimaclub";
    public static final String WECIMA = "wecima";
    public static final String MYSEED = "myseed";

    public static final List<String> ALL = Collections.unmodifiableList(Arrays.asList(
            MOVIESHUB, NETFLIX, PRIME_VIDEO, HOTSTAR, CIMACLUB, WECIMA, MYSEED));

    private Providers() {
    }

    public static List<Provider> create(final PluginPreferences preferences,
                                        final String workerBaseUrl,
                                        final String cimaClubUrl,
                                        final String wecimaUrl,
                                        final String mySeedUrl) {
        // Plugin API 1.1 only offers string/boolean settings, so every source is a switch.
        // The manifest defaults all of them to true; the null check keeps a host without
        // preferences (tests, a fresh install) fully enabled.
        final List<Provider> providers = new ArrayList<>();
        if (enabled(preferences, "source_movieshub")) {
            providers.add(new MoviesHubProvider(workerBaseUrl));
        }
        if (enabled(preferences, "source_netflix")) {
            providers.add(new NetMirrorProvider(NETFLIX, "Netflix", "nf"));
        }
        if (enabled(preferences, "source_primevideo")) {
            providers.add(new NetMirrorProvider(PRIME_VIDEO, "Prime Video", "pv"));
        }
        if (enabled(preferences, "source_hotstar")) {
            providers.add(new NetMirrorProvider(HOTSTAR, "Hotstar", "hs"));
        }
        if (enabled(preferences, "source_cimaclub")) {
            providers.add(new CimaClubProvider(cimaClubUrl));
        }
        if (enabled(preferences, "source_wecima")) {
            providers.add(new WecimaProvider(wecimaUrl));
        }
        if (enabled(preferences, "source_myseed")) {
            providers.add(new MySeedProvider(mySeedUrl));
        }
        return Collections.unmodifiableList(providers);
    }

    private static boolean enabled(final PluginPreferences preferences, final String key) {
        return preferences == null || preferences.getBoolean(key);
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
