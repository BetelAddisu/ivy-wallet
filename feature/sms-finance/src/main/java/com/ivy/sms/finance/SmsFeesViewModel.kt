package com.ivy.sms.finance

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ivy.sms.SmsImporter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Bank fees and taxes per month, read from the imported SMS records. */
@HiltViewModel
class SmsFeesViewModel @Inject constructor(
    private val importer: SmsImporter,
) : ViewModel() {

    var months by mutableStateOf<ImmutableList<SmsImporter.MonthFees>>(persistentListOf())
        private set
    var loading by mutableStateOf(true)
        private set

    init {
        viewModelScope.launch {
            months = importer.feesByMonth().toImmutableList()
            loading = false
        }
    }
}
