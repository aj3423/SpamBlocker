package spam.blocker.ui.history

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import spam.blocker.Events
import spam.blocker.G
import spam.blocker.R
import spam.blocker.db.ContentRegexTable
import spam.blocker.db.NumberRegexTable
import spam.blocker.db.SpamTable
import spam.blocker.def.Def
import spam.blocker.def.Def.RESULT_ALLOWED_BY_CARRIER_REGEX
import spam.blocker.def.Def.RESULT_ALLOWED_BY_CNAP_REGEX
import spam.blocker.def.Def.RESULT_ALLOWED_BY_CONTACT_GROUP_REGEX
import spam.blocker.def.Def.RESULT_ALLOWED_BY_CONTACT_PREFIX_REGEX
import spam.blocker.def.Def.RESULT_ALLOWED_BY_CONTACT_REGEX
import spam.blocker.def.Def.RESULT_ALLOWED_BY_CONTENT_REGEX
import spam.blocker.def.Def.RESULT_ALLOWED_BY_DATABASE_PREFIX_REGEX
import spam.blocker.def.Def.RESULT_ALLOWED_BY_GEO_LOCATION_REGEX
import spam.blocker.def.Def.RESULT_ALLOWED_BY_NAIVE_BAYES
import spam.blocker.def.Def.RESULT_ALLOWED_BY_NUMBER_REGEX
import spam.blocker.def.Def.RESULT_BLOCKED_BY_CARRIER_REGEX
import spam.blocker.def.Def.RESULT_BLOCKED_BY_CNAP_REGEX
import spam.blocker.def.Def.RESULT_BLOCKED_BY_CONTACT_GROUP_REGEX
import spam.blocker.def.Def.RESULT_BLOCKED_BY_CONTACT_PREFIX_REGEX
import spam.blocker.def.Def.RESULT_BLOCKED_BY_CONTACT_REGEX
import spam.blocker.def.Def.RESULT_BLOCKED_BY_CONTENT_REGEX
import spam.blocker.def.Def.RESULT_BLOCKED_BY_DATABASE_PREFIX_REGEX
import spam.blocker.def.Def.RESULT_BLOCKED_BY_GEO_LOCATION_REGEX
import spam.blocker.def.Def.RESULT_BLOCKED_BY_NAIVE_BAYES
import spam.blocker.def.Def.RESULT_BLOCKED_BY_NUMBER_REGEX
import spam.blocker.def.Def.RESULT_BLOCKED_BY_SPAM_DB
import spam.blocker.def.Def.isBlocked
import spam.blocker.service.checker.ByRegexRule
import spam.blocker.service.checker.Checker
import spam.blocker.service.checker.Checker.PassedByDefault
import spam.blocker.service.checker.CheckingFrom
import spam.blocker.service.checker.IChecker
import spam.blocker.service.checker.numberRuleToChecker
import spam.blocker.ui.M
import spam.blocker.ui.history.HistoryOptions.showHistoryIndicator
import spam.blocker.ui.setting.quick.Bayes
import spam.blocker.ui.setting.regex.RegexMode
import spam.blocker.ui.widgets.ResIcon
import spam.blocker.ui.widgets.RowVCenterSpaced
import spam.blocker.util.ComplementNaiveBayes
import spam.blocker.util.FileUtils.readInternalFile
import spam.blocker.util.spf

data class Indicator(
    val type: Int, // same as CheckResult.type, e.g.: RESULT_BLOCKED_BY_SPAM_DB
    val priority: Int, // 0 for spamDB, or rule.priority
)
typealias Indicators = List<Indicator>

@Composable
fun IndicatorIcons(indicators: Indicators) {
    val C = G.palette

    RowVCenterSpaced(2) {
        // Db existence indicator
        indicators.sortedByDescending { it.priority }.forEach {
            when (it.type) {
                RESULT_BLOCKED_BY_SPAM_DB -> {
                    ResIcon(R.drawable.ic_db_delete, modifier = M.size(16.dp), color = C.error)
                }

                RESULT_ALLOWED_BY_NUMBER_REGEX, RESULT_BLOCKED_BY_NUMBER_REGEX -> {
                    RegexMode.PhoneNumber().Icon(color = if(isBlocked(it.type)) C.error else C.success)
                }
                RESULT_ALLOWED_BY_CONTACT_REGEX, RESULT_BLOCKED_BY_CONTACT_REGEX -> {
                    RegexMode.ContactName().Icon(color = if(isBlocked(it.type)) C.error else C.success)
                }
                RESULT_ALLOWED_BY_CONTACT_GROUP_REGEX, RESULT_BLOCKED_BY_CONTACT_GROUP_REGEX -> {
                    RegexMode.ContactGroup().Icon(color = if(isBlocked(it.type)) C.error else C.success)
                }
                RESULT_ALLOWED_BY_CONTACT_PREFIX_REGEX, RESULT_BLOCKED_BY_CONTACT_PREFIX_REGEX -> {
                    RegexMode.ContactPrefix().Icon(color = if(isBlocked(it.type)) C.error else C.success)
                }
                RESULT_ALLOWED_BY_CNAP_REGEX, RESULT_BLOCKED_BY_CNAP_REGEX -> {
                    RegexMode.CallerName().Icon(color = if(isBlocked(it.type)) C.error else C.success)
                }
                RESULT_ALLOWED_BY_GEO_LOCATION_REGEX, RESULT_BLOCKED_BY_GEO_LOCATION_REGEX -> {
                    RegexMode.Geolocation().Icon(color = if(isBlocked(it.type)) C.error else C.success)
                }
                RESULT_ALLOWED_BY_CARRIER_REGEX, RESULT_BLOCKED_BY_CARRIER_REGEX -> {
                    RegexMode.Carrier().Icon(color = if(isBlocked(it.type)) C.error else C.success)
                }
                RESULT_ALLOWED_BY_DATABASE_PREFIX_REGEX, RESULT_BLOCKED_BY_DATABASE_PREFIX_REGEX -> {
                    RegexMode.DatabasePrefix().Icon(color = if(isBlocked(it.type)) C.error else C.success)
                }

                RESULT_ALLOWED_BY_CONTENT_REGEX -> {
                    ResIcon(R.drawable.ic_sms_pass, modifier = M.size(14.dp), color = C.success)
                }
                RESULT_BLOCKED_BY_CONTENT_REGEX -> {
                    ResIcon(R.drawable.ic_sms_blocked, modifier = M.size(14.dp), color = C.error)
                }
                RESULT_BLOCKED_BY_NAIVE_BAYES, RESULT_ALLOWED_BY_NAIVE_BAYES -> {
                    ResIcon(
                        R.drawable.ic_ai,
                        modifier = M.size(18.dp),
                        color = if (it.type == RESULT_BLOCKED_BY_NAIVE_BAYES) C.error else C.success
                    )
                }
            }
        }
    }
}

// Keep track of:
//  1. number's existence in the spam database.
//  2. number matches any regex rule
//  3. sms content matches regex rule
// and show red/green indicators(icons) before the number
@Composable
fun IndicatorsWrapper(
    vm: HistoryViewModel,
    content: @Composable (
            (number: String, cnap: String?, smsContent: String?, simSlot: Int?) -> Indicators,
            Boolean,
    ) -> Unit,
) {
    val ctx = LocalContext.current

    var onRefresh by remember { mutableStateOf(false) }

    // load from tables and generate ICheckers
    fun loadNumberCheckers(): List<IChecker> {
        val ret = if (showHistoryIndicator.value) {
            NumberRegexTable().listAll(ctx).map {
                it.numberRuleToChecker(ctx)
            }
        } else listOf()

        return ret + PassedByDefault(ctx)
    }

    fun loadContentCheckers(): List<IChecker> {
        val ret = if (showHistoryIndicator.value && vm.forType == Def.ForSms) {
            ContentRegexTable().listAll(ctx).map {
                Checker.Content(ctx, it)
            }
        } else listOf()
        return ret + PassedByDefault(ctx)
    }

    var numberCheckers by remember(showHistoryIndicator.value) {
        mutableStateOf(loadNumberCheckers())
    }
    var contentCheckers by remember(showHistoryIndicator.value) {
        mutableStateOf(loadContentCheckers())
    }


    // Refresh the list on regex change or spam db change
    Events.regexRuleUpdated.Listen {
        numberCheckers = loadNumberCheckers()
        contentCheckers = loadContentCheckers()
        onRefresh = !onRefresh // refresh all records
    }
    Events.spamDbUpdated.Listen {
        onRefresh = !onRefresh // refresh all records
    }

    fun check(number: String, cnap: String?, smsContent: String?, simSlot: Int?): Indicators {
        return buildList {
            // 1. Number exist in spam db?
            run {
                if (SpamTable.findByNumber(ctx, number) != null) {
                    add(
                        Indicator(type = RESULT_BLOCKED_BY_SPAM_DB, priority = spf.SpamDB(ctx).priority)
                    )
                }
            }

            if (vm.forType == Def.ForNumber) { // in Call Tab
                // 2. Check if the call number matches any Number Rule?
                run {

                    val (checkResult, _, _) = Checker.checkCall(
                        ctx = ctx,
                        logger = null,
                        rawNumber = number,
                        cnap = cnap,
                        checkers = numberCheckers,
                        simSlot = simSlot,
                        checkingFrom = CheckingFrom.FromHistoryIndicator
                    )
                    val resultType = checkResult.byType

                    when (resultType) {
                        RESULT_ALLOWED_BY_NUMBER_REGEX, RESULT_BLOCKED_BY_NUMBER_REGEX,
                        RESULT_ALLOWED_BY_CONTACT_REGEX, RESULT_BLOCKED_BY_CONTACT_REGEX,
                        RESULT_ALLOWED_BY_CONTACT_GROUP_REGEX, RESULT_BLOCKED_BY_CONTACT_GROUP_REGEX,
                        RESULT_ALLOWED_BY_CONTACT_PREFIX_REGEX, RESULT_BLOCKED_BY_CONTACT_PREFIX_REGEX,
                        RESULT_ALLOWED_BY_CNAP_REGEX, RESULT_BLOCKED_BY_CNAP_REGEX,
                        RESULT_ALLOWED_BY_GEO_LOCATION_REGEX, RESULT_BLOCKED_BY_GEO_LOCATION_REGEX,
                        RESULT_ALLOWED_BY_CARRIER_REGEX, RESULT_BLOCKED_BY_CARRIER_REGEX,
                        RESULT_ALLOWED_BY_DATABASE_PREFIX_REGEX, RESULT_BLOCKED_BY_DATABASE_PREFIX_REGEX

                            -> {
                                add(
                                    Indicator(
                                        type = resultType,
                                        priority = (checkResult as ByRegexRule).rule?.priority
                                            ?: -1, // -1: rule deleted
                                    )
                                )
                             }
                    }
                }
            } else { // in SMS Tab

                // 2. Check if the sms number matches any Number Rule?
                run {
                    val (checkResult, _, _) = Checker.checkSms(
                        ctx = ctx,
                        logger = null,
                        rawNumber = number,
                        messageBody = smsContent ?: "",
                        simSlot = simSlot,
                        checkers = numberCheckers,
                    )
                    val resultType = checkResult.byType

                    when (resultType) {
                        RESULT_ALLOWED_BY_NUMBER_REGEX, RESULT_BLOCKED_BY_NUMBER_REGEX,
                        RESULT_ALLOWED_BY_CONTACT_REGEX, RESULT_BLOCKED_BY_CONTACT_REGEX,
                        RESULT_ALLOWED_BY_CONTACT_GROUP_REGEX, RESULT_BLOCKED_BY_CONTACT_GROUP_REGEX,
                        RESULT_ALLOWED_BY_CONTACT_PREFIX_REGEX, RESULT_BLOCKED_BY_CONTACT_PREFIX_REGEX,
                        RESULT_ALLOWED_BY_CNAP_REGEX, RESULT_BLOCKED_BY_CNAP_REGEX,
                        RESULT_ALLOWED_BY_GEO_LOCATION_REGEX, RESULT_BLOCKED_BY_GEO_LOCATION_REGEX,
                        RESULT_ALLOWED_BY_CARRIER_REGEX, RESULT_BLOCKED_BY_CARRIER_REGEX,
                        RESULT_ALLOWED_BY_DATABASE_PREFIX_REGEX, RESULT_BLOCKED_BY_DATABASE_PREFIX_REGEX

                            -> {
                                add(
                                    Indicator(
                                        type = resultType,
                                        priority = (checkResult as ByRegexRule).rule?.priority
                                            ?: -1, // -1: rule deleted
                                    )
                                )
                            }
                    }
                }
                // 3. Check if the SMS matches any Content Rule?
                run {
                    val (checkResult, _, _) = Checker.checkSms(
                        ctx = ctx,
                        logger = null,
                        rawNumber = number,
                        messageBody = smsContent ?: "",
                        simSlot = simSlot,
                        checkers = contentCheckers,
                    )
                    val resultType = checkResult.byType

                    when (checkResult.byType) {
                        RESULT_ALLOWED_BY_CONTENT_REGEX, RESULT_BLOCKED_BY_CONTENT_REGEX -> {
                            add(
                                Indicator(
                                    type = resultType,
                                    priority = (checkResult as ByRegexRule).rule?.priority
                                        ?: -1, // -1: rule deleted
                                )
                            )
                        }
                    }
                }

                // 4. Local AI classification
                val spf = spf.NaiveBayes(ctx)
                if (spf.isEnabled) {
                    val modelBytes = readInternalFile(ctx, Bayes.Model_File)
                    if (modelBytes != null) {
                        val threshold = spf.threshold

                        val cnb = ComplementNaiveBayes()
                        cnb.deserialize(String(modelBytes))
                        val prob = cnb.spamProbability(smsContent ?: "")
                        val isSpam = prob > threshold


                        add(
                            Indicator(
                                type = if(isSpam) RESULT_BLOCKED_BY_NAIVE_BAYES else RESULT_ALLOWED_BY_NAIVE_BAYES,
                                priority = if(isSpam) spf.prioritySpam else spf.priorityHam
                            )
                        )
                    }
                }
            }
        }
    }

    content(::check, onRefresh)
}
