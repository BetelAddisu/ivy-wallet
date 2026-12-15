package com.ivy.sms.finance

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ivy.data.model.Category
import com.ivy.data.repository.CategoryRepository
import com.ivy.sms.SmsImporter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Lists SMS transactions Ivy wasn't sure about and applies the user's answer. */
@HiltViewModel
class CategorizeViewModel @Inject constructor(
    private val importer: SmsImporter,
    private val categoryRepository: CategoryRepository,
) : ViewModel() {

    var items by mutableStateOf<ImmutableList<SmsImporter.Pending>>(persistentListOf())
        private set
    var categories by mutableStateOf<ImmutableList<Category>>(persistentListOf())
        private set
    var loading by mutableStateOf(true)
        private set

    init {
        load()
    }

    fun pick(item: SmsImporter.Pending, category: Category, answer: Answer) {
        viewModelScope.launch {
            importer.categorize(
                recordId = item.recordId,
                categoryId = category.id,
                note = answer.note.takeIf { it.isNotBlank() && it != item.note },
                remember = answer.remember,
            )
            load()
        }
    }

    fun cashWithdrawal(item: SmsImporter.Pending) {
        viewModelScope.launch {
            importer.markCashWithdrawal(item.recordId)
            load()
        }
    }

    fun skip(item: SmsImporter.Pending) {
        viewModelScope.launch {
            importer.skip(item.recordId)
            load()
        }
    }

    private fun load() {
        viewModelScope.launch {
            categories = categoryRepository.findAll().sortedBy { it.orderNum }.toImmutableList()
            items = importer.pending().toImmutableList()
            loading = false
        }
    }
}
