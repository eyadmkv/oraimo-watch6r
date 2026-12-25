package com.eyadmkv.watch6r

import android.content.Context
import java.util.Locale

/**
 * Two languages, chosen in Settings. English strings are the keys; Arabic is a lookup over them, so a
 * string that has no translation still shows in English instead of disappearing. Numbers stay Western
 * in both languages (the user's own rule for this app).
 */
object Loc {
    const val EN = "en"
    const val AR = "ar"

    var lang: String = EN
    val rtl: Boolean get() = lang == AR

    fun apply(ctx: Context) {
        lang = if (Config.language(ctx) == AR) AR else EN
        Locale.setDefault(if (rtl) Locale("ar", "EG") else Locale.US)
    }

    fun t(en: String): String = if (lang == AR) ar[en] ?: en else en

    /**
     * Placeholder fill with Western digits in every language. String.format without a locale picks
     * ar-EG's Arabic-Indic digits, which is what put ٧٢ next to a Western 6,603 on the same screen.
     */
    fun t(en: String, vararg args: Any): String = String.format(java.util.Locale.US, t(en), *args)

    /**
     * A day count with its noun, as one string, so the platform's bidi resolves the
     * order and the Arabic plural is right: 1 يوم, 3-10 أيام, 11+ يومًا.
     */
    fun days(n: Int): String = when {
        lang != AR -> if (n == 1) "1 day" else "$n days"
        n == 1 -> "يوم"
        n in 3..10 -> "$n أيام"
        else -> "$n يومًا"
    }

    /** A count of times as a phrase, so 1 never reads as "1 times". */
    fun times(n: Int): String = when {
        lang != AR -> if (n == 1) "once" else "$n times"
        n == 1 -> "مرة واحدة"
        n == 2 -> "مرتين"
        n in 3..10 -> "$n مرات"
        else -> "$n مرة"
    }

    /**
     * A sleep stage or workout type as the band names it ("sober", "run", "indoor_cycling"), in the
     * language the app is showing. The band's names are the stored keys, so a stage read from the
     * database is still translatable; nothing that comes off the watch is ever displayed raw.
     */
    fun sleepStage(name: String): String = when (name) {
        "sober" -> t("Awake")
        // Stage 2 of the band's 0-3 coding is deep sleep; the vendor app says deep, and the English
        // label said "restful" for the same stage, so the label is now the true one in both languages.
        "restful", "deep" -> t("Deep")
        else -> named(name)
    }

    fun workout(name: String): String = named(name)

    private val unknownName = Regex("^unknown \\((.*)\\)$")

    private fun named(name: String): String {
        val m = unknownName.find(name) ?: return t(name)
        return t("unknown (%s)", m.groupValues[1])
    }

    /** Arabic for the strings the app shows. Keys are the English text, placeholders included. */
    private val ar = mapOf(
        // tabs and titles
        "Today" to "اليوم",
        "History" to "السجل",
        "Watch" to "الساعة",
        "Settings" to "الإعدادات",
        "Watch" to "ساعة",

        // status
        "Connected" to "متصل",
        "Disconnected" to "غير متصل",
        "stopped" to "متوقف",
        "no watch" to "لا ساعة",
        "battery %d%%" to "البطارية %d%%",
        "● %s" to "● %s",

        // today
        "Heart rate" to "نبض القلب",
        "Steps" to "الخطوات",
        "Distance" to "المسافة",
        "Calories" to "السعرات",
        "Last 7 days · steps" to "آخر 7 أيام · الخطوات",
        "bpm" to "نبضة/د",
        "waiting for a reading" to "في انتظار قراءة",
        "Last hour" to "آخر ساعة",
        "Last hour   min %d · avg %d · max %d" to "آخر ساعة   أدنى %d · متوسط %d · أقصى %d",
        "of %s" to "من %s",
        "steps" to "خطوة",
        "Start" to "ابدأ",
        "Stop" to "إيقاف",
        "Publish now" to "انشر الآن",
        "no push yet" to "لا نشر بعد",
        "last push %s" to "آخر نشر %s",
        "push failed %s" to "فشل النشر %s",
        "Publishing to %s · %s" to "النشر إلى %s · %s",
        "Not publishing" to "لا ينشر",
        "Add a secret to publish" to "أضف مفتاحًا للنشر",
        "Secret (the same one the bridge uses)" to "المفتاح (نفس المفتاح الذي يستخدمه الجسر)",
        "Synced %s" to "آخر مزامنة %s",
        "Not synced yet" to "لم تتم المزامنة بعد",
        "just now" to "الآن",
        "yesterday %s" to "أمس %s",
        "Resting %d · last 24 h" to "الراحة %d · آخر 24 ساعة",
        "Collecting readings" to "جمع القراءات",
        "Collecting readings · %d so far" to "جمع القراءات · %d حتى الآن",
        "No sleep recorded" to "لا يوجد نوم مسجل",
        "%d s ago" to "قبل %d ث",
        "%d min ago" to "قبل %d د",
        "%d h ago" to "قبل %d س",

        // step 7: what the band does and does not answer
        "Blood oxygen" to "الأكسجين في الدم",
        "Stress" to "التوتر",
        "%d%%" to "%d%%",
        "Lowest %d%% today" to "أدنى %d%% اليوم",
        "measured %s" to "قياس %s",
        "Low" to "منخفض",
        "Normal" to "طبيعي",
        "High" to "مرتفع",
        "Very high" to "مرتفع جدًا",
        "1 workout" to "تمرين واحد",
        "%d workouts" to "%d تمارين",
        "%d min" to "%d د",
        "%s: answered %s · last reading %s" to "%s: أجابت %s · آخر قراءة %s",
        // sleep stages and every workout type the band can send
        "Awake" to "مستيقظ",
        "Deep" to "عميق",
        "light" to "خفيف",
        "restful" to "عميق",
        "rem" to "حركة العين",
        "unknown (%s)" to "غير معروف (%s)",
        "walk" to "مشي",
        "run" to "جري",
        "biking" to "دراجة",
        "rope" to "نط الحبل",
        "badminton" to "بادمنتون",
        "basketball" to "كرة سلة",
        "football" to "كرة قدم",
        "swim" to "سباحة",
        "mountaineering" to "تسلق",
        "tennis" to "تنس",
        "rugby" to "رغبي",
        "golf" to "جولف",
        "yoga" to "يوغا",
        "fitness" to "لياقة",
        "dancing" to "رقص",
        "baseball" to "بيسبول",
        "elliptical" to "إليبتيكال",
        "indoor_cycling" to "دراجة ثابتة",
        "free_exercise" to "تمرين حر",
        "rowing_machine" to "تجديف",
        // a reading the user asks for
        "Readings" to "القياسات",
        "Measure \u203A" to "قياس \u203A",
        "Measuring… %d s" to "جارٍ القياس… %d ث",
        "No answer from the watch" to "لا رد من الساعة",
        "Connect first" to "اتصل أولًا",
        "A reading runs the watch's sensor for about a minute. Nothing starts it unless you tap here." to "القياس يشغّل مستشعر الساعة لنحو دقيقة. لا يبدأ شيء إلا بلمسك هنا.",
        "%s: never answered · asked %s" to "%s: لم تجب أبدًا · سُئلت %s",

        // history
        "Everything the watch has sent, kept on this phone" to "كل ما أرسلته الساعة، محفوظ على هذا الهاتف",
        "Heart rate · last 24 h" to "نبض القلب · آخر 24 ساعة",
        "Daily activity" to "النشاط اليومي",
        "Steps by bucket today" to "الخطوات حسب الفترة اليوم",
        "Sleep" to "النوم",
        "Last night" to "الليلة الماضية",
        "Night before" to "الليلة قبلها",
        "Workouts" to "التمارين",
        "Nothing stored yet. Days fill in as the app runs." to "لا شيء محفوظ بعد. تمتلئ الأيام مع تشغيل التطبيق.",
        "No workouts from the watch yet." to "لا تمارين من الساعة بعد.",
        "no data from the watch" to "لا بيانات من الساعة",
        "%d stages" to "%d مراحل",
        "%s steps · %s · %d kcal" to "%s خطوة · %s · %d سعرة",
        "no data yet" to "لا بيانات بعد",
        "No reading yet \u00b7 collecting" to "لا قراءة بعد \u00b7 جارٍ الجمع",

        "\u2039 Today" to "\u2039 اليوم",
        "\u2039 Watch" to "\u2039 الساعة",
        "\u2699 Settings" to "\u2699 الإعدادات",
        "of %s steps" to "من %s خطوة",
        "%d bpm" to "%d نبضة/د",
        "-- bpm" to "-- نبضة/د",
        "%d h %d m" to "%d س %d د",
        "%s   \u00B7   %s" to "%s   \u00B7   %s",
        "%d kcal" to "%d سعرة",
        "-- kcal" to "-- سعرة",
        "\u25CF Live" to "\u25CF مباشر",
        "Not connected. Open the Watch tab to connect." to "غير متصل. افتح تبويب الساعة للاتصال.",
        "Shared to %s" to "يُشارك إلى %s",
        "%d%% battery" to "%d%% بطارية",
        "%.1f km" to "%.1f كم",
        "%.1f mi" to "%.1f ميل",
        "%s steps \u00B7 %s \u00B7 %d kcal" to "%s خطوة \u00B7 %s \u00B7 %d سعرة",
        "%s \u00B7 %d steps \u00B7 %d kcal" to "%s \u00B7 %d خطوة \u00B7 %d سعرة",
        "Watch %s" to "ساعة %s",
        // his redesign
        "Buttons" to "الأزرار",
        "Not connected" to "غير متصل",
        "Looking for your watch" to "أبحث عن ساعتك",
        "Battery unknown" to "البطارية غير معروفة",
        "Connect" to "اتصل",
        "Disconnect" to "افصل",
        "Sync now" to "زامن الآن",
        "Syncing..." to "تتم المزامنة...",
        "Find my watch" to "أوجد ساعتي",
        "Ring this phone" to "أرن هذا الهاتف",
        "Stop ringing" to "أوقف الرنين",
        "Send a message" to "أرسل رسالة",
        "Send to watch" to "أرسل إلى الساعة",
        "Send" to "أرسل",
        "Plain English letters, max 120" to "حروف إنجليزية فقط، 120 حرفًا كحد أقصى",
        "Goal reached alert" to "تنبيه بلوغ الهدف",
        "Disconnected over 10 min" to "انقطع الاتصال أكثر من 10 دقائق",
        "Step goal (set on the watch)" to "هدف الخطوات (يُضبط على الساعة)",
        "Firmware" to "البرنامج الثابت",
        "Watch buttons" to "أزرار الساعة",
        "Music: play" to "الموسيقى: تشغيل",
        "Music: next" to "الموسيقى: التالي",
        "Music: previous" to "الموسيقى: السابق",
        "Music: volume +" to "الموسيقى: رفع الصوت",
        "Music: volume -" to "الموسيقى: خفض الصوت",
        "Camera shutter" to "زر الكاميرا",
        "Find phone" to "أوجد الهاتف",
        "Stop finding" to "أوقف البحث",
        "Play / pause" to "تشغيل / إيقاف مؤقت",
        "Next track" to "المقطع التالي",
        "Previous track" to "المقطع السابق",
        "Volume up" to "رفع الصوت",
        "Volume down" to "خفض الصوت",
        "Flashlight on / off" to "الكشاف",
        "Do Not Disturb on / off" to "عدم الإزعاج",
        "Show camera notice" to "إظهار تنبيه الكاميرا",
        "Open an app" to "افتح تطبيقًا",
        "Call a web link" to "نادِ رابط ويب",
        "Do nothing" to "لا شيء",
        "Open which app?" to "أي تطبيق؟",
        "Web link to call" to "رابط الويب",
        "Save" to "احفظ",
        "Cancel" to "إلغاء",
        "Not saved. The link must start with https://" to "لم يُحفظ. يجب أن يبدأ الرابط بـ https://",
        "Open settings" to "افتح الإعدادات",
        "Not now" to "ليس الآن",
        "Daily steps" to "الخطوات اليومية",
        "Hourly steps" to "الخطوات بالساعة",
        "Steps · last 7 days" to "الخطوات · آخر 7 أيام",
        "Heart rate · last 24 h" to "النبض · آخر 24 ساعة",
        "Data" to "البيانات",
        "About" to "حول",
        "Publish now" to "انشر الآن",
        "Endpoint URL" to "عنوان النهاية",
        "Replace secret" to "استبدل المفتاح",
        "Save settings" to "احفظ الإعدادات",
        "saved, encrypted" to "محفوظ ومشفّر",
        "not set" to "غير مضبوط",
        "Live options" to "خيارات مباشرة",
        "Battery settings" to "إعدادات البطارية",
        "Unrestricted" to "بلا قيود",
        "Restricted" to "مقيّد",
        "Unrestricted \u2713" to "بلا قيود \u2713",
        "Night before" to "الليلة السابقة",
        "Last night" to "الليلة الماضية",
        "Daily activity" to "النشاط اليومي",
        "No workouts from the watch yet." to "لا توجد تمارين من الساعة بعد.",
        "no data from the watch" to "لا بيانات من الساعة",
        "Copied" to "تم النسخ",
        "Copy output" to "انسخ المخرجات",
        "Clear history" to "امسح السجل",
        "Start when phone boots" to "ابدأ عند تشغيل الهاتف",
        "Publish to website" to "انشر إلى الموقع",
        "Live" to "مباشر",
        // watch
        "Battery" to "البطارية",
        // values the watch reports for its own settings
        "metric" to "مترية", "imperial" to "إمبراطورية",
        "24-hour" to "24 ساعة", "12-hour" to "12 ساعة",
        "arabic" to "العربية", "english" to "الإنجليزية",
        "left" to "اليسرى", "right" to "اليمنى",
        "~%s left at this rate" to "~%s متبقيًا بهذا المعدل",
        "estimate needs a few readings" to "التقدير يحتاج قراءات أكثر",
        "Device" to "الجهاز",
        "Watch settings" to "إعدادات الساعة",
        "Alerts" to "التنبيهات",
        "Tools" to "أدوات",
        "Name" to "الاسم",
        "Manufacturer" to "المصنّع",
        "Firmware" to "البرنامج الثابت",
        "Software" to "البرنامج",
        "Step goal" to "هدف الخطوات",
        "Units" to "الوحدات",
        "Time format" to "صيغة الوقت",
        "Language" to "اللغة",
        "Dominant hand" to "اليد المستخدمة",
        "Version" to "الإصدار",
        "Quick view" to "العرض السريع",
        "Sedentary reminder" to "تذكير الجلوس",
        "Breathing light" to "إضاءة التنفس",
        "Do not disturb" to "عدم الإزعاج",
        "Move reminder" to "تذكير الحركة",
        "Alarms" to "المنبهات",
        "Goal reached" to "بلوغ الهدف",
        "Battery below 15%" to "البطارية أقل من 15%",
        "Watch disconnected > 10 min" to "انقطاع الساعة أكثر من 10 دقائق",
        "on" to "مفعّل",
        "off" to "مغلق",
        "none" to "لا شيء",
        "no answer" to "لا رد",
        "every %d min, %d steps, %s-%s" to "كل %d دقيقة، %d خطوة، %s-%s",
        "Text to show on the watch (ASCII, max 120)" to "نص يظهر على الساعة (ASCII، 120 حرفًا كحد أقصى)",
        "Send text to watch" to "أرسل نصًا إلى الساعة",
        "Find my watch" to "أوجد ساعتي",
        "Sync now" to "زامن الآن",
        "Syncing..." to "جارٍ المزامنة...",
        "Ring this phone" to "أرنّ هذا الهاتف",
        "Stop ringing" to "أوقف الرنين",
        "Texts and Find my watch write a notification to the watch. The watch does not confirm that it displayed it." to
            "النصوص و«أوجد ساعتي» تكتب إشعارًا على الساعة. الساعة لا تؤكد أنها عرضته.",

        // settings
        "Appearance" to "المظهر",
        "Light" to "فاتح",
        "Dark" to "داكن",
        "System" to "النظام",
        "Accent" to "اللون",
        "Metric" to "متري",
        "Imperial" to "إمبراطوري",
        "Publishing" to "النشر",
        "Battery optimisation" to "تحسين البطارية",
        "Diagnostics" to "التشخيص",
        "About" to "حول",
        "Unrestricted" to "بلا قيود",
        "Restricted" to "مقيّد",
        "Live to %s" to "يعمل إلى %s",
        "Off" to "مغلق",
        "Last sync %s" to "آخر مزامنة %s",
        "never" to "أبدًا",
        "Publish to website" to "النشر إلى الموقع",
        "Endpoint" to "العنوان",
        "Secret" to "المفتاح",
        "saved, encrypted" to "محفوظ ومشفّر",
        "not set" to "غير مضبوط",
        "Replace secret" to "استبدل المفتاح",
        "Save" to "احفظ",
        "Secret (the same one the bridge uses)" to "المفتاح (نفس المفتاح الذي يستخدمه الجسر)",
        "The secret is stored encrypted with the Android Keystore and is never shown again." to
            "المفتاح محفوظ مشفّرًا بمخزن مفاتيح أندرويد ولا يظهر مرة أخرى.",
        "Live" to "البث",
        "Keep heart-rate sensor running" to "أبقِ مستشعر النبض يعمل",
        "Pause heart rate when battery < 20%" to "أوقف النبض عندما تقل البطارية عن 20%",
        "Step refresh: every %d s" to "تحديث الخطوات: كل %d ث",
        "Start when phone boots" to "ابدأ عند تشغيل الهاتف",
        "Watch buttons control phone media" to "أزرار الساعة تتحكم بوسائط الهاتف",
        "History stays on this phone only. Only live heart rate and steps are published." to
            "السجل على هذا الهاتف فقط. يُنشر النبض والخطوات الحيّة فقط.",
        "Copy output" to "انسخ المخرجات",
        "Clear history" to "امسح السجل",
        "Copied" to "تم النسخ",
        "Licence" to "الرخصة",
        "Source" to "المصدر",
        "MIT licence. The app talks to the watch over Bluetooth and publishes only what you turn on." to
            "رخصة MIT. يتحدث التطبيق مع الساعة عبر البلوتوث ولا ينشر إلا ما تشغله.",
        "%s steps" to "%s خطوة",


        // phone notifications
        "Phone notifications" to "إشعارات الهاتف",
        "Send phone notifications to the watch" to "أرسل إشعارات الهاتف إلى الساعة",
        "Notification access" to "الوصول إلى الإشعارات",
        "Allowed" to "مسموح",
        "Not allowed" to "غير مسموح",
        "Allow notification access" to "اسمح بالوصول إلى الإشعارات",
        "Which apps" to "أي تطبيقات",
        "All apps" to "كل التطبيقات",
        "%d apps" to "%d تطبيقات",
        "Which apps are forwarded?" to "أي التطبيقات تُرسل؟",
        "One line per notification: the app name and the title, up to 120 Latin letters. Ongoing notifications and this app's own alerts are never sent." to
            "سطر واحد لكل إشعار: اسم التطبيق والعنوان، حتى 120 حرفًا لاتينيًا. الإشعارات المستمرة وإشعارات هذا التطبيق لا تُرسل أبدًا.",

        // buttons: double press
        "Tap a control to set what a single press does, or give it a different action for a double press." to
            "اضغط على أي زر لتحديد ما يفعله الضغط مرة واحدة، أو أعطه فعلًا آخر للضغط مرتين.",
        "Single press" to "ضغطة واحدة",
        "Double press" to "ضغطتان",
        "Double press: %s" to "ضغطتان: %s",
        "Remove the double-press action" to "احذف فعل الضغطتين",
    )
}
