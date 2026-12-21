package com.lunacalendar.app.data

internal interface PasswordStore {
    fun available(): Boolean
    fun exists(): Boolean
    fun save(password: CharArray, active: () -> Boolean = { true })
    fun read(active: () -> Boolean = { true }): CharArray
    fun forget()
}
