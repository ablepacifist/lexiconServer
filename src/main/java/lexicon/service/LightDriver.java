package lexicon.service;

import com.fasterxml.jackson.databind.JsonNode;
import lexicon.object.LightCommand;
import lexicon.object.LightReport;

import java.util.List;

/**
 * Translates between Lexicon's lights and one brand's MQTT messages. Drivers never touch the network
 * themselves, so adding a brand is one class and needs no bulb to test.
 */
public interface LightDriver {

    record OutgoingMessage(String topic, Object payload) {
    }

    String type();

    List<String> subscriptions();

    /** What a message says about this driver's lights; empty when it says nothing. */
    List<LightReport> read(String topic, JsonNode payload);

    OutgoingMessage command(String address, LightCommand command);

    /** Like {@link #command}, for one of the many small steps of a moving show, where a late one is worthless. */
    default OutgoingMessage frame(String address, LightCommand command) {
        return command(address, command);
    }

    /** The address of the light that this message shows someone else (Lexi's voice control) is commanding, or null. */
    default String commandedElsewhere(String topic) {
        return null;
    }

    /** Messages that make a newly seen light report its state; empty when it reports by itself. */
    default List<OutgoingMessage> requestState(String address) {
        return List.of();
    }

    /** Messages that let a new light join; empty when lights are not added through Lexicon. */
    default List<OutgoingMessage> allowPairing(int seconds) {
        return List.of();
    }

    /** Messages that disconnect a light the owner has removed. */
    default List<OutgoingMessage> remove(String address) {
        return List.of();
    }
}
