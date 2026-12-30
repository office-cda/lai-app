package io.github.officecda.lai;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;

/** Selects the listening microphone: "auto", "phone" or "bluetooth". */
final class AudioRoute implements AutoCloseable {
    static final String AUTO = "auto";
    static final String PHONE = "phone";
    static final String BLUETOOTH = "bluetooth";

    private final AudioManager audio;
    private boolean communication;
    AudioDeviceInfo input;
    boolean headset;

    private AudioRoute(AudioManager audio) {
        this.audio = audio;
    }

    /**
     * @param duplex true when the microphone stays open during playback, so that echo
     *               cancellation is needed if the reply comes out of the phone speaker.
     */
    static AudioRoute open(Context context, String choice, boolean duplex) throws InterruptedException {
        AudioRoute route = new AudioRoute(context.getSystemService(AudioManager.class));
        if (!PHONE.equals(choice) && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED) {
            route.useHeadset();
        }
        if (route.headset) {
            // Bluetooth voice links need a moment before they carry audio.
            try {
                Thread.sleep(1200);
            } catch (InterruptedException e) {
                route.close();
                throw e;
            }
            return route;
        }
        if (BLUETOOTH.equals(choice)) {
            route.close();
            throw new IllegalStateException("No Bluetooth headset microphone available");
        }
        for (AudioDeviceInfo device : route.audio.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (device.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) route.input = device;
        }
        if (duplex && !route.hasHeadphones()) route.useSpeaker();
        return route;
    }

    /** True when playback must use the voice-communication stream of this route. */
    boolean communication() {
        return communication;
    }

    private void useHeadset() {
        for (AudioDeviceInfo device : audio.getAvailableCommunicationDevices()) {
            if (device.getType() != AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    && device.getType() != AudioDeviceInfo.TYPE_BLE_HEADSET) continue;
            audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
            communication = true;
            headset = audio.setCommunicationDevice(device);
            if (!headset) {
                close();
                return;
            }
            for (AudioDeviceInfo candidate : audio.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                if (candidate.getType() == device.getType()) input = candidate;
            }
            return;
        }
    }

    private void useSpeaker() {
        for (AudioDeviceInfo device : audio.getAvailableCommunicationDevices()) {
            if (device.getType() != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) continue;
            audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
            communication = true;
            audio.setCommunicationDevice(device);
            return;
        }
    }

    private boolean hasHeadphones() {
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int type = device.getType();
            if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                    || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || type == AudioDeviceInfo.TYPE_USB_HEADSET) {
                return true;
            }
        }
        return false;
    }

    @Override public void close() {
        if (!communication) return;
        audio.clearCommunicationDevice();
        audio.setMode(AudioManager.MODE_NORMAL);
        communication = false;
    }
}
