package no.nav.helse.flex.annetarbeidsforhold

import no.nav.helse.flex.*
import no.nav.helse.flex.controller.domain.sykepengesoknad.RSArbeidssituasjon
import no.nav.helse.flex.controller.domain.sykepengesoknad.RSSoknadstatus
import no.nav.helse.flex.controller.domain.sykepengesoknad.RSSvartype
import no.nav.helse.flex.domain.Arbeidssituasjon
import no.nav.helse.flex.soknadsopprettelse.*
import no.nav.helse.flex.sykepengesoknad.kafka.ArbeidssituasjonDTO
import no.nav.helse.flex.sykepengesoknad.kafka.SoknadsstatusDTO
import no.nav.helse.flex.sykepengesoknad.kafka.SoknadstypeDTO
import no.nav.helse.flex.testdata.heltSykmeldt
import no.nav.helse.flex.testdata.sykmeldingKafkaMessage
import no.nav.helse.flex.testutil.SoknadBesvarer
import no.nav.helse.flex.testutil.byttSvar
import no.nav.helse.flex.util.getSporsmalMedTag
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestMethodOrder
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.LocalDate

@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class VernepliktigIntegrationTest : FellesTestOppsett() {
    private val fnr = "70707070707"

    @Test
    @Order(1)
    fun `Vi oppretter en søknad med arbeidssituasjon VERNEPLIKTIG`() {
        val soknader =
            sendSykmelding(
                sykmeldingKafkaMessage(
                    arbeidssituasjon = Arbeidssituasjon.VERNEPLIKTIG,
                    fnr = fnr,
                    sykmeldingsperioder =
                        heltSykmeldt(
                            fom = LocalDate.of(2018, 1, 1),
                            tom = LocalDate.of(2018, 1, 10),
                        ),
                ),
            )

        assertThat(soknader).hasSize(1)
        assertThat(soknader.last().type).isEqualTo(SoknadstypeDTO.ANNET_ARBEIDSFORHOLD)
        assertThat(soknader.last().status).isEqualTo(SoknadsstatusDTO.NY)
        assertThat(soknader.last().arbeidssituasjon).isEqualTo(ArbeidssituasjonDTO.VERNEPLIKTIG)
    }

    @Test
    @Order(2)
    fun `Søknaden har riktig arbeidssituasjon og spørsmål`() {
        val soknader = hentSoknaderMetadata(fnr)
        assertThat(soknader).hasSize(1)

        val soknaden = hentSoknad(soknader.first().id, fnr)
        assertThat(soknaden.arbeidssituasjon).isEqualTo(RSArbeidssituasjon.VERNEPLIKTIG)
        assertThat(soknaden.sporsmal!!.map { it.tag }).isEqualTo(
            listOf(
                ANSVARSERKLARING,
                FRISKMELDT,
                PERMISJON_V2,
                VERNEPLIKTIG_TJENESTE_GRUPPE,
                VERNEPLIKTIG_DIMITTERT_DATO,
                ARBEID_UTENFOR_NORGE,
                ANDRE_INNTEKTSKILDER_V2,
                OPPHOLD_UTENFOR_EOS,
                TIL_SLUTT,
            ),
        )
    }

    @Test
    @Order(3)
    fun `Spørsmålene om verneplikt har riktig tekst og svartype`() {
        val soknaden =
            hentSoknad(
                soknadId = hentSoknaderMetadata(fnr).first().id,
                fnr = fnr,
            )

        val dimittertDato = soknaden.getSporsmalMedTag(VERNEPLIKTIG_DIMITTERT_DATO)
        assertThat(dimittertDato.sporsmalstekst).isEqualTo("Når ble du dimittert fra tjenesten?")
        assertThat(dimittertDato.svartype).isEqualTo(RSSvartype.DATO)
        assertThat(dimittertDato.min).isEqualTo("2015-01-01")
        assertThat(dimittertDato.max).isEqualTo("2019-07-01")

        val tjenesteStartDato = soknaden.getSporsmalMedTag(VERNEPLIKTIG_TJENESTE_START_DATO)
        assertThat(tjenesteStartDato.sporsmalstekst).isEqualTo("Når startet du i tjenesten som vernepliktig?")
        assertThat(tjenesteStartDato.svartype).isEqualTo(RSSvartype.DATO)
        assertThat(tjenesteStartDato.min).isEqualTo("2015-01-01")
        assertThat(tjenesteStartDato.max).isEqualTo("2019-07-01")

        val tjenesteVarighet = soknaden.getSporsmalMedTag(VERNEPLIKTIG_TJENESTE_VARIGHET)
        assertThat(tjenesteVarighet.sporsmalstekst).isEqualTo("Varer eller varte tjenesten mer enn 28 dager?")
        assertThat(tjenesteVarighet.svartype).isEqualTo(RSSvartype.JA_NEI)

        assertThat(soknaden.getSporsmalMedTag(VERNEPLIKTIG_TJENESTE_GRUPPE).undersporsmal.map { it.tag }).isEqualTo(
            listOf(
                VERNEPLIKTIG_TJENESTE_START_DATO,
                VERNEPLIKTIG_TJENESTE_VARIGHET,
            ),
        )
    }

    @Test
    @Order(4)
    fun `Datospørsmålene avviser svar utenfor grensene og godtar endepunktene`() {
        val soknaden = hentSoknad(hentSoknaderMetadata(fnr).first().id, fnr)
        val sporsmal =
            listOf(
                VERNEPLIKTIG_TJENESTE_START_DATO to
                    soknaden.getSporsmalMedTag(VERNEPLIKTIG_TJENESTE_GRUPPE).byttSvar(
                        VERNEPLIKTIG_TJENESTE_VARIGHET,
                        "JA",
                    ),
                VERNEPLIKTIG_DIMITTERT_DATO to soknaden.getSporsmalMedTag(VERNEPLIKTIG_DIMITTERT_DATO),
            )

        sporsmal.forEach { (tag, hovedsporsmal) ->
            listOf("2014-12-31", "2019-07-02").forEach { dato ->
                oppdaterSporsmalMedResult(fnr, hovedsporsmal.byttSvar(tag, dato), soknaden.id)
                    .andExpect(status().isBadRequest)
            }

            listOf("2015-01-01", "2019-07-01").forEach { dato ->
                oppdaterSporsmalMedResult(fnr, hovedsporsmal.byttSvar(tag, dato), soknaden.id)
                    .andExpect(status().isOk)

                val oppdatertSoknad = hentSoknad(soknaden.id, fnr)
                assertThat(oppdatertSoknad.getSporsmalMedTag(tag).svar.map { it.verdi })
                    .isEqualTo(listOf(dato))
            }
        }
    }

    @Test
    @Order(5)
    fun `Vi svarer på spørsmålene om verneplikt og sender søknaden`() {
        val soknaden =
            hentSoknad(
                soknadId = hentSoknaderMetadata(fnr).first().id,
                fnr = fnr,
            )

        val sendtSoknad =
            SoknadBesvarer(rSSykepengesoknad = soknaden, testOppsettInterfaces = this, fnr = fnr)
                .besvarSporsmal(ANSVARSERKLARING, "CHECKED")
                .besvarSporsmal(FRISKMELDT, "JA")
                .besvarSporsmal(PERMISJON_V2, "NEI")
                .besvarSporsmal(VERNEPLIKTIG_DIMITTERT_DATO, "2018-01-02")
                .besvarSporsmal(VERNEPLIKTIG_TJENESTE_START_DATO, "2017-08-01", ferdigBesvart = false)
                .besvarSporsmal(VERNEPLIKTIG_TJENESTE_VARIGHET, "JA")
                .besvarSporsmal(ARBEID_UTENFOR_NORGE, "NEI")
                .besvarSporsmal(ANDRE_INNTEKTSKILDER_V2, "NEI")
                .besvarSporsmal(OPPHOLD_UTENFOR_EOS, "NEI")
                .oppsummering()
                .sendSoknad()

        assertThat(sendtSoknad.status).isEqualTo(RSSoknadstatus.SENDT)

        val kafkaSoknad = sykepengesoknadKafkaConsumer.ventPåRecords(antall = 1).tilSoknader().single()
        assertThat(kafkaSoknad.type).isEqualTo(SoknadstypeDTO.ANNET_ARBEIDSFORHOLD)
        assertThat(kafkaSoknad.status).isEqualTo(SoknadsstatusDTO.SENDT)
        assertThat(kafkaSoknad.arbeidssituasjon).isEqualTo(ArbeidssituasjonDTO.VERNEPLIKTIG)
        assertThat(kafkaSoknad.getSporsmalMedTag(VERNEPLIKTIG_DIMITTERT_DATO).svar!!.map { it.verdi })
            .isEqualTo(listOf("2018-01-02"))
        assertThat(kafkaSoknad.getSporsmalMedTag(VERNEPLIKTIG_TJENESTE_START_DATO).svar!!.map { it.verdi })
            .isEqualTo(listOf("2017-08-01"))
        assertThat(kafkaSoknad.getSporsmalMedTag(VERNEPLIKTIG_TJENESTE_VARIGHET).svar!!.map { it.verdi })
            .isEqualTo(listOf("JA"))
    }

    @Test
    @Order(6)
    fun `Søknad nummer to i samme sykeforløp får ikke spørsmålene om verneplikt`() {
        val soknader =
            sendSykmelding(
                sykmeldingKafkaMessage(
                    arbeidssituasjon = Arbeidssituasjon.VERNEPLIKTIG,
                    fnr = fnr,
                    sykmeldingsperioder =
                        heltSykmeldt(
                            fom = LocalDate.of(2018, 1, 11),
                            tom = LocalDate.of(2018, 1, 20),
                        ),
                ),
                oppfolgingsdato = LocalDate.of(2018, 1, 1),
            )

        assertThat(soknader).hasSize(1)
        assertThat(soknader.last().arbeidssituasjon).isEqualTo(ArbeidssituasjonDTO.VERNEPLIKTIG)

        val andreSoknad = hentSoknaderMetadata(fnr).single { it.status == RSSoknadstatus.NY }
        val soknaden = hentSoknad(andreSoknad.id, fnr)
        assertThat(soknaden.sporsmal!!.map { it.tag }).isEqualTo(
            listOf(
                ANSVARSERKLARING,
                FRISKMELDT,
                PERMISJON_V2,
                ANDRE_INNTEKTSKILDER_V2,
                OPPHOLD_UTENFOR_EOS,
                TIL_SLUTT,
            ),
        )
    }
}
