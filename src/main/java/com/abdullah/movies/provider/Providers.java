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
    public static final String MOVIZLAND = "movizland";
    public static final String FUSHAAR = "fushaar";
    public static final String CIMA4U = "cima4u";
    public static final String TOPCINEMA = "topcinema";
    public static final String TUKTUK = "tuktuk";
    public static final String AKWAM = "akwam";
    public static final String AFLAM = "aflaam";
    public static final String FIVETV = "5tv";
    public static final String PRESSPLAY = "pressplay";
    public static final String CIMAWEBAS = "cimawebas";
    public static final String ARABSEED = "arabsed";
    public static final String EGYBEST = "egybest";

    public static final List<String> ALL = Collections.unmodifiableList(Arrays.asList(
            MOVIESHUB, NETFLIX, PRIME_VIDEO, HOTSTAR, CIMACLUB, WECIMA, MYSEED,
            MOVIZLAND, FUSHAAR, CIMA4U, TOPCINEMA, TUKTUK, AKWAM, AFLAM, FIVETV,
            PRESSPLAY, CIMAWEBAS, ARABSEED, EGYBEST));

    private Providers() {
    }

    public static List<Provider> create(final PluginPreferences preferences,
                                        final String workerBaseUrl,
                                        final String cimaClubUrl,
                                        final String wecimaUrl,
                                        final String mySeedUrl,
                                        final String movizLandUrl,
                                        final String fushaarUrl,
                                        final String cima4uUrl,
                                        final String topCinemaUrl,
                                        final String tukTukUrl,
                                        final String akwamUrl,
                                        final String aflaamUrl,
                                        final String fiveTvUrl,
                                        final String pressPlayUrl,
                                        final String cimaWebasUrl,
                                        final String arabSeedUrl,
                                        final String egyBestUrl) {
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
        if (enabled(preferences, "source_movizland")) {
            providers.add(new MovizLandProvider(movizLandUrl));
        }
        if (enabled(preferences, "source_fushaar")) {
            providers.add(new FushaarProvider(fushaarUrl));
        }
        if (enabled(preferences, "source_cima4u")) {
            providers.add(new Cima4UProvider(cima4uUrl));
        }
        if (enabled(preferences, "source_topcinema")) {
            providers.add(new TopCinemaProvider(topCinemaUrl));
        }
        if (enabled(preferences, "source_tuktuk")) {
            providers.add(new TukTukProvider(tukTukUrl));
        }
        if (enabled(preferences, "source_akwam")) {
            providers.add(new AkwamProvider(akwamUrl));
        }
        if (enabled(preferences, "source_aflaam")) {
            providers.add(new AflaamProvider(aflaamUrl));
        }
        if (enabled(preferences, "source_fivetv")) {
            providers.add(new FiveTvProvider(fiveTvUrl));
        }
        if (enabled(preferences, "source_pressplay")) {
            providers.add(new PressPlayZProvider(pressPlayUrl));
        }
        if (enabled(preferences, "source_cimawebas")) {
            providers.add(new CimaWebasProvider(cimaWebasUrl));
        }
        if (enabled(preferences, "source_arabsed")) {
            providers.add(new ArabSeedProvider(arabSeedUrl));
        }
        if (enabled(preferences, "source_egybest")) {
            providers.add(new EgyBestProvider(egyBestUrl));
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
