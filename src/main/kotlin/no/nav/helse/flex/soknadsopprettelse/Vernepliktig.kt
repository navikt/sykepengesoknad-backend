@file:Suppress("ktlint:standard:max-line-length")

package no.nav.helse.flex.soknadsopprettelse

import no.nav.helse.flex.domain.Sporsmal
import no.nav.helse.flex.domain.Svartype.DATO
import no.nav.helse.flex.domain.Svartype.GRUPPE_AV_UNDERSPORSMAL
import no.nav.helse.flex.domain.Svartype.JA_NEI
import java.time.LocalDate
import java.time.format.DateTimeFormatter.ISO_LOCAL_DATE

fun vernepliktigTjeneste(fom: LocalDate) =
    Sporsmal(
        tag = VERNEPLIKTIG_TJENESTE_GRUPPE,
        svartype = GRUPPE_AV_UNDERSPORSMAL,
        undersporsmal =
            listOf(
                Sporsmal(
                    tag = VERNEPLIKTIG_TJENESTE_START_DATO,
                    sporsmalstekst = "Når startet du i tjenesten som vernepliktig?",
                    svartype = DATO,
                    min = fom.minusYears(3).format(ISO_LOCAL_DATE),
                    max = fom.plusYears(1).plusMonths(6).format(ISO_LOCAL_DATE),
                ),
                Sporsmal(
                    tag = VERNEPLIKTIG_TJENESTE_VARIGHET,
                    sporsmalstekst = "Varer eller varte tjenesten mer enn 28 dager?",
                    undertekst = "Svar ut fra planlagt lengde, også hvis du måtte avbryte.",
                    svartype = JA_NEI,
                ),
            ),
    )

fun vernepliktigDimittertDato(fom: LocalDate) =
    Sporsmal(
        tag = VERNEPLIKTIG_DIMITTERT_DATO,
        sporsmalstekst = "Når ble du dimittert fra tjenesten?",
        undertekst = "Du kan få sykepenger fra og med dagen etter at du ble dimittert, også hvis det var midlertidig. Er du ikke dimittert ennå, kan du lagre søknaden og fortsette senere.",
        svartype = DATO,
        min = fom.minusYears(3).format(ISO_LOCAL_DATE),
        max = fom.plusYears(1).plusMonths(6).format(ISO_LOCAL_DATE),
    )
