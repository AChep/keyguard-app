package com.artemchep.keyguard.common.service.database

import app.cash.sqldelight.ColumnAdapter

class EnumCodeToStringAdapter<T : Any>(
    private val decoder: (String) -> T,
    private val encoder: (T) -> String,
) : ColumnAdapter<T, String> {
    override fun decode(databaseValue: String): T = decoder(databaseValue)
    override fun encode(value: T): String = encoder(value)
}
