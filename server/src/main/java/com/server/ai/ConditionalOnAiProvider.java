package com.server.ai;

import org.springframework.context.annotation.Conditional;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The bean exists only when its job's provider ({@link AiJob#provider}: the job's own setting, else
 * {@code app.ai.provider}) is this one, so each AI feature has exactly one implementation to inject.
 * An unknown provider stops startup with a clear message.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Conditional(AiProviderCondition.class)
public @interface ConditionalOnAiProvider {
    AiProvider value();

    /** The job the bean does: its provider decides (voice, or documents). */
    AiJob job();
}
