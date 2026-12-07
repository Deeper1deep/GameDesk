package com.deeper.gamedesk.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.StationType

@Composable
fun StationType.label(): String = when (this) {
    StationType.PS3 -> "PS3"
    StationType.PS4 -> "PS4"
    StationType.PS5 -> "PS5"
    StationType.XBOX -> "Xbox"
    StationType.PC -> "PC"
    StationType.OTHER -> stringResource(R.string.type_other)
}

/** A null policy means "use the shop default". */
@Composable
fun RoundingPolicy?.label(): String = when (this) {
    null -> stringResource(R.string.rounding_shop_default)
    RoundingPolicy.PER_MINUTE_NEAREST -> stringResource(R.string.rounding_nearest_minute)
    RoundingPolicy.PER_MINUTE_UP -> stringResource(R.string.rounding_up_minute)
    RoundingPolicy.UP_15_MIN -> stringResource(R.string.rounding_15)
    RoundingPolicy.UP_30_MIN -> stringResource(R.string.rounding_30)
    RoundingPolicy.UP_60_MIN -> stringResource(R.string.rounding_60)
}

@Composable
fun PaymentMethod.label(): String = when (this) {

    PaymentMethod.CASH -> stringResource(R.string.pay_cash)
    PaymentMethod.WALLET -> stringResource(R.string.pay_wallet)
    PaymentMethod.CARD -> stringResource(R.string.pay_card)
    PaymentMethod.BANK_TRANSFER -> stringResource(R.string.pay_bank)
    PaymentMethod.OTHER -> stringResource(R.string.pay_other)
}
