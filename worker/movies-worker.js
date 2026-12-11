/**
 * MoviesHub resolver Worker
 * ---------------------------------------------------------------------------
 * Endpoints
 *   GET /search?q=...          -> [{ id, title, poster }]
 *   GET /movie/{tmdbId}       -> { id, tmdbId, imdbId, title, description,
 *                                  poster, duration, streams[], subtitles[] }
 *
 * Environment
 *   TMDB_API_KEY        TMDB v3 API key (or TMDB_BEARER for a v4 token)
 *   TMDB_BEARER         optional TMDB v4 bearer token
 *   CUSTOM_ADDON        Jellyfin config, one of:
 *                         https://jellyfin.example.com|API_KEY
 *                         {"url":"https://...","apiKey":"...","userId":"..."}
 *                         https://jellyfin.example.com   (+ CUSTOM_ADDON_KEY)
 *   CUSTOM_ADDON_KEY    Jellyfin API key when CUSTOM_ADDON is a plain URL
 *   JELLYFIN_URL        alternative to CUSTOM_ADDON
 *   JELLYFIN_API_KEY    alternative to CUSTOM_ADDON_KEY
 *   ARCHIVE_ENABLED     "false" to disable archive.org
 *   ARCHIVE_ROWS        advancedsearch rows (default 50, max 100)
 *   ARCHIVE_MAX_ITEMS   metadata lookups per request (default 12, max 20)
 *   TMDB_LANGUAGE       default "en-US"
 *   SUBTITLE_LIMIT      max subtitles per language (default 3)
 *   JELLYFIN_PROXY      "false" returns a direct Jellyfin URL (leaks the API key)
 *   HLS_SECRET          optional extra HMAC secret for proxy tokens
 *
 * Jellyfin is returned as a single HLS master playlist URL served by this Worker.
 * The Worker proxies playlists and segments, so the Jellyfin API key never reaches
 * the client, and the master keeps every audio track and embedded subtitle.
 */

const TMDB_BASE = "https://api.themoviedb.org/3";
const ARCHIVE_BASE = "https://archive.org";
const OPENSUBTITLES_BASE = "https://opensubtitles-v3.strem.io";
const TMDB_IMAGE_BASE = "https://image.tmdb.org/t/p/w500";

const CORS_HEADERS = {
  "access-control-allow-origin": "*",
  "access-control-allow-methods": "GET, HEAD, OPTIONS",
  "access-control-allow-headers": "content-type, range",
  "access-control-expose-headers": "content-length, content-range, accept-ranges",
  "access-control-max-age": "86400",
};

const REJECTED_EXTRA_TERMS = [
  "trailer", "teaser", "clip", "sample", "commentary", "review", "reaction",
  "riff", "promo", "special", "show", "host", "presents", "drive in",
  "triple feature", "double feature", "marathon", "festival", "interview",
  "behind the scenes", "making of", "fan edit", "rescored", "rescore",
  "re scored", "old time movie", "shock cinema", "b movie mayhem",
  "halloween", "education", "live from", "reinterpretation", "stick figure",
  "podcast", "radio drama", "audiobook", "soundtrack", "score only",
];

const ISO3_TO_ISO1 = {
  ara: "ar", eng: "en", fre: "fr", fra: "fr", spa: "es", ger: "de",
  deu: "de", ita: "it", por: "pt", pob: "pt-BR", rus: "ru", tur: "tr",
  hin: "hi", urd: "ur", jpn: "ja", kor: "ko", chi: "zh", zho: "zh",
  dut: "nl", nld: "nl", pol: "pl", swe: "sv", dan: "da", nor: "no",
  fin: "fi", gre: "el", ell: "el", heb: "he", per: "fa", fas: "fa",
  may: "ms", msa: "ms", ind: "id", tha: "th", vie: "vi", ukr: "uk",
  rum: "ro", ron: "ro", hun: "hu", cze: "cs", ces: "cs", bul: "bg",
  srp: "sr", hrv: "hr", slo: "sk", slk: "sk", slv: "sl", lit: "lt",
  lav: "lv", est: "et", fil: "tl", ben: "bn", tam: "ta", tel: "te",
  mal: "ml", kan: "kn", mar: "mr", guj: "gu", pan: "pa", nep: "ne",
  sin: "si", khm: "km", lao: "lo", mya: "my", geo: "ka", kat: "ka",
  aze: "az", kaz: "kk", uzb: "uz", afr: "af", swa: "sw", amh: "am",
  som: "so", yor: "yo", hau: "ha", ibo: "ig", zul: "zu", alb: "sq",
  arm: "hy", baq: "eu", bur: "my", wel: "cy", ice: "is", mac: "mk",
  mao: "mi", mol: "ro", tib: "bo", scc: "sr", scr: "hr", zht: "zh",
  zhe: "zh", bos: "bs", sqi: "sq", mkd: "mk", nob: "no", nno: "no",
  prs: "fa", kur: "ku", ckb: "ku",
};

export default {
  async fetch(request, env, ctx) {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }
    if (request.method !== "GET" && request.method !== "HEAD") {
      return json({ error: "Method not allowed" }, 405);
    }

    const url = new URL(request.url);
    try {
      if (url.pathname === "/" || url.pathname === "/health") {
        return json({
          ok: true,
          service: "MoviesHub",
          version: "1.2.0",
          jellyfinConfigured: Boolean(parseJellyfinConfig(env)),
          endpoints: ["/search?q=", "/movie/{tmdbId}", "/jellyfin/health"],
        });
      }
      if (url.pathname === "/jellyfin/health") {
        return await handleJellyfinHealth(env);
      }
      if (url.pathname === "/search") {
        return await handleSearch(url, env, ctx);
      }
      const movieMatch = url.pathname.match(/^\/movie\/(\d+)\/?$/);
      if (movieMatch) {
        return await handleMovie(Number(movieMatch[1]), url.origin, env, ctx);
      }
      const hlsMatch = url.pathname.match(/^\/hls\/([A-Za-z0-9._-]+)\/(master\.m3u8|proxy)\/?$/);
      if (hlsMatch) {
        return await handleHls(hlsMatch[1], hlsMatch[2], url, request, env);
      }
      return json({ error: "Not found" }, 404);
    } catch (error) {
      const status = error instanceof HttpError ? error.status : 500;
      console.error("MoviesHub error:", error && error.stack ? error.stack : error);
      return json({ error: error.message || "Internal error" }, status);
    }
  },
};

/* ========================================================================== */
/* Endpoints                                                                  */
/* ========================================================================== */

async function handleSearch(url, env, ctx) {
  const query = (url.searchParams.get("q") || "").trim();
  if (!query) {
    return json([]);
  }

  const cache = getEdgeCache();
  const cacheKey = cache
    ? new Request(`https://cache.movieshub.internal/search?q=${encodeURIComponent(query.toLowerCase())}&lang=${encodeURIComponent(env.TMDB_LANGUAGE || "en-US")}`)
    : null;
  if (cache && cacheKey) {
    const hit = await cache.match(cacheKey);
    if (hit && isCacheFresh(hit, 300)) {
      return hit;
    }
  }

  const data = await tmdb(env, "/search/movie", {
    query,
    include_adult: "false",
    page: "1",
  });

  const results = (Array.isArray(data.results) ? data.results : [])
    .filter((movie) => movie && movie.id)
    .slice(0, 20)
    .map((movie) => {
      const title = movie.title || movie.original_title || "";
      if (!title) {
        return null;
      }
      const year = (movie.release_date || "").slice(0, 4);
      return {
        id: movie.id,
        title: year ? `${title} (${year})` : title,
        poster: movie.poster_path ? `${TMDB_IMAGE_BASE}${movie.poster_path}` : "",
      };
    })
    .filter(Boolean);

  const response = json(results, 200, { "cache-control": "public, max-age=300" });
  if (cache && cacheKey) {
    storeInCache(cache, cacheKey, response, ctx);
  }
  return response;
}

async function handleMovie(tmdbId, origin, env, ctx) {
  const cache = getEdgeCache();
  // Jellyfin responses embed a session token, so never put them in a shared
  // cache. Archive-only responses are stable and safe to cache for a while.
  const cacheKey = cache && !parseJellyfinConfig(env)
    ? new Request(`https://cache.movieshub.internal/movie/${tmdbId}?lang=${encodeURIComponent(env.TMDB_LANGUAGE || "en-US")}`)
    : null;
  if (cache && cacheKey) {
    const hit = await cache.match(cacheKey);
    if (hit && isCacheFresh(hit, 600)) {
      return hit;
    }
  }

  const details = await tmdb(env, `/movie/${tmdbId}`, {
    append_to_response: "external_ids",
  });

  const title = details.title || details.original_title || "Movie";
  const originalTitle = details.original_title || title;
  const year = Number((details.release_date || "").slice(0, 4)) || 0;
  const runtimeMinutes = Number(details.runtime) || 0;
  const imdbId = details.imdb_id || (details.external_ids && details.external_ids.imdb_id) || "";

  const movie = {
    tmdbId,
    imdbId,
    title,
    originalTitle,
    year,
    runtimeMinutes,
    runtimeSeconds: runtimeMinutes * 60,
  };

  // Prefer the configured media server; only fall back to archive.org when it
  // does not have the title. This keeps the quality list short and avoids
  // mixing unrelated rips into a Jellyfin library.
  const jellyfinStream = await resolveJellyfin(env, movie, origin);
  const archiveEnabled = env.ARCHIVE_ENABLED !== "false";
  const [archiveStreams, subtitles] = await Promise.all([
    jellyfinStream || !archiveEnabled
      ? Promise.resolve([])
      : searchArchive(env, movie),
    imdbId ? fetchSubtitles(imdbId, year, env) : Promise.resolve([]),
  ]);

  const streams = [];
  if (jellyfinStream) {
    streams.push(jellyfinStream);
  } else {
    streams.push(...archiveStreams);
  }

  const response = json({
    id: String(tmdbId),
    tmdbId,
    imdbId,
    title,
    description: details.overview || "",
    poster: details.poster_path ? `${TMDB_IMAGE_BASE}${details.poster_path}` : "",
    year,
    runtimeMinutes,
    duration: movie.runtimeSeconds,
    streams,
    subtitles,
    sources: {
      jellyfin: Boolean(jellyfinStream),
      archive: archiveStreams.length,
    },
  }, 200, {
    // A Jellyfin URL carries an API key and a session id, so keep it out of
    // shared caches. Archive-only responses are safe to cache.
    "cache-control": jellyfinStream ? "private, max-age=60" : "public, max-age=600",
  });
  if (cache && cacheKey && !jellyfinStream) {
    storeInCache(cache, cacheKey, response, ctx);
  }
  return response;
}

/* ========================================================================== */
/* TMDB                                                                       */
/* ========================================================================== */

async function tmdb(env, path, params) {
  const key = env.TMDB_API_KEY || env.TMDB_KEY || "";
  const bearer = env.TMDB_BEARER || "";
  if (!key && !bearer) {
    throw new HttpError(500, "TMDB_API_KEY is not configured on the Worker");
  }

  const query = new URLSearchParams({
    language: env.TMDB_LANGUAGE || "en-US",
    ...params,
  });
  if (!bearer) {
    query.set("api_key", key);
  }

  const response = await fetchWithTimeout(`${TMDB_BASE}${path}?${query}`, {
    headers: bearer
      ? { accept: "application/json", authorization: `Bearer ${bearer}` }
      : { accept: "application/json" },
    cf: { cacheTtl: 300, cacheEverything: true },
  }, 12000);

  if (!response.ok) {
    throw new HttpError(
      response.status === 401 ? 500 : 502,
      `TMDB request failed with HTTP ${response.status}`,
    );
  }
  return await response.json();
}

/* ========================================================================== */
/* Jellyfin                                                                   */
/* ========================================================================== */

function parseJellyfinConfig(env) {
  return parseJellyfinConfigDetailed(env).config;
}

function parseJellyfinConfigDetailed(env) {
  let url = env.JELLYFIN_URL || "";
  let apiKey = env.JELLYFIN_API_KEY || env.CUSTOM_ADDON_KEY || "";
  let userId = env.JELLYFIN_USER_ID || "";

  const raw = stripQuotes((env.CUSTOM_ADDON || "").trim());
  if (raw) {
    if (raw.startsWith("{")) {
      try {
        const parsed = JSON.parse(raw);
        url = stripQuotes(parsed.url || parsed.baseUrl || url);
        apiKey = stripQuotes(parsed.apiKey || parsed.key || parsed.token || apiKey);
        userId = stripQuotes(parsed.userId || userId);
      } catch (error) {
        console.warn("CUSTOM_ADDON is not valid JSON:", error.message);
      }
    } else if (raw.includes("|")) {
      const parts = raw.split("|");
      url = stripQuotes(parts[0] || url);
      apiKey = stripQuotes(parts[1] || apiKey);
    } else if (!url) {
      url = raw;
    }
  }

  if (!url) {
    return { config: null, reason: raw ? "invalid_custom_addon" : "missing_url" };
  }
  if (/^http:\/\//i.test(url) && env.JELLYFIN_ALLOW_HTTP === "true") {
    console.warn("Jellyfin is reached over http://; the API key is exposed on that hop");
  } else if (!/^https:\/\//i.test(url)) {
    console.warn("Jellyfin URL must use https:// (or set JELLYFIN_ALLOW_HTTP=true)");
    return { config: null, reason: "url_not_https" };
  }
  if (!apiKey) {
    return { config: null, reason: "missing_api_key" };
  }
  return { config: { url: url.replace(/\/+$/, ""), apiKey, userId }, reason: null };
}

function stripQuotes(value) {
  return String(value || "").trim().replace(/^["']+|["']+$/g, "").trim();
}

function detectScheme(value) {
  const raw = stripQuotes(value || "");
  const match = /^([a-z][a-z0-9+.-]*):\/\//i.exec(raw);
  if (match) {
    return match[1].toLowerCase();
  }
  return raw ? "none" : null;
}

async function resolveJellyfin(env, movie, origin) {
  const config = parseJellyfinConfig(env);
  if (!config) {
    return null;
  }

  try {
    const item = await findJellyfinItem(config, movie);
    if (!item) {
      return null;
    }

    let mediaSourceId = item.MediaSources && item.MediaSources[0] && item.MediaSources[0].Id;
    if (!mediaSourceId) {
      mediaSourceId = await fetchPlaybackInfo(config, item.Id);
    }
    if (!mediaSourceId) {
      return null;
    }

    const sessionId = randomHex(16);
    const directUrl = jellyfinMasterUrl(
      config.url, item.Id, mediaSourceId, config.apiKey, { sessionId },
    );

    let url = directUrl;
    if (env.JELLYFIN_PROXY !== "false") {
      const token = await createHlsToken({
        i: item.Id,
        m: mediaSourceId,
        s: sessionId,
        e: Math.floor(Date.now() / 1000) + 6 * 3600,
      }, env, config.apiKey);
      url = `${origin}/hls/${token}/master.m3u8`;
    } else {
      console.warn("JELLYFIN_PROXY=false leaks the Jellyfin API key to clients");
    }

    return {
      url,
      quality: "auto",
      format: "hls",
      type: "hls_master",
      provider: "jellyfin",
      title: item.Name || movie.title,
    };
  } catch (error) {
    console.warn("Jellyfin resolve failed:", error.message);
    return null;
  }
}

async function handleJellyfinHealth(env) {
  const { config, reason } = parseJellyfinConfigDetailed(env);
  if (!config) {
    return json({
      configured: false,
      ok: false,
      reason,
      hasCustomAddon: Boolean((env.CUSTOM_ADDON || "").trim()),
      customAddonScheme: detectScheme(env.CUSTOM_ADDON),
      allowHttp: env.JELLYFIN_ALLOW_HTTP === "true",
    });
  }

  try {
    const response = await fetchWithTimeout(`${config.url}/System/Info`, {
      headers: {
        accept: "application/json",
        "X-Emby-Token": config.apiKey,
      },
    }, 8000);
    return json({
      configured: true,
      ok: response.ok,
      status: response.status,
      allowHttp: env.JELLYFIN_ALLOW_HTTP === "true",
    });
  } catch (error) {
    return json({
      configured: true,
      ok: false,
      error: "unreachable",
    });
  }
}

async function findJellyfinItem(config, movie) {
  const terms = [movie.title];
  if (movie.originalTitle && movie.originalTitle !== movie.title) {
    terms.push(movie.originalTitle);
  }

  for (const term of terms) {
    const item = await findJellyfinItemByTerm(config, movie, term);
    if (item) {
      return item;
    }
  }
  return null;
}

async function findJellyfinItemByTerm(config, movie, term) {
  const query = new URLSearchParams({
    Recursive: "true",
    IncludeItemTypes: "Movie",
    Fields: "ProviderIds,ProductionYear,MediaSources,Path",
    Limit: "20",
    searchTerm: term,
    api_key: config.apiKey,
  });
  if (config.userId) {
    query.set("userId", config.userId);
  }

  const response = await fetchWithTimeout(`${config.url}/Items?${query}`, {
    headers: { accept: "application/json" },
  }, 10000);
  if (!response.ok) {
    return null;
  }

  const data = await response.json();
  const items = Array.isArray(data.Items) ? data.Items : [];

  let best = null;
  let bestScore = 0;
  for (const item of items) {
    const score = scoreJellyfinItem(item, movie);
    if (score > bestScore) {
      best = item;
      bestScore = score;
    }
  }
  if (!best || bestScore < 40) {
    return null;
  }

  if (!best.MediaSources || !best.MediaSources.length) {
    const details = await fetchJellyfinItem(config, best.Id);
    if (details) {
      best = { ...best, ...details };
    }
  }
  return best;
}

function scoreJellyfinItem(item, movie) {
  let score = 0;
  const title = item.Name || "";
  if (movie.imdbId && item.ProviderIds && item.ProviderIds.Imdb === movie.imdbId) {
    score += 100;
  }
  if (item.ProviderIds && item.ProviderIds.Tmdb
      && String(item.ProviderIds.Tmdb) === String(movie.tmdbId)) {
    score += 100;
  }

  const titleMatch = titleMatches(title, movie)
    || (movie.originalTitle
      && titleMatches(title, { title: movie.originalTitle }));
  if (titleMatch) {
    score += 40;
  }

  if (item.ProductionYear && movie.year) {
    if (Math.abs(Number(item.ProductionYear) - movie.year) <= 1) {
      score += 20;
    } else if (titleMatch) {
      score -= 30;
    }
  }
  return score;
}

async function fetchJellyfinItem(config, itemId) {
  const query = new URLSearchParams({
    Fields: "ProviderIds,ProductionYear,MediaSources,Path",
    api_key: config.apiKey,
  });
  if (config.userId) {
    query.set("userId", config.userId);
  }
  const response = await fetchWithTimeout(
    `${config.url}/Items/${encodeURIComponent(itemId)}?${query}`,
    { headers: { accept: "application/json" } },
    10000,
  );
  return response.ok ? await response.json() : null;
}

async function fetchPlaybackInfo(config, itemId) {
  const query = new URLSearchParams({ api_key: config.apiKey });
  if (config.userId) {
    query.set("userId", config.userId);
  }
  const response = await fetchWithTimeout(
    `${config.url}/Items/${encodeURIComponent(itemId)}/PlaybackInfo?${query}`,
    {
      method: "POST",
      headers: { accept: "application/json", "content-type": "application/json" },
      body: "{}",
    },
    15000,
  );
  if (!response.ok) {
    return null;
  }
  const data = await response.json();
  const source = data.MediaSources && data.MediaSources[0];
  return source ? source.Id : null;
}

function jellyfinMasterUrl(baseUrl, itemId, mediaSourceId, apiKey, options) {
  const opts = options || {};
  const query = new URLSearchParams({
    MediaSourceId: mediaSourceId,
    api_key: apiKey,
    PlaySessionId: opts.sessionId || randomHex(16),
    DeviceId: "movieshub-worker",
    VideoCodec: "h264",
    AudioCodec: "aac",
    SegmentContainer: "ts",
    MinSegments: "1",
    BreakOnNonKeyFrames: "True",
    RequireAvc: "true",
    TranscodingMaxAudioChannels: "2",
  });
  if (opts.height) {
    query.set("VideoHeight", String(opts.height));
  }
  if (opts.bitrate) {
    query.set("VideoBitrate", String(opts.bitrate));
    query.set("MaxStreamingBitrate", String(opts.bitrate));
  }
  if (opts.audioBitrate) {
    query.set("AudioBitrate", String(opts.audioBitrate));
  }
  return `${baseUrl}/Videos/${encodeURIComponent(itemId)}/master.m3u8?${query}`;
}

/* ========================================================================== */
/* Secure Jellyfin HLS proxy                                                  */
/* ========================================================================== */

async function handleHls(token, action, url, request, env) {
  const config = parseJellyfinConfig(env);
  if (!config) {
    return new Response("Jellyfin is not configured", { status: 404, headers: CORS_HEADERS });
  }

  const payload = await verifyHlsToken(token, env, config.apiKey);
  if (!payload || (payload.e && payload.e < Math.floor(Date.now() / 1000))) {
    return new Response("Invalid or expired stream token", { status: 403, headers: CORS_HEADERS });
  }

  try {
    if (action === "master.m3u8") {
      const masterUrl = jellyfinMasterUrl(
        config.url,
        payload.i,
        payload.m,
        config.apiKey,
        { sessionId: payload.s },
      );
      return await hlsPlaylistResponse(masterUrl, token, config);
    }

    const raw = url.searchParams.get("u");
    const upstream = safeUpstreamUrl(raw, config);
    if (!upstream) {
      return new Response("Invalid upstream URL", { status: 400, headers: CORS_HEADERS });
    }
    return await hlsUpstreamResponse(upstream, token, config, request);
  } catch (error) {
    console.warn("HLS proxy failed:", error.message);
    return new Response("Upstream stream failed", { status: 502, headers: CORS_HEADERS });
  }
}

async function hlsPlaylistResponse(upstreamUrl, token, config) {
  const response = await fetchWithTimeout(upstreamUrl, {
    headers: { accept: "application/vnd.apple.mpegurl, application/x-mpegURL, */*" },
  }, 15000);

  if (!response.ok) {
    return new Response("Jellyfin playlist failed", {
      status: response.status === 401 ? 502 : response.status,
      headers: CORS_HEADERS,
    });
  }

  const finalUrl = new URL(response.url || upstreamUrl);
  if (!sameJellyfinOrigin(finalUrl, config)) {
    return new Response("Playlist left the Jellyfin origin", {
      status: 502,
      headers: CORS_HEADERS,
    });
  }

  const text = await response.text();
  if (!text.trimStart().startsWith("#EXTM3U")) {
    return new Response("Jellyfin returned an invalid playlist", {
      status: 502,
      headers: CORS_HEADERS,
    });
  }

  return new Response(rewritePlaylist(text, finalUrl.toString(), token), {
    headers: {
      ...CORS_HEADERS,
      "content-type": "application/vnd.apple.mpegurl",
      "cache-control": "no-store",
    },
  });
}

async function hlsUpstreamResponse(upstream, token, config, request) {
  ensureApiKey(upstream, config.apiKey);

  const headers = { accept: request.headers.get("accept") || "*/*" };
  const range = request.headers.get("range");
  if (range) {
    headers.range = range;
  }

  const response = await fetchWithTimeout(upstream.toString(), {
    headers,
    redirect: "follow",
  }, 20000);

  if (!response.ok && response.status !== 206) {
    return new Response("Jellyfin segment failed", {
      status: response.status === 401 ? 502 : response.status,
      headers: CORS_HEADERS,
    });
  }

  const finalUrl = new URL(response.url || upstream.toString());
  if (!sameJellyfinOrigin(finalUrl, config)) {
    return new Response("Upstream left the Jellyfin origin", {
      status: 502,
      headers: CORS_HEADERS,
    });
  }

  const contentType = response.headers.get("content-type") || "";
  const isPlaylist = /mpegurl/i.test(contentType)
    || /\.m3u8$/i.test(finalUrl.pathname);

  if (isPlaylist) {
    const text = await response.text();
    return new Response(rewritePlaylist(text, finalUrl.toString(), token), {
      headers: {
        ...CORS_HEADERS,
        "content-type": "application/vnd.apple.mpegurl",
        "cache-control": "no-store",
      },
    });
  }

  const passthrough = [
    "content-type",
    "content-length",
    "content-range",
    "accept-ranges",
    "last-modified",
    "etag",
  ];
  const outHeaders = {
    ...CORS_HEADERS,
    "cache-control": "private, max-age=3600",
  };
  for (const name of passthrough) {
    const value = response.headers.get(name);
    if (value) {
      outHeaders[name] = value;
    }
  }

  return new Response(response.body, {
    status: response.status,
    headers: outHeaders,
  });
}

function rewritePlaylist(text, baseUrl, token) {
  return text.split(/\r?\n/).map((line) => {
    if (!line) {
      return line;
    }
    if (line.startsWith("#")) {
      return line.replace(/URI="([^"]+)"/g, (match, uri) => {
        const absolute = resolveUrl(uri, baseUrl);
        return absolute ? `URI="${proxyUrl(token, absolute)}"` : match;
      });
    }
    const absolute = resolveUrl(line.trim(), baseUrl);
    return absolute ? proxyUrl(token, absolute) : line;
  }).join("\n");
}

function proxyUrl(token, absoluteUrl) {
  const clean = new URL(absoluteUrl);
  for (const key of ["api_key", "ApiKey", "X-Emby-Token", "apikey"]) {
    clean.searchParams.delete(key);
  }
  return `/hls/${token}/proxy?u=${base64UrlEncode(clean.toString())}`;
}

function resolveUrl(value, baseUrl) {
  try {
    return new URL(value, baseUrl).toString();
  } catch (error) {
    return null;
  }
}

function safeUpstreamUrl(raw, config) {
  if (!raw) {
    return null;
  }
  try {
    const upstream = new URL(new TextDecoder().decode(base64UrlDecode(raw)));
    if (upstream.protocol !== "https:" || !sameJellyfinOrigin(upstream, config)) {
      return null;
    }
    return upstream;
  } catch (error) {
    return null;
  }
}

function sameJellyfinOrigin(candidate, config) {
  try {
    const base = new URL(config.url);
    return candidate.protocol === "https:"
      && candidate.host === base.host
      && (base.pathname === "/"
        || candidate.pathname === base.pathname.replace(/\/$/, "")
        || candidate.pathname.startsWith(`${base.pathname.replace(/\/$/, "")}/`));
  } catch (error) {
    return false;
  }
}

function ensureApiKey(url, apiKey) {
  if (!url.searchParams.has("api_key")) {
    url.searchParams.set("api_key", apiKey);
  }
}

async function createHlsToken(payload, env, fallbackSecret) {
  const body = base64UrlEncode(JSON.stringify(payload));
  const secret = env.HLS_SECRET || fallbackSecret;
  if (!secret) {
    return body;
  }
  const signature = await hmacSign(body, secret);
  return `${body}.${base64UrlEncode(signature)}`;
}

async function verifyHlsToken(token, env, fallbackSecret) {
  const [body, signature] = String(token).split(".");
  if (!body) {
    return null;
  }

  const secret = env.HLS_SECRET || fallbackSecret;
  if (secret) {
    if (!signature) {
      return null;
    }
    const valid = await hmacVerify(body, signature, secret);
    if (!valid) {
      return null;
    }
  }

  try {
    return JSON.parse(new TextDecoder().decode(base64UrlDecode(body)));
  } catch (error) {
    return null;
  }
}

async function hmacSign(value, secret) {
  const key = await importHmacKey(secret);
  const signature = await crypto.subtle.sign(
    "HMAC",
    key,
    new TextEncoder().encode(value),
  );
  return new Uint8Array(signature);
}

async function hmacVerify(value, signature, secret) {
  try {
    const key = await importHmacKey(secret);
    return await crypto.subtle.verify(
      "HMAC",
      key,
      base64UrlDecode(signature),
      new TextEncoder().encode(value),
    );
  } catch (error) {
    return false;
  }
}

async function importHmacKey(secret) {
  return crypto.subtle.importKey(
    "raw",
    new TextEncoder().encode(secret),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign", "verify"],
  );
}

function base64UrlEncode(value) {
  const bytes = typeof value === "string" ? new TextEncoder().encode(value) : value;
  let binary = "";
  for (const byte of bytes) {
    binary += String.fromCharCode(byte);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function base64UrlDecode(value) {
  const padding = value.length % 4 ? "=".repeat(4 - (value.length % 4)) : "";
  const binary = atob(value.replace(/-/g, "+").replace(/_/g, "/") + padding);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

/* ========================================================================== */
/* archive.org                                                                */
/* ========================================================================== */

async function searchArchive(env, movie) {
  const rows = clampInt(env.ARCHIVE_ROWS, 50, 1, 100);
  const maxItems = clampInt(env.ARCHIVE_MAX_ITEMS, 12, 1, 20);

  const titles = [movie.title];
  if (movie.originalTitle && movie.originalTitle !== movie.title) {
    titles.push(movie.originalTitle);
  }

  const queries = [];
  for (const title of titles) {
    queries.push(`title:("${cleanLucene(title)}") AND mediatype:(movies)`);

    // The exact phrase misses titles with a leading article or reordered words.
    // A loose AND query widens recall; local title/year filters remove noise.
    const tokens = titleTokens(title).map(cleanLucene).filter(Boolean);
    if (tokens.length > 1) {
      const clause = tokens.map((token) => `title:(${token})`).join(" AND ");
      queries.push(`${clause} AND mediatype:(movies)`);
    }
  }

  const docsById = new Map();
  await Promise.all(queries.map(async (query) => {
    const docs = await archiveSearch(query, rows);
    for (const doc of docs) {
      if (doc && doc.identifier) {
        docsById.set(doc.identifier, doc);
      }
    }
  }));

  const candidates = [...docsById.values()]
    .filter((doc) => isArchiveCandidate(doc, movie))
    .slice(0, maxItems);

  // archive.org metadata can be very slow for a few items. Fetch candidates in
  // parallel but stop waiting after a deadline and use whatever arrived; this
  // keeps first-open latency bounded instead of hanging on one bad item.
  const results = new Array(candidates.length).fill(null);
  const pending = candidates.map(async (doc, index) => {
    results[index] = await archiveMetadata(doc.identifier);
  });
  await Promise.race([
    Promise.allSettled(pending),
    new Promise((resolve) => setTimeout(resolve, 6000)),
  ]);

  const streams = [];
  results.forEach((value, index) => {
    if (!value) {
      return;
    }
    streams.push(...extractArchiveStreams(candidates[index], value, movie));
  });

  return pickBestStreams(streams, movie.runtimeSeconds);
}

async function archiveSearch(query, rows) {
  const params = new URLSearchParams();
  params.set("q", query);
  for (const field of ["identifier", "title", "year", "date", "downloads"]) {
    params.append("fl[]", field);
  }
  params.append("sort[]", "downloads desc");
  params.set("rows", String(rows));
  params.set("page", "1");
  params.set("output", "json");

  try {
    const response = await fetchWithTimeout(
      `${ARCHIVE_BASE}/advancedsearch.php?${params}`,
      {
        headers: { accept: "application/json" },
        cf: { cacheTtl: 21600, cacheEverything: true },
      },
      12000,
    );
    if (!response.ok) {
      return [];
    }
    const data = await response.json();
    return (data.response && Array.isArray(data.response.docs))
      ? data.response.docs
      : [];
  } catch (error) {
    console.warn("archive.org search failed:", error.message);
    return [];
  }
}

async function archiveMetadata(identifier) {
  try {
    const response = await fetchWithTimeout(
      `${ARCHIVE_BASE}/metadata/${encodeURIComponent(identifier)}`,
      {
        headers: { accept: "application/json" },
        cf: { cacheTtl: 21600, cacheEverything: true },
      },
      12000,
    );
    if (!response.ok) {
      return null;
    }
    return await response.json();
  } catch (error) {
    return null;
  }
}

function isArchiveCandidate(doc, movie) {  const title = String(doc.title || "");
  if (!title || title.length > 300) {
    return false;
  }
  if (hasRejectedExtraTerm(title, movie)) {
    return false;
  }
  if (!titleMatches(title, movie)) {
    return false;
  }
  if (!yearMatches(title, movie.year, doc.year || doc.date)) {
    return false;
  }
  if (hasSequelMarker(title, movie)) {
    return false;
  }
  return true;
}

function extractArchiveStreams(doc, meta, movie) {
  if (!meta || meta.is_dark || meta.metadata && meta.metadata["access-restricted-item"] === "true") {
    return [];
  }

  const itemRuntime = parseDurationSeconds(meta.metadata && meta.metadata.runtime);
  const streams = [];

  for (const file of meta.files || []) {
    if (!file || !file.name || file.private === "true") {
      continue;
    }

    const format = videoFormat(file);
    if (!format) {
      continue;
    }

    const height = heightOf(file);
    if (height > 1080 || (height > 0 && height < 200)) {
      continue;
    }

    const length = parseDurationSeconds(file.length) || itemRuntime;
    if (!durationMatches(length, movie.runtimeSeconds)) {
      continue;
    }

    const label = qualityLabel(height);
    streams.push({
      url: `${ARCHIVE_BASE}/download/${encodeURIComponent(doc.identifier)}/${encodePath(file.name)}`,
      quality: label,
      format,
      type: "progressive",
      provider: "archive.org",
      page: `${ARCHIVE_BASE}/details/${encodeURIComponent(doc.identifier)}`,
      duration: Math.round(length),
      height,
      source: file.source || "",
      size: Number(file.size) || 0,
      name: file.name,
      identifier: doc.identifier,
    });
  }

  return streams;
}

function pickBestStreams(streams, targetSeconds) {
  const best = new Map();

  for (const stream of streams) {
    const score = streamScore(stream, targetSeconds);
    const current = best.get(stream.quality);
    if (!current || score > current.score) {
      best.set(stream.quality, { ...stream, score });
    }
  }

  return [...best.values()]
    .sort((a, b) => heightRank(b.quality) - heightRank(a.quality))
    .slice(0, 5)
    .map(({ score, height, source, size, name, identifier, ...stream }) => stream);
}

function streamScore(stream, targetSeconds) {
  let score = 0;
  if (stream.format === "mp4") {
    score += 50;
  } else if (stream.format === "webm") {
    score += 40;
  }
  if (stream.source === "original") {
    score += 8;
  }
  const name = String(stream.name || "").toLowerCase();
  if (name.includes(".ia.mp4")) {
    score -= 6;
  }
  if (/remaster|restor|blu.?ray|1080p|720p/.test(name)) {
    score += 2;
  }
  score += Math.log10(Math.max(1, stream.size));
  if (targetSeconds) {
    score -= Math.abs(stream.duration - targetSeconds) / 1000;
  }
  return score;
}

function heightRank(quality) {
  const match = String(quality).match(/(\d{3,4})/);
  return match ? Number(match[1]) : 0;
}

/* ========================================================================== */
/* Opening titles / subtitles                                                 */
/* ========================================================================== */

async function fetchSubtitles(imdbId, movieYear, env) {
  const base = env.OPENSUBTITLES_URL || OPENSUBTITLES_BASE;
  const limit = clampInt(env.SUBTITLE_LIMIT, 3, 1, 10);

  try {
    const response = await fetchWithTimeout(
      `${base}/subtitles/movie/${encodeURIComponent(imdbId)}.json`,
      { headers: { accept: "application/json" }, cf: { cacheTtl: 3600, cacheEverything: true } },
      12000,
    );
    if (!response.ok) {
      return [];
    }

    const data = await response.json();
    const list = Array.isArray(data.subtitles) ? data.subtitles : [];
    const scored = [];
    const seen = new Set();

    for (const subtitle of list) {
      if (!subtitle || !subtitle.url || !/^https:\/\//i.test(subtitle.url)) {
        continue;
      }
      if (seen.has(subtitle.url)) {
        continue;
      }

      const language = normalizeLanguage(subtitle.lang);
      if (!language) {
        continue;
      }

      const releaseYears = yearsIn(
        `${subtitle.movieReleaseName || ""} ${subtitle.subtitleFileName || ""}`,
      );
      if (releaseYears.length && movieYear
          && !releaseYears.some((value) => Math.abs(value - movieYear) <= 1)) {
        continue;
      }

      seen.add(subtitle.url);
      let score = 0;
      if (releaseYears.some((value) => value === movieYear)) {
        score += 5;
      }
      if (/blu.?ray|brrip|web.?rip|web.?dl|hdrip/i.test(subtitle.movieReleaseName || "")) {
        score += 2;
      }
      if (String(subtitle.SubEncoding || "").toUpperCase() === "ASCII") {
        score += 1;
      }
      if (String(subtitle.m || "") === "i") {
        score += 1;
      }

      scored.push({
        url: subtitle.url,
        lang: language,
        format: "srt",
        score,
        id: subtitle.id,
        name: subtitle.subtitleFileName || "",
      });
    }

    const perLanguage = new Map();
    for (const subtitle of scored) {
      const bucket = perLanguage.get(subtitle.lang) || [];
      bucket.push(subtitle);
      perLanguage.set(subtitle.lang, bucket);
    }

    const output = [];
    for (const [language, bucket] of perLanguage) {
      bucket.sort((a, b) => b.score - a.score);
      output.push(...bucket.slice(0, limit).map(({ score, ...subtitle }) => subtitle));
    }

    return output.sort((a, b) => languageRank(a.lang) - languageRank(b.lang));
  } catch (error) {
    console.warn("OpenSubtitles lookup failed:", error.message);
    return [];
  }
}

function languageRank(language) {
  if (language === "ar") return 0;
  if (language === "en") return 1;
  return 10;
}

/* ========================================================================== */
/* Shared helpers                                                             */
/* ========================================================================== */

function normalizeTitle(value) {
  return String(value || "")
    .toLowerCase()
    .normalize("NFKD")
    .replace(/[\u0300-\u036f]/g, "")
    .replace(/&/g, " and ")
    .replace(/[^a-z0-9]+/g, " ")
    .trim();
}

function titleTokens(value) {
  return normalizeTitle(value)
    .split(" ")
    .filter((token) => token
      && !["the", "a", "an", "of", "and", "in", "on", "to", "for", "with"].includes(token));
}

function yearsIn(value) {
  return [...String(value || "").matchAll(/\b(18|19|20)\d{2}\b/g)]
    .map((match) => Number(match[0]));
}

function titleMatches(itemTitle, movie) {
  const itemTokens = titleTokens(itemTitle);
  const movieTokens = titleTokens(movie.title);
  if (!movieTokens.length || !itemTokens.length) {
    return false;
  }
  const hits = movieTokens.filter((token) => itemTokens.includes(token)).length;
  if (hits / movieTokens.length < 0.8) {
    return false;
  }
  if (movieTokens.length <= 2
      && !normalizeTitle(itemTitle).includes(normalizeTitle(movie.title))) {
    return false;
  }
  return true;
}

function yearMatches(itemTitle, movieYear, metaYear) {
  if (!movieYear) {
    return true;
  }
  const years = yearsIn(itemTitle);
  if (years.length) {
    return years.some((year) => Math.abs(year - movieYear) <= 1);
  }
  // Many archive items omit the year from the title but expose it in metadata.
  const fallback = Number(String(metaYear || "").slice(0, 4));
  if (fallback >= 1880 && fallback <= 2100) {
    return Math.abs(fallback - movieYear) <= 1;
  }
  return true;
}

function hasRejectedExtraTerm(itemTitle, movie) {
  const item = normalizeTitle(itemTitle);
  const itemWords = item.split(" ");
  const movieTitle = normalizeTitle(movie.title);
  return REJECTED_EXTRA_TERMS.some((term) => {
    const normalized = normalizeTitle(term);
    if (!normalized || movieTitle.includes(normalized)) {
      return false;
    }
    // Match whole words for single-word terms so "Showgirls" is not treated as
    // a TV "show", while still matching multi-word phrases as substrings.
    return normalized.includes(" ")
      ? item.includes(normalized)
      : itemWords.includes(normalized);
  });
}

function hasSequelMarker(itemTitle, movie) {
  let extra = normalizeTitle(itemTitle).replace(normalizeTitle(movie.title), " ");
  if (movie.originalTitle && movie.originalTitle !== movie.title) {
    extra = extra.replace(normalizeTitle(movie.originalTitle), " ");
  }
  extra = extra.replace(/\b(18|19|20)\d{2}\b/g, " ");
  return /(^|\s)(ii|iii|iv|part\s*\d+|chapter\s*\d+|\d{1,2})(\s|$)/.test(extra);
}

function cleanLucene(value) {
  return String(value || "").replace(/["\\]/g, " ").trim();
}

function videoFormat(file) {
  const name = String(file.name || "").toLowerCase();
  const format = String(file.format || "").toLowerCase();

  // Matroska/OGV/AVI are intentionally skipped: the bundled ExoPlayer cannot
  // reliably decode their audio codecs, so a 1080p MKV would often play muted.
  if (/\.(mkv|ogv|avi|wmv|flv|mov|mpg|mpeg|ts)$/.test(name)) {
    return "";
  }
  if (/\.(mp4|m4v)$/.test(name)) {
    return "mp4";
  }
  if (/\.webm$/.test(name)) {
    return "webm";
  }
  if (!/\.\w{2,5}$/.test(name)) {
    if (format === "mpeg4" || format === "h.264" || format === "h.264 ia"
        || format === "512kb mpeg4") {
      return "mp4";
    }
    if (format.includes("webm")) {
      return "webm";
    }
  }
  return "";
}

function heightOf(file) {
  const metadataHeight = parseInt(file.height, 10);
  if (metadataHeight > 0) {
    return metadataHeight;
  }
  const match = String(file.name || "").match(/(\d{3,4})p/i);
  return match ? Number(match[1]) : 0;
}

function qualityLabel(height) {
  if (height >= 1000) return "1080p";
  if (height >= 700) return "720p";
  if (height >= 400) return "480p";
  if (height >= 300) return "360p";
  if (height >= 200) return "240p";
  return "auto";
}

function durationMatches(length, targetSeconds) {
  if (!length || length <= 0) {
    return false;
  }
  if (!targetSeconds) {
    return length >= 20 * 60 && length <= 4 * 3600;
  }
  const tolerance = Math.max(150, targetSeconds * 0.05);
  return Math.abs(length - targetSeconds) <= tolerance;
}

/**
 * Convert archive.org / TMDB style durations to seconds.
 * Supports: 6912.81, "6912.81", "1:55:12", "96:00", "PT1H36M4S",
 * "1h 36m", "96 min".
 */
function parseDurationSeconds(value) {
  if (value === null || value === undefined) {
    return 0;
  }
  if (typeof value === "number") {
    return value > 0 ? value : 0;
  }

  const text = String(value).trim();
  if (!text) {
    return 0;
  }

  if (/^\d+(\.\d+)?$/.test(text)) {
    return Number(text);
  }

  const iso = text.match(/^PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?$/i);
  if (iso) {
    return Number(iso[1] || 0) * 3600
      + Number(iso[2] || 0) * 60
      + Number(iso[3] || 0);
  }

  const words = text.match(/^(?:(\d+)\s*h)?\s*(?:(\d+)\s*m(?:in)?)?\s*(?:(\d+)\s*s)?$/i);
  if (words && (words[1] || words[2] || words[3])) {
    return Number(words[1] || 0) * 3600
      + Number(words[2] || 0) * 60
      + Number(words[3] || 0);
  }

  const parts = text.split(":").map((part) => Number(part.trim()));
  if (parts.some((part) => !Number.isFinite(part))) {
    return 0;
  }
  if (parts.length === 2) {
    return parts[0] * 60 + parts[1];
  }
  if (parts.length === 3) {
    return parts[0] * 3600 + parts[1] * 60 + parts[2];
  }
  return 0;
}

function normalizeLanguage(raw) {
  if (!raw) {
    return null;
  }
  const tag = String(raw).trim().toLowerCase().replace(/_/g, "-");
  if (!tag) {
    return null;
  }

  const parts = tag.split("-");
  let language = parts[0];
  if (ISO3_TO_ISO1[language]) {
    language = ISO3_TO_ISO1[language];
  }

  // "pt-BR" from pob: keep the useful region, but validate both pieces.
  if (language.includes("-")) {
    return language;
  }
  if (!/^[a-z]{2,3}$/.test(language)) {
    return null;
  }
  if (parts.length > 1 && /^[a-z]{2,4}$/.test(parts[1])) {
    return `${language}-${parts[1]}`;
  }
  return language;
}

function encodePath(path) {
  return String(path)
    .split("/")
    .map((part) => encodeURIComponent(part))
    .join("/");
}

function randomHex(length) {
  const bytes = new Uint8Array(length / 2);
  crypto.getRandomValues(bytes);
  return [...bytes].map((byte) => byte.toString(16).padStart(2, "0")).join("");
}

function clampInt(value, fallback, min, max) {
  const parsed = parseInt(value, 10);
  if (!Number.isFinite(parsed)) {
    return fallback;
  }
  return Math.min(max, Math.max(min, parsed));
}

async function fetchWithTimeout(url, options, timeoutMs) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs || 10000);
  try {
    return await fetch(url, { ...options, signal: controller.signal });
  } finally {
    clearTimeout(timer);
  }
}

function json(data, status, extraHeaders) {
  return new Response(JSON.stringify(data), {
    status: status || 200,
    headers: {
      ...CORS_HEADERS,
      "content-type": "application/json; charset=utf-8",
      ...(extraHeaders || {}),
    },
  });
}

function getEdgeCache() {
  try {
    return typeof caches !== "undefined" && caches.default ? caches.default : null;
  } catch (error) {
    return null;
  }
}

function isCacheFresh(response, maxAgeSeconds) {
  const cachedAt = Number(response.headers.get("x-cached-at") || 0);
  return cachedAt > 0 && (Date.now() / 1000 - cachedAt) <= maxAgeSeconds;
}

function storeInCache(cache, key, response, ctx) {
  const headers = new Headers(response.headers);
  headers.set("x-cached-at", String(Math.floor(Date.now() / 1000)));
  const copy = response.clone().arrayBuffer().then((body) => new Response(body, {
    status: response.status,
    headers,
  }));
  const write = copy.then((stored) => cache.put(key, stored)).catch(() => {});
  if (ctx && typeof ctx.waitUntil === "function") {
    ctx.waitUntil(write);
  }
}

class HttpError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}
