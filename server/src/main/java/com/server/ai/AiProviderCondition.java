package com.server.ai;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

import java.util.Map;

/** Matches when the bean's job's provider ({@link AiJob#provider}) is that of {@link ConditionalOnAiProvider}; throws on an unknown one. */
class AiProviderCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        Map<String, Object> attributes = metadata.getAnnotationAttributes(ConditionalOnAiProvider.class.getName());
        Object job = attributes != null ? attributes.get("job") : null;
        AiProvider chosen = job instanceof AiJob j ? j.provider(context.getEnvironment())
                : AiProvider.from(context.getEnvironment().getProperty(AiProvider.PROPERTY));
        Object wanted = attributes != null ? attributes.get("value") : null;
        String name = wanted instanceof Enum<?> e ? e.name() : String.valueOf(wanted);
        return chosen.name().equals(name);
    }
}
