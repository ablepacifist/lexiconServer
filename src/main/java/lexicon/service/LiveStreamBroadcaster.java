package lexicon.service;

import lexicon.data.ILiveStreamDatabase;
import lexicon.object.LiveStreamQueue;
import lexicon.object.LiveStreamState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Service
public class LiveStreamBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(LiveStreamBroadcaster.class);

    @Autowired
    private ILiveStreamDatabase liveStreamDb;

    private final ConcurrentHashMap<String, CopyOnWriteArrayList<SseEmitter>> channelEmitters = new ConcurrentHashMap<>();
    private final ExecutorService broadcastExecutor = Executors.newFixedThreadPool(4);

    @jakarta.annotation.PostConstruct
    public void initialize() {
        channelEmitters.put("music", new CopyOnWriteArrayList<>());
        channelEmitters.put("video", new CopyOnWriteArrayList<>());
    }

    public void registerEmitter(String channel, SseEmitter emitter) {
        channelEmitters.computeIfAbsent(channel, k -> new CopyOnWriteArrayList<>()).add(emitter);
    }

    public void unregisterEmitter(String channel, SseEmitter emitter) {
        CopyOnWriteArrayList<SseEmitter> emitters = channelEmitters.get(channel);
        if (emitters != null) {
            emitters.remove(emitter);
        }
    }

    public void sendHeartbeatToAll() {
        for (Map.Entry<String, CopyOnWriteArrayList<SseEmitter>> entry : channelEmitters.entrySet()) {
            CopyOnWriteArrayList<SseEmitter> emitters = entry.getValue();
            if (emitters == null || emitters.isEmpty()) continue;

            List<SseEmitter> deadEmitters = new ArrayList<>();
            for (SseEmitter emitter : emitters) {
                try {
                    emitter.send(SseEmitter.event()
                            .name("heartbeat")
                            .data("ping"));
                } catch (Exception e) {
                    deadEmitters.add(emitter);
                }
            }
            if (!deadEmitters.isEmpty()) {
                emitters.removeAll(deadEmitters);
            }
        }
    }

    public void broadcastStateChange(String channel) {
        broadcastExecutor.submit(() -> {
            try {
                LiveStreamState state = liveStreamDb.getStreamState(channel);

                Map<String, Object> stateData = new HashMap<>();
                stateData.put("id", state.getId());
                stateData.put("channel", channel);
                stateData.put("currentMediaId", state.getCurrentMediaId());
                stateData.put("currentMedia", state.getCurrentMedia());
                stateData.put("currentStartTime", state.getCurrentStartTime());
                stateData.put("currentPositionMs", state.getCurrentPositionMs());
                stateData.put("totalSkipVotes", state.getTotalSkipVotes());
                stateData.put("requiredSkipVotes", state.getRequiredSkipVotes());
                stateData.put("calculatedPositionMs", state.calculateCurrentPosition());
                stateData.put("timestamp", System.currentTimeMillis());

                sendUpdateToClients(channel, "state-update", stateData);
            } catch (Exception e) {
                log.error("Error broadcasting state change for {}: {}", channel, e.getMessage());
            }
        });
    }

    public void broadcastQueueChange(String channel) {
        broadcastExecutor.submit(() -> {
            try {
                List<LiveStreamQueue> fullQueue = liveStreamDb.getQueueItemsLightweight(channel);

                List<LiveStreamQueue> minimalQueue = new ArrayList<>();
                if (fullQueue != null && !fullQueue.isEmpty()) {
                    int playingIndex = -1;
                    for (int i = 0; i < fullQueue.size(); i++) {
                        if (fullQueue.get(i).getStatus() == LiveStreamQueue.QueueStatus.PLAYING) {
                            playingIndex = i;
                            break;
                        }
                    }

                    int startIdx = Math.max(0, playingIndex == -1 ? 0 : playingIndex);
                    int endIdx = Math.min(fullQueue.size(), startIdx + 11);
                    minimalQueue = fullQueue.subList(startIdx, endIdx);
                }

                sendUpdateToClients(channel, "queue-update", minimalQueue);
            } catch (Exception e) {
                log.error("Error broadcasting queue change for {}: {}", channel, e.getMessage());
            }
        });
    }

    private void sendUpdateToClients(String channel, String eventType, Object data) {
        CopyOnWriteArrayList<SseEmitter> emitters = channelEmitters.get(channel);
        if (emitters == null || emitters.isEmpty()) return;

        List<SseEmitter> deadEmitters = new ArrayList<>();

        Map<String, Object> eventData = new HashMap<>();
        eventData.put("type", eventType);
        eventData.put("data", data);

        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event()
                        .name(eventType)
                        .data(eventData));
            } catch (Exception e) {
                deadEmitters.add(emitter);
            }
        }

        if (!deadEmitters.isEmpty()) {
            emitters.removeAll(deadEmitters);
        }
    }
}
