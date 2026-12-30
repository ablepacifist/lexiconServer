package lexicon.data;

import lexicon.object.LightDevice;
import lexicon.object.LightScene;

import java.util.List;

public interface ILightingDatabase {

    List<LightDevice> getDevices();

    /** Stores a light seen for the first time; the given id is ignored and the stored one returned. */
    LightDevice insertDevice(LightDevice device);

    void updateDevice(LightDevice device);

    void deleteDevice(int deviceId);

    List<LightScene> getScenes();

    /** Saves the scene and returns it with its new id. */
    LightScene insertScene(LightScene scene);

    void updateScene(LightScene scene);

    void deleteScene(int sceneId);
}
