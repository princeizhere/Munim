package com.server.config;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Startup checks: refuses to start on a database whose quantities aren't decimal, and logs data
 * problems ({@code SetupChecks}). First of the startup runners: the others run after it, outside its
 * transaction. Nothing is seeded: people sign up themselves (AuthController#signUp).
 */
@Component
@Order(1)
@RequiredArgsConstructor
public class DataInitializer implements CommandLineRunner {

    private final com.server.service.SetupChecks setupChecks;

    @Override
    @Transactional
    public void run(String... args) {
        setupChecks.requireDecimalQuantities();
        setupChecks.logWarnings();
    }
}
