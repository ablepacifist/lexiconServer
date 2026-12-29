package lexicon.data;

import lexicon.object.LightDevice;

import java.util.List;

public interface ILightingDatabase {

    List<LightDevice> getDevices();

    /** Stores a light seen for the first time; the given id is ignored and the stored one returned. */
    LightDevice insertDevice(LightDevice device);

    void updateDevice(LightDevice device);

    void deleteDevice(int deviceId);
}
