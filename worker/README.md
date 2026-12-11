# MoviesHub Resolver Worker

وسيط Cloudflare Worker يربط إضافة **MoviesHub** لـ PipePipe بـ TMDB و OpenSubtitles و archive.org و Jellyfin.

## المسارات

| المسار | الوصف |
| --- | --- |
| `GET /` أو `/health` | فحص سريع للخدمة |
| `GET /jellyfin/health` | هل إعداد Jellyfin صالح ومتصل؟ يعيد `reason` عند الفشل (`missing_url`, `missing_api_key`, `url_not_https`, `invalid_custom_addon`) دون كشف أي سر |
| `GET /search?q=...` | بحث TMDB، يعيد مصفوفة JSON مباشرة |
| `GET /movie/{tmdbId}` | تفاصيل الفيلم + `streams` + `subtitles` + `duration` |
| `GET /hls/{token}/master.m3u8` | HLS master من Jellyfin عبر وسيط موقّع |
| `GET /hls/{token}/proxy?u=...` | وسيط مقاطع/قوائم HLS (داخلي) |

مثال استجابة `/movie/10331`:

```json
{
  "id": "10331",
  "tmdbId": 10331,
  "imdbId": "tt0063350",
  "title": "Night of the Living Dead",
  "description": "...",
  "poster": "https://image.tmdb.org/t/p/w500/....jpg",
  "year": 1968,
  "runtimeMinutes": 96,
  "duration": 5760,
  "streams": [
    {
      "url": "https://archive.org/download/.../film.mp4",
      "quality": "1080p",
      "format": "mp4",
      "type": "progressive",
      "duration": 5753
    }
  ],
  "subtitles": [
    {
      "url": "https://subs5.strem.io/en/download/...",
      "lang": "ar",
      "format": "srt"
    }
  ],
  "sources": { "jellyfin": false, "archive": 5 }
}
```

## متغيرات البيئة

| المتغير | إلزامي | الوصف |
| --- | --- | --- |
| `TMDB_API_KEY` | نعم* | مفتاح TMDB v3 |
| `TMDB_BEARER` | لا | توكن TMDB v4 بدل المفتاح |
| `CUSTOM_ADDON` | لا | إعداد Jellyfin: `https://jellyfin.example.com\|API_KEY` أو JSON |
| `CUSTOM_ADDON_KEY` | لا | مفتاح Jellyfin إذا كان `CUSTOM_ADDON` رابطًا فقط |
| `JELLYFIN_URL` / `JELLYFIN_API_KEY` | لا | بديل عن `CUSTOM_ADDON` |
| `JELLYFIN_USER_ID` | لا | معرّف مستخدم Jellyfin عند الحاجة |
| `JELLYFIN_PROXY` | لا | `false` لإرجاع رابط Jellyfin مباشرة (يكشف المفتاح — غير مستحسن) |
| `JELLYFIN_ALLOW_HTTP` | لا | `true` للسماح بـ Jellyfin عبر `http://`؛ العميل يبقى HTTPS لكن المفتاح يمرّ غير مشفّر بين Cloudflare وسيرفرك |
| `HLS_SECRET` | لا | سر إضافي لتوقيع روابط HLS؛ الافتراضي مفتاح Jellyfin |
| `ARCHIVE_ENABLED` | لا | `false` لتعطيل archive.org |
| `ARCHIVE_ROWS` | لا | عدد نتائج البحث (افتراضي 50، أقصى 100) |
| `ARCHIVE_MAX_ITEMS` | لا | عدد عناصر archive.org التي تُقرأ (افتراضي 12، أقصى 20). خفّضه إلى 8 إذا واجهت حد CPU |
| `TMDB_LANGUAGE` | لا | لغة TMDB، افتراضي `en-US` |
| `SUBTITLE_LIMIT` | لا | أقصى ترجمات لكل لغة، افتراضي 3 |

\* يكفي `TMDB_API_KEY` أو `TMDB_BEARER`.

مثال `CUSTOM_ADDON` بصيغة JSON:

```json
{"url":"https://jellyfin.example.com","apiKey":"...","userId":"..."}
```

## النشر

### عبر لوحة Cloudflare

1. Workers & Pages → أنشئ Worker جديدًا.
2. الصق محتوى `movies-worker.js` في المحرر.
3. أضف المتغيرات أعلاه من Settings → Variables and Secrets (استخدم Secret للمفاتيح).
4. Deploy.

### عبر Wrangler

```bash
cd worker
npx wrangler login
npx wrangler secret put TMDB_API_KEY
npx wrangler secret put CUSTOM_ADDON        # اختياري
npx wrangler secret put HLS_SECRET          # اختياري
npx wrangler deploy
```

بعد النشر، حدّث `base_url` في إعدادات الإضافة داخل PipePipe إذا تغيّر عنوان العامل.

## ملاحظات مهمة

- **archive.org**: المصدر الوحيد للأفلام الحديثة هو Jellyfin؛ archive.org مناسب للأفلام ذات الملكية العامة. يتم فلترة العنوان والسنة والمدة، ثم اختيار أفضل نسخة لكل جودة.
- **Jellyfin**: يُعاد رابط HLS master واحد. يمرّ عبر العامل حتى لا يصل `api_key` إلى العميل. لا تضع `JELLYFIN_PROXY=false` على عامل عام. لفحص الاتصال استخدم `/jellyfin/health`.
- **شبكة محلية**: Cloudflare لا يستطيع الوصول إلى `192.168.x.x` أو `10.x.x.x`. إن كان Jellyfin داخل شبكتك فقط فاستخدم Cloudflare Tunnel أو نطاق HTTPS عام، أو استضف الـ Worker على جهازك.
- **الترجمات**: تأتي من OpenSubtitles v3. تُرتّب العربية أولًا، ثم الإنجليزية، ثم بقية اللغات. الصيغة `srt`.
- **MKV/OGV/AVI**: تُستبعد من archive.org لأن ExoPlayer قد يفشل في صوتها. يُفضّل MP4/M4V/WebM.
- **الوسيط**: كل مقطع HLS يمر عبر العامل. هذا آمن لكنه يستهلك طلبات Cloudflare؛ للاستخدام الشخصي عادةً لا مشكلة.
- **السرعة**: `/search` يُخزَّن 5 دقائق، ونتائج archive.org في `/movie` تُخزَّن 10 دقائق، وبيانات archive.org نفسها 6 ساعات على حافة Cloudflare. أول فتح لفيلم قد يستغرق 2–10 ثوانٍ، والفتح المتكرر يصبح أسرع بكثير.
- **الاختبار**: بعد النشر جرّب:

```bash
curl -s 'https://YOUR-WORKER.workers.dev/search?q=night' | head
curl -s 'https://YOUR-WORKER.workers.dev/movie/10331' | head
```

- **الأسرار**: لا تضع `TMDB_API_KEY` أو مفتاح Jellyfin داخل `movies-worker.js` أو داخل المستودع.
