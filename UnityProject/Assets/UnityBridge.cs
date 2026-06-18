using System.Collections;
using UnityEngine;
using UnityEngine.SceneManagement;

/// <summary>
/// Engine-side endpoint of the host ↔ Unity IPC bridge.
///
/// The native host (Android UnityBridgeService) addresses this
/// component by sending messages to a GameObject named "UnityBridge". The object is
/// created automatically before the first scene loads, marked DontDestroyOnLoad, and
/// signals readiness back to the host in Start(). Scene loads acknowledge themselves
/// after two end-of-frame waits, so the host only invokes follow-up APIs once a frame
/// has actually been presented.
/// </summary>
public class UnityBridge : MonoBehaviour
{
    const string GameObjectName = "UnityBridge";

#if UNITY_ANDROID && !UNITY_EDITOR
    const string AndroidBridgeClass = "com.unity.mynativeapp.UnityBridgeService";
#endif

    [RuntimeInitializeOnLoadMethod(RuntimeInitializeLoadType.BeforeSceneLoad)]
    static void Bootstrap()
    {
        Debug.Log("[UnityBridge] Bootstrap running");
        var go = new GameObject(GameObjectName);
        go.AddComponent<UnityBridge>();
        DontDestroyOnLoad(go);
    }

    void Start()
    {
        CallHost("onUnityReady");
    }

    // ===== Entry points invoked by the host via UnitySendMessage =====

    // Host service may have been recreated while the engine kept running. The service
    // sends Ping in its CMD_REGISTER handler when it has no remembered ready state;
    // we just re-emit onUnityReady so the new service instance catches up.
    public void Ping(string _)
    {
        CallHost("onUnityReady");
    }

    public void ShowScene(string sceneName)
    {
        StartCoroutine(LoadSceneAndAck(sceneName));
    }

    public void ChangeColor(string color)
    {
        var cube = GameObject.Find("Cube");
        if (cube == null)
        {
            Debug.LogWarning("[UnityBridge] No 'Cube' in active scene");
            return;
        }
        cube.SendMessage("ChangeColor", color, SendMessageOptions.DontRequireReceiver);
    }

    public void OnVehicleData(string json)
    {
        Debug.Log("[UnityBridge] Vehicle data received: " + json);
        // Your app routes JSON to the right scene controller here.
        // Demo: echo the payload back as an ack.
        CallHost("onApiResult", "{\"ok\":true}");
    }

    // ===== Scene load + render acknowledgement =====

    IEnumerator LoadSceneAndAck(string sceneName)
    {
        Debug.Log("[UnityBridge] Loading scene: " + sceneName);
        AsyncOperation op;
        try
        {
            op = SceneManager.LoadSceneAsync(sceneName);
        }
        catch (System.Exception e)
        {
            Debug.LogError("[UnityBridge] LoadSceneAsync threw for '" + sceneName + "': " + e.Message);
            yield break;
        }
        if (op == null)
        {
            Debug.LogError("[UnityBridge] Unknown scene: " + sceneName);
            yield break;
        }
        op.allowSceneActivation = true;
        while (!op.isDone) yield return null;

        // First WaitForEndOfFrame lets Start/Awake of new scene objects run; the second
        // covers the GPU swap so the host's "scene ready" reflects pixels on screen,
        // not just engine state.
        yield return new WaitForEndOfFrame();
        yield return new WaitForEndOfFrame();

        CallHost("onSceneReady", sceneName);
    }

    // ===== Java callback plumbing (Android).

    static void CallHost(string method, string arg = null)
    {
#if UNITY_ANDROID && !UNITY_EDITOR
        try
        {
            using (var cls = new AndroidJavaClass(AndroidBridgeClass))
            {
                if (arg == null) cls.CallStatic(method);
                else             cls.CallStatic(method, arg);
            }
        }
        catch (System.Exception e)
        {
            Debug.LogWarning("[UnityBridge] Host callback '" + method + "' failed: " + e.Message);
        }
#else
        Debug.Log("[UnityBridge] (no-op outside Android player) " + method + "(" + (arg ?? "") + ")");
#endif
    }
}
