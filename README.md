# Bright Bulk — مدير حملات برايت

تطبيق أندرويد لإدارة حملات مراسلة عملاء **برايت للخيوط**: استيراد العملاء،
إعداد الحملة، والإرسال عبر **APIs رسمية فقط** مع تتبع حالة كل عميل.

An Android campaign manager for **Bright Threads**: import contacts, prepare
a campaign, and send through **official APIs only**, with per-contact status
tracking.

## القنوات | Channels

| القناة | الطريقة |
|---|---|
| Telegram | Bot API الرسمي — البوت يراسل فقط من بدأ محادثة معه أو مجموعات هو عضو فيها |
| WhatsApp | WhatsApp Business Platform / Cloud API الرسمي من Meta — قوالب معتمدة لأول تواصل، ونص حر داخل نافذة 24 ساعة |
| WhatsApp يدوي | يفتح المحادثة (wa.me) وأنت ترسل وتؤكد بنفسك لكل عميل |

لا توجد أي أتمتة داخل تطبيقات المراسلة، ولا ضغط تلقائي على زر إرسال،
ولا تجاوز لحدود المنصات. خدمة إمكانية الوصول اختيارية وللتنقل فقط.

No in-app automation, no auto-clicking send buttons, no platform-limit
bypassing. The accessibility service is optional and navigation-only.

## قواعد الإرسال | Sending rules

- **موافقة العميل (opt-in) شرط أساسي**: من لا توجد له موافقة مسجلة لا يتم
  مراسلته أبدًا، ويظهر في التقرير كـ "تم تخطيه".
- تأخير قابل للضبط بين الرسائل (rate limiting) وإعادة محاولة بتراجع تدريجي
  للأخطاء المؤقتة وHTTP 429 مع احترام `Retry-After`.
- حالة كل عميل (تم/فشل/تخطي + السبب + عدد المحاولات) محفوظة وقابلة
  للتصدير CSV.
- إيقاف مؤقت/استئناف/إيقاف نهائي أثناء الحملة.
- التوكنات تُحفظ مشفرة (AES-256-GCM بمفتاح Android Keystore) ولا تُرفع
  لأي مكان ولا تُسجل في الـ logs.

- **Recorded opt-in is mandatory**; contacts without consent are skipped.
- Configurable send delay, exponential-backoff retries for transient errors
  and HTTP 429 (honoring `Retry-After`), pause/resume/stop.
- Per-contact results are stored and exportable as CSV.
- Tokens are encrypted at rest (AES-256-GCM, Android Keystore key).

## استيراد العملاء | Importing contacts

CSV/TSV/TXT أو لصق قائمة أو جهات اتصال الهاتف. الأعمدة المعروفة
(عربي/إنجليزي): `name`, `phone`, `telegram_chat_id`, `opt_in`, `tags`.
انظر `samples/contacts-sample.csv`.

```csv
name,phone,telegram_chat_id,opt_in,tags
أحمد محمد,01012345678,123456789,yes,wholesale
Mona Ali,+201155555555,,no,retail
```

الأرقام المصرية المحلية (01xxxxxxxxx) تُحوّل تلقائيًا لصيغة دولية،
والمكرر وغير الصالح يُحسب ويُعرض في تقرير الاستيراد.

## الإعداد | Setup

### Telegram
1. أنشئ بوتًا من [@BotFather](https://t.me/BotFather) وخذ الـ Bot Token.
2. في التطبيق: الإعدادات ← الصق التوكن ← حفظ ← اختبار الاتصال.
3. كل عميل يحتاج `telegram_chat_id` (يحصل عليه عندما يبدأ محادثة مع البوت).

### WhatsApp Business Cloud API
1. من [Meta for Developers](https://developers.facebook.com) أنشئ تطبيقًا
   وفعّل منتج WhatsApp واربط رقمًا.
2. خذ **Phone Number ID** و**Access Token** (يفضل System User token دائم).
3. أنشئ قالب رسالة تسويقي واعتمده من WhatsApp Manager لأول تواصل؛
   النص الحر مسموح فقط داخل 24 ساعة من آخر رسالة من العميل.
4. في التطبيق: الإعدادات ← أدخل البيانات ← اختبار الاتصال. اسم القالب
   يُكتب في شاشة الحملة، و`{{1}}` في القالب يُستبدل باسم العميل.

## البناء | Build

يتطلب JDK 17 وAndroid SDK 35.

```bash
./gradlew testDebugUnitTest   # unit tests
./gradlew assembleDebug       # debug APK
```

أو من الهاتف عبر GitHub Actions: تبويب **Actions** ←
**Build Bright Bulk APK** ← **Run workflow** ← حمّل artifact
`BrightBulk-debug-apk`.

## هيكل المشروع | Project structure

```
app/src/main/java/com/brightbulk/app/
  domain/    Models, CsvParser, PhoneNormalizer, MessageTemplate,
             CampaignPlanner (opt-in eligibility), RateLimiter
  data/      SecureStore (Keystore encryption), repositories, ContactCodec
  network/   TelegramApi, WhatsAppCloudApi, Http/Json helpers
  campaign/  CampaignEngine (rate-limited, pausable, retrying sender)
  ui/        MainActivity (dashboard / contacts / campaign / settings)
app/src/test/  JVM unit tests for parsing, planning, templates, codec
```

## الخصوصية | Privacy

كل البيانات على الهاتف فقط. لا خوادم وسيطة، لا تتبع، والاتصال الوحيد
بالخارج هو APIs الرسمية لـ Telegram وMeta عند الإرسال أو اختبار الاتصال.
