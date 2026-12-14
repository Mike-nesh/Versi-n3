package com.thapp.gamebooster.session.detection

internal object GameCategoryCompat {

    private const val CATEGORY_GAME = 0
    private const val FLAG_IS_GAME = 0x02000000

    fun isGame(androidApi: Int, category: Int?, flags: Int): Boolean =
        if (androidApi >= 26)
            category == CATEGORY_GAME
        else
            (flags and FLAG_IS_GAME) != 0
}
