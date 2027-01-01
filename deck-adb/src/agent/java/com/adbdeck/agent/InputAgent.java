package com.adbdeck.agent;

import android.os.SystemClock;
import android.util.Base64;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Tiny resident input-injection agent pushed once to /data/local/tmp/adbdeck-input-v1.dex
 * and run via `CLASSPATH=... app_process / com.adbdeck.agent.InputAgent`.
 *
 * Avoids spawning a fresh `app_process` VM on every `input keyevent` (~300–700ms on TVs/STBs),
 * delivering < 10ms key injection with native DOWN / REPEAT / UP / LONG_PRESS / TEXT.
 *
 * Rebuild:
 *   javac --release 8 -cp "$ANDROID_JAR" -d /tmp/agent-classes deck-adb/src/agent/java/com/adbdeck/agent/InputAgent.java
 *   "$D8" --min-api 24 --output /tmp/agent-dex /tmp/agent-classes/com/adbdeck/agent/InputAgent.class
 *   cp /tmp/agent-dex/classes.dex deck-adb/src/main/resources/adbdeck/input-agent.bin
 */
public final class InputAgent {
    private static final int INJECT_INPUT_EVENT_MODE_ASYNC = 0;

    private final Object inputManager;
    private final Method injectMethod;
    private final KeyCharacterMap keyCharMap;
    private final Map<Integer, Long> downTimes = new HashMap<>();
    private final Map<Integer, Integer> repeatCounts = new HashMap<>();

    private InputAgent() throws Exception {
        Class<?> imClass;
        try {
            imClass = Class.forName("android.hardware.input.InputManagerGlobal");
        } catch (ClassNotFoundException e) {
            imClass = Class.forName("android.hardware.input.InputManager");
        }
        Method getInstance = imClass.getMethod("getInstance");
        this.inputManager = getInstance.invoke(null);
        this.injectMethod = imClass.getMethod("injectInputEvent", InputEvent.class, int.class);
        this.keyCharMap = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
    }

    private void inject(InputEvent event) throws Exception {
        injectMethod.invoke(inputManager, event, INJECT_INPUT_EVENT_MODE_ASYNC);
    }

    private void sendTap(int keyCode) throws Exception {
        long now = SystemClock.uptimeMillis();
        inject(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD));
        inject(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD));
    }

    private void sendDown(int keyCode) throws Exception {
        long now = SystemClock.uptimeMillis();
        downTimes.put(keyCode, now);
        repeatCounts.put(keyCode, 0);
        inject(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD));
    }

    private void sendRepeat(int keyCode) throws Exception {
        long now = SystemClock.uptimeMillis();
        Long downTime = downTimes.get(keyCode);
        if (downTime == null) {
            sendDown(keyCode);
            return;
        }
        int nextRepeat = (repeatCounts.get(keyCode) == null ? 0 : repeatCounts.get(keyCode)) + 1;
        repeatCounts.put(keyCode, nextRepeat);
        int flags = nextRepeat == 1 ? KeyEvent.FLAG_LONG_PRESS : 0;
        inject(new KeyEvent(downTime, now, KeyEvent.ACTION_DOWN, keyCode, nextRepeat, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, InputDevice.SOURCE_KEYBOARD));
    }

    private void sendUp(int keyCode) throws Exception {
        long now = SystemClock.uptimeMillis();
        Long downTime = downTimes.remove(keyCode);
        repeatCounts.remove(keyCode);
        inject(new KeyEvent(downTime != null ? downTime : now, now, KeyEvent.ACTION_UP, keyCode, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD));
    }

    private void sendLongPress(int keyCode) throws Exception {
        long now = SystemClock.uptimeMillis();
        inject(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD));
        inject(new KeyEvent(now, now + 50L, KeyEvent.ACTION_DOWN, keyCode, 1, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_LONG_PRESS, InputDevice.SOURCE_KEYBOARD));
        inject(new KeyEvent(now, now + 60L, KeyEvent.ACTION_UP, keyCode, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD));
    }

    private void sendText(String b64) throws Exception {
        String text = new String(Base64.decode(b64, Base64.NO_WRAP), StandardCharsets.UTF_8);
        KeyEvent[] events = keyCharMap.getEvents(text.toCharArray());
        if (events == null) return;
        for (KeyEvent event : events) {
            inject(event);
        }
    }

    public static void main(String[] args) {
        BufferedWriter out = new BufferedWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8));
        try {
            InputAgent agent = new InputAgent();
            out.write("READY\n");
            out.flush();

            BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isEmpty()) continue;
                char cmd = line.charAt(0);
                try {
                    switch (cmd) {
                        case 'T':
                            agent.sendTap(Integer.parseInt(line.substring(2).trim()));
                            break;
                        case 'D':
                            agent.sendDown(Integer.parseInt(line.substring(2).trim()));
                            break;
                        case 'R':
                            agent.sendRepeat(Integer.parseInt(line.substring(2).trim()));
                            break;
                        case 'U':
                            agent.sendUp(Integer.parseInt(line.substring(2).trim()));
                            break;
                        case 'L':
                            agent.sendLongPress(Integer.parseInt(line.substring(2).trim()));
                            break;
                        case 'X':
                            agent.sendText(line.substring(2).trim());
                            break;
                        case 'P':
                            out.write("OK\n");
                            out.flush();
                            break;
                        case 'Q':
                            return;
                        default:
                            break;
                    }
                } catch (Throwable t) {
                    out.write("ERR:" + t.getClass().getSimpleName() + "\n");
                    out.flush();
                }
            }
        } catch (Throwable t) {
            try {
                out.write("FATAL:" + t.getClass().getSimpleName() + ":" + t.getMessage() + "\n");
                out.flush();
            } catch (Throwable ignored) {
            }
        }
    }
}
