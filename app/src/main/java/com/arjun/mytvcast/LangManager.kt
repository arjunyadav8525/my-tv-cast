package com.arjun.mytvcast

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import java.util.WeakHashMap

object LangManager {
    data class LangOption(val code: String, val label: String)

    val languages = listOf(
        LangOption("en", "English"),
        LangOption("hinglish", "Hinglish"),
        LangOption("hi", "हिंदी (Hindi)"),
        LangOption("bn", "বাংলা (Bengali)"),
        LangOption("pa", "ਪੰਜਾਬੀ (Punjabi)"),
        LangOption("mr", "मराठी (Marathi)"),
        LangOption("gu", "ગુજરાતી (Gujarati)"),
        LangOption("ta", "தமிழ் (Tamil)"),
        LangOption("te", "తెలుగు (Telugu)"),
        LangOption("kn", "ಕನ್ನಡ (Kannada)")
    )

    private val origKeys = WeakHashMap<View, String>()

    private val exactToKey = mapOf(
        "No TV connected" to "no_tv",
        "Cloud service chunein ya video link paste karein" to "status_default",
        "Public share link paste karein" to "public_link",
        "Play on Phone" to "play_phone",
        "Cast to TV" to "cast_tv",
        "Cloud Services & Files" to "cloud_files",
        "Phone Files" to "phone_files",
        "Connect TV" to "connect_tv",
        "Recent Media" to "recent_media",
        "Clear" to "clear",
        "CLOUD SERVICES" to "cloud_hdr",
        "LOCAL & SMART TV" to "local_hdr",
        "Select TV Device" to "select_tv",
        "My Cloud File • Tap to edit" to "tap_edit"
    )

    private val dict: Map<String, Map<String, String>> = mapOf(
        "en" to mapOf(
            "no_tv" to "No TV connected", "status_default" to "Select a cloud service or paste a media link",
            "public_link" to "Paste public share link", "play_phone" to "Play on Phone", "cast_tv" to "Cast to TV",
            "cloud_files" to "Cloud Services & Files", "phone_files" to "Phone Files", "connect_tv" to "Connect TV",
            "recent_media" to "Recent Media", "clear" to "Clear", "cloud_hdr" to "CLOUD SERVICES",
            "local_hdr" to "LOCAL & SMART TV", "select_tv" to "Select TV Device", "tap_edit" to "My Cloud File • Tap to edit",
            "pick_lang" to "Choose App Language", "change_lang" to "Change Language", "allow" to "Allow", "later" to "Later",
            "perm_title" to "Permissions Required",
            "perm_msg" to "Allow Notifications, Photos/Videos/Music, and Nearby Wi-Fi permissions for smooth casting."
        ),
        "hinglish" to mapOf(
            "no_tv" to "Koi TV connected nahi", "status_default" to "Cloud service chunein ya video link paste karein",
            "public_link" to "Public share link paste karein", "play_phone" to "Phone Par Chalayein", "cast_tv" to "TV Par Cast Karein",
            "cloud_files" to "Cloud Services & Files", "phone_files" to "Phone Files", "connect_tv" to "TV Connect Karein",
            "recent_media" to "Recent Media", "clear" to "Saaf Karein", "cloud_hdr" to "CLOUD SERVICES",
            "local_hdr" to "PHONE AUR SMART TV", "select_tv" to "TV Device Chunein", "tap_edit" to "My Cloud File • Edit karein",
            "pick_lang" to "App ki Bhasha Chunein", "change_lang" to "Language Badlein", "allow" to "Allow Karein", "later" to "Baad Mein",
            "perm_title" to "Permissions Zaroori Hain",
            "perm_msg" to "Notifications, Gallery (Photo/Video/Music) aur TV scan ke liye permissions allow karein."
        ),
        "hi" to mapOf(
            "no_tv" to "कोई टीवी कनेक्ट नहीं", "status_default" to "क्लाउड चुनें या वीडियो लिंक पेस्ट करें",
            "public_link" to "पब्लिक शेयर लिंक पेस्ट करें", "play_phone" to "फोन पर चलाएं", "cast_tv" to "टीवी पर कास्ट करें",
            "cloud_files" to "क्लाउड और फ़ाइलें", "phone_files" to "फोन फ़ाइलें", "connect_tv" to "टीवी कनेक्ट करें",
            "recent_media" to "हाल की फ़ाइलें", "clear" to "साफ़ करें", "cloud_hdr" to "क्लाउड सेवाएं",
            "local_hdr" to "फोन और स्मार्ट टीवी", "select_tv" to "टीवी चुनें", "tap_edit" to "My Cloud File • संपादित करें",
            "pick_lang" to "ऐप की भाषा चुनें", "change_lang" to "भाषा बदलें", "allow" to "अनुमति दें", "later" to "बाद में",
            "perm_title" to "अनुमतियां आवश्यक हैं",
            "perm_msg" to "नोटिफिकेशन, गैलरी (फोटो/वीडियो/म्यूज़िक) और टीवी स्कैन के लिए अनुमतियां दें।"
        ),
        "bn" to mapOf(
            "no_tv" to "কোনো টিভি যুক্ত নেই", "status_default" to "ক্লাউড বেছে নিন বা ভিডিও লিংক দিন",
            "public_link" to "পাবলিক শেয়ার লিংক পেস্ট করুন", "play_phone" to "ফোনে চালান", "cast_tv" to "টিভিতে কাস্ট করুন",
            "cloud_files" to "ক্লাউড ও ফাইল", "phone_files" to "ফোন ফাইল", "connect_tv" to "টিভি যুক্ত করুন",
            "recent_media" to "সাম্প্রতিক মিডিয়া", "clear" to "মুছুন", "cloud_hdr" to "ক্লাউড সার্ভিস",
            "local_hdr" to "ফোন ও স্মার্ট টিভি", "select_tv" to "টিভি বেছে নিন", "tap_edit" to "My Cloud File • এডিট করুন",
            "pick_lang" to "ভাষা নির্বাচন করুন", "change_lang" to "ভাষা পরিবর্তন করুন", "allow" to "অনুমতি দিন", "later" to "পরে",
            "perm_title" to "অনুমতি প্রয়োজন",
            "perm_msg" to "নোটিফিকেশন, গ্যালারি এবং টিভি স্ক্যানের জন্য অনুমতি দিন।"
        ),
        "pa" to mapOf(
            "no_tv" to "ਕੋਈ ਟੀਵੀ ਕਨੈਕਟ ਨਹੀਂ", "status_default" to "ਕਲਾਉਡ ਚੁਣੋ ਜਾਂ ਵੀਡੀਓ ਲਿੰਕ ਪੇਸਟ ਕਰੋ",
            "public_link" to "ਪਬਲਿਕ ਸ਼ੇਅਰ ਲਿੰਕ ਪੇਸਟ ਕਰੋ", "play_phone" to "ਫੋਨ ਤੇ ਚਲਾਓ", "cast_tv" to "ਟੀਵੀ ਤੇ ਕਾਸਟ ਕਰੋ",
            "cloud_files" to "ਕਲਾਉਡ ਅਤੇ ਫਾਈਲਾਂ", "phone_files" to "ਫੋਨ ਫਾਈਲਾਂ", "connect_tv" to "ਟੀਵੀ ਕਨੈਕਟ ਕਰੋ",
            "recent_media" to "ਹਾਲੀਆ ਮੀਡੀਆ", "clear" to "ਸਾਫ਼ ਕਰੋ", "cloud_hdr" to "ਕਲਾਉਡ ਸੇਵਾਵਾਂ",
            "local_hdr" to "ਫੋਨ ਅਤੇ ਸਮਾਰਟ ਟੀਵੀ", "select_tv" to "ਟੀਵੀ ਚੁਣੋ", "tap_edit" to "My Cloud File • ਐਡਿਟ ਕਰੋ",
            "pick_lang" to "ਭਾਸ਼ਾ ਚੁਣੋ", "change_lang" to "ਭਾਸ਼ਾ ਬਦਲੋ", "allow" to "ਇਜਾਜ਼ਤ ਦਿਓ", "later" to "ਬਾਅਦ ਵਿੱਚ",
            "perm_title" to "ਇਜਾਜ਼ਤਾਂ ਲੋੜੀਂਦੀਆਂ ਹਨ",
            "perm_msg" to "ਨੋਟੀਫਿਕੇਸ਼ਨ, ਗੈਲਰੀ ਅਤੇ ਟੀਵੀ ਸਕੈਨ ਲਈ ਇਜਾਜ਼ਤਾਂ ਦਿਓ।"
        ),
        "mr" to mapOf(
            "no_tv" to "टीव्ही कनेक्ट नाही", "status_default" to "क्लाउड निवडा किंवा व्हिडिओ लिंक पेस्ट करा",
            "public_link" to "पब्लिक शेअर लिंक पेस्ट करा", "play_phone" to "फोनवर चालवा", "cast_tv" to "टीव्हीवर कास्ट करा",
            "cloud_files" to "क्लाउड आणि फाईल्स", "phone_files" to "फोन फाईल्स", "connect_tv" to "टीव्ही कनेक्ट करा",
            "recent_media" to "अलीकडील मीडिया", "clear" to "साफ करा", "cloud_hdr" to "क्लाउड सेवा",
            "local_hdr" to "फोन आणि स्मार्ट टीव्ही", "select_tv" to "टीव्ही निवडा", "tap_edit" to "My Cloud File • संपादित करा",
            "pick_lang" to "भाषा निवडा", "change_lang" to "भाषा बदला", "allow" to "परवानगी द्या", "later" to "नंतर",
            "perm_title" to "परवानग्या आवश्यक",
            "perm_msg" to "नोटिफिकेशन, गॅलरी आणि टीव्ही स्कॅनसाठी परवानग्या द्या."
        ),
        "gu" to mapOf(
            "no_tv" to "કોઈ ટીવી કનેક્ટ નથી", "status_default" to "ક્લાઉડ પસંદ કરો અથવા લિંક પેસ્ટ કરો",
            "public_link" to "પબ્લિક શેર લિંક પેસ્ટ કરો", "play_phone" to "ફોન પર ચલાવો", "cast_tv" to "ટીવી પર કાસ્ટ કરો",
            "cloud_files" to "ક્લાઉડ અને ફાઇલો", "phone_files" to "ફોન ફાઇલો", "connect_tv" to "ટીવી કનેક્ટ કરો",
            "recent_media" to "તાજેતરનું મીડિયા", "clear" to "સાફ કરો", "cloud_hdr" to "ક્લાઉડ સેવાઓ",
            "local_hdr" to "ફોન અને સ્માર્ટ ટીવી", "select_tv" to "ટીવી પસંદ કરો", "tap_edit" to "My Cloud File • એડિટ કરો",
            "pick_lang" to "ભાષા પસંદ કરો", "change_lang" to "ભાષા બદલો", "allow" to "મંજૂરી આપો", "later" to "પછી",
            "perm_title" to "પરવાનગીઓ જરૂરી છે",
            "perm_msg" to "નોટિફિકેશન, ગેલેરી અને ટીવી સ્કેન માટે પરવાનગી આપો."
        ),
        "ta" to mapOf(
            "no_tv" to "டிவி இணைக்கப்படவில்லை", "status_default" to "கிளவுட் தேர்வு செய்க அல்லது லிங்க் ஒட்டவும்",
            "public_link" to "பகிர்வு லிங்க் ஒட்டவும்", "play_phone" to "போனில் இயக்கு", "cast_tv" to "டிவியில் காஸ்ட் செய்",
            "cloud_files" to "கிளவுட் & கோப்புகள்", "phone_files" to "போன் கோப்புகள்", "connect_tv" to "டிவி இணை",
            "recent_media" to "சமீபத்தியவை", "clear" to "அழி", "cloud_hdr" to "கிளவுட் சேவைகள்",
            "local_hdr" to "போன் & ஸ்மார்ட் டிவி", "select_tv" to "டிவியைத் தேர்ந்தெடு", "tap_edit" to "My Cloud File • திருத்து",
            "pick_lang" to "மொழியைத் தேர்ந்தெடுக்கவும்", "change_lang" to "மொழி மாற்று", "allow" to "அனுமதி", "later" to "பிறகு",
            "perm_title" to "அனுமதிகள் தேவை",
            "perm_msg" to "அறிவிப்புகள், கேலரி மற்றும் டிவி ஸ்கேன் அனுமதிகளை வழங்கவும்."
        ),
        "te" to mapOf(
            "no_tv" to "టీవీ కనెక్ట్ కాలేదు", "status_default" to "క్లౌడ్ ఎంచుకోండి లేదా లింక్ పేస్ట్ చేయండి",
            "public_link" to "షేర్ లింక్ పేస్ట్ చేయండి", "play_phone" to "ఫోన్‌లో ప్లే చేయి", "cast_tv" to "టీవీలో కాస్ట్ చేయి",
            "cloud_files" to "క్లౌడ్ & ఫైల్స్", "phone_files" to "ఫోన్ ఫైల్స్", "connect_tv" to "టీవీ కనెక్ట్ చేయి",
            "recent_media" to "ఇటీవలి మీడియా", "clear" to "క్లియర్", "cloud_hdr" to "క్లౌడ్ సేవలు",
            "local_hdr" to "ఫోన్ & స్మార్ట్ టీవీ", "select_tv" to "టీవీ ఎంచుకోండి", "tap_edit" to "My Cloud File • ఎడిట్",
            "pick_lang" to "భాషను ఎంచుకోండి", "change_lang" to "భాష మార్చండి", "allow" to "అనుమతించు", "later" to "తర్వాత",
            "perm_title" to "అనుమతులు అవసరం",
            "perm_msg" to "నోటిఫికేషన్లు, గ్యాలరీ మరియు టీవీ స్కాన్ అనుమతులు ఇవ్వండి."
        ),
        "kn" to mapOf(
            "no_tv" to "ಟಿವಿ ಸಂಪರ್ಕವಾಗಿಲ್ಲ", "status_default" to "ಕ್ಲೌಡ್ ಆಯ್ಕೆಮಾಡಿ ಅಥವಾ ಲಿಂಕ್ ಅಂಟಿಸಿ",
            "public_link" to "ಶೇರ್ ಲಿಂಕ್ ಅಂಟಿಸಿ", "play_phone" to "ಫೋನ್‌ನಲ್ಲಿ ಪ್ಲೇ ಮಾಡಿ", "cast_tv" to "ಟಿವಿಗೆ ಕಾಸ್ಟ್ ಮಾಡಿ",
            "cloud_files" to "ಕ್ಲೌಡ್ ಮತ್ತು ಫೈಲ್‌ಗಳು", "phone_files" to "ಫೋನ್ ಫೈಲ್‌ಗಳು", "connect_tv" to "ಟಿವಿ ಸಂಪರ್ಕಿಸಿ",
            "recent_media" to "ಇತ್ತೀಚಿನ ಮೀಡಿಯಾ", "clear" to "ತೆರವುಗೊಳಿಸಿ", "cloud_hdr" to "ಕ್ಲೌಡ್ ಸೇವೆಗಳು",
            "local_hdr" to "ಫೋನ್ ಮತ್ತು ಸ್ಮಾರ್ಟ್ ಟಿವಿ", "select_tv" to "ಟಿವಿ ಆಯ್ಕೆಮಾಡಿ", "tap_edit" to "My Cloud File • ಎಡಿಟ್",
            "pick_lang" to "ಭಾಷೆಯನ್ನು ಆಯ್ಕೆಮಾಡಿ", "change_lang" to "ಭಾಷೆ ಬದಲಿಸಿ", "allow" to "ಅನುಮತಿಸಿ", "later" to "ನಂತರ",
            "perm_title" to "ಅನುಮತಿಗಳು ಅಗತ್ಯವಿದೆ",
            "perm_msg" to "ನೋಟಿಫಿಕೇಶನ್, ಗ್ಯಾಲರಿ ಮತ್ತು ಟಿವಿ ಸ್ಕ್ಯಾನ್ ಅನುಮತಿಗಳನ್ನು ನೀಡಿ."
        )
    )

    fun current(ctx: android.content.Context): String =
        ctx.getSharedPreferences("mytvcast_prefs", android.content.Context.MODE_PRIVATE)
            .getString("app_lang", "hinglish") ?: "hinglish"

    fun t(lang: String, key: String): String =
        dict[lang]?.get(key) ?: LangExtras.dict[lang]?.get(key) ?: dict["en"]?.get(key) ?: LangExtras.dict["en"]?.get(key) ?: key

    fun tf(ctx: android.content.Context, key: String, vararg args: Any): String {
        val raw = t(current(ctx), key)
        return if (args.isEmpty()) raw else try { String.format(raw, *args) } catch (_: Exception) { raw }
    }

    fun applyToTree(root: View, lang: String) {
        if (root is EditText) {
            val h = origKeys[root] ?: (exactToKey[root.hint?.toString()?.trim()] ?: LangExtras.exactToKey[root.hint?.toString()?.trim()])?.also { origKeys[root] = it }
            if (h != null) root.hint = t(lang, h)
        } else if (root is TextView) {
            val e = origKeys[root] ?: (exactToKey[root.text?.toString()?.trim()] ?: LangExtras.exactToKey[root.text?.toString()?.trim()])?.also { origKeys[root] = it }
            if (e != null) root.text = t(lang, e)
        }
        if (root is ViewGroup) for (i in 0 until root.childCount) applyToTree(root.getChildAt(i), lang)
    }
}
