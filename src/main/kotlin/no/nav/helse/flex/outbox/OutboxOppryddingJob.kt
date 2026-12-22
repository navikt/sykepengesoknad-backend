package no.nav.helse.flex.outbox

import no.nav.helse.flex.logger
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit

private const val BATCH_STØRRELSE = 5000

// Én batch per kjøring, så andre jobber på samme scheduler-tråd slipper til mellom batchene.
// Kjører på alle poder uten leader election. FOR UPDATE SKIP LOCKED hindrer at podene sletter de samme radene.
@Component
class OutboxOppryddingJob(
    private val outboxDbRepository: OutboxDbRepository,
) {
    private val log = logger()

    @Scheduled(
        initialDelayString = "\${outbox.opprydding.initial-delay-ms:120000}",
        fixedDelay = 5000,
        timeUnit = TimeUnit.MILLISECONDS,
    )
    fun kjørJobb() {
        slettEnBatch(OffsetDateTime.now().minusMonths(1).toInstant())
    }

    fun slettEnBatch(
        grense: Instant,
        batchStørrelse: Int = BATCH_STØRRELSE,
    ): Int {
        log.info("OutboxOppryddingJob: Starter sletting av sendte outbox-rader med sendt_timestamp før $grense")
        val slettet = outboxDbRepository.slettSendteEldreEnn(grense, batchStørrelse)
        log.info("OutboxOppryddingJob: Slettet $slettet sendte outbox-rader med sendt_timestamp før $grense")
        return slettet
    }
}
