package no.nav.helse.flex.soknadsopprettelse.sporsmal

import no.nav.helse.flex.arbeidsgiverperiode.harDagerNAVSkalBetaleFor
import no.nav.helse.flex.config.EnvironmentToggles
import no.nav.helse.flex.domain.*
import no.nav.helse.flex.domain.Arbeidssituasjon.*
import no.nav.helse.flex.domain.Soknadstype
import no.nav.helse.flex.domain.Sporsmal
import no.nav.helse.flex.domain.Sykepengesoknad
import no.nav.helse.flex.frisktilarbeid.FriskTilArbeidRepository
import no.nav.helse.flex.frisktilarbeid.tilPeriode
import no.nav.helse.flex.logger
import no.nav.helse.flex.medlemskap.KjentOppholdstillatelse
import no.nav.helse.flex.medlemskap.MedlemskapVurderingClient
import no.nav.helse.flex.medlemskap.MedlemskapVurderingRequest
import no.nav.helse.flex.medlemskap.MedlemskapVurderingResponse
import no.nav.helse.flex.medlemskap.MedlemskapVurderingSporsmal
import no.nav.helse.flex.medlemskap.MedlemskapVurderingSvarType
import no.nav.helse.flex.repository.SykepengesoknadDAO
import no.nav.helse.flex.repository.SykepengesoknadDbRecord
import no.nav.helse.flex.repository.SykepengesoknadRepository
import no.nav.helse.flex.service.FolkeregisterIdenter
import no.nav.helse.flex.service.IdentService
import no.nav.helse.flex.service.SykepengegrunnlagForNaeringsdrivende
import no.nav.helse.flex.service.SykepengegrunnlagNaeringsdrivende
import no.nav.helse.flex.soknadsopprettelse.*
import no.nav.helse.flex.soknadsopprettelse.aaregdata.AaregDataHenting
import no.nav.helse.flex.soknadsopprettelse.aaregdata.ArbeidsforholdFraAAreg
import no.nav.helse.flex.soknadsopprettelse.frisktilarbeid.settOppSykepengesoknadFriskmeldtTilArbeidsformidling
import no.nav.helse.flex.util.objectMapper
import no.nav.helse.flex.util.serialisertTilString
import no.nav.helse.flex.yrkesskade.YrkesskadeIndikatorer
import no.nav.helse.flex.yrkesskade.YrkesskadeSporsmalGrunnlag
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.module.kotlin.readValue
import kotlin.jvm.optionals.getOrElse

@Service
@Transactional
class SporsmalGenerator(
    private val identService: IdentService,
    private val arbeidsforholdFraInntektskomponentenHenting: ArbeidsforholdFraInntektskomponentenHenting,
    private val sykepengegrunnlagForNaeringsdrivende: SykepengegrunnlagForNaeringsdrivende,
    private val sykepengesoknadDAO: SykepengesoknadDAO,
    private val sykepengesoknadRepository: SykepengesoknadRepository,
    private val yrkesskadeIndikatorer: YrkesskadeIndikatorer,
    private val medlemskapVurderingClient: MedlemskapVurderingClient,
    private val environmentToggles: EnvironmentToggles,
    private val friskTilArbeidRepository: FriskTilArbeidRepository,
    private val aaregDataHenting: AaregDataHenting,
) {
    private val log = logger()

    data class SporsmalOgAndreKjenteArbeidsforhold(
        val sporsmal: List<Sporsmal>,
        val andreKjenteArbeidsforhold: List<ArbeidsforholdFraInntektskomponenten>? = null,
        val arbeidsforholdFraAAreg: List<ArbeidsforholdFraAAreg>? = null,
        val ghostInntekter: List<KjentInntektskilde>? = null,
    )

    fun lagSporsmalPaSoknad(id: String) {
        val soknad = sykepengesoknadDAO.finnSykepengesoknad(id)
        val identer = identService.hentFolkeregisterIdenterMedHistorikkForFnr(soknad.fnr)
        val eksisterendeSoknader =
            sykepengesoknadDAO
                .finnSykepengesoknader(identer)
                .filterNot { it.id == soknad.id }
                .filterNot { it.soknadstype == Soknadstype.OPPHOLD_UTLAND }

        val sykepengegrunnlagNaeringsdrivende =
            if (soknad.erTilsvarendeSelvstendig()) {
                sykepengegrunnlagForNaeringsdrivende.beregnSykepengegrunnlag(soknad)
            } else {
                null
            }

        val sporsmalOgAndreKjenteArbeidsforhold =
            lagSykepengesoknadSporsmal(
                soknad = soknad,
                eksisterendeSoknader = eksisterendeSoknader,
                identer = identer,
                sykepengegrunnlagNaeringsdrivende = sykepengegrunnlagNaeringsdrivende,
            )
        sykepengesoknadDAO.byttUtSporsmal(soknad.copy(sporsmal = sporsmalOgAndreKjenteArbeidsforhold.sporsmal))

        sykepengesoknadRepository.findBySykepengesoknadUuid(id)?.let {
            sykepengesoknadRepository.save(
                it
                    .leggTilSykepengegrunnlagNaringsdrivende(sykepengegrunnlagNaeringsdrivende)
                    .copy(
                        inntektskilderDataFraInntektskomponenten =
                            sporsmalOgAndreKjenteArbeidsforhold
                                .andreKjenteArbeidsforhold
                                ?.serialisertTilString(),
                        arbeidsforholdFraAareg =
                            sporsmalOgAndreKjenteArbeidsforhold
                                .arbeidsforholdFraAAreg
                                ?.serialisertTilString(),
                        ghostInntekter = sporsmalOgAndreKjenteArbeidsforhold.ghostInntekter?.serialisertTilString(),
                    ),
            )
        }
    }

    private fun SykepengesoknadDbRecord.leggTilSykepengegrunnlagNaringsdrivende(
        sykepengegrunnlag: SykepengegrunnlagNaeringsdrivende? = null,
    ): SykepengesoknadDbRecord {
        val selvstendigNaringsdrivendeInfo: SelvstendigNaringsdrivendeInfo? =
            this.selvstendigNaringsdrivende?.let { naringsdrivendeString ->
                objectMapper.readValue(naringsdrivendeString)
            }
        return this.copy(
            selvstendigNaringsdrivende =
                selvstendigNaringsdrivendeInfo
                    ?.copy(
                        sykepengegrunnlagNaeringsdrivende = sykepengegrunnlag,
                    )?.serialisertTilString(),
        )
    }

    private fun List<Sporsmal>.tilSporsmalOgAndreKjenteArbeidsforhold(): SporsmalOgAndreKjenteArbeidsforhold =
        SporsmalOgAndreKjenteArbeidsforhold(
            sporsmal = this,
            andreKjenteArbeidsforhold = null,
        )

    private fun lagSykepengesoknadSporsmal(
        soknad: Sykepengesoknad,
        eksisterendeSoknader: List<Sykepengesoknad>,
        identer: FolkeregisterIdenter,
        sykepengegrunnlagNaeringsdrivende: SykepengegrunnlagNaeringsdrivende? = null,
    ): SporsmalOgAndreKjenteArbeidsforhold {
        requireNotNull(soknad.startSykeforlop)
        requireNotNull(soknad.fom)
        requireNotNull(soknad.tom)

        val erForsteSoknadISykeforlop = erForsteSoknadTilArbeidsgiverIForlop(eksisterendeSoknader, soknad)

        when (soknad.soknadstype) {
            Soknadstype.BEHANDLINGSDAGER -> {
                val inntektsgrunnlag = hentArbeidsforhold(soknad, eksisterendeSoknader)

                return SporsmalOgAndreKjenteArbeidsforhold(
                    sporsmal =
                        settOppSykepengesoknadBehandlingsdager(
                            fom = soknad.fom,
                            tom = soknad.tom,
                            arbeidssituasjon = soknad.arbeidssituasjon!!,
                            soknadPerioder = soknad.soknadPerioder!!,
                            erForsteSoknadISykeforlop = erForsteSoknadISykeforlop,
                            ghostInntekter = inntektsgrunnlag.ghostInntekter,
                        ),
                    andreKjenteArbeidsforhold = inntektsgrunnlag.andreKjenteArbeidsforhold,
                    arbeidsforholdFraAAreg = inntektsgrunnlag.arbeidsforholdFraAAreg,
                    ghostInntekter = inntektsgrunnlag.ghostInntekter,
                )
            }

            Soknadstype.REISETILSKUDD -> {
                return skapReisetilskuddsoknad(
                    fom = soknad.fom,
                    tom = soknad.tom,
                    arbeidssituasjon = soknad.arbeidssituasjon!!,
                    yrkesskade = hentYrkesskadeSporsmalGrunnlag(soknad, identer, erForsteSoknadISykeforlop),
                ).tilSporsmalOgAndreKjenteArbeidsforhold()
            }

            Soknadstype.FRISKMELDT_TIL_ARBEIDSFORMIDLING -> {
                val vedtakId =
                    soknad.friskTilArbeidVedtakId
                        ?: throw RuntimeException("Frisk til arbeid vedtak id mangler for søknad ${soknad.id}")
                val friskTilArbeidVedtak =
                    friskTilArbeidRepository
                        .findById(vedtakId)
                        .getOrElse { throw RuntimeException("Fant ikke frisk til arbeid vedtak med id $vedtakId") }
                return settOppSykepengesoknadFriskmeldtTilArbeidsformidling(
                    fom = soknad.fom,
                    tom = soknad.tom,
                    vedtakPeriode = friskTilArbeidVedtak.tilPeriode(),
                ).tilSporsmalOgAndreKjenteArbeidsforhold()
            }

            else -> {}
        }

        if (soknad.erTilsvarendeArbeidstaker()) {
            val medlemskapSporsmalResultat = lagMedlemsskapSporsmalResultat(eksisterendeSoknader, soknad)
            val inntektsgrunnlag = hentArbeidsforhold(soknad, eksisterendeSoknader)

            val arbeidstakerSporsmal =
                settOppSoknadArbeidstaker(
                    fom = soknad.fom,
                    tom = soknad.tom,
                    soknadstype = soknad.soknadstype,
                    arbeidsgiverNavn = soknad.arbeidsgiverNavn,
                    soknadPerioder = soknad.soknadPerioder!!,
                    utenlandskSykmelding = soknad.utenlandskSykmelding,
                    yrkesskade = hentYrkesskadeSporsmalGrunnlag(soknad, identer, erForsteSoknadISykeforlop),
                    nyeArbeidsforholdFraAAreg = inntektsgrunnlag.arbeidsforholdFraAAreg,
                    kjentOppholdstillatelse = medlemskapSporsmalResultat.kjentOppholdstillatelse,
                    medlemskapSporsmalTags = medlemskapSporsmalResultat.medlemskapSporsmalTags,
                    harTidligereUtenlandskSpm = harBlittStiltUtlandsSporsmal(eksisterendeSoknader, soknad),
                    erForsteSoknadISykeforlop = erForsteSoknadISykeforlop,
                    ghostInntekter = inntektsgrunnlag.ghostInntekter,
                )

            val naringsdrivendeSporsmal =
                if (soknad.fiskerLottOgHyre == FiskerLottOgHyre.BEGGE) {
                    fellesLottOgSelvstendigSporsmal(
                        fom = soknad.fom,
                        tom = soknad.tom,
                        startSykeforlop = soknad.startSykeforlop,
                        erForsteSoknadISykeforlop = erForsteSoknadISykeforlop,
                        sykepengegrunnlagNaeringsdrivende = sykepengegrunnlagNaeringsdrivende,
                        gradert = soknad.harNaringsdrivendeGradertPeriodeEllerOppgittArbeidUnderveis(),
                        erFiskerMedLott = true,
                        erTilsvarendeSelvstendig = soknad.erTilsvarendeSelvstendig(),
                    )
                } else {
                    emptyList()
                }
            if (arbeidstakerSporsmal.any { it.tag.startsWith(NYTT_ARBEIDSFORHOLD_UNDERVEIS) }) {
                log.info("Skapte tilkommen inntekt spørsmål for søknad ${soknad.id}")
            }
            return SporsmalOgAndreKjenteArbeidsforhold(
                sporsmal = arbeidstakerSporsmal + naringsdrivendeSporsmal,
                andreKjenteArbeidsforhold = inntektsgrunnlag.andreKjenteArbeidsforhold,
                arbeidsforholdFraAAreg = inntektsgrunnlag.arbeidsforholdFraAAreg,
                ghostInntekter = inntektsgrunnlag.ghostInntekter,
            )
        }

        return when (soknad.arbeidssituasjon) {
            FISKER,
            JORDBRUKER,
            BARNEPASSER,
            NAERINGSDRIVENDE,
            FRILANSER,
            -> {
                val inntektsgrunnlag = hentArbeidsforhold(soknad, eksisterendeSoknader)
                SporsmalOgAndreKjenteArbeidsforhold(
                    sporsmal =
                        settOppSoknadSelvstendigOgFrilanser(
                            fom = soknad.fom,
                            tom = soknad.tom,
                            soknadstype = soknad.soknadstype,
                            arbeidssituasjon = soknad.arbeidssituasjon,
                            soknadPerioder = soknad.soknadPerioder!!,
                            startSykeforlop = soknad.startSykeforlop,
                            utenlandskSykmelding = soknad.utenlandskSykmelding,
                            gradert = soknad.harNaringsdrivendeGradertPeriodeEllerOppgittArbeidUnderveis(),
                            erFiskerMedLott = soknad.erFiskerMedLott(),
                            erTilsvarendeSelvstendig = soknad.erTilsvarendeSelvstendig(),
                            sykepengegrunnlagNaeringsdrivende = sykepengegrunnlagNaeringsdrivende,
                            harTidligereUtenlandskSpm = harBlittStiltUtlandsSporsmal(eksisterendeSoknader, soknad),
                            erForsteSoknadISykeforlop = erForsteSoknadISykeforlop,
                            ghostInntekter = inntektsgrunnlag.ghostInntekter,
                        ),
                    andreKjenteArbeidsforhold = inntektsgrunnlag.andreKjenteArbeidsforhold,
                    arbeidsforholdFraAAreg = inntektsgrunnlag.arbeidsforholdFraAAreg,
                    ghostInntekter = inntektsgrunnlag.ghostInntekter,
                )
            }

            ARBEIDSLEDIG -> {
                val inntektsgrunnlag = hentArbeidsforhold(soknad, eksisterendeSoknader)
                SporsmalOgAndreKjenteArbeidsforhold(
                    sporsmal =
                        settOppSoknadArbeidsledig(
                            fom = soknad.fom,
                            tom = soknad.tom,
                            soknadstype = soknad.soknadstype,
                            utenlandskSykmelding = soknad.utenlandskSykmelding,
                            yrkesskade = hentYrkesskadeSporsmalGrunnlag(soknad, identer, erForsteSoknadISykeforlop),
                            harTidligereUtenlandskSpm = harBlittStiltUtlandsSporsmal(eksisterendeSoknader, soknad),
                            erForsteSoknadISykeforlop = erForsteSoknadISykeforlop,
                            ghostInntekter = inntektsgrunnlag.ghostInntekter,
                        ),
                    andreKjenteArbeidsforhold = inntektsgrunnlag.andreKjenteArbeidsforhold,
                    arbeidsforholdFraAAreg = inntektsgrunnlag.arbeidsforholdFraAAreg,
                    ghostInntekter = inntektsgrunnlag.ghostInntekter,
                )
            }

            VERNEPLIKTIG,
            ANNET,
            -> {
                val inntektsgrunnlag = hentArbeidsforhold(soknad, eksisterendeSoknader)
                SporsmalOgAndreKjenteArbeidsforhold(
                    sporsmal =
                        settOppSoknadAnnetArbeidsforhold(
                            fom = soknad.fom,
                            tom = soknad.tom,
                            soknadstype = soknad.soknadstype,
                            utenlandskSykmelding = soknad.utenlandskSykmelding,
                            yrkesskade = hentYrkesskadeSporsmalGrunnlag(soknad, identer, erForsteSoknadISykeforlop),
                            harTidligereUtenlandskSpm = harBlittStiltUtlandsSporsmal(eksisterendeSoknader, soknad),
                            erForsteSoknadISykeforlop = erForsteSoknadISykeforlop,
                            ghostInntekter = inntektsgrunnlag.ghostInntekter,
                            arbeidssituasjon = soknad.arbeidssituasjon,
                        ),
                    andreKjenteArbeidsforhold = inntektsgrunnlag.andreKjenteArbeidsforhold,
                    arbeidsforholdFraAAreg = inntektsgrunnlag.arbeidsforholdFraAAreg,
                    ghostInntekter = inntektsgrunnlag.ghostInntekter,
                )
            }

            else -> {
                throw RuntimeException(
                    "Arbeidssituasjon ${soknad.arbeidssituasjon?.name} for sykepengesøknad ${soknad.id} er ukjent. " +
                        "Kan ikke generere spørsmål.",
                )
            }
        }
    }

    private data class Inntektsgrunnlag(
        val andreKjenteArbeidsforhold: List<ArbeidsforholdFraInntektskomponenten>,
        val arbeidsforholdFraAAreg: List<ArbeidsforholdFraAAreg>,
        val ghostInntekter: List<KjentInntektskilde>,
    )

    private fun hentArbeidsforhold(
        soknad: Sykepengesoknad,
        eksisterendeSoknader: List<Sykepengesoknad>,
    ): Inntektsgrunnlag {
        val arbeidsforholdFraAareg =
            tilkommenInntektGrunnlagHenting(soknad, eksisterendeSoknader)
                .arbeidsforholdInnenforPerioden(soknad.fom!!, soknad.tom!!)

        val inntektskomponentenArbeidsforhold =
            arbeidsforholdFraInntektskomponentenHenting.hentArbeidsforhold(
                fnr = soknad.fnr,
                arbeidsgiverOrgnummer = soknad.arbeidsgiverOrgnummer,
                startSykeforlop = soknad.startSykeforlop!!,
            )

        val ghostInntekter =
            finnGhostInntekter(
                arbeidsforholdFraInntektskomponenten = inntektskomponentenArbeidsforhold,
                arbeidsforholdFraAareg = arbeidsforholdFraAareg,
                skjulOrgnumre = setOfNotNull(soknad.arbeidsgiverOrgnummer, soknad.tidligereArbeidsgiverOrgnummer),
            )

        return Inntektsgrunnlag(
            andreKjenteArbeidsforhold = inntektskomponentenArbeidsforhold,
            arbeidsforholdFraAAreg = arbeidsforholdFraAareg,
            ghostInntekter = ghostInntekter,
        )
    }

    private fun hentYrkesskadeSporsmalGrunnlag(
        soknad: Sykepengesoknad,
        identer: FolkeregisterIdenter,
        erForsteSoknadISykeforlop: Boolean,
    ): YrkesskadeSporsmalGrunnlag =
        yrkesskadeIndikatorer.hentYrkesskadeSporsmalGrunnlag(
            soknad = soknad,
            identer = identer,
            erForsteSoknadISykeforlop = erForsteSoknadISykeforlop,
        )

    private fun tilkommenInntektGrunnlagHenting(
        soknad: Sykepengesoknad,
        eksisterendeSoknader: List<Sykepengesoknad>,
    ): List<ArbeidsforholdFraAAreg>? =
        if (soknad.arbeidssituasjon != ARBEIDSTAKER) {
            log.info("Leter ikke etter nye arbeidsforhold for soknad ${soknad.id} siden arbeidssituasjon er ${soknad.arbeidssituasjon}")
            null
        } else {
            if (!soknad.harDagerNAVSkalBetaleFor(eksisterendeSoknader)) {
                log.info(
                    "Leter ikke etter nye arbeidsforhold for person med soknad ${soknad.id} siden søknaden " +
                        "er estimert helt innenfor agp",
                )
                null
            } else {
                log.info("Leter etter nye arbeidsforhold for soknad ${soknad.id} siden søknaden er estimert utenfor agp")
                aaregDataHenting.hentNyeArbeidsforhold(
                    fnr = soknad.fnr,
                    sykepengesoknad = soknad,
                    eksisterendeSoknader = eksisterendeSoknader,
                )
            }
        }

    private fun lagMedlemsskapSporsmalResultat(
        eksisterendeSoknader: List<Sykepengesoknad>,
        soknad: Sykepengesoknad,
    ): MedlemskapSporsmalResultat {
        if (soknad.arbeidssituasjon == FISKER) {
            return MedlemskapSporsmalResultat(
                medlemskapSporsmalTags = emptyList(),
                kjentOppholdstillatelse = null,
            )
        }

        // Medlemskapspørsmål skal kun stilles i én første søknad i et sykeforløp, uavhengig av arbeidsgiver.
        if (!skalHaSporsmalOmMedlemskap(eksisterendeSoknader, soknad)) {
            return MedlemskapSporsmalResultat(medlemskapSporsmalTags = emptyList())
        }

        // Stiller spørsmål om ARBEID_UTENFOR_NORGE hvis det ikke blir returnert en medlemskapvurdering fra LovMe.
        val medlemskapVurderingResponse =
            hentMedlemskapVurdering(soknad)
                ?: return MedlemskapSporsmalResultat(medlemskapSporsmalTags = listOf(SykepengesoknadSporsmalTag.ARBEID_UTENFOR_NORGE))

        val (svar, sporsmal, kjentOppholdstillatelse) = medlemskapVurderingResponse

        val medlemskapSporsmalTags =
            when {
                // Det skal ikke stilles medlemskapspørsmål hvis det er et avklart medlemskapsforhold.
                svar in
                    listOf(
                        MedlemskapVurderingSvarType.JA,
                        MedlemskapVurderingSvarType.NEI,
                    )
                -> emptyList()

                // LovMe kan returnerer UAVKLART uten tilhørende spørsmål når det ikke er et scenario de har implementert
                // på sin side. Blir også brukt hvis LovMe anser tidligere svar (på spørsmål i søkand) som fortsatt gyldige.
                // I disse tilfellene stiller vi det "gamle" spørsmålet om Arbeid Utenfor Norge.
                svar == MedlemskapVurderingSvarType.UAVKLART && sporsmal.isEmpty() -> {
                    log.info("Medlemskapvurdering er UAVKLART for søknad ${soknad.id}, men LovMe returnerte ingen spørsmål.")
                    listOf(SykepengesoknadSporsmalTag.ARBEID_UTENFOR_NORGE)
                }

                //  LovMe kan returnerer UAVKLART med tilhørende spørsmål.
                else -> {
                    log.info("Medlemskapvurdering er UAVKLART med spørsmål for søknad ${soknad.id}.")
                    sporsmal.map {
                        when (it) {
                            MedlemskapVurderingSporsmal.OPPHOLDSTILATELSE -> LovMeSporsmalTag.OPPHOLDSTILATELSE
                            MedlemskapVurderingSporsmal.ARBEID_UTENFOR_NORGE -> LovMeSporsmalTag.ARBEID_UTENFOR_NORGE
                            MedlemskapVurderingSporsmal.OPPHOLD_UTENFOR_NORGE -> LovMeSporsmalTag.OPPHOLD_UTENFOR_NORGE
                            MedlemskapVurderingSporsmal.OPPHOLD_UTENFOR_EØS_OMRÅDE -> LovMeSporsmalTag.OPPHOLD_UTENFOR_EØS_OMRÅDE
                        }
                    }
                }
            }

        return MedlemskapSporsmalResultat(
            medlemskapSporsmalTags = medlemskapSporsmalTags,
            kjentOppholdstillatelse = kjentOppholdstillatelse,
        )
    }

    private fun hentMedlemskapVurdering(soknad: Sykepengesoknad): MedlemskapVurderingResponse? =
        runCatching {
            medlemskapVurderingClient.hentMedlemskapVurdering(
                MedlemskapVurderingRequest(
                    // Bruker 'fnr' fra sykepengesøknaden, ikke liste over identer siden det ikke støttes av LovMe.
                    fnr = soknad.fnr,
                    fom = soknad.fom ?: error("'fom' kan ikke være null."),
                    tom = soknad.tom ?: error("'tom' kan ikke være null."),
                    sykepengesoknadId = soknad.id,
                ),
            )
        }.onFailure { e ->
            // Vi kaster exception i PROD, men logger bare og returnerer tom liste i DEV siden det er såpass
            // mange brukere som ikke finnes i PDL, som igjen gjør at LovMe ikke får gjort oppslag.
            if (environmentToggles.isProduction()) {
                throw e
            } else {
                log.warn(
                    "Henting av medlemskapvurdering feilet for søknad ${soknad.id}, men vi er i DEV og gjør ikke" +
                        "noe med det annet enn å returnere en tom liste med spørsmål.",
                    e,
                )
            }
        }.getOrNull()
}

data class MedlemskapSporsmalResultat(
    val medlemskapSporsmalTags: List<MedlemskapSporsmalTag>,
    val kjentOppholdstillatelse: KjentOppholdstillatelse? = null,
)
