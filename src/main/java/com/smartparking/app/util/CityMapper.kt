package com.smartparking.app.util

object CityMapper {
    private val ibgeMap = mapOf(
        3550308 to "São Paulo",
        3524402 to "Jacareí",
        3549904 to "São José dos Campos",
        3552205 to "Sorocaba",
        3547809 to "Santo André",
        3548708 to "São Bernardo do Campo",
        3548807 to "São Caetano do Sul",
        3530607 to "Mogi das Cruzes",
        3516200 to "Franca",
        3543402 to "Ribeirão Preto",
        3509502 to "Campinas",
        3525904 to "Jundiaí"
    )

    fun getCityName(code: Int): String {
        return ibgeMap[code] ?: "Cod: $code"
    }
}
