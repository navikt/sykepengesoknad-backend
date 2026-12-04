package no.nav.helse.flex.domain

enum class Arbeidssituasjon(
    val navn: String,
) {
    NAERINGSDRIVENDE("selvstendig næringsdrivende"),
    FRILANSER("frilanser"),
    ARBEIDSTAKER("arbeidstaker"),
    BARNEPASSER("barnepasser"),
    ARBEIDSLEDIG("arbeidsledig"),
    FISKER("fisker"),
    JORDBRUKER("jordbruker"),
    VERNEPLIKTIG("vernepliktig"),
    ANNET("annet"),
    ;

    override fun toString(): String = navn
}
