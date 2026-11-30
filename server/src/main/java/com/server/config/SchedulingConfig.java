package com.server.config;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/**
 * Background jobs ({@code @Scheduled}). Owners' new firms not paid for in time lapse and free their
 * web addresses ({@code NewFirmPaymentService#lapseOverdue}); AutoPay cancels Cashfree hasn't confirmed
 * are asked again ({@code AutoPayMandates#retryStops}); unpaid Cashfree orders are checked
 * ({@code OpenOrderSweep#sweep}). Each server runs them; each job locks each row
 * and checks it again, so two servers never lapse one twice (asking Cashfree twice is harmless). The jobs get their own
 * thread, whatever other schedulers the app has (WebSocket's, say), and it stops with the app.
 * {@code app.scheduling.enabled=false} turns the jobs off: the tests do, and run each job themselves.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig implements SchedulingConfigurer, DisposableBean {

    private final ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("munim-jobs-");
        scheduler.setDaemon(true);
        scheduler.initialize();
        registrar.setTaskScheduler(scheduler);
    }

    @Override
    public void destroy() {
        scheduler.shutdown();
    }
}
