package lexicon.object;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LightColorTest {

    private static LightColor strong(int hue) {
        return new LightColor(hue, 100, 100);
    }

    @Test
    void fadesTheShortWayAroundTheHues() {
        assertEquals(strong(0), strong(350).towards(strong(10), 0.5));
        assertEquals(strong(350), strong(10).towards(strong(330), 0.5));
        assertEquals(new LightColor(30, 50, 60), new LightColor(0, 100, 100).towards(new LightColor(60, 0, 20), 0.5));
        assertEquals(strong(120), strong(120).towards(strong(200), 0));
        assertEquals(strong(200), strong(120).towards(strong(200), 1));
    }

    @Test
    void aWhiteBulbShowsYellowBrighterThanBlue() {
        assertEquals(100, new LightColor(200, 0, 100).perceivedBrightness());
        assertEquals(40, new LightColor(0, 0, 40).perceivedBrightness());
        assertEquals(97, strong(60).perceivedBrightness());
        assertEquals(49, strong(0).perceivedBrightness());
        assertEquals(30, strong(240).perceivedBrightness());
    }

    @Test
    void neverDimsToNothingAndRefusesImpossibleColors() {
        assertEquals(1, strong(0).dimmedTo(0).brightness());
        assertThrows(IllegalArgumentException.class, () -> new LightColor(361, 0, 50));
        assertThrows(IllegalArgumentException.class, () -> new LightColor(0, 0, 0));
    }
}
