package lexicon.service;

import jakarta.annotation.PreDestroy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Pushes light changes to every open Lights page. */
@Service
public class LightUpdateBroadcaster {

    private static final long TIMEOUT_MILLIS = 1_800_000L;
    /** While the lights move by themselves they change many times a second; pages only need the newest state. */
    private static final long MILLIS_BETWEEN_UPDATES = 250;

    private final List<SseEmitter> emitters = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService sender = Executors.newSingleThreadScheduledExecutor();
    private final AtomicReference<Supplier<?>> waitingUpdate = new AtomicReference<>();

    public SseEmitter open(Object firstUpdate) {
        SseEmitter emitter = new SseEmitter(TIMEOUT_MILLIS);
        emitter.onCompletion(() -> emitters.remove(emitter));
        emitter.onTimeout(emitter::complete);
        emitter.onError(error -> emitters.remove(emitter));
        sender.execute(() -> {
            emitters.add(emitter);
            send(emitter, "lights", firstUpdate);
        });
        return emitter;
    }

    /** @param update makes the update when it is about to be sent, on another thread */
    public void broadcast(Supplier<?> update) {
        if (waitingUpdate.getAndSet(update) == null) {
            sender.schedule(() -> {
                Object newest = waitingUpdate.getAndSet(null).get();
                emitters.forEach(emitter -> send(emitter, "lights", newest));
            }, MILLIS_BETWEEN_UPDATES, TimeUnit.MILLISECONDS);
        }
    }

    @Scheduled(fixedDelay = 25_000)
    public void heartbeat() {
        sender.execute(() -> emitters.forEach(emitter -> send(emitter, "heartbeat", "ping")));
    }

    @PreDestroy
    public void stop() {
        sender.shutdownNow();
    }

    private void send(SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data));
        } catch (Exception e) {
            emitters.remove(emitter);
        }
    }
}
