package lexicon.service;

import jakarta.annotation.PreDestroy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Pushes light changes to every open Lights page. */
@Service
public class LightUpdateBroadcaster {

    private static final long TIMEOUT_MILLIS = 1_800_000L;

    private final List<SseEmitter> emitters = new CopyOnWriteArrayList<>();
    private final ExecutorService sender = Executors.newSingleThreadExecutor();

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

    public void broadcast(Object update) {
        sender.execute(() -> emitters.forEach(emitter -> send(emitter, "lights", update)));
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
