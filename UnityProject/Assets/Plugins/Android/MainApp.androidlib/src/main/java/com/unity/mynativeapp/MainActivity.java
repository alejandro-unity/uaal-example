package com.unity.mynativeapp;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends AppCompatActivity {
    private enum ActivityType {
        PLAYER_ACTIVITY, PLAYER_GAME_ACTIVITY, BOTH
    }

    boolean isUnityLoaded = false;
    private ActivityType mActivityType = ActivityType.BOTH;
    private boolean isGameActivity = false;

    private Button mShowUnityButton;
    private Button mShowUnityGameButton;

    // ===== IPC bridge state =====
    private Messenger mToBridge;
    private boolean mBridgeBound = false;
    private boolean mUnityReady = false;
    private TextView mBridgeStatus;

    private final Messenger mFromBridge = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message msg) {
            switch (msg.what) {
                case UnityBridgeService.EVT_UNITY_READY:
                    mUnityReady = true;
                    updateBridgeStatus("Bridge: Unity ready");
                    break;
                case UnityBridgeService.EVT_SCENE_READY: {
                    String scene = msg.getData().getString(UnityBridgeService.KEY_SCENE);
                    updateBridgeStatus("Bridge: scene '" + scene + "' rendered");
                    // Host is now safe to invoke vehicle-data APIs — gate any auto-stream here.
                    break;
                }
                case UnityBridgeService.EVT_API_RESULT: {
                    String result = msg.getData().getString(UnityBridgeService.KEY_RESULT);
                    updateBridgeStatus("Bridge: API result " + result);
                    break;
                }
                case UnityBridgeService.EVT_UNITY_GONE:
                    mUnityReady = false;
                    updateBridgeStatus("Bridge: Unity process gone");
                    break;
            }
        }
    });

    private final ServiceConnection mConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            mToBridge = new Messenger(service);
            mBridgeBound = true;
            updateBridgeStatus("Bridge: bound, waiting for Unity");
            // Register replyTo so the service can push events back. If Unity is already
            // up (e.g. user re-entered MainActivity), the service responds with EVT_UNITY_READY.
            Message m = Message.obtain(null, UnityBridgeService.CMD_REGISTER);
            m.replyTo = mFromBridge;
            try { mToBridge.send(m); } catch (RemoteException ignored) { }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            mToBridge = null;
            mBridgeBound = false;
            mUnityReady = false;
            updateBridgeStatus("Bridge: disconnected");
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        isUnityLoaded = false;
        setContentView(R.layout.activity_main);
        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        adjustButtons();

        mBridgeStatus = findViewById(R.id.bridge_status);
        handleIntent(getIntent());
    }

    @Override
    protected void onStart() {
        super.onStart();
        bindService(new Intent(this, UnityBridgeService.class), mConn, Context.BIND_AUTO_CREATE);
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (mBridgeBound) {
            unbindService(mConn);
            mBridgeBound = false;
            mToBridge = null;
            mUnityReady = false;
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
        setIntent(intent);
    }

    void handleIntent(Intent intent) {
        if (intent == null || intent.getExtras() == null)
            return;

        if (intent.getExtras().containsKey("setColor")) {
            View v = findViewById(R.id.finish_button);
            switch (intent.getExtras().getString("setColor")) {
                case "yellow":
                    v.setBackgroundColor(Color.YELLOW);
                    break;
                case "red":
                    v.setBackgroundColor(Color.RED);
                    break;
                case "blue":
                    v.setBackgroundColor(Color.BLUE);
                    break;
                default:
                    v.setBackgroundColor(0xFFd6d7d7);
                    break;
            }
        }
    }

    public void onClickShowUnity(View v) {
        isUnityLoaded = true;
        isGameActivity = !(v.getId() == R.id.show_unity_button);
        disableShowUnityButtons();

        int id = v.getId();
        if (id == R.id.show_unity_button) {
            startUnityWithClass(getMainUnityActivityClass());
        } else if (id == R.id.show_unity_game_button) {
            startUnityWithClass(getMainUnityGameActivityClass());
        }
    }

    private void startUnityWithClass(Class klass) {
        Intent intent = new Intent(this, klass);
        intent.setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        startActivityForResult(intent, 1);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 1) {
            isUnityLoaded = false;
            enableShowUnityButtons();
            showToast("Unity finished.");
        }
    }

    public void unloadUnity(Boolean doShowToast) {
        if (isUnityLoaded) {
            Intent intent;
            if (isGameActivity)
                intent = new Intent(this, getMainUnityGameActivityClass());
            else
                intent = new Intent(this, getMainUnityActivityClass());
            intent.setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            intent.putExtra("doQuit", true);
            startActivity(intent);
            isUnityLoaded = false;
        } else if (doShowToast) {
            showToast("Show Unity First");
        }
    }

    public void onClickFinish(View v) {
        unloadUnity(true);
    }

    // ===== IPC bridge click handlers =====

    public void onClickBridgeRed(View v)    { sendColor("red"); }
    public void onClickBridgeBlue(View v)   { sendColor("blue"); }

    public void onClickBridgeReload(View v) {
        if (!ensureBridgeBound()) return;
        Bundle b = new Bundle();
        b.putString(UnityBridgeService.KEY_SCENE, "SampleScene");
        sendToBridge(UnityBridgeService.CMD_SHOW_SCENE, b);
    }

    private void sendColor(String color) {
        if (!ensureBridgeBound()) return;
        Bundle b = new Bundle();
        b.putString(UnityBridgeService.KEY_COLOR, color);
        sendToBridge(UnityBridgeService.CMD_CHANGE_COLOR, b);
    }

    private boolean ensureBridgeBound() {
        if (!mBridgeBound || mToBridge == null) {
            showToast("Bridge not bound yet — wait a moment");
            return false;
        }
        if (!mUnityReady) {
            // The service queues commands until Unity reports ready, so this is a UX hint,
            // not an error. Comment this out if your app prefers silent queuing.
            showToast("Unity not ready — command will be queued");
        }
        return true;
    }

    private void sendToBridge(int what, Bundle data) {
        if (mToBridge == null) return;
        Message m = Message.obtain(null, what);
        if (data != null) m.setData(data);
        m.replyTo = mFromBridge;
        try {
            mToBridge.send(m);
        } catch (RemoteException e) {
            showToast("Send failed: " + e.getMessage());
        }
    }

    private void updateBridgeStatus(String text) {
        if (mBridgeStatus != null) mBridgeStatus.setText(text);
    }

    // ===== existing helpers (unchanged) =====

    private void showToast(String message) {
        CharSequence text = message;
        int duration = Toast.LENGTH_SHORT;
        Toast toast = Toast.makeText(getApplicationContext(), text, duration);
        toast.show();
    }

    @Override
    public void onBackPressed() {
        finishAffinity();
    }

    private Class findClassUsingReflection(String className) {
        try {
            return Class.forName(className);
        } catch (final ClassNotFoundException e) {
            e.printStackTrace();
        }
        return null;
    }

    private Class getMainUnityActivityClass() {
        return findClassUsingReflection("com.unity.mynativeapp.MainUnityActivity");
    }

    private Class getMainUnityGameActivityClass() {
        return findClassUsingReflection("com.unity.mynativeapp.MainUnityGameActivity");
    }

    private void adjustButtons() {
        mShowUnityButton = findViewById(R.id.show_unity_button);
        mShowUnityGameButton = findViewById(R.id.show_unity_game_button);

        if (getMainUnityActivityClass() != null) {
            mShowUnityButton.setVisibility(View.VISIBLE);
            mActivityType = ActivityType.PLAYER_ACTIVITY;
        }

        if (getMainUnityGameActivityClass() != null) {
            mShowUnityGameButton.setVisibility(View.VISIBLE);
            mActivityType = ActivityType.PLAYER_GAME_ACTIVITY;
        }

        if (mShowUnityButton.getVisibility() == View.VISIBLE && mShowUnityGameButton.getVisibility() == View.VISIBLE) {
            mActivityType = ActivityType.BOTH;
        }
    }

    private void disableShowUnityButtons() {
        if (mActivityType != ActivityType.BOTH)
            return;

        mShowUnityButton.setEnabled(!isGameActivity);
        mShowUnityGameButton.setEnabled(isGameActivity);
    }

    private void enableShowUnityButtons() {
        if (mActivityType != ActivityType.BOTH)
            return;

        mShowUnityButton.setEnabled(true);
        mShowUnityGameButton.setEnabled(true);
    }
}
