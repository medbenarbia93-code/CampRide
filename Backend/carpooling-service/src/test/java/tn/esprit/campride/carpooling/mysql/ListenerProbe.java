package tn.esprit.campride.carpooling.mysql;

import tn.esprit.campride.carpooling.messaging.ReservationEventListener;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.support.ListenerExecutionFailedException;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.boot.autoconfigure.amqp.RabbitRetryTemplateCustomizer;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.core.PriorityOrdered;
import org.springframework.retry.RetryCallback;
import org.springframework.retry.RetryContext;
import org.springframework.retry.RetryListener;

/**
 * Observes the REAL listener: a pass-through proxy around ReservationEventListener that records every invocation the
 * container makes (so each retry attempt is counted on its own, independently of any dead-letter header) and lets a
 * test run code right after an attempt, on the consumer thread: after the service transaction committed or rolled
 * back, before the container acknowledges, retries or rejects. It never calls, skips or alters the listener.
 * Added to an application with --spring.main.sources; not a @Component, so no other test picks it up.
 *
 * <p>Whatever the container does with a message before calling the listener is inside the retried unit, so a second,
 * lower-level observer (a
 * RetryListener on the listener's own retry template, registered through Spring Boot's customizer; the retry policy
 * is untouched) records every failed processing attempt, including those the listener method never sees.
 */
class ListenerProbe {

    /** One invocation of the production listener; failure is null when it returned normally. */
    record Attempt(String messageId, String body, boolean redelivered, String consumerTag, long startedNanos,
                   Throwable failure) {
    }

    /** One failed processing attempt as the container's retry template saw it. */
    record Failure(String messageId, Throwable error) {
    }

    private static final List<Attempt> ATTEMPTS = new ArrayList<>();
    private static final List<Failure> FAILURES = new ArrayList<>();
    static volatile Consumer<Attempt> afterAttempt = a -> { };

    static synchronized void reset() {
        ATTEMPTS.clear();
        FAILURES.clear();
        afterAttempt = a -> { };
    }

    static synchronized List<Failure> failures(String messageId) {
        return FAILURES.stream().filter(f -> messageId.equals(f.messageId())).toList();
    }

    private static synchronized void add(Failure failure) {
        FAILURES.add(failure);
    }

    static synchronized List<Attempt> attempts() {
        return new ArrayList<>(ATTEMPTS);
    }

    static List<Attempt> attempts(String messageId) {
        return attempts().stream().filter(a -> messageId.equals(a.messageId())).toList();
    }

    private static synchronized void add(Attempt attempt) {
        ATTEMPTS.add(attempt);
    }

    static final class Wrapper implements BeanPostProcessor, PriorityOrdered {
        @Override
        public int getOrder() {
            return PriorityOrdered.HIGHEST_PRECEDENCE; // before @RabbitListener registration picks up the bean
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if (!(bean instanceof ReservationEventListener)) {
                return bean;
            }
            ProxyFactory proxy = new ProxyFactory(bean);
            proxy.setProxyTargetClass(true);
            proxy.addAdvice((MethodInterceptor) invocation -> {
                if (!invocation.getMethod().getName().equals("onMessage")) {
                    return invocation.proceed();
                }
                Message m = (Message) invocation.getArguments()[0];
                long started = System.nanoTime();
                Throwable failure = null;
                try {
                    return invocation.proceed();
                } catch (Throwable t) {
                    failure = t;
                    throw t;
                } finally {
                    Attempt attempt = new Attempt(m.getMessageProperties().getMessageId(),
                            new String(m.getBody(), StandardCharsets.UTF_8),
                            Boolean.TRUE.equals(m.getMessageProperties().getRedelivered()),
                            m.getMessageProperties().getConsumerTag(), started, failure);
                    afterAttempt.accept(attempt);
                    add(attempt);
                }
            });
            return proxy.getProxy();
        }
    }

    @Bean
    static Wrapper reservationListenerProbe() {
        return new Wrapper();
    }

    @Bean
    RabbitRetryTemplateCustomizer failedAttemptProbe() {
        return (target, retryTemplate) -> {
            if (target == RabbitRetryTemplateCustomizer.Target.LISTENER) {
                retryTemplate.registerListener(new RetryListener() {
                    @Override
                    public <T, E extends Throwable> void onError(RetryContext context, RetryCallback<T, E> callback,
                                                                 Throwable error) {
                        String id = error instanceof ListenerExecutionFailedException failed
                                ? failed.getFailedMessage().getMessageProperties().getMessageId() : null;
                        add(new Failure(id, error));
                    }
                });
            }
        };
    }
}
