package de.reonic.visits;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.view.WindowInsets;
import android.webkit.*;
import androidx.core.content.FileProvider;
import androidx.webkit.WebViewAssetLoader;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;

public final class VisitsActivity extends Activity {
    private static final String ORIGIN = "https://appassets.androidplatform.net";
    private WebView web;
    private String pendingCall;
    private PermissionRequest recording;
    private ValueCallback<Uri[]> files;
    private File cameraFile;
    private static final int MIC = 11, FILE = 12;

    @Override public void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        web = new WebView(this);
        web.setOnApplyWindowInsetsListener((view,insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left,bars.top,bars.right,bars.bottom);
            }
            return insets;
        });
        setContentView(web);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        var assets = new WebViewAssetLoader.Builder()
                .addPathHandler("/app/", new WebViewAssetLoader.AssetsPathHandler(this)).build();
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                var response = assets.shouldInterceptRequest(request.getUrl());
                if (response != null && request.getUrl().getPath().endsWith(".wasm"))
                    response.setMimeType("application/wasm");
                return response;
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !request.getUrl().toString().startsWith(ORIGIN+"/app/");
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onPermissionRequest(PermissionRequest request) {
                if (!request.getOrigin().toString().startsWith(ORIGIN+"/") ||
                    !Arrays.asList(request.getResources()).contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) {
                    request.deny();
                    return;
                }
                recording = request;
                requestMic();
            }
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> result, FileChooserParams params) {
                if (files!=null) files.onReceiveValue(null);
                files=result;
                if (params.isCaptureEnabled() && Arrays.asList(params.getAcceptTypes()).contains("image/*")) {
                    openCamera();
                    return true;
                }
                try { startActivityForResult(params.createIntent(),FILE); }
                catch(ActivityNotFoundException e) { files=null; result.onReceiveValue(null); }
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(),"ReonicVoice");
        web.loadUrl(ORIGIN+"/app/index.html");
    }

    public static final class CameraFiles extends FileProvider {}

    private void openCamera() {
        try {
            File folder = new File(getCacheDir(), "camera");
            if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Camera storage unavailable");
            cameraFile = new File(folder, "capture.jpg");
            if (cameraFile.exists() && !cameraFile.delete()) throw new IOException("Camera storage unavailable");
            Uri output = FileProvider.getUriForFile(this, getPackageName() + ".camera", cameraFile);
            Intent capture = new Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                    .putExtra(MediaStore.EXTRA_OUTPUT, output)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            capture.setClipData(ClipData.newRawUri("Visit photo", output));
            startActivityForResult(capture, FILE);
        } catch (ActivityNotFoundException | IOException e) {
            cameraFile = null;
            files.onReceiveValue(null);
            files = null;
            android.widget.Toast.makeText(this, "Camera unavailable. Use Photo library.", android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (request==FILE && files!=null) {
            if (cameraFile != null) {
                Uri saved = result == RESULT_OK && cameraFile.length() > 0
                        ? FileProvider.getUriForFile(this, getPackageName() + ".camera", cameraFile)
                        : null;
                cameraFile = null;
                files.onReceiveValue(saved == null ? null : new Uri[]{saved});
            } else {
                files.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result,data));
            }
            files=null;
        }
    }
    private void requestMic() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED) grant(true);
        else requestPermissions(Build.VERSION.SDK_INT>=33 ?
            new String[]{Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS} :
            new String[]{Manifest.permission.RECORD_AUDIO},MIC);
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results){
        super.onRequestPermissionsResult(code,permissions,results);
        if(code==MIC) grant(results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED);
    }
    private void grant(boolean enabled){
        if(recording!=null){
            if(enabled) recording.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
            else recording.deny();
            recording=null;
        } else if(pendingCall!=null){
            if(enabled) startForegroundService(new Intent(this,VoiceService.class).putExtra("start",pendingCall));
            else VoiceService.error("Allow microphone access to talk.");
            pendingCall=null;
        }
    }

    static void directions(Context context,String address) {
        try {
            context.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("geo:0,0?q="+Uri.encode(address)))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch(ActivityNotFoundException e) {
            android.widget.Toast.makeText(context,"No maps app available",android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    final class Bridge {
        @JavascriptInterface public String snapshot(){ return VoiceService.snapshot(); }
        @JavascriptInterface public void action(String command,String data) {
            runOnUiThread(() -> {
                switch(command){
                    case "directions" -> directions(VisitsActivity.this,data);
                    case "start" -> {
                        VoiceService.connecting();
                        pendingCall=data;
                        requestMic();
                    }
                    case "stop" -> {
                        pendingCall=null;
                        stopService(new Intent(VisitsActivity.this,VoiceService.class));
                    }
                    case "mute" -> VoiceService.toggle();
                }
            });
        }
    }
    @Override protected void onDestroy() {
        web.destroy();
        if(isFinishing()) stopService(new Intent(this,VoiceService.class));
        super.onDestroy();
    }
}
