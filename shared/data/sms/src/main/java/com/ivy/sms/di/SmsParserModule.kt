package com.ivy.sms.di

import com.ivy.sms.parser.FinancialSmsParser
import com.ivy.sms.parser.cbe.CbeSmsParser
import com.ivy.sms.parser.dashen.DashenSmsParser
import com.ivy.sms.parser.mpesa.MpesaSmsParser
import com.ivy.sms.parser.telebirr.TelebirrSmsParser
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/**
 * Binds all [FinancialSmsParser] implementations into a set injected into
 * [com.ivy.sms.parser.ProviderParserRegistry].
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class SmsParserModule {

    @Binds
    @IntoSet
    abstract fun bindCbeParser(impl: CbeSmsParser): FinancialSmsParser

    @Binds
    @IntoSet
    abstract fun bindDashenParser(impl: DashenSmsParser): FinancialSmsParser

    @Binds
    @IntoSet
    abstract fun bindTelebirrParser(impl: TelebirrSmsParser): FinancialSmsParser

    @Binds
    @IntoSet
    abstract fun bindMpesaParser(impl: MpesaSmsParser): FinancialSmsParser
}
