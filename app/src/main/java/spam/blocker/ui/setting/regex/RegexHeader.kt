package spam.blocker.ui.setting.regex

import android.annotation.SuppressLint
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import spam.blocker.Events
import spam.blocker.G
import spam.blocker.R
import spam.blocker.config.Configs
import spam.blocker.config.ContentRules
import spam.blocker.config.NumberRules
import spam.blocker.db.RegexRule
import spam.blocker.db.defaultRegexRuleByType
import spam.blocker.def.Def
import spam.blocker.ui.M
import spam.blocker.ui.setting.LabeledRow
import spam.blocker.ui.widgets.ConfigImportDialog
import spam.blocker.ui.widgets.DividerItem
import spam.blocker.ui.widgets.GreyIcon
import spam.blocker.ui.widgets.GreyIcon16
import spam.blocker.ui.widgets.GreyIcon18
import spam.blocker.ui.widgets.HtmlText
import spam.blocker.ui.widgets.LabelItem
import spam.blocker.ui.widgets.MenuButton
import spam.blocker.ui.widgets.PopupDialog
import spam.blocker.ui.widgets.ResIcon
import spam.blocker.ui.widgets.RowVCenterSpaced
import spam.blocker.ui.widgets.Str
import spam.blocker.ui.widgets.StrokeButton
import spam.blocker.util.Lambda
import spam.blocker.util.Lambda1
import spam.blocker.util.PermissiveJson

@SuppressLint("LocalContextGetResourceValueCall")
@Composable
fun RegexHeader(
    vm: RegexViewModel,
) {
    val C = G.palette
    val ctx = LocalContext.current
    val forType = vm.forType

    val labelId = remember {
        when (forType) {
            Def.ForNumber -> R.string.label_number_rules
            Def.ForSms -> R.string.label_content_rules
            else -> R.string.quick_copy
        }
    }


    var initRule by remember { mutableStateOf<RegexRule?>(null) }
    val addRuleTrigger = rememberSaveable { mutableStateOf(false) }

    if (addRuleTrigger.value) {
        EditRegexDialog(
            trigger = addRuleTrigger,
            initRule = initRule ?: defaultRegexRuleByType(forType),
            forType = forType,
            onSave = { newRule ->
                // 1. add to db
                vm.table.addNew(ctx, newRule)

                // 2. reload from db
                vm.reloadDb(ctx)
            }
        )
    }

    val errTrigger = remember { mutableStateOf(false) }
    var errStr by remember { mutableStateOf("") }
    PopupDialog(errTrigger) {
        Text(
            text = errStr,
            color = C.error
        )
    }

    val importTrigger = remember { mutableStateOf(false) }
    if (importTrigger.value) {
        ConfigImportDialog(
            trigger = importTrigger,
        ) { configJson ->
            when (forType) {
                Def.ForNumber, Def.ForSms -> {
                    val configs = Configs.decodeFromJson(configJson)
                    val imported = if (forType == Def.ForNumber) {
                        configs.numberRules ?: NumberRules().apply {
                            rules.add(PermissiveJson.decodeFromString<RegexRule>(configJson))
                        }
                    } else {
                        configs.contentRules ?: ContentRules().apply {
                            rules.add(PermissiveJson.decodeFromString<RegexRule>(configJson))
                        }
                    }
                    imported.append(ctx)
                }
                else -> {
                    val newRule = PermissiveJson.decodeFromString<RegexRule>(configJson).copy(id = 0)
                    vm.table.addNew(ctx, newRule)
                }
            }
            // reload UI
            vm.reloadDb(ctx)
        }
    }

    val shortClickItems = remember {
        val ret = mutableListOf(
            LabelItem(
                label = ctx.getString(R.string.customize),
                leadingIcon = { GreyIcon(R.drawable.ic_note) }
            ) {
                initRule = null
                addRuleTrigger.value = true
            },
            LabelItem(
                label = ctx.getString(R.string.import_),
                leadingIcon = { GreyIcon(R.drawable.ic_import) }
            ) {
                importTrigger.value = true
            },
            DividerItem(),
        )
        ret += RegexPresets.getValue(forType).map { preset ->
            LabelItem(
                label = preset.label(ctx),
                tooltip = preset.tooltip(ctx)
            ) {
                val onSuccess: Lambda = {
                    val newRules = preset.newInstance(ctx)
                    // 1. add to db
                    newRules.forEach {
                        vm.table.addNew(ctx, it)
                    }
                    // 2. reload from db
                    vm.reloadDb(ctx)
                }
                val onFail: Lambda1<String> = { err ->
                    errStr = err
                    errTrigger.value = true
                }
                preset.preCheck(ctx, onSuccess, onFail)
            }
        }
        ret
    }

    val warningTrigger = rememberSaveable { mutableStateOf(false) }
    if (warningTrigger.value) {
        PopupDialog(
            trigger = warningTrigger,
            content = {
                HtmlText(html = ctx.getString(R.string.failed_to_import_from_csv))
            },
            icon = { ResIcon(R.drawable.ic_fail_red, color = C.error) },
        )
    }
    val longClickItems = remember {
        importCsvItems(ctx, vm, warningTrigger)
    }

    val helpTooltip = remember {
        when (forType) {
            Def.ForNumber -> ctx.getString(R.string.help_number_rules) + ctx.getString(R.string.import_csv_columns)
            Def.ForSms -> ctx.getString(R.string.help_sms_content_filter)
            else -> ctx.getString(R.string.help_quick_copy)
        }
    }

    LabeledRow(
        labelId = labelId,
        modifier = M.clickable{ vm.toggleCollapse(ctx) },
        isCollapsed = vm.listCollapsed.value,
        toggleCollapse = { vm.toggleCollapse(ctx) },
        helpTooltip = helpTooltip,
    ) {
        if (forType == Def.ForNumber || forType == Def.ForSms) {
            MenuButton(
                label = Str(R.string.new_),
                color = C.infoBlue,
                items = shortClickItems,
                longTapItems = longClickItems,
            )
        } else {
            MenuButton(
                label = Str(R.string.new_),
                color = C.infoBlue,
                items = shortClickItems,
            )
        }
    }
}

@Composable
fun RegexSummary(vm: RegexViewModel) {
    val ctx = LocalContext.current
    val C = G.palette

    LaunchedEffect(Unit) {
        vm.reloadDb(ctx)
    }

    // Refresh UI on global events, such as workflow action AddToRegexRule
    Events.regexRuleUpdated.Listen {
        vm.reloadDb(ctx)
    }
    if (vm.rules.isNotEmpty()) {
        if (vm.forType == Def.ForQuickCopy) {
                StrokeButton(
                    color = C.textGrey,
                    enabled = false,
                    icon = {
                        RowVCenterSpaced(4) {
                            GreyIcon18(R.drawable.ic_copy)
                            Text(text = "${vm.rules.size}", color = C.textGrey)
                        }
                    }
                )
        } else {
            val allowCount = vm.rules.count { !it.isBlacklist }
            val blockCount = vm.rules.count { it.isBlacklist }
            StrokeButton(
                color = C.textGrey,
                enabled = false,
                icon = {
                    RowVCenterSpaced(4) {
                        GreyIcon16(if (vm.forType == Def.ForNumber) R.drawable.ic_number_sign else R.drawable.ic_open_msg)
                        Text(text = "$allowCount", color = C.success)
                        Text(text = "$blockCount", color = C.error)
                    }
                }
            )
        }
    }
}
