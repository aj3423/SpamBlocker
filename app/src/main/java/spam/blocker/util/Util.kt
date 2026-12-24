package spam.blocker.util

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.LocaleManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.LocaleList
import android.os.PowerManager
import android.os.UserManager
import android.provider.CalendarContract
import android.provider.CallLog.Calls
import android.provider.DocumentsContract
import android.provider.Settings
import android.provider.Telephony
import android.provider.Telephony.Sms
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.core.content.edit
import androidx.core.database.getLongOrNull
import androidx.core.database.getStringOrNull
import androidx.core.graphics.scale
import com.google.i18n.phonenumbers.PhoneNumberToCarrierMapper
import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.google.i18n.phonenumbers.geocoding.PhoneNumberOfflineGeocoder
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import spam.blocker.R
import spam.blocker.def.Def
import spam.blocker.def.Def.ANDROID_13
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

typealias Lambda = () -> Unit
typealias Lambda1<A> = (A) -> Unit
typealias Lambda2<A, B> = (A, B) -> Unit
typealias Lambda3<A, B, C> = (A, B, C) -> Unit
typealias Lambda4<A, B, C, D> = (A, B, C, D) -> Unit

inline fun Modifier.thenIf(
    condition: Boolean,
    modifier: Modifier.() -> Modifier
): Modifier = if (condition) modifier() else this

fun String.escape(): String {
    return this
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
        .replace("\t", "\\t")
}
// replace 
//   \u041d\u0435\u0436\u0435\u043b\u0430\u0442\u0435\u043b\u044c\u043d\u044b\u0439
// -> 
//   Нежелательный
fun String.unescapeUnicode(): String {
    return replace(Regex("""\\u([0-9A-Fa-f]{4})""")) { match ->
        val code = match.groupValues[1].toInt(16)
        code.toChar().toString()
    }
}

// parse json -> map
private fun toValue(element: Any) = when (element) {
    JSONObject.NULL -> null
    is JSONObject -> element.toMap()
    is JSONArray -> element.toList()
    else -> element
}

fun JSONArray.toList(): List<Any?> =
    (0 until length()).map { index -> toValue(get(index)) }

fun JSONObject.toMap(): Map<String, Any?> =
    keys().asSequence().associateWith { key -> toValue(get(key)) }

fun JSONObject.toStringMap(): Map<String, String> =
    keys().asSequence().associateWith { key -> toValue(get(key)) as String }

// A json serializer that allows unknown attributes
val PermissiveJson =  Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}
val PermissivePrettyJson =  Json {
    prettyPrint = true

    encodeDefaults = true
    ignoreUnknownKeys = true
}
val PermissivePrettyNoDefaultsJson =  Json {
    prettyPrint = true

    encodeDefaults = false
    ignoreUnknownKeys = true
}

// Apply all regex flags to the rawNumber, return the result string
fun String.applyRegexFlags(ctx: Context, regexFlags: Int): String {
    // 1. Strip leading +CC if "Ignore Country Code" is enabled
    var num = if (regexFlags.hasFlag(Def.FLAG_REGEX_IGNORE_CC)) {
        val intn = Util.parseInternationalNumber(ctx, this) // it returns Pair<CC, Phone>?
        intn?.second ?: this
    } else {
        this
    }

    // 2. Clear + and leading 0s if "Raw Number" is not enabled
    if(!regexFlags.hasFlag(Def.FLAG_REGEX_RAW_NUMBER)) {
        num = Util.clearNumber(num)
    }
    return num
}

// For matching phone numbers only, it handles all regex flags like: RawNumber/IgnoreCC
fun String.regexMatchesNumber(ctx: Context, rawNumber: String, regexFlags: Int): Boolean {
    val num = rawNumber.applyRegexFlags(ctx, regexFlags)

    val opts = Util.flagsToRegexOptions(regexFlags)
    return try {
        this.toRegex(opts).matches(num)
    } catch (_: Exception) {
        false
    }
}
// For matching anything other than phone number, it won't raise exception.
// An invalid pattern never matches, rules can get in through imports without being validated.
fun String.regexMatches(targetStr: String, regexFlags: Int = Def.DefaultRegexFlags): Boolean {
    val opts = Util.flagsToRegexOptions(regexFlags)
    return try {
        this.toRegex(opts).matches(targetStr)
    } catch (e: PatternSyntaxException) {
        logw("invalid regex, treated as no match: ${e.description} at index ${e.index}")
        false
    }
}

fun String.regexExtract(html: String, regexFlags: Int): String? {
    val opts = Util.flagsToRegexOptions(regexFlags)
    return Util.extractString(regex = this.toRegex(opts), haystack = html)
}

fun String.regexReplace(
    from: String,
    to: String,
    regexFlags: Int
): String {
    val opts = Util.flagsToRegexOptions(regexFlags)
    return from.toRegex(opts).replace(this, to)
}

fun String.truncate(limit: Int = 300, showEllipsis: Boolean = true): String {
    return if (length >= limit)
        this.substring(0, limit) + if (showEllipsis) "…" else ""
    else
        this
}

fun Uri.toFolderDisplayName(): String? {
    return try {
        val documentId = DocumentsContract.getTreeDocumentId(this)
            ?: DocumentsContract.getDocumentId(this)

        // Extract the part after the last colon
        val name = documentId.substringAfterLast(':')

        // Decode in case there are encoded characters (like %3A for :)
        Uri.decode(name)
            .replace("/", " > ") // make nested folders nicer
            .ifBlank { "?" }

    } catch (e: Exception) {
        null
    }
}

fun Uri.hasFolderAccess(ctx: Context): Boolean {
    // Get all the URIs the app currently has persisted access to
    val persistedPermissions = ctx.contentResolver.persistedUriPermissions

    return persistedPermissions.any { permission ->
        permission.uri == this &&
                permission.isReadPermission && // Read
                permission.isWritePermission   // Write
    }
}

object Util {

    fun <T>inRange(index: Int, list: List<T>) : Boolean {
        return index >= 0 && index < list.size
    }
    fun isFreshInstall(ctx: Context) : Boolean {
        return with(ctx.packageManager.getPackageInfo(ctx.packageName, 0)) {
            firstInstallTime == lastUpdateTime
        }
    }

    // Returns Pair<CC, Domestic> if it's an international number, or null if it's not
    fun parseInternationalNumber(ctx: Context, rawNumber: String): Pair<String, String>? {
        return if (rawNumber.startsWith("+")) { // if it starts with "+", parse it using a juicy regex
            val number = rawNumber.substring(1)

            val matcher =
                Pattern.compile("^([17]|2[07]|3[0123469]|4[013456789]|5[12345678]|6[0123456]|8[1246]|9[0123458]|\\d{3})\\d*?(\\d{4,6})$")
                    .matcher(number);
            if (!matcher.find()) {
                return null
            }
            val cc = matcher.group(1) ?: return null

            Pair(cc, number.substring(cc.length))
        } else { // there's no leading "+", check if it starts with local country code, e.g. 12223334444
            val cc = CountryCode.current(ctx)?.toString()
            if (cc == null) {
                null
            } else {
                if (rawNumber.startsWith(cc)) {
                    Pair(cc, rawNumber.substring(cc.length))
                } else {
                    null
                }
            }
        }
    }


    // Check if it only contains:
    //   0-9 space - ( )
    val nonAlphaPattern = "^[0-9\\s+\\-()]*\$".toRegex()
    fun isAlphaNumber(number: String): Boolean {
        return !nonAlphaPattern.matches(number)
    }
    // check if a string only contains:
    //   digit spaces + - ( )
    // Param:
    //   when `force`==true, numbers like "+123####" will also be cleared.
    fun clearNumber(number: String, force: Boolean = false): String {
        // check if it contains alphabetical characters like "Microsoft"
        if (!force && isAlphaNumber(number)) { // don't clear for enterprise string number
            return number
        }

        return number
            .trimStart('0') // remove leading "0"s
            .replace("-", "")
            .replace("+", "")
            .replace(" ", "")
            .replace("(", "")
            .replace(")", "")
    }

    fun extractString(regex: Regex, haystack: String): String? {
        /*
            lookbehind: there is `value`, no `group`
            capturing group: there are both `value` and `group`, should use `group` only

            so the logic is:
                if there is only `value`, no `group`
                    use `value`
                else if both exist
                    use `group`
         */
        val result = regex.find(haystack)

        val v = result?.value
        // https://github.com/aj3423/SpamBlocker/discussions/192#discussioncomment-11328612
        val group = result?.groups
            ?.drop(1) // skip group[0], it's always the entire string
            ?.filterNotNull()
            ?.firstOrNull()?.value

        if (v != null && group == null) {
            return v
        } else if (v != null && group != null) {
            return group
        }

        return null
    }

    private fun isRegexValid(regex: String): Boolean {
        return try {
            Regex(regex)
            true
        } catch (e: Exception) {
            false
        }
    }

    // The user is using wildcard `*` instead of `.*`, it could be a typo
    fun regexWildcardNotSupported(
        regexStr: String,
    ): Boolean {
        val regex = Regex("[0-9a-zA-Z]\\*")
        return regex.containsMatchIn(regexStr)
    }

    // It returns first found error
    fun validateRegex(
        ctx: Context,
        regexStr: String,
        disableNumberOptimization: Boolean
    ): String? {
        var s = regexStr
        if (s.isNotEmpty() && s.trim() != s)
            return ctx.getString(R.string.pattern_contain_invisible_characters)

        if (!isRegexValid(s))
            return ctx.getString(R.string.invalid_regex_pattern)

        if (s.startsWith("^")) // may be it's `^0` or `^+1`
            s = s.substring(1)

        if ((s.startsWith("+") || s.startsWith("\\+")) && !disableNumberOptimization)
            return listOf(
                ctx.getString(R.string.pattern_contain_leading_plus),
                ctx.getString(R.string.disable_number_optimization),
                ctx.getString(R.string.check_balloon_for_explanation),
            ).joinToString(separator = "\n")

        if (s.startsWith("0") && !disableNumberOptimization) {
            return listOf(
                ctx.getString(R.string.pattern_contain_leading_zeroes),
                ctx.getString(R.string.disable_number_optimization),
                ctx.getString(R.string.check_balloon_for_explanation),
            ).joinToString(separator = "\n")
        }

        return null
    }

    fun flagsToRegexOptions(flags: Int): Set<RegexOption> {
        val opts = mutableSetOf<RegexOption>()

        if (!flags.hasFlag(Def.FLAG_REGEX_CASE_SENSITIVE)) {
            opts.add(RegexOption.IGNORE_CASE)
        }

        opts.add(RegexOption.MULTILINE)
        opts.add(RegexOption.DOT_MATCHES_ALL)

        return opts
    }

    /* This function matches any `.` followed by a quantifier, including:
        .*  .+  .?  .{n}  .{n,}  .{n,m}  .*?  .+?  .??  .{n,m}?  .*+  .++  .?+
       and wrap them with ()
       e.g.:  `.*verif.*\\d+.*`  ->  `(.*)verif(.*)\\d+(.*)`
    */
    fun wrapDotQuantifiers(pattern: String): String {
        val dotQuantifierRegex = Regex(
            """\.(?:(?:[?*+]|(?:\+\?|\*\?|\?\?)|\{[0-9]+(?:,[0-9]*)?\})(?:[?+])?)"""
        )

        val result = StringBuilder()
        var lastEnd = 0

        dotQuantifierRegex.findAll(pattern).forEach { match ->
            // Add the text before this match
            result.append(pattern.substring(lastEnd, match.range.first))

            // Add the wrapped version: (.*?) or (.+?) etc.
            val captured = "(${match.value})"
            result.append(captured)

            lastEnd = match.range.last + 1
        }

        // Add the remaining part after last match
        if (lastEnd < pattern.length) {
            result.append(pattern.substring(lastEnd))
        }

        return result.toString()
    }
    fun makeAllGroupsNonCapturing(pattern: String): String {
        // Step 1: Replace already non-capturing groups with a placeholder
        //         so we don't touch them later
        val placeholder = "___NONCAP___"
        var result = pattern.replace(Regex("""\(\?:"""), placeholder)

        // Step 2: Replace normal capturing groups ( that are not preceded by ? )
        // We match balanced parentheses to avoid breaking nested groups
        result = result.replace(Regex("""\((?!\?)""")) { match ->
            // We found '(' that does NOT start a special group (?...
            "(?:"
        }

        // Step 3: Put back the original non-capturing groups
        result = result.replace(placeholder, "(?:")

        return result
    }


    /*
      Highlight keywords in the SMS content that caused the block.

      Instead of highlighting any concrete text, this function highlights the wildcards.
      For example:
        SMS content: `your verification code is: 12345, ...`
        RegEx: `.*verif.*?\d+.*`

      It's impossible to highlight text "verif" and "12345" in Red and other parts in Grey,
       so instead, use Red for the entire string and highlight the those  .*, .*?, .* in Grey.

      Steps:
        1. wrap all wildcards with ()
          `.*verif.*?\d+.*`  ->   `(.*)verif(.*?)\d+(.*)`
        2. match with the text
        3. highlight all matched groups in Grey
        4. highlight the rest in Red ("verif" and "12345")
     */
    fun highlightMatchedText(
        text: String,
        regexStr: String,
        regexFlags: Int,
        wildcardColor: Color,
        textColor: Color,
    ): AnnotatedString = buildAnnotatedString {
        // use `highlightColor` for the full text
        withStyle(style = SpanStyle(color = wildcardColor)) {
            append(text) // ← put full text first
        }

        val qRegexStr = regexStr
            // Remove all existing capturing group, e.g.
            //   `.*(verif|valid).*code.*?\d+.*`
            // ->
            //   `.*(?:verif|valid).*code.*?\d+.*`
            .run(::makeAllGroupsNonCapturing)

            // wrap dot quantifiers with brackets
            // ->
            //   `(.*)(?:verif|valid)(.*)code(.*?)\d+(.*`)
            .run(::wrapDotQuantifiers)

        val opts = flagsToRegexOptions(regexFlags)
        val result = qRegexStr.toRegex(opts).matchEntire(text)

        if (result == null) {
            return@buildAnnotatedString
        } else {
            result.groups.forEachIndexed { index, group ->
                // Skip group 0 (whole match), highlight all real capturing groups
                if (index == 0 || group == null) return@forEachIndexed

                addStyle(
                    style = SpanStyle(
                        color = textColor,
//                    fontWeight = FontWeight.Bold
                    ),
                    start = group.range.first,
                    end = group.range.last + 1
                )
            }
        }
    }

    private var cacheAppList: List<AppInfo>? = null
    private val lock_1 = Any()

    @SuppressLint("UseCompatLoadingForDrawables")
    fun listApps(ctx: Context): List<AppInfo> {
        synchronized(lock_1) {
            if (cacheAppList == null) {
                val pm = ctx.packageManager

                val packageInfos = getPackagesHoldingPermissions(
                    pm,
                    arrayOf(Manifest.permission.INTERNET)
                )

                cacheAppList = packageInfos.filter {
                    if (it.applicationInfo == null)
                        false
                    else
                        (it.applicationInfo!!.flags and ApplicationInfo.FLAG_SYSTEM) == 0
                }.map {
                    val appInfo = it.applicationInfo

                    AppInfo().apply {
                        pkgName = it.packageName
                        label = appInfo!!.loadLabel(pm).toString()
                        icon = appInfo.loadIcon(pm)
                    }
                }
            }
        }

        return cacheAppList!!
    }

    // android<13 will always return `false`
    @RequiresApi(Def.ANDROID_13)
    fun isDefaultSmsAppNotificationEnabled(ctx: Context): Boolean {
        // It can throw exception, ref: https://github.com/aj3423/SpamBlocker/issues/122
        try {
            val defSmsPkg = Telephony.Sms.getDefaultSmsPackage(ctx)

            val pm = ctx.packageManager

            val result = pm.checkPermission(Manifest.permission.POST_NOTIFICATIONS, defSmsPkg)

            return result == PERMISSION_GRANTED
        } catch (e: Exception) {
            loge("exception in isDefaultSmsAppNotificationEnabled: $e")
            return false
        }
    }

    fun openDefaultSmsAppNotificationSetting(ctx: Context) {
        try {
            val defSmsPkg = Telephony.Sms.getDefaultSmsPackage(ctx)

            val intent = Intent().apply {
                action = Settings.ACTION_APP_NOTIFICATION_SETTINGS
                putExtra(Settings.EXTRA_APP_PACKAGE, defSmsPkg)
            }
            ctx.startActivity(intent)
        } catch (e: Exception) {
            loge("exception in openSettingForDefaultSmsApp: $e")
        }
    }

    fun isPackageInstalled(ctx: Context, pkgName: String): Boolean {
        val pm = ctx.packageManager
        val flags = 0
        return try {
            pm.getPackageUid(pkgName, flags)
            true
        } catch (_: Exception) {
            false
        }
    }

    // Get the geolocation from the number using libphonenumber's geo database
    fun numberGeoLocation(ctx: Context, rawNumber: String) : String? {
        return try {
            val phoneUtil = PhoneNumberUtil.getInstance()
            val geocoder = PhoneNumberOfflineGeocoder.getInstance()

            val ccAlpha2 = CountryCode.alpha2(ctx) // "US"
            val phoneNumber = phoneUtil.parse(rawNumber, ccAlpha2)

            if (!phoneUtil.isValidNumber(phoneNumber)) {
                return null
            }
            val location = geocoder.getDescriptionForNumber(phoneNumber, Locale.getDefault())
            location
        } catch (_: Exception) {
            null
        }
    }
    // Get the carrier name from the number using libphonenumber's carrier database
    fun numberCarrier(ctx: Context, rawNumber: String) : String? {
        return try {
            val phoneUtil = PhoneNumberUtil.getInstance()
            val carrierMapper = PhoneNumberToCarrierMapper.getInstance()

            val ccAlpha2 = CountryCode.alpha2(ctx) // "US"
            val phoneNumber = phoneUtil.parse(rawNumber, ccAlpha2)

            if (!phoneUtil.isValidNumber(phoneNumber)) {
                return null
            }
            val carrier = carrierMapper.getNameForNumber(phoneNumber, Locale.getDefault())
            carrier
        } catch (_: Exception) {
            null
        }
    }

    fun isEmergencyNumber(ctx: Context, rawNumber: String) : Boolean {
        return try { // try catch here is necessary: https://github.com/aj3423/SpamBlocker/issues/708
            val telephonyManager = ctx.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            telephonyManager.isEmergencyNumber(rawNumber)
        } catch (_: Exception) {
            false
        }
    }
    fun setLocale(ctx: Context, languageCode: String) {
        if (Build.VERSION.SDK_INT >= ANDROID_13) {
            // Convert pt-rBR -> pt-BR, which is the format used by Android API.
            val normalizedCode = languageCode.replace("-r", "-")
            val localeList = LocaleList.forLanguageTags(normalizedCode)
            ctx.getSystemService(LocaleManager::class.java)?.applicationLocales = localeList
        } else {
            setLocale_Android_12(ctx, languageCode)
        }
    }

    // `updateConfiguration` only works on app start
    // Do NOT use `AppCompatDelegate.setApplicationLocales()`, that library costs 400k bytes.
    private fun setLocale_Android_12(ctx: Context, languageCode: String) {
        val locale = if (languageCode == "")
            Locale.getDefault()
        else {
            if (languageCode.contains("-")) { // e.g.: pt-rBR
                val parts = languageCode.split("-")
                val p0 = parts[0]
                val p1 = parts[1]
                if (p1.startsWith("r")) {
                    Locale(p0, p1.substring(1)) // remove leading "r" from "rBR"
                } else {
                    Locale(p0, p1)
                }
            } else {
                Locale(languageCode)
            }
        }
        Locale.setDefault(locale)

        val resources = ctx.resources
        val configuration = resources.configuration
        configuration.setLocale(locale)

        resources.updateConfiguration(configuration, resources.displayMetrics)
    }

    fun isRunningInWorkProfile(ctx: Context): Boolean {
        val um = ctx.getSystemService(Context.USER_SERVICE) as UserManager

        return if (Build.VERSION.SDK_INT >= Def.ANDROID_11) { // android 10 ignored
            um.isManagedProfile
        } else
            false
    }

    // returns `true` if it's the first time
    fun doOnce(ctx: Context, tag: String, doSomething: () -> Unit): Boolean {
        val spf = spf.SharedPref(ctx)
        val alreadyExist = spf.prefs.getBoolean(tag, false)
        if (!alreadyExist) {
            spf.prefs.edit { putBoolean(tag, true) }
            doSomething()
            return true
        }
        return false
    }

    fun isUUID(string: String): Boolean {
        return try {
            UUID.fromString(string)
            true
        } catch (exception: IllegalArgumentException) {
            false
        }
    }

    // extract "abc" from "https://www.abc.com/...."
    fun domainFromUrl(url: String?): String? {
        if (url == null)
            return null

        return try {
            val uri = Uri.parse(url)
            val host = uri.host ?: return null
            val domain = host.split('.').takeLast(2).joinToString(".")
            domain
        } catch (_: Exception) {
            null
        }
    }

    // Device is considered in lockscreen mode if:
    // 1. Screen is off
    // 2. Screen is on but requires PIN/passcode/... to unlock
    fun isDeviceLocked(ctx: Context): Boolean {
        val keyguardManager = ctx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val powerManager = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager

        // Check if the screen is off
        val isScreenOff = !powerManager.isInteractive

        // Check if the device is locked (requires authentication)
        val isDeviceLocked = keyguardManager.isDeviceLocked

        return isScreenOff || isDeviceLocked
    }


    fun listUsedAppWithinXSecond(ctx: Context, sec: Int): List<String> {
        val mapApps = mutableMapOf<String, Boolean>()

        val usageStatsManager =
            ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val currentTime = Now.currentMillis()
        val events = usageStatsManager.queryEvents(currentTime - sec * 1000, currentTime)

        while (events.hasNextEvent()) {
            val event = UsageEvents.Event()
            events.getNextEvent(event)

            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                event.eventType == UsageEvents.Event.ACTIVITY_PAUSED ||
                event.eventType == UsageEvents.Event.ACTIVITY_STOPPED
            ) {
                mapApps[event.packageName] = true
            }
        }

        return mapApps.keys.toList()
    }

    // Get all events of a list of apps.
    // Returns a Map<pkgName, List<Event>>
    fun getAppsEvents(
        ctx: Context,
        pkgNames: Set<String>,
        withinMillis: Long = 24 * 3600 * 1000, // last 24 hours
    ): Map<String, List<UsageEvents.Event>> {
        val ret = mutableMapOf<String, MutableList<UsageEvents.Event>>()

        val usageStatsManager =
            ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val currentTime = Now.currentMillis()
        val events = usageStatsManager.queryEvents(currentTime - withinMillis, currentTime)

        while (events.hasNextEvent()) {
            val event = UsageEvents.Event()
            events.getNextEvent(event)

            val pkg = event.packageName
            if (pkgNames.contains(pkg)) {
                ret.getOrPut(pkg) { mutableListOf() }.add(event)
            }
        }
        return ret
    }

    fun isAppInForeground(ctx: Context, targetPackageName: String): Boolean {
        val usageStatsManager = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager?
            ?: return false // Usage stats service not available

        val now = System.currentTimeMillis()
        // Query stats for a short period (e.g., last 10 seconds)
        // Adjust the interval as needed, but keep it short for efficiency.
        val usageStatsList = usageStatsManager.queryUsageStats(
            UsageStatsManager.INTERVAL_DAILY,
            now - 1000 * 10, // 10 seconds ago
            now
        )

        if (usageStatsList == null || usageStatsList.isEmpty()) {
            return false
        }

        // Sort stats by last time used in descending order
        usageStatsList.sortByDescending { it.lastTimeUsed }

        // The first element in the sorted list is the most recently used app
        val mostRecentApp = usageStatsList[0]

        // Check if the most recently used app's package name matches the target
        return mostRecentApp.packageName == targetPackageName
    }

    fun isSmsAppInForeground(ctx: Context) : Boolean {
        return try {
            val defaultSmsApp = Telephony.Sms.getDefaultSmsPackage(ctx)
            isAppInForeground(ctx, defaultSmsApp)
        } catch (_: Exception) {
            false
        }
    }

    // List all foreground service names that have started but not stopped yet.
    fun listRunningForegroundServiceNames(
        appEvents: List<UsageEvents.Event>?,
    ): List<String> {

        val startedServices = mutableMapOf<String, Boolean>()
        appEvents
            ?.filter {
                it.eventType == UsageEvents.Event.FOREGROUND_SERVICE_START
                        || it.eventType == UsageEvents.Event.FOREGROUND_SERVICE_STOP
            }
            ?.forEach {
                // Set to `true` if it's START, set to `false` if it's STOP
                startedServices[it.className] =
                    it.eventType == UsageEvents.Event.FOREGROUND_SERVICE_START
            }

        return startedServices.filterValues { it  }.keys.toList()
    }

    fun getPackagesHoldingPermissions(
        pm: PackageManager,
        permissions: Array<String>
    ): List<PackageInfo> {
        return if (Build.VERSION.SDK_INT >= Def.ANDROID_14) {
            pm.getPackagesHoldingPermissions(
                permissions,
                PackageManager.PackageInfoFlags.of(0L)
            )
        } else {
            pm.getPackagesHoldingPermissions(permissions, 0)
        }
    }
    class CallInfo(
        val rawNumber: String,
        val type: Int, // answered, missed, ...
        val time: Long,
        val duration: Long, // in seconds
    )
    fun getHistoryCalls(
        ctx: Context,
        direction: Int, // Def.DIRECTION_INCOMING, Def.DIRECTION_OUTGOING
        withinMillis: Long?
    ): List<CallInfo> {
        if (!Permission.callLog.isGranted) { // required for querying content resolver Calls.CONTENT_URI
            return listOf()
        }

        val selection = mutableListOf<String>()

        withinMillis?.let {
            selection.add(
                "${Calls.DATE} >= ${System.currentTimeMillis() - withinMillis}"
            )
        }

        if (direction == Def.DIRECTION_INCOMING) {
            selection.add(
                "${Calls.TYPE} IN (${Calls.INCOMING_TYPE}, ${Calls.MISSED_TYPE}, ${Calls.VOICEMAIL_TYPE}, ${Calls.REJECTED_TYPE}, ${Calls.BLOCKED_TYPE}, ${Calls.ANSWERED_EXTERNALLY_TYPE})"
            )
        } else {
            selection.add(
                "${Calls.TYPE} = ${Calls.OUTGOING_TYPE}"
            )
        }

        val ret = mutableListOf<CallInfo>()
        ctx.contentResolver.query(
            Calls.CONTENT_URI,
            arrayOf(
                Calls.NUMBER,
                Calls.TYPE,
                Calls.DURATION,
                Calls.DATE,
            ),
            selection.joinToString(" AND "),
            null,
            null
        )?.use {
            if (it.moveToFirst()) {
                do {
                    ret += CallInfo(
                        rawNumber = it.getStringOrNull(0) ?: "",
                        type = it.getInt(1),
                        duration = it.getLong(2),
                        time = it.getLong(3)
                    )
                } while (it.moveToNext())
            }
        }
        return ret
    }
    fun getHistoryCallsByNumber(
        ctx: Context,
        phoneNumber: PhoneNumber,
        direction: Int, // Def.DIRECTION_INCOMING, Def.DIRECTION_OUTGOING
        withinMillis: Long?
    ): List<CallInfo> {
        return getHistoryCalls(ctx, direction, withinMillis)
            .filter {
                phoneNumber.isSame(it.rawNumber)
            }
    }
    fun recentCalls(
        ctx: Context,
        withinMillis: Long,

        includingBlocked: Boolean,
        includingAnswered: Boolean,
        minCallDurationSec: Int,
    ): List<CallInfo> {
        return getHistoryCalls(ctx, Def.DIRECTION_INCOMING, withinMillis)
            .filter {
                when (it.type) {
                    Calls.REJECTED_TYPE, Calls.BLOCKED_TYPE -> includingBlocked
                    else -> {
                        if (includingAnswered) {
                            // > 0 means it's answered
                            it.duration > 0 && it.duration < minCallDurationSec.toLong() * 1000
                        } else {
                            false
                        }
                    }
                }
            }
    }

    class SmsInfo(
        val rawNumber: String,
//        val type: Int, // sent, ...
        val content: String,
        val time: Long,
    )
    fun getHistorySMSes(
        ctx: Context,
        direction: Int, // Def.DIRECTION_INCOMING, Def.DIRECTION_OUTGOING
        withinMillis: Long,
        limit: Int? = null,
    ): List<SmsInfo> {
        val selection = mutableListOf(
            "${Sms.DATE} >= ${Now.currentMillis() - withinMillis}"
        )

        if (direction == Def.DIRECTION_INCOMING) {
            selection.add(
                "${Sms.TYPE} = ${Sms.MESSAGE_TYPE_INBOX}"
            )
        } else {
            selection.add(
                "${Sms.TYPE} IN (${Sms.MESSAGE_TYPE_SENT}, ${Sms.MESSAGE_TYPE_OUTBOX}, ${Sms.MESSAGE_TYPE_FAILED})"
            )
        }

        val projection = mutableListOf(Sms.ADDRESS, Sms.BODY, Sms.DATE)

        val sortOrder = limit?.let { "${Sms.DATE} DESC LIMIT $it" }

        val ret = mutableListOf<SmsInfo>()
        try {
            ctx.contentResolver.query(
                Sms.CONTENT_URI,
                projection.toTypedArray(),
                selection.joinToString(" AND "),
                null,
                sortOrder
            )?.use {
                if (it.moveToFirst()) {
                    do {
                        val messagedNumber = it.getStringOrNull(0) ?: ""
                        val content = it.getStringOrNull(1) ?: ""
                        val time = it.getLongOrNull(2) ?: 0L
                        ret += SmsInfo(rawNumber = messagedNumber, content = content, time = time)

                    } while (it.moveToNext())
                }
            }
        } catch (ignore: Exception) {
        }
        return ret
    }
    fun countHistorySMSByNumber(
        ctx: Context,
        phoneNumber: PhoneNumber,
        direction: Int, // Def.DIRECTION_INCOMING, Def.DIRECTION_OUTGOING
        withinMillis: Long
    ): Int {
        return getHistorySMSes(ctx, direction, withinMillis).filter {
            phoneNumber.isSame(it.rawNumber)
        }.size
    }

    fun ongoingCalendarEvents(ctx: Context) : List<String> {
        if (!Permission.calendar.isGranted)
            return listOf()
        val contentResolver = ctx.contentResolver
        val currentTime = System.currentTimeMillis()
        val timeBuffer = 24 * 60 * 60 * 1000 // 24 hours in milliseconds

        // Define the projection (columns to retrieve)
        val projection = arrayOf(
//            CalendarContract.Events._ID,
            CalendarContract.Events.TITLE,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.DTEND
        )

        // Query events within a time range (e.g., from now to 24 hours ago/forward)
        val selection = "${CalendarContract.Events.DTSTART} <= ? AND ${CalendarContract.Events.DTEND} >= ?"
        val selectionArgs = arrayOf(
            (currentTime + timeBuffer).toString(),
            (currentTime - timeBuffer).toString()
        )

        val cursor: Cursor? = contentResolver.query(
            CalendarContract.Events.CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            null
        )

        // List to store ongoing events
        val ongoingEvents = mutableListOf<String>()

        cursor?.use {
            while (it.moveToNext()) {
//                val eventId = it.getLong(it.getColumnIndexOrThrow(CalendarContract.Events._ID))
                val title = it.getString(it.getColumnIndexOrThrow(CalendarContract.Events.TITLE))
                val startTime = it.getLong(it.getColumnIndexOrThrow(CalendarContract.Events.DTSTART))
                val endTime = it.getLong(it.getColumnIndexOrThrow(CalendarContract.Events.DTEND))

                // Check if current time is between startTime and endTime
                if (currentTime in startTime..endTime) {
                    ongoingEvents.add(title)
                }
            }
        }
        return ongoingEvents
    }

    fun isInCall(ctx: Context): Boolean {
        // 1. Fast permissionless check first
        val audioManager = ctx.getSystemService(AudioManager::class.java)
        when (audioManager?.mode) {
            AudioManager.MODE_IN_CALL,
            AudioManager.MODE_IN_COMMUNICATION -> return true
        }

        // 2. Official Telecom check when permission is available
        if (!Permission.phoneState.isGranted) return false

        return try {
            val telecomManager = ctx.getSystemService(TelecomManager::class.java)
            telecomManager?.isInCall == true
        } catch (e: SecurityException) {
            logw("isInCall(): telecom restricted: ${e.message}")
            false
        } catch (e: Exception) {
            loge("isInCall(): telecom check failed: ${e.message}")
            false
        }
    }

    // Scale icons 6m -> 100kb, for use in notification channels
    fun scaleIcon(
        bytes: ByteArray,
        maxSizePx: Int = 96
    ): ByteArray? {
        return try {
            // Decode with alpha channel support
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }

            val original = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                ?: return null

            // Only downscale if the image is larger than maxSizePx
            val scaledBitmap: Bitmap = if (maxOf(original.width, original.height) > maxSizePx) {
                val scale = maxSizePx.toFloat() / maxOf(original.width, original.height)
                original.scale((original.width * scale).toInt(), (original.height * scale).toInt())
            } else {
                original
            }

            // Compress back to PNG (preserves transparency)
            ByteArrayOutputStream().use { outputStream ->
                scaledBitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
                outputStream.toByteArray()
            }
        } catch (e: Exception) {
            null
        }
    }
}