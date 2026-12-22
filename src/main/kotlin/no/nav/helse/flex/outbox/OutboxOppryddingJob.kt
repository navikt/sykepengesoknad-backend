package no.nav.helse.flex.outbox

import no.nav.helse.flex.logger
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.OffsetDateTime

private const val BATCH_STØRRELSE = 20_000

// Kjører på alle poder uten leader election. FOR UPDATE SKIP LOCKED gjør at podene deler radene mellom seg,
// og feiler én pod, sletter de andre resten. Feiler alle, blir radene slettet ved neste kjøring.
@Component
class OutboxOppryddingJob(
    private val outboxDbRepository: OutboxDbRepository,
) {
    private val log = logger()

    @Scheduled(cron = "\${outbox.opprydding.cron:0 0 22 * * *}", zone = "Europe/Oslo")
    fun kjørJobb() {
        slettAlleEldreEnn(OffsetDateTime.now().minusMonths(1).toInstant())
    }

    fun slettAlleEldreEnn(
        grense: Instant,
        batchStørrelse: Int = BATCH_STØRRELSE,
    ): Int {
        log.info("OutboxOppryddingJob: Starter sletting av sendte outbox-rader med sendt_timestamp før $grense")
        val start = System.currentTimeMillis()
        var totalt = 0
        try {
            do {
                val slettet = outboxDbRepository.slettSendteEldreEnn(grense, batchStørrelse)
                totalt += slettet
            } while (slettet == batchStørrelse)
        } catch (e: Exception) {
            log.error(
                "OutboxOppryddingJob: Sletting feilet etter $totalt slettede rader " +
                    "på ${System.currentTimeMillis() - start} ms, med sendt_timestamp før $grense",
                e,
            )
            return totalt
        }
        log.info(
            "OutboxOppryddingJob: Slettet $totalt sendte outbox-rader " +
                "på ${System.currentTimeMillis() - start} ms, med sendt_timestamp før $grense",
        )
        return totalt
    }
}
