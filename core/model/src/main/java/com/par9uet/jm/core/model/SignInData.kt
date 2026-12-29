package com.par9uet.jm.core.model

data class SignInData(
    val dailyId: Int,
    val threeDaysCoin: Int,
    val threeDaysExp: Int,
    val sevenDaysCoin: Int,
    val sevenDaysExp: Int,
    val eventName: String,
    val currentProgress: String,
    val dateMap: Map<Int, SignInDataDateMapValue>,
    val backgroundPc: String? = null,
    val backgroundPhone: String? = null,
    val record: List<List<SignInRecord>>? = null,
    val owner: Int = 0,
    val asOf: String = "",
    val signedToday: Boolean = false,
    val monthlyStreak: Int = 0,
    val autoAllowed: Boolean = false,
    val receipt: String? = null,
) {
    data class SignInDataDateMapValue(
        val isSign: Boolean,
        val hasExtraBonus: Boolean,
        val date: String? = null,
    )

    data class SignInRecord(
        val date: String,
        val signed: Boolean,
        val bonus: Boolean,
    )
}
