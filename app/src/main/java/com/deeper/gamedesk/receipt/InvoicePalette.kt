package com.deeper.gamedesk.receipt

/**
 * The invoice's colours. An invoice is a sheet of white paper in both app themes (it is printed
 * and shared, so it must not follow dark mode); the purple is GameDesk's brand primary
 * (`GameDeskColors.LightPrimary` and friends). The preview and the PDF read the same constants.
 */
object InvoicePalette {
    const val PAPER = 0xFFFFFFFF.toInt()
    const val PURPLE = 0xFF5B3DF5.toInt()
    const val PURPLE_DEEP = 0xFF3A22B8.toInt()
    const val PURPLE_TINT = 0xFFF1EDFF.toInt()
    const val PURPLE_WASH = 0xFFF8F6FF.toInt()
    const val PURPLE_LINE = 0xFFDDD5FB.toInt()
    const val INK = 0xFF121829.toInt()
    const val MUTED = 0xFF5E6883.toInt()
    const val HAIRLINE = 0xFFE6E9F2.toInt()
}
