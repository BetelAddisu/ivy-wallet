package com.ivy.sms.parser

/**
 * Real SMS fixtures supplied by the product specification. Used by every
 * provider parser test so the suite stays anchored to actual messages.
 *
 * Sensitive account/phone numbers in these fixtures are already masked in the
 * source SMS (the banks mask them) — no full account numbers are present.
 */
object SmsFixtures {

    object Cbe {
        const val INCOMING_TRANSFER =
            "Dear Bethel Addisu Bitew You have received ETB 470.00 from account " +
                "1**6745 (Etenesh Assefa Adinew) to your account 1**1964. " +
                "Your current balance is ETB2,948.43. Thanks for Banking with CBE."

        const val OUTGOING_TRANSFER =
            "Dear  Bethel Addisu Bitew You have successfully transferred ETB470.00 from account " +
                "1**1964 to account 1**9775 (Degu Fentahun Zeleke). Service charge of ETB 0.50 " +
                "and VAT(15%) of ETB0.08 and Disaster Recovery(5%) of 0.03 with total of " +
                "ETB470.61 .Your current balance is ETB2,478.43."

        const val INCOMING_SALARY =
            "Dear Miss Betel your Account 1**1964 has been credited by MEKANISA MAZORIYA " +
                "PAYROL with ETB 200. Your Current Balance is ETB 2949.04. Thank you for " +
                "Banking with CBE!"

        const val GENERIC_DEBIT =
            "Dear Bethel Addisu Bitew A debit transaction of ETB 1200.0. has occurred on " +
                "your account 1**1964. Service charge of ETB 10.00 and VAT(15%) of ETB1.50 " +
                "and Disaster Recovery(5%) of 0.50 with total of ETB1212.00 .Your current " +
                "balance is ETB2,749.04."

        const val GENERIC_DEBIT_VARIANT =
            "Dear Miss Betel your Account 1****1964 has been debited with ETB 599.99. " +
                "Your Current Balance is ETB 4046.65. Thank you for Banking with CBE!."

        /** Real ATM withdrawal of ETB 4,000 (name/account changed): fees are inside the amount. */
        const val ATM_WITHDRAWAL =
            "Dear Miss Abebech your Account 1****0000 has been debited with ETB 4016.8 including " +
                "Service charge ETB14.00ETB0.70 and VAT(15%) ETB2.10. Your Current Balance is " +
                "ETB 21855.07. Thank you for Banking with CBE!. For feedback https://shorturl.at/auUX0"

        /** Real branch (teller) withdrawal of ETB 5,000 (name/account changed). */
        const val BRANCH_WITHDRAWAL =
            "Dear Miss Abebech your Account 1****0000 has been debited with ETB 5011.50 including " +
                "Service charge 10.00 and VAT(15%) 1.50. Your Current Balance is ETB 11851.61. " +
                "Thank you for Banking with CBE!. For feedback https://shorturl.at/auUX0"
    }

    object Telebirr {
        const val AIRTIME_RECEIVED =
            "Dear Customer\nYou have received ETB 5.00 airtime from 251941147708 on " +
                "06/08/2026 13:34:09. Your transaction number is DH60KHUWLK.\n" +
                "Thank you for using telebirr\nethio telecom"

        const val PACKAGE_PURCHASE =
            "Dear Betel\nYou have paid ETB 5.00 for package Daily Internet Package 120 MB " +
                "purchase made for 941147708 on 03/08/2026 15:36:39. Your transaction number " +
                "is DH30HLPNYU. Your current balance is ETB 1,037.05."

        const val TRANSFER =
            "Dear Betel \nYou have transferred ETB 156.00 to etenesh asefa (2519****7979) " +
                "on 03/08/2026 13:54:30. Your transaction number is DH35HHZ5YR. The service " +
                "fee is ETB 1.74 and 15% VAT on the service fee is ETB 0.26. Your current " +
                "E-Money Account balance is ETB 1,042.05."

        /** Real (reference changed): telebirr puts two spaces in "is  ETB" and "Account  balance". */
        const val TRANSFER_DOUBLE_SPACES =
            "Dear Betel \nYou have transferred ETB 1,000.00 to etenesh asefa (2519****7979) on " +
                "25/11/2026 07:15:44. Your transaction number is DKP0A0AAAA. The service fee is  ETB 3.48 " +
                "and  15% VAT on the service fee is ETB 0.52. Your current E-Money Account  balance is " +
                "ETB 52.07. To download your payment information please click this link: " +
                "https://transactioninfo.ethiotelecom.et/receipt/DKP0A0AAAA.\n\nThank you for using telebirr\n" +
                "Ethio telecom"

        const val AIRTIME_RECHARGE =
            "Dear Betel\nYou have recharged ETB 5.00 airtime for 956818188 on " +
                "01/08/2026 08:37:52. Your transaction number is DH16FE4ZEY."

        const val INCOMING_BANK_TRANSFER =
            "Dear Betel,\nYou have received ETB 770.00 by transaction number DGS0BQV0Q6 " +
                "on 2026-07-28 19:48:52 from Commercial Bank of Ethiopia to your telebirr " +
                "Account 251941147708 - Betel Addisu Bitew. Your current balance is ETB 788.05."

        /** Real format (name and transaction number changed): "for Service Fee", not "for goods purchased". */
        const val MERCHANT_SERVICE_FEE =
            "Dear Abebech\nYou have paid ETB 1,399.98 for Service Fee from 515600 - HAILE AND ALEM " +
                "INTERNATIONAL PLC ALEM CINEMA BOLE on 11/12/2026 13:56:51. The service fee is  ETB 0.00 and  " +
                "15% VAT on the service fee is ETB 0.00. Your transaction number is  DLB0A0AAAA. Your current " +
                "balance is ETB 50.09. To download your payment information please click this link: " +
                "https://transactioninfo.ethiotelecom.et/receipt/DLB0A0AAAA\nThank you for using telebirr\n" +
                "Ethio telecom"

        const val MERCHANT_PURCHASE =
            "Dear Betel\nYou have paid ETB 3,331.00 for goods purchased from 514965 - " +
                "KLIK INVESTMENT PLC on 15/07/2026 17:22:47. Your transaction number is " +
                "DGF0V1SRNA. Your current balance is ETB 88.05."
    }

    object Mpesa {
        // Amharic fixtures — must be handled as Unicode, never ASCII-only.
        const val BUNDLE_PURCHASE =
            "ውድ Etinesh፣ የ5.00 ብር የሳፋሪኮም ጥቅል ... በ18/7/26 በ9:39 PM ላይ ገዝተዋል። " +
                "የገንዘብ ዝውውር መለያ ቁጥር UGI3C7QIJV ነው። የአገልግሎት ክፍያ 0.00 ብር ነው። ... 140.00 ብር ..."

        const val AIRTIME =
            "ውድ Etinesh፣ የ4.00 ብር የአየር ሰዓት ለራስዎ ስልክ ... ገዝተዋል።"

        const val INCOMING_CBE_TRANSFER =
            "ውድ Etinesh፣ 300.00 ብር ከ Commercial Bank Of Ethiopia-B2C - ከ Bethel Addisu " +
                "በ 6/7/26 በ 12:20 PM ላይ ተቀብለዋል።"

        const val INCOMING_DASHEN_TRANSFER =
            "ውድ Etinesh፣ 300.00 ብር ከ DASHEN BANK SHARE COMPANY- B2C - ከ BETEL ADDISU " +
                "BITEW በ 26/6/26 በ 7:59 AM ላይ ተቀብለዋል።"
    }

    object Dashen {
        const val INCOMING_FROM_CBE =
            "Dear, Betel Your Account '5387**011' has been credited with ETB 3,350.00 " +
                "from Other Bank (CBE) on 15/07/2026 at 05:18:19 PM. your current balance " +
                "is ETB 3,401.87."

        const val TRANSFER_TO_TELEBIRR =
            "Dear Betel, you have successfully transferred ETB 3,345.00 from your account " +
                "5387**011 to Betel Addisu Bitew tele birr account +251941147708 on " +
                "2026-07-15 at 05:19:40 with transaction reference 387LTWS2619600Wl. " +
                "The service charge is ETB 5, VAT (15%) ETB 0.75 and DRRF (5%) ETB 0.25. " +
                "Your current balance is ETB 50.87."

        /**
         * NOT a real SMS yet: the owner expects Dashen withdrawals to follow CBE's
         * "including Service charge" format. Replace with a real one when available.
         */
        const val ASSUMED_ATM_WITHDRAWAL =
            "Dear Customer, your account 5387****011 has been debited with ETB 2016.8 including " +
                "Service charge ETB14.00ETB0.70 and VAT(15%) ETB2.10. Your current balance is ETB 3,120.45. " +
                "Thank you for banking with Dashen Bank."

        const val GENERIC_DEBIT =
            "Dear Customer, your account 5387****011 has been debited with ETB 4,000.00 " +
                "on 2026-03-06 at 06:46:54. A service fee of ETB 16, VAT of ETB 2.4 and " +
                "DRRF fee of ETB 0.8 have been applied. Your current balance is ETB 619.01."
    }

    /** A clearly non-financial SMS — must NOT be parsed by any provider. */
    const val NON_FINANCIAL =
        "Hey, are we still on for lunch at 1pm? Let me know!"

    /** A malformed financial-looking SMS missing key fields. */
    const val MALFORMED_CBE =
        "Dear Customer a debit transaction has occurred. Thanks for Banking with CBE."

    /** A spoofed SMS that imitates CBE structure but omits CBE markers. */
    const val SPOOFED_CBE_NO_MARKER =
        "Dear Customer your account has been debited with ETB 500.00. " +
            "Your balance is ETB 1,000.00."

    /** A CBE-style SMS with a zero amount — must be rejected by the amount guard. */
    const val CBE_ZERO_AMOUNT =
        "Dear Bethel A debit transaction of ETB 0.00 has occurred on your account " +
            "1**1964. Your current balance is ETB2,749.04. Thanks for Banking with CBE."

    /** A CBE-style SMS with an absurdly large amount — must be rejected. */
    const val CBE_HUGE_AMOUNT =
        "Dear Bethel A debit transaction of ETB 999999999999.00 has occurred on your " +
            "account 1**1964. Your current balance is ETB2,749.04. Thanks for Banking with CBE."

    /** A malicious-looking SMS containing a suspicious URL that must not be opened. */
    const val MALICIOUS_URL_SMS =
        "Dear Customer you paid ETB 5.00. See receipt at " +
            "https://evil.example.com/steal?token=xyz. Thanks for Banking with CBE."

    /** An oversized SMS (well beyond normal length) — must not crash the parser. */
    val OVERSIZED_SMS = "Dear Bethel Thanks for Banking with CBE. " + "x".repeat(4000)

    /** A malformed Unicode SMS with Amharic + garbage bytes. */
    const val MALFORMED_UNICODE =
        "ውድ Customer፣ \u0000\u0001\u0002 garbage ብር 5.00 \uFFFF"

    /** A Telebirr transfer with an invalid timestamp (impossible date). */
    const val TELEBIRR_INVALID_DATE =
        "Dear Betel You have transferred ETB 156.00 to etenesh (2519****7979) on " +
            "99/99/9999 99:99:99. Your transaction number is DH35HHZ5YR. " +
            "Thank you for using telebirr"
}
