package com.ivy.sms.finance

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ivy.design.l0_system.Gray
import com.ivy.design.l0_system.Green
import com.ivy.design.l0_system.Orange
import com.ivy.design.l0_system.UI
import com.ivy.design.l0_system.style
import com.ivy.design.l1_buildingBlocks.ColumnRoot
import com.ivy.design.l1_buildingBlocks.SpacerVer
import com.ivy.legacy.IvyWalletPreview
import com.ivy.navigation.SmsAccountLinkingScreen
import com.ivy.navigation.SmsImportHistoryScreen
import com.ivy.navigation.navigation
import com.ivy.ui.R
import com.ivy.wallet.ui.theme.components.IvyButton
import com.ivy.wallet.ui.theme.components.IvySwitch
import com.ivy.wallet.ui.theme.components.IvyToolbar
import kotlinx.collections.immutable.persistentListOf

@Composable
fun BoxWithConstraintsScope.SmsFinanceScreen() {
    val viewModel: SmsFinanceViewModel = viewModel()
    val state = viewModel.uiState()
    val nav = navigation()
    val context = LocalContext.current

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.RECEIVE_SMS] == true
        if (granted) {
            viewModel.onPermissionResult(granted = true, permanentlyDenied = false)
        } else {
            // Detect permanent denial: if we can no longer show a rationale,
            // Android treats the denial as "don't ask again".
            viewModel.onPermissionResult(granted = false, permanentlyDenied = true)
        }
    }

    SmsFinanceUi(
        state = state,
        onToggle = { enabled ->
            if (enabled && !state.permissionGranted) {
                permissionLauncher.launch(arrayOf(Manifest.permission.RECEIVE_SMS))
            } else {
                viewModel.onEvent(SmsFinanceEvent.SetIngestionEnabled(enabled))
            }
        },
        onGrantPermission = {
            permissionLauncher.launch(arrayOf(Manifest.permission.RECEIVE_SMS))
        },
        onOpenAppSettings = {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        },
        onOpenAccountLinking = { nav.navigateTo(SmsAccountLinkingScreen) },
        onOpenReviewQueue = {
            // Review queue is shown within import history (pending items first).
            nav.navigateTo(SmsImportHistoryScreen)
        },
        onOpenImportHistory = { nav.navigateTo(SmsImportHistoryScreen) },
        onBack = { nav.back() },
    )
}

@Composable
private fun SmsFinanceUi(
    state: SmsFinanceState,
    onToggle: (Boolean) -> Unit,
    onGrantPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenAccountLinking: () -> Unit,
    onOpenReviewQueue: () -> Unit,
    onOpenImportHistory: () -> Unit,
    onBack: () -> Unit,
) {
    ColumnRoot {
        IvyToolbar(onBack = onBack) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.sms_finance),
                style = UI.typo.h2.style(
                    fontWeight = FontWeight.Bold
                )
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 160.dp)
        ) {
            item {
                EnableCard(
                    state = state,
                    onToggle = onToggle,
                    onGrantPermission = onGrantPermission,
                    onOpenAppSettings = onOpenAppSettings
                )
            }

            item {
                SpacerVer(height = 24.dp)
                SectionLabel(stringResource(R.string.sms_finance_supported_providers))
            }
            items(items = state.supportedProviders) { provider ->
                ProviderRow(provider)
            }

            item {
                SpacerVer(height = 24.dp)
                SectionLabel(stringResource(R.string.sms_finance_connected_accounts))
                SpacerVer(height = 8.dp)
                StatusRow(
                    text = if (state.linkedAccountsCount > 0) {
                        stringResource(
                            R.string.sms_finance_connected_accounts_count,
                            state.linkedAccountsCount
                        )
                    } else {
                        stringResource(R.string.sms_finance_no_accounts_connected)
                    },
                    action = if (state.linkedAccountsCount == 0) {
                        stringResource(R.string.sms_finance_connect_accounts)
                    } else {
                        stringResource(R.string.sms_finance_open)
                    },
                    onClick = onOpenAccountLinking
                )
            }

            item {
                SpacerVer(height = 16.dp)
                SectionLabel(stringResource(R.string.sms_finance_imported_transactions))
                SpacerVer(height = 8.dp)
                StatusRow(
                    text = if (state.pendingReviewCount > 0) {
                        stringResource(R.string.sms_finance_pending_review, state.pendingReviewCount)
                    } else {
                        stringResource(R.string.sms_finance_no_pending_review)
                    },
                    action = if (state.pendingReviewCount > 0) {
                        stringResource(R.string.sms_finance_review_queue)
                    } else {
                        stringResource(R.string.sms_finance_view_history)
                    },
                    onClick = onOpenReviewQueue,
                    highlight = state.pendingReviewCount > 0
                )
                SpacerVer(height = 8.dp)
                StatusRow(
                    text = "${state.totalImportsCount} ${stringResource(R.string.sms_finance_imported_transactions)}",
                    action = stringResource(R.string.sms_finance_view_history),
                    onClick = onOpenImportHistory
                )
            }

            if (state.firstTimeSetup) {
                item {
                    SpacerVer(height = 24.dp)
                    SectionLabel(stringResource(R.string.sms_finance))
                    SpacerVer(height = 8.dp)
                    FirstTimeSteps()
                }
            }
        }
    }
}

@Composable
private fun EnableCard(
    state: SmsFinanceState,
    onToggle: (Boolean) -> Unit,
    onGrantPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(UI.shapes.r4)
            .background(UI.colors.medium)
            .padding(20.dp)
    ) {
        Text(
            text = stringResource(R.string.sms_finance_automatic_tracking),
            style = UI.typo.b1.style(fontWeight = FontWeight.Bold)
        )
        SpacerVer(height = 8.dp)
        Text(
            text = stringResource(R.string.sms_finance_automatic_tracking_desc),
            style = UI.typo.nB2.style(color = Gray)
        )
        SpacerVer(height = 16.dp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (state.ingestionEnabled) {
                    stringResource(R.string.sms_finance_enable)
                } else {
                    stringResource(R.string.sms_finance_disable)
                },
                style = UI.typo.b2.style(color = if (state.ingestionEnabled) Green else Gray),
                modifier = Modifier.weight(1f)
            )
            IvySwitch(
                enabled = state.ingestionEnabled,
                onEnabledChange = onToggle
            )
        }

        if (!state.permissionGranted) {
            SpacerVer(height = 16.dp)
            PermissionWarning(
                permanentlyDenied = state.permissionPermanentlyDenied,
                onGrantPermission = onGrantPermission,
                onOpenAppSettings = onOpenAppSettings
            )
        }
    }
}

@Composable
private fun PermissionWarning(
    permanentlyDenied: Boolean,
    onGrantPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(UI.shapes.r4)
            .background(Orange.copy(alpha = 0.12f))
            .padding(16.dp)
    ) {
        Text(
            text = stringResource(R.string.sms_finance_permission_required),
            style = UI.typo.b2.style(color = Orange, fontWeight = FontWeight.Bold)
        )
        SpacerVer(height = 8.dp)
        Text(
            text = stringResource(
                if (permanentlyDenied) {
                    R.string.sms_finance_permission_permanently_denied
                } else {
                    R.string.sms_finance_permission_rationale
                }
            ),
            style = UI.typo.nB2.style(color = UI.colors.pureInverse)
        )
        SpacerVer(height = 12.dp)
        IvyButton(
            text = stringResource(
                if (permanentlyDenied) {
                    R.string.sms_finance_open_settings
                } else {
                    R.string.sms_finance_grant
                }
            ),
            backgroundGradient = com.ivy.wallet.ui.theme.Gradient.solid(Orange),
            iconStart = R.drawable.ic_vue_security_shield,
            onClick = if (permanentlyDenied) onOpenAppSettings else onGrantPermission
        )
    }
}

@Composable
private fun ProviderRow(provider: ProviderUi) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Green.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_vue_money_wallet),
                contentDescription = null,
                tint = Green,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = provider.displayName,
            style = UI.typo.b2.style(fontWeight = FontWeight.Bold),
            modifier = Modifier.weight(1f)
        )
        Text(
            text = if (provider.accountsConnected > 0) "${provider.accountsConnected}" else "—",
            style = UI.typo.nB2.style(color = Gray)
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        modifier = Modifier.padding(horizontal = 24.dp),
        text = text.uppercase(),
        style = UI.typo.nC.style(
            color = Gray,
            fontWeight = FontWeight.Bold
        )
    )
}

@Composable
private fun StatusRow(
    text: String,
    action: String,
    onClick: () -> Unit,
    highlight: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(UI.shapes.r4)
            .clickable(onClick = onClick)
            .background(if (highlight) Orange.copy(alpha = 0.08f) else UI.colors.medium)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = text,
            style = UI.typo.b2.style(),
            modifier = Modifier.weight(1f)
        )
        Text(
            text = action,
            style = UI.typo.b2.style(color = Green, fontWeight = FontWeight.Bold)
        )
    }
}

@Composable
private fun FirstTimeSteps() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(UI.shapes.r4)
            .background(UI.colors.medium)
            .padding(20.dp)
    ) {
        FirstTimeStep(stringResource(R.string.sms_finance_first_time_step1))
        SpacerVer(height = 12.dp)
        FirstTimeStep(stringResource(R.string.sms_finance_first_time_step2))
        SpacerVer(height = 12.dp)
        FirstTimeStep(stringResource(R.string.sms_finance_first_time_step3))
    }
}

@Composable
private fun FirstTimeStep(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(Green.copy(alpha = 0.2f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_check),
                contentDescription = null,
                tint = Green,
                modifier = Modifier.size(14.dp)
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = text,
            style = UI.typo.b2.style(color = UI.colors.pureInverse)
        )
    }
}

@Preview
@Composable
private fun SmsFinancePreview() {
    IvyWalletPreview {
        SmsFinanceUi(
            state = SmsFinanceState(
                ingestionEnabled = true,
                permissionGranted = true,
                permissionPermanentlyDenied = false,
                linkedAccountsCount = 0,
                pendingReviewCount = 0,
                totalImportsCount = 0L,
                supportedProviders = persistentListOf(),
                firstTimeSetup = false,
            ),
            onToggle = {},
            onGrantPermission = {},
            onOpenAppSettings = {},
            onOpenAccountLinking = {},
            onOpenReviewQueue = {},
            onOpenImportHistory = {},
            onBack = {}
        )
    }
}
