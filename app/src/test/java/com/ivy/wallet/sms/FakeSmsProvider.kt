package com.ivy.wallet.sms

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony

/** Stands in for the phone's SMS inbox (`content://sms/inbox`). */
class FakeSmsProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val columns = projection ?: arrayOf(Telephony.Sms.DATE, Telephony.Sms.ADDRESS, Telephony.Sms.BODY)
        val since = selectionArgs?.firstOrNull()?.toLongOrNull() ?: 0L
        val cursor = MatrixCursor(columns)
        messages
            .filter { it.receivedAt.toEpochMilli() >= since }
            .sortedBy { it.receivedAt }
            .forEach { sms ->
                cursor.addRow(
                    columns.map { column ->
                        when (column) {
                            Telephony.Sms.DATE -> sms.receivedAt.toEpochMilli()
                            Telephony.Sms.ADDRESS -> sms.sender
                            Telephony.Sms.BODY -> sms.body
                            else -> null
                        }
                    }
                )
            }
        return cursor
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        @Volatile
        var messages: List<FakeSms> = emptyList()
    }
}
