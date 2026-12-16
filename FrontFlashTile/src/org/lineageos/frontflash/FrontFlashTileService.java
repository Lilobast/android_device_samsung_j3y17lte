package org.lineageos.frontflash;

import android.os.SystemProperties;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.util.Log;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;

/** Quick Settings tile that toggles the front LED through its sysfs torch node. */
public class FrontFlashTileService extends TileService {
    private static final String TAG = "FrontFlashTile";

    private static String node() {
        return SystemProperties.get("ro.vendor.camera.front_flash_node",
                "/sys/class/camera/flash/front_torch_flash");
    }

    private static boolean isOn() {
        try {
            return new String(Files.readAllBytes(Paths.get(node()))).trim().equals("1");
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean setOn(boolean on) {
        try (FileOutputStream out = new FileOutputStream(node())) {
            out.write((on ? "1" : "0").getBytes());
            return true;
        } catch (IOException e) {
            Log.e(TAG, "cannot write " + node(), e);
            return false;
        }
    }

    private void update() {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setState(isOn() ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.updateTile();
    }

    @Override
    public void onStartListening() {
        update();
    }

    @Override
    public void onClick() {
        setOn(!isOn());
        update();
    }
}
