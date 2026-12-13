package com.ramaking.demo.order.internal.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Periodically retries durable Modulith publications without changing transaction semantics. */
@Component
public class IncompleteEventPublicationRecoveryJob {

    private static final Logger log = LoggerFactory.getLogger(IncompleteEventPublicationRecoveryJob.class);

    private final IncompleteEventPublications publications;
    private final Duration minimumAge;
    private final Counter runs;
    private final Counter failures;

    public IncompleteEventPublicationRecoveryJob(IncompleteEventPublications publications,
                                                 MeterRegistry meterRegistry,
                                                 org.springframework.core.env.Environment environment) {
        this.publications = publications;
        this.minimumAge = Duration.parse(environment.getProperty(
                "app.scheduling.event-publication-recovery-age", "PT30S"));
        this.runs = meterRegistry.counter("modulith.event.publication.recovery.runs");
        this.failures = meterRegistry.counter("modulith.event.publication.recovery.failures");
    }

    @Scheduled(
            initialDelayString = "${app.scheduling.initial-delay:0}",
            fixedDelayString = "${app.scheduling.event-publication-recovery-delay:60000}")
    public void recover() {
        runs.increment();
        try {
            publications.resubmitIncompletePublicationsOlderThan(minimumAge);
        } catch (RuntimeException ex) {
            failures.increment();
            log.error("Incomplete event publication recovery failed", ex);
        }
    }
}
