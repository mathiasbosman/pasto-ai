package be.pasto;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.fasterxml.jackson.databind.node.ObjectNode;

import static be.pasto.PipelineFailure.Reason.*;

class PipelineConversation {
    private static final int HISTORY_MESSAGES = 16;
    private final ArrayDeque<ObjectNode> history = new ArrayDeque<>();
    private boolean running;
    private boolean closed;
    private FutureTask<?> current;

    synchronized boolean begin() {
        if (closed || running) return false;
        running = true;
        return true;
    }

    synchronized boolean running() { return running; }

    synchronized void finish() { running = false; }

    synchronized List<ObjectNode> history() { return List.copyOf(history); }

    synchronized void remember(ObjectNode user, ObjectNode assistant) {
        if (closed) return;
        history.addLast(user);
        history.addLast(assistant);
        if (history.size() > HISTORY_MESSAGES) {
            history.removeFirst();
            history.removeFirst();
        }
    }

    synchronized void close() {
        closed = true;
        history.clear();
        if (current != null) current.cancel(true);
    }

    <T> T run(Duration timeout, Callable<T> operation) {
        var task = new FutureTask<>(operation);
        synchronized (this) {
            if (closed) throw new PipelineFailure(CANCELLED);
            current = task;
            // Interrupting a virtual thread also interrupts its blocking socket operations.
            Thread.startVirtualThread(task);
        }
        try {
            return task.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException failure) {
            task.cancel(true);
            throw new PipelineFailure(TIMEOUT);
        } catch (InterruptedException failure) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            throw new PipelineFailure(CANCELLED);
        } catch (CancellationException failure) {
            throw new PipelineFailure(CANCELLED);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof PipelineFailure providerFailure) throw providerFailure;
            throw new PipelineFailure(INVALID_RESPONSE);
        } finally {
            synchronized (this) {
                current = null;
            }
        }
    }
}
