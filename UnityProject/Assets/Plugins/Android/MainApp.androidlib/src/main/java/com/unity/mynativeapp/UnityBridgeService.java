package com.unity.mynativeapp;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.util.Log;

import com.unity3d.player.UnityPlayer;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * IPC bridge between host-process callers (e.g. MainActivity) and the Unity engine.
 *
 * Runs in the :Unity process — declared in AndroidManifest.xml — so it can call
 * UnityPlayer.UnitySendMessage directly. Host process binds via Messenger.
 *
 * Protocol:
 *   1. Host binds, sends CMD_REGISTER with replyTo set. This captures the reply channel
 *      and, if Unity is already up, immediately echoes EVT_UNITY_READY.
 *   2. UnityBridge.cs (in the engine) calls onUnityReady() once Start() runs. The
 *      service flips mUnityReady=true, sends EVT_UNITY_READY to the host, and flushes
 *      any commands that arrived before ready.
 *   3. Host sends CMD_* commands. Service forwards them via UnitySendMessage to the
 *      "UnityBridge" GameObject.
 *   4. C# bridge acks scene loads / API results via onSceneReady() / onApiResult(),
 *      which the service relays as EVT_* messages back to the host.
 */
public class UnityBridgeService extends Service {

    private static final String TAG = "UnityBridgeService";

    // Host -> service
    public static final int CMD_REGISTER     = 0;
    public static final int CMD_SHOW_SCENE   = 1;
    public static final int CMD_CHANGE_COLOR = 2;
    public static final int CMD_VEHICLE_DATA = 3;

    // Service -> host
    public static final int EVT_UNITY_READY  = 100;
    public static final int EVT_SCENE_READY  = 101;
    public static final int EVT_API_RESULT   = 102;
    public static final int EVT_UNITY_GONE   = 103;

    // Bundle keys
    public static final String KEY_SCENE   = "scene";
    public static final String KEY_COLOR   = "color";
    public static final String KEY_PAYLOAD = "payload";
    public static final String KEY_RESULT  = "result";

    // Target GameObject name used by UnitySendMessage. Must match the name created
    // by UnityBridge.cs's RuntimeInitializeOnLoadMethod bootstrap.
    private static final String UNITY_BRIDGE_GO = "UnityBridge";

    private static volatile UnityBridgeService sInstance;

    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final Deque<Message> mPending = new ArrayDeque<>();
    private Messenger mClient;
    private boolean mUnityReady = false;

    private final Messenger mIncoming = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message msg) {
            if (msg.replyTo != null) mClient = msg.replyTo;

            if (msg.what == CMD_REGISTER) {
                if (mUnityReady) {
                    sendEvent(EVT_UNITY_READY, null);
                } else {
                    // Service may have been recreated while the :Unity process kept running
                    // (e.g. host MainActivity was backgrounded, unbound, then re-bound). The
                    // C# UnityBridge GameObject is DontDestroyOnLoad so it survives; ask it
                    // to re-emit readiness. If the engine isn't up yet, this UnitySendMessage
                    // is a no-op and the normal Start() path will fire onUnityReady later.
                    UnityPlayer.UnitySendMessage(UNITY_BRIDGE_GO, "Ping", "");
                }
                return;
            }

            if (!mUnityReady) {
                Log.d(TAG, "Queueing command " + msg.what + " until Unity is ready");
                Message copy = Message.obtain();
                copy.copyFrom(msg);
                mPending.offer(copy);
                return;
            }

            dispatch(msg);
        }
    });

    private void dispatch(Message msg) {
        Bundle data = msg.getData();
        switch (msg.what) {
            case CMD_SHOW_SCENE:
                UnityPlayer.UnitySendMessage(UNITY_BRIDGE_GO, "ShowScene",
                        data.getString(KEY_SCENE, ""));
                break;
            case CMD_CHANGE_COLOR:
                UnityPlayer.UnitySendMessage(UNITY_BRIDGE_GO, "ChangeColor",
                        data.getString(KEY_COLOR, ""));
                break;
            case CMD_VEHICLE_DATA:
                UnityPlayer.UnitySendMessage(UNITY_BRIDGE_GO, "OnVehicleData",
                        data.getString(KEY_PAYLOAD, ""));
                break;
            default:
                Log.w(TAG, "Unknown command " + msg.what);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        Log.i(TAG, "Bridge service created in :Unity process");
    }

    @Override
    public IBinder onBind(Intent intent) {
        Log.i(TAG, "Host bound; unityReady=" + mUnityReady);
        return mIncoming.getBinder();
    }

    @Override
    public void onDestroy() {
        Log.i(TAG, "Bridge service destroyed");
        sendEvent(EVT_UNITY_GONE, null);
        sInstance = null;
        super.onDestroy();
    }

    // ===== Invoked from C# (UnityBridge.cs) via AndroidJavaClass.CallStatic. =====
    // These run on the Unity thread; bounce to the main thread before touching state.

    public static void onUnityReady() {
        final UnityBridgeService self = sInstance;
        if (self == null) return;
        self.mMain.post(() -> {
            Log.i(TAG, "Unity engine signalled ready");
            self.mUnityReady = true;
            self.sendEvent(EVT_UNITY_READY, null);
            while (!self.mPending.isEmpty()) {
                self.dispatch(self.mPending.poll());
            }
        });
    }

    public static void onSceneReady(String scene) {
        final UnityBridgeService self = sInstance;
        if (self == null) return;
        final Bundle b = new Bundle();
        b.putString(KEY_SCENE, scene);
        self.mMain.post(() -> {
            Log.i(TAG, "Scene rendered: " + scene);
            self.sendEvent(EVT_SCENE_READY, b);
        });
    }

    public static void onApiResult(String json) {
        final UnityBridgeService self = sInstance;
        if (self == null) return;
        final Bundle b = new Bundle();
        b.putString(KEY_RESULT, json);
        self.mMain.post(() -> self.sendEvent(EVT_API_RESULT, b));
    }

    private void sendEvent(int what, Bundle data) {
        Messenger client = mClient;
        if (client == null) {
            Log.d(TAG, "No client; dropping event " + what);
            return;
        }
        Message m = Message.obtain(null, what);
        if (data != null) m.setData(data);
        try {
            client.send(m);
        } catch (RemoteException e) {
            Log.w(TAG, "Client dead; clearing reference", e);
            mClient = null;
        }
    }
}
