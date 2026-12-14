package no.nav.helse.flex.controller

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import no.nav.helse.flex.*
import no.nav.helse.flex.client.aareg.Arbeidsforhold
import no.nav.helse.flex.client.arbeidssokerregister.ArbeidssokerperiodeResponse
import no.nav.helse.flex.client.pdl.PdlIdent
import no.nav.helse.flex.client.sigrun.HentPensjonsgivendeInntektResponse
import no.nav.helse.flex.client.yrkesskade.SakDto
import no.nav.helse.flex.client.yrkesskade.SakerResponse
import no.nav.helse.flex.domain.Arbeidssituasjon
import no.nav.helse.flex.domain.AuditEntry
import no.nav.helse.flex.domain.EventType
import no.nav.helse.flex.domain.Soknadstatus
import no.nav.helse.flex.domain.Soknadstype
import no.nav.helse.flex.domain.Sykepengesoknad
import no.nav.helse.flex.frisktilarbeid.*
import no.nav.helse.flex.mockdispatcher.YrkesskadeMockDispatcher
import no.nav.helse.flex.repository.SoknadLagrerImpl
import no.nav.helse.flex.repository.SykepengesoknadDAO
import no.nav.helse.flex.testutil.lagSoknad
import no.nav.helse.flex.util.objectMapper
import no.nav.helse.flex.util.serialisertTilString
import org.junit.jupiter.api.*
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.result.MockMvcResultMatchers
import org.springframework.transaction.annotation.Transactional
import tools.jackson.module.kotlin.readValue
import java.net.URI
import java.time.Duration
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

class FlexAPITest : FellesTestOppsett() {
    private val fnrFlexer = genererTestFnr()

    @Autowired
    lateinit var soknadLagrer: SoknadLagrerImpl

    @Autowired
    private lateinit var sykepengesoknadDAO: SykepengesoknadDAO

    @Autowired
    private lateinit var friskTilArbeidRepository: FriskTilArbeidRepository

    @BeforeEach
    fun setupEach() {
        mockFlexSyketilfelleSykeforloep(emptyList())
        databaseReset.resetDatabase()
    }

    private fun genererTestFnr(): String = (10000000000L + ThreadLocalRandom.current().nextLong(9_000_000_000L)).toString()

    // ------- READ TESTS (bruker delt data) --------

    @Test
    fun `Kan hente flere søknader fra flex-internal-frontend`() {
        val fnr = genererTestFnr()

        soknadLagrer.lagreSoknad(
            lagSoknad(
                fnr = fnr,
                arbeidsgiver = 1,
                fom = LocalDate.parse("2025-01-01"),
                tom = LocalDate.parse("2025-01-30"),
                startSykeforlop = LocalDate.parse("2025-01-01"),
                arbeidsSituasjon = Arbeidssituasjon.ARBEIDSTAKER,
                soknadsType = Soknadstype.ARBEIDSTAKERE,
                status = Soknadstatus.NY,
            ),
        )

        val soknader = sykepengesoknadRepository.findAll()

        val result =
            performOkRequest(
                MockMvcRequestBuilders
                    .post("/api/v1/flex/sykepengesoknader")
                    .header("Authorization", "Bearer ${skapAzureJwt("flex-internal-frontend-client-id", fnrFlexer)}")
                    .content(SoknadFlexAzureController.HentSykepengesoknaderRequest(fnr).serialisertTilString())
                    .contentType(MediaType.APPLICATION_JSON),
            )

        val fraRest: FlexInternalResponse = objectMapper.readValue(result.response.contentAsString)
        fraRest.sykepengesoknadListe.shouldHaveSize(1)
        soknader.shouldHaveSize(1)

        verifiserAuditLog(
            fnr = fnr,
            eventType = EventType.READ,
            beskrivelse = "Henter alle sykepengesoknader",
            requestUrl = URI.create("/api/v1/flex/sykepengesoknader"),
            requestMethod = "POST",
        )
    }

    @Test
    fun `Kan hente enkelt søknad med GET`() {
        val fnr = genererTestFnr()
        val id = UUID.randomUUID().toString()

        soknadLagrer.lagreSoknad(
            lagSoknad(
                fnr = fnr,
                id = id,
                arbeidsgiver = 1,
                fom = LocalDate.parse("2025-01-01"),
                tom = LocalDate.parse("2025-01-30"),
                startSykeforlop = LocalDate.parse("2025-01-01"),
                arbeidsSituasjon = Arbeidssituasjon.ARBEIDSTAKER,
                soknadsType = Soknadstype.ARBEIDSTAKERE,
                status = Soknadstatus.NY,
            ),
        )

        val result =
            performOkRequest(
                MockMvcRequestBuilders
                    .get("/api/v1/flex/sykepengesoknader/$id")
                    .header("Authorization", "Bearer ${skapAzureJwt("flex-internal-frontend-client-id", fnrFlexer)}")
                    .contentType(MediaType.APPLICATION_JSON),
            )

        val fraRest: FlexInternalSoknadResponse = objectMapper.readValue(result.response.contentAsString)
        fraRest.sykepengesoknad.id.shouldBe(id)

        verifiserAuditLog(
            fnr = fnr,
            eventType = EventType.READ,
            beskrivelse = "Henter en sykepengesoknad",
            requestUrl = URI.create("/api/v1/flex/sykepengesoknader/${fraRest.sykepengesoknad.id}"),
            requestMethod = "GET",
        )
    }

    @Test
    fun `Andre apper kan ikke hente søknader`() {
        val fnr = genererTestFnr()
        mockMvc
            .perform(
                MockMvcRequestBuilders
                    .post("/api/v1/flex/sykepengesoknader")
                    .header("Authorization", "Bearer ${skapAzureJwt("en-annen-client-id")}")
                    .content(SoknadFlexAzureController.HentSykepengesoknaderRequest(fnr).serialisertTilString())
                    .contentType(MediaType.APPLICATION_JSON),
            ).andExpect(MockMvcResultMatchers.status().is4xxClientError)
    }

    @Test
    fun `Kan ikke hente søknader som bruker`() {
        val fnr = genererTestFnr()

        mockMvc
            .perform(
                MockMvcRequestBuilders
                    .post("/api/v1/flex/sykepengesoknader")
                    .header("Authorization", "Bearer ${jwt(fnr)}")
                    .content(SoknadFlexAzureController.HentSykepengesoknaderRequest(fnr).serialisertTilString())
                    .contentType(MediaType.APPLICATION_JSON),
            ).andExpect(MockMvcResultMatchers.status().is4xxClientError)
    }

    @Test
    fun `Kan hente identer`() {
        val testIdent = "234567111"

        val result =
            performOkRequest(
                MockMvcRequestBuilders
                    .post("/api/v1/flex/identer")
                    .header("Authorization", "Bearer ${skapAzureJwt("flex-internal-frontend-client-id", fnrFlexer)}")
                    .content(SoknadFlexAzureController.HentIdenterRequest(testIdent).serialisertTilString())
                    .contentType(MediaType.APPLICATION_JSON),
            )

        val fraRest: List<PdlIdent> = objectMapper.readValue(result.response.contentAsString)
        fraRest.shouldHaveSize(3)

        verifiserAuditLog(
            fnr = testIdent,
            eventType = EventType.READ,
            beskrivelse = "Henter alle identer for ident",
            requestUrl = URI.create("/api/v1/flex/identer"),
            requestMethod = "POST",
        )
    }

    @Test
    fun `Kan hente aaregdata`() {
        val testIdent = "22222220001"

        val result =
            performOkRequest(
                MockMvcRequestBuilders
                    .post("/api/v1/flex/aareg")
                    .header("Authorization", "Bearer ${skapAzureJwt("flex-internal-frontend-client-id", fnrFlexer)}")
                    .content(SoknadFlexAzureController.HentAaregdataRequest(testIdent).serialisertTilString())
                    .contentType(MediaType.APPLICATION_JSON),
            )

        val fraRest: List<Arbeidsforhold> = objectMapper.readValue(result.response.contentAsString)
        fraRest.shouldHaveSize(2)

        verifiserAuditLog(
            fnr = testIdent,
            eventType = EventType.READ,
            beskrivelse = "Henter aareg data",
            requestUrl = URI.create("/api/v1/flex/aareg"),
            requestMethod = "POST",
        )
    }

    @Test
    fun `Kan hente yrkesskadesaker`() {
        val testIdent = "22222220001"
        YrkesskadeMockDispatcher.queuedSakerRespons.add(
            SakerResponse(
                listOf(
                    SakDto(
                        kommunenr = "0301",
                        saksblokk = "A",
                        saksnr = 1,
                        sakstype = "Y",
                        mottattdato = LocalDate.of(2024, 1, 1),
                        resultat = "GODKJENT",
                        resultattekst = "Innvilget",
                        vedtaksdato = LocalDate.of(2024, 2, 1),
                        skadeart = "Skade",
                        diagnose = "Diagnose",
                        skadedato = LocalDate.of(2023, 12, 1),
                        kildetabell = "Infotrygd",
                        saksreferanse = "ref",
                    ),
                ),
            ),
        )

        val result =
            performOkRequest(
                MockMvcRequestBuilders
                    .post("/api/v1/flex/yrkesskade")
                    .header("Authorization", "Bearer ${skapAzureJwt("flex-internal-frontend-client-id", fnrFlexer)}")
                    .content(SoknadFlexAzureController.HentYrkesskadeRequest(testIdent).serialisertTilString())
                    .contentType(MediaType.APPLICATION_JSON),
            )

        val fraRest: SakerResponse = objectMapper.readValue(result.response.contentAsString)
        fraRest.saker.shouldHaveSize(1)
        fraRest.saker.first().saksreferanse shouldBe "ref"

        verifiserAuditLog(
            fnr = testIdent,
            eventType = EventType.READ,
            beskrivelse = "Henter yrkesskadesaker",
            requestUrl = URI.create("/api/v1/flex/yrkesskade"),
            requestMethod = "POST",
        )
    }

    @Test
    fun `Kan hente Sigrun-data`() {
        val testIdent = "22222220001"

        val result =
            performOkRequest(
                MockMvcRequestBuilders
                    .post("/api/v1/flex/sigrun")
                    .header("Authorization", "Bearer ${skapAzureJwt("flex-internal-frontend-client-id", fnrFlexer)}")
                    .content(SoknadFlexAzureController.HentPensjonsgivendeInntektRequest(testIdent, "2024").serialisertTilString())
                    .contentType(MediaType.APPLICATION_JSON),
            )

        val fraRest: HentPensjonsgivendeInntektResponse = objectMapper.readValue(result.response.contentAsString)
        fraRest.inntektsaar shouldBe "2024"

        verifiserAuditLog(
            fnr = testIdent,
            eventType = EventType.READ,
            beskrivelse = "Henter pensjonsgivende inntekt",
            requestUrl = URI.create("/api/v1/flex/sigrun"),
            requestMethod = "POST",
        )
    }

    @Test
    fun `Kan hente arbeidsøkerregisterdata`() {
        val testIdent = "22222220001"

        val result =
            performOkRequest(
                MockMvcRequestBuilders
                    .post("/api/v1/flex/arbeidssokerregister")
                    .header("Authorization", "Bearer ${skapAzureJwt("flex-internal-frontend-client-id", fnrFlexer)}")
                    .content(SoknadFlexAzureController.FnrRequest(testIdent).serialisertTilString())
                    .contentType(MediaType.APPLICATION_JSON),
            )

        val fraRest: List<ArbeidssokerperiodeResponse> = objectMapper.readValue(result.response.contentAsString)
        fraRest.shouldHaveSize(1)

        verifiserAuditLog(
            fnr = testIdent,
            eventType = EventType.READ,
            beskrivelse = "Henter arbeidssøkerregister status",
            requestUrl = URI.create("/api/v1/flex/arbeidssokerregister"),
            requestMethod = "POST",
        )
    }

    @Test
    fun `Kan hente friskmeldt vedtak`() {
        val testIdent = "22222220001"

        val result =
            performOkRequest(
                MockMvcRequestBuilders
                    .post("/api/v1/flex/fta-vedtak-for-person")
                    .header("Authorization", "Bearer ${skapAzureJwt("flex-internal-frontend-client-id", fnrFlexer)}")
                    .content(SoknadFlexAzureController.FnrRequest(testIdent).serialisertTilString())
                    .contentType(MediaType.APPLICATION_JSON),
            )

        result.response.contentAsString shouldBe "[]"

        verifiserAuditLog(
            fnr = testIdent,
            eventType = EventType.READ,
            beskrivelse = "Henter friskmeldt til arbeidsformidling vedtak",
            requestUrl = URI.create("/api/v1/flex/fta-vedtak-for-person"),
            requestMethod = "POST",
        )
    }

    @ParameterizedTest
    @EnumSource(BehandletStatus::class)
    fun `Finn fnr fra vedtakUuid uavhengig av status`(status: BehandletStatus) {
        val fnr = genererTestFnr()
        val lagret =
            friskTilArbeidRepository.save(
                lagFriskTilArbeidVedtakDbRecord(lagFriskTilArbeidVedtakStatus(fnr, Status.FATTET))
                    .copy(behandletStatus = status),
            )
        val forOppslag = friskTilArbeidRepository.findById(lagret.id!!).get()

        listOf(lagret.id, lagret.vedtakUuid).forEach { id ->
            val result =
                performOkRequest(
                    MockMvcRequestBuilders
                        .get("/api/v1/flex/fta-vedtak/$id")
                        .header("Authorization", "Bearer ${skapAzureJwt("flex-internal-frontend-client-id", fnrFlexer)}"),
                )

            objectMapper.readValue<Map<String, String>>(result.response.contentAsString) shouldBe mapOf("fnr" to fnr)
            result.response.contentType shouldBe MediaType.APPLICATION_JSON_VALUE
            friskTilArbeidRepository.findById(lagret.id).get() shouldBe forOppslag

            verifiserAuditLog(
                fnr = fnr,
                eventType = EventType.READ,
                beskrivelse = "Henter friskmeldt til arbeidsformidling vedtak",
                requestUrl = URI.create("/api/v1/flex/fta-vedtak/$id"),
                requestMethod = "GET",
            )
        }
    }

    @ParameterizedTest
    @EnumSource(BehandletStatus::class, names = ["BEHANDLET", "OVERLAPP"])
    fun `Kan endre begge datoene på vedtak med tillatt status`(status: BehandletStatus) {
        val vedtak =
            friskTilArbeidRepository.save(
                lagFriskTilArbeidVedtakDbRecord(lagFriskTilArbeidVedtakStatus(genererTestFnr(), Status.FATTET))
                    .copy(behandletStatus = status),
            )
        val id = requireNotNull(vedtak.id)
        val nyFom = vedtak.fom.minusDays(1)
        val nyTom = vedtak.tom.plusDays(1)

        listOf("endre-fom" to nyFom, "endre-tom" to nyTom).forEach { (endepunkt, dato) ->
            performOkRequest(
                MockMvcRequestBuilders
                    .post("/api/v1/flex/fta-vedtak/$endepunkt")
                    .header("Authorization", "Bearer ${skapAzureJwt("flex-internal-frontend-client-id", fnrFlexer)}")
                    .content(SoknadFlexAzureController.EndreDatoRequest(id, dato).serialisertTilString())
                    .contentType(MediaType.APPLICATION_JSON),
            )
        }

        val oppdatert = friskTilArbeidRepository.findById(id).orElseThrow()
        oppdatert.fom shouldBe nyFom
        oppdatert.tom shouldBe nyTom
        oppdatert.behandletStatus shouldBe status
    }

    @ParameterizedTest
    @ValueSource(strings = ["00000000-0000-0000-0000-000000000000", "ukjent-id"])
    fun `Ukjent vedtaksid gir 404`(id: String) {
        mockMvc
            .perform(
                MockMvcRequestBuilders
                    .get("/api/v1/flex/fta-vedtak/$id")
                    .header("Authorization", "Bearer ${skapAzureJwt("flex-internal-frontend-client-id", fnrFlexer)}"),
            ).andExpect(MockMvcResultMatchers.status().isNotFound)
    }

    @Test
    fun `Bare flex-internal-frontend kan slå opp vedtaksid`() {
        val id = lagreFriskTilArbeidVedtakStatus(lagFriskTilArbeidVedtakStatus(genererTestFnr(), Status.FATTET))

        listOf(
            skapAzureJwt("en-annen-client-id") to 403,
            jwt(genererTestFnr()) to 401,
            null to 401,
        ).forEach { (token, forventetStatus) ->
            val request = MockMvcRequestBuilders.get("/api/v1/flex/fta-vedtak/$id")
            if (token != null) {
                request.header("Authorization", "Bearer $token")
            }
            mockMvc.perform(request).andExpect(MockMvcResultMatchers.status().`is`(forventetStatus))
        }
    }

    @Test
    fun `Kan ikke hente identer som bruker`() {
        val fnr = genererTestFnr()
        mockMvc
            .perform(
                MockMvcRequestBuilders
                    .post("/api/v1/flex/identer")
                    .header("Authorization", "Bearer ${jwt(fnr)}")
                    .content(SoknadFlexAzureController.HentIdenterRequest("211111111111").serialisertTilString())
                    .contentType(MediaType.APPLICATION_JSON),
            ).andExpect(MockMvcResultMatchers.status().is4xxClientError)
    }

    @Test
    fun `Kan slette FriskTilArbeid-søknad med status NY`() {
        val testFnr = genererTestFnr()
        val friskTilArbeidVedtakId = lagreFriskTilArbeidVedtakStatus(lagFriskTilArbeidVedtakStatus(testFnr, Status.FATTET))

        val sendtSoknad =
            lagFriskTilArbeidSoknad(
                fnr = testFnr,
                friskTilArbeidVedtakId = friskTilArbeidVedtakId,
                soknadStatus = Soknadstatus.SENDT,
                fom = LocalDate.now(),
                tom = LocalDate.now().plusDays(4),
            ).also { sykepengesoknadDAO.lagreSykepengesoknad(it) }

        val nySoknad =
            lagFriskTilArbeidSoknad(
                fnr = testFnr,
                friskTilArbeidVedtakId = friskTilArbeidVedtakId,
                soknadStatus = Soknadstatus.NY,
                fom = LocalDate.now().plusDays(5),
                tom = LocalDate.now().plusDays(9),
            ).also { sykepengesoknadDAO.lagreSykepengesoknad(it) }

        slettSoknad(testFnr, nySoknad)

        sykepengesoknadDAO.finnSykepengesoknader(listOf(testFnr)).also {
            it.single().id shouldBe sendtSoknad.id
        }

        verifiserAuditLog(
            fnr = testFnr,
            eventType = EventType.DELETE,
            beskrivelse = "Sletter sykepengesoknad av type FRISKMELDT_TIL_ARBEIDSFORMIDLING med id: ${nySoknad.id}.",
            requestUrl = URI.create("http://localhost/api/v1/flex/fta-soknad"),
            requestMethod = "DELETE",
        )
    }

    @Test
    fun `Kan slette FriskTilArbeid-søknad med status FREMTIDIG`() {
        val testFnr = genererTestFnr()
        val friskTilArbeidVedtakId = lagreFriskTilArbeidVedtakStatus(lagFriskTilArbeidVedtakStatus(testFnr, Status.FATTET))

        val sendtSoknad =
            lagFriskTilArbeidSoknad(
                fnr = testFnr,
                friskTilArbeidVedtakId = friskTilArbeidVedtakId,
                soknadStatus = Soknadstatus.SENDT,
                fom = LocalDate.now(),
                tom = LocalDate.now().plusDays(4),
            ).also { sykepengesoknadDAO.lagreSykepengesoknad(it) }

        val fremtidigSoknad =
            lagFriskTilArbeidSoknad(
                fnr = testFnr,
                friskTilArbeidVedtakId = friskTilArbeidVedtakId,
                soknadStatus = Soknadstatus.FREMTIDIG,
                fom = LocalDate.now().plusDays(5),
                tom = LocalDate.now().plusDays(9),
            ).also { sykepengesoknadDAO.lagreSykepengesoknad(it) }

        slettSoknad(testFnr, fremtidigSoknad)

        sykepengesoknadDAO.finnSykepengesoknader(listOf(testFnr)).also {
            it.single().id shouldBe sendtSoknad.id
        }

        verifiserAuditLog(
            fnr = testFnr,
            eventType = EventType.DELETE,
            beskrivelse = "Sletter sykepengesoknad av type FRISKMELDT_TIL_ARBEIDSFORMIDLING med id: ${fremtidigSoknad.id}.",
            requestUrl = URI.create("http://localhost/api/v1/flex/fta-soknad"),
            requestMethod = "DELETE",
        )
    }

    @Test
    @Transactional
    fun `Kan ikke slette FRISKMELDT_TIL_ARBEIDSFORMIDLING søknad med status SENDT`() {
        val testFnr = genererTestFnr()
        val friskTilArbeidVedtakId = lagreFriskTilArbeidVedtakStatus(lagFriskTilArbeidVedtakStatus(testFnr, Status.FATTET))

        val sendtSoknad =
            lagFriskTilArbeidSoknad(
                fnr = testFnr,
                friskTilArbeidVedtakId = friskTilArbeidVedtakId,
                soknadStatus = Soknadstatus.SENDT,
                fom = LocalDate.now(),
                tom = LocalDate.now().plusDays(4),
            ).also { sykepengesoknadDAO.lagreSykepengesoknad(it) }

        val result = slettSoknad(testFnr, sendtSoknad)

        result.response.status shouldBe 400
        result.response.contentAsString shouldBe "Kan kun slette søknader med status NY eller FREMTIDIG."
    }

    @Test
    @Transactional
    fun `Feiler når FriskTilArbeid-søknad ikke tilhører bruker`() {
        val testFnr = genererTestFnr()
        val otherFnr = genererTestFnr()
        val friskTilArbeidVedtakId = lagreFriskTilArbeidVedtakStatus(lagFriskTilArbeidVedtakStatus(testFnr, Status.FATTET))

        val nySoknad =
            lagFriskTilArbeidSoknad(
                fnr = testFnr,
                friskTilArbeidVedtakId = friskTilArbeidVedtakId,
                soknadStatus = Soknadstatus.NY,
                fom = LocalDate.now(),
                tom = LocalDate.now().plusDays(4),
            ).also { sykepengesoknadDAO.lagreSykepengesoknad(it) }

        val result = slettSoknad(otherFnr, nySoknad)

        result.response.status shouldBe 404
        result.response.contentAsString shouldBe "Fant ikke søknad med id: ${nySoknad.id} tilhørende den aktuelle brukeren."
    }

    // ------- Helpers --------
    private fun performOkRequest(requestBuilder: MockHttpServletRequestBuilder): MvcResult =
        mockMvc.perform(requestBuilder).andExpect(MockMvcResultMatchers.status().isOk).andReturn()

    private fun lagreFriskTilArbeidVedtakStatus(s: FriskTilArbeidVedtakStatus): String =
        friskTilArbeidRepository.save(lagFriskTilArbeidVedtakDbRecord(s)).id!!

    private fun slettSoknad(
        fnr: String,
        soknad: Sykepengesoknad,
    ): MvcResult =
        mockMvc
            .perform(
                MockMvcRequestBuilders
                    .delete("/api/v1/flex/fta-soknad")
                    .header("Authorization", "Bearer ${skapAzureJwt("flex-internal-frontend-client-id", fnrFlexer)}")
                    .content(SoknadFlexAzureController.SlettSykepengesoknadRequest(fnr, soknad.id).serialisertTilString())
                    .contentType(MediaType.APPLICATION_JSON),
            ).andReturn()

    private fun verifiserAuditLog(
        fnr: String,
        utfortAv: String = fnrFlexer,
        eventType: EventType,
        beskrivelse: String,
        requestUrl: URI,
        requestMethod: String,
    ) {
        val records = auditlogKafkaConsumer.ventPåRecords(1, Duration.ofSeconds(5))

        val entry = objectMapper.readValue<AuditEntry>(records.single().value())
        with(entry) {
            appNavn shouldBe "flex-internal"
            utførtAv shouldBe utfortAv
            oppslagPå shouldBe fnr
            this.eventType shouldBe eventType
            forespørselTillatt shouldBe true
            this.beskrivelse shouldBe beskrivelse
            this.requestUrl.path shouldBe requestUrl.path
            this.requestMethod shouldBe requestMethod
        }
    }
}
