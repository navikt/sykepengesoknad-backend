package no.nav.helse.flex.controller.domain.sykepengesoknad

enum class RSArbeidssituasjon(
    val navn: String,
) {
    NAERINGSDRIVENDE("selvstendig næringsdrivende"),
    FISKER("selvstendig næringsdrivende"),
    JORDBRUKER("selvstendig næringsdrivende"),
    BARNEPASSER("barnepasser"),
    FRILANSER("frilanser"),
    ARBEIDSTAKER("arbeidstaker"),
    ARBEIDSLEDIG("arbeidsledig"),
    VERNEPLIKTIG("vernepliktig"),
    ANNET("annet"),
    ;

    override fun toString(): String = navn
}
