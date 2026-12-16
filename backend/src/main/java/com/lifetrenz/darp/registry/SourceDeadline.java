package com.lifetrenz.darp.registry;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/** An overall deadline for a read made of several queries. When it passes, the running statement is cancelled. */
@Component
public class SourceDeadline implements DisposableBean {

    public static class Exceeded extends RuntimeException {
        Exceeded() {
            super("the source read passed its deadline");
        }
    }

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public <T> T call(ReadLimit limit, int deadlineSeconds, Supplier<T> read) {
        Future<T> future = executor.submit(read::get);
        try {
            return future.get(deadlineSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            limit.cancel();
            future.cancel(true);
            throw new Exceeded();
        } catch (InterruptedException e) {
            limit.cancel();
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("source read interrupted");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw new IllegalStateException(e.getCause());
        }
    }

    @Override
    public void destroy() {
        executor.shutdownNow();
    }
}
