package com.ivy.sms.finance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.ivy.base.threading.DispatchersProvider
import com.ivy.data.db.sms.AccountExternalIdentifierDao
import com.ivy.data.db.sms.AccountExternalIdentifierEntity
import com.ivy.data.db.sms.WriteAccountExternalIdentifierDao
import com.ivy.data.repository.AccountRepository
import com.ivy.sms.model.FinancialProvider
import com.ivy.ui.ComposeViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

private const val SuffixMinDigits = 4
private const val SuffixLength = 4

@Stable
@HiltViewModel
class AccountLinkingViewModel @Inject constructor(
    private val identifierDao: AccountExternalIdentifierDao,
    private val writeIdentifierDao: WriteAccountExternalIdentifierDao,
    private val accountRepository: AccountRepository,
    private val dispatchers: DispatchersProvider,
) : ComposeViewModel<AccountLinkingState, AccountLinkingEvent>() {

    private var links by mutableStateOf<List<AccountLinkUi>>(emptyList())
    private var ivyAccounts by mutableStateOf<List<com.ivy.data.model.Account>>(emptyList())
    private var addModalVisible by mutableStateOf(false)
    private var editingLink by mutableStateOf<AccountLinkUi?>(null)

    init {
        viewModelScope.launch {
            withContext(dispatchers.io) {
                ivyAccounts = accountRepository.findAll()
                refreshLinks()
            }
        }
    }

    private suspend fun refreshLinks() {
        val accountsById = ivyAccounts.associateBy { it.id.value }
        links = identifierDao.findAll().map { e ->
            AccountLinkUi(
                id = e.id,
                provider = runCatching { FinancialProvider.valueOf(e.provider) }
                    .getOrDefault(FinancialProvider.CBE),
                suffix = e.normalizedSuffix,
                ivyAccountId = e.ivyAccountId,
                ivyAccountName = accountsById[e.ivyAccountId]?.name?.value ?: "—",
                label = e.label,
            )
        }
    }

    @Composable
    override fun uiState(): AccountLinkingState = AccountLinkingState(
        links = links.toImmutableList(),
        ivyAccounts = ivyAccounts.toImmutableList(),
        addModalVisible = addModalVisible,
        editingLink = editingLink,
    )

    override fun onEvent(event: AccountLinkingEvent) {
        viewModelScope.launch {
            when (event) {
                is AccountLinkingEvent.OpenAdd -> {
                    editingLink = null
                    addModalVisible = true
                }
                is AccountLinkingEvent.OpenEdit -> {
                    editingLink = event.link
                    addModalVisible = true
                }
                is AccountLinkingEvent.Delete -> withContext(dispatchers.io) {
                    writeIdentifierDao.deleteById(event.link.id)
                    refreshLinks()
                }
                AccountLinkingEvent.DismissModal -> {
                    addModalVisible = false
                    editingLink = null
                }
                is AccountLinkingEvent.Save -> withContext(dispatchers.io) {
                    val suffix = normalizeSuffix(event.suffix) ?: return@withContext
                    val id = editingLink?.id ?: UUID.randomUUID()
                    val entity = AccountExternalIdentifierEntity(
                        provider = event.provider.name,
                        identifierType = if (event.provider == FinancialProvider.TELEBIRR ||
                            event.provider == FinancialProvider.MPESA
                        ) {
                            "PHONE"
                        } else {
                            "ACCOUNT"
                        },
                        normalizedSuffix = suffix,
                        ivyAccountId = event.ivyAccountId,
                        label = event.label?.trim()?.takeIf { it.isNotBlank() },
                        id = id,
                    )
                    writeIdentifierDao.save(entity)
                    addModalVisible = false
                    editingLink = null
                    refreshLinks()
                }
                AccountLinkingEvent.Back -> {
                    // handled in composable
                }
            }
        }
    }

    /**
     * Normalizes a user-entered masked account/phone to the last 4 digits,
     * matching [com.ivy.sms.parser.SmsParseUtils.accountSuffix]. Only the
     * 4-digit suffix is ever stored (never a full account/phone number).
     */
    private fun normalizeSuffix(input: String): String? {
        val digits = input.filter { it.isDigit() }
        return digits.takeIf { it.length >= SuffixMinDigits }?.takeLast(SuffixLength)
    }
}

internal fun com.ivy.data.model.Account.displayName(): String = name.value
