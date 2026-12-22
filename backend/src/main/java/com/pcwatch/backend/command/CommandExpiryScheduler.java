package com.pcwatch.backend.command;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class CommandExpiryScheduler {

    private static final Logger log = LoggerFactory.getLogger(CommandExpiryScheduler.class);
    private final CommandService commandService;

    public CommandExpiryScheduler(CommandService commandService) {
        this.commandService = commandService;
    }

    @Scheduled(fixedDelay = 30_000)
    public void sweepExpiredCommands() {
        try {
            int expired = commandService.expireOverdueCommands();
            if (expired > 0) {
                log.info("Expired {} overdue remote power command(s)", expired);
            }
        } catch (Exception ex) {
            log.warn("Command expiry sweep encountered an error: {}", ex.getMessage());
        }
    }
}
