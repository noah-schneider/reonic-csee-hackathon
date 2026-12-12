package de.reonic.visits;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.media.*;
import android.media.audiofx.AcousticEchoCanceler;
import android.os.*;
import java.util.concurrent.*;
import okhttp3.*;
import okio.ByteString;
import org.json.*;

/** One microphone foreground service owns both directions, including over Maps and screen lock. */
public final class VoiceService extends Service {
    private static final String CHANNEL = "site-visit-talk";
    private static final int RATE=24000;
    private static final OkHttpClient CLIENT=new OkHttpClient.Builder().pingInterval(10,TimeUnit.SECONDS).build();
    private static final Handler UI=new Handler(Looper.getMainLooper());
    private static volatile String state="idle";
    private static volatile double level, outputLevel;
    private static JSONArray events=new JSONArray();
    private static VoiceService active;
    private volatile WebSocket socket;
    private AudioRecord mic;
    private AudioTrack output;
    private AcousticEchoCanceler echo;
    private AudioManager manager;
    private AudioFocusRequest focus;
    private PowerManager.WakeLock wake;
    private final ExecutorService audio=Executors.newSingleThreadExecutor();
    private final BlockingQueue<byte[]> playback=new ArrayBlockingQueue<>(20);
    private Thread player;

    static synchronized void connecting(){
        events=new JSONArray();
        level=outputLevel=0;
        state="connecting";
    }
    static synchronized String snapshot(){
        try{
            String result=new JSONObject().put("events",events).put("state",state).put("level",level).put("output",outputLevel).toString();
            events=new JSONArray();
            level*=0.6;
            outputLevel*=0.65;
            return result;
        }catch(JSONException e){return "{}";}
    }
    private static synchronized void emit(JSONObject e) {
        if(events.length()>=128) events.remove(0);
        events.put(e);
    }
    static void error(String text){
        try{emit(new JSONObject().put("type","error").put("text",text));}catch(JSONException ignored){}
        state="error";
    }
    static void toggle(){
        if(active==null||active.socket==null)return;
        boolean mute=state.equals("listening");
        state=mute?"muted":"listening";
        active.socket.send("{\"type\":\"mute\",\"muted\":"+mute+"}");
    }

    private Notification notification(){
        var notifications=getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL,"Voice assistant",NotificationManager.IMPORTANCE_LOW));
        Intent stop=new Intent(this,VoiceService.class).setAction("end");
        var end=PendingIntent.getService(this,1,stop,PendingIntent.FLAG_IMMUTABLE);
        var open=PendingIntent.getActivity(this,2,new Intent(this,VisitsActivity.class),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Site visit assistant").setContentText("Voice conversation in progress")
                .setContentIntent(open).setOngoing(true)
                .addAction(new Notification.Action.Builder(null,"End",end).build()).build();
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(intent==null || "end".equals(intent.getAction())){ stopSelf();return START_NOT_STICKY; }
        startForeground(23,notification());
        if(socket!=null)return START_NOT_STICKY;
        active=this;
        wake=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"visits:voice");
        wake.acquire(16*60*1000L);
        String start=intent.getStringExtra("start");
        socket=CLIENT.newWebSocket(new Request.Builder().url(BuildConfig.VOICE_URL).build(),new WebSocketListener(){
            @Override public void onOpen(WebSocket ws,Response response){ws.send(start);}
            @Override public void onMessage(WebSocket ws,String data){
                UI.post(()->{
                    if(ws!=socket)return;
                    try{
                        var event=new JSONObject(data);
                        switch(event.getString("type")){
                            case "ready" -> startAudio();
                            case "directions" -> VisitsActivity.directions(VoiceService.this,event.getString("address"));
                            case "end" -> finish(null);
                            case "error" -> finish(event.optString("text"));
                            default -> emit(event);
                        }
                    }catch(JSONException|RuntimeException e){finish("Check your microphone and connection.");}
                });
            }
            @Override public void onMessage(WebSocket ws,ByteString data){
                if(ws==socket) playback.offer(data.toByteArray());
            }
            @Override public void onClosing(WebSocket ws,int status,String reason){ws.close(1000,"end");}
            @Override public void onClosed(WebSocket ws,int status,String reason){lost(ws);}
            @Override public void onFailure(WebSocket ws,Throwable e,Response response){lost(ws);}
        });
        return START_NOT_STICKY;
    }
    private void lost(WebSocket ws){
        UI.post(()->{if(ws==socket)finish("Disconnected. Restart to check saved answers.");});
    }
    private void finish(String reason){
        if(reason!=null)error(reason);
        else state="ended";
        if(socket!=null)socket.close(1000,"end");
        socket=null;
        stopSelf();
    }
    private static double measure(byte[] data,int n){
        double power=0;
        for(int i=1;i<n;i+=2){
            int x=(data[i]<<8)|(data[i-1]&255);
            power+=x*x;
        }
        return Math.min(1,Math.sqrt(power*2/n)/4000);
    }
    private void startAudio(){
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            finish("Microphone permission is required.");return;
        }
        manager=getSystemService(AudioManager.class);
        var attrs=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs).setOnAudioFocusChangeListener(change->{
                    if(change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK && output!=null)output.setVolume(0.15f);
                    else if(change==AudioManager.AUDIOFOCUS_GAIN && output!=null)output.setVolume(1);
                    else if(change<0)finish("Call interrupted. Restart when ready.");
                }).build();
        if(manager.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED){finish("Audio is in use.");return;}
        manager.setMode(AudioManager.MODE_IN_COMMUNICATION);
        if(Build.VERSION.SDK_INT>=31){
            for(var d:manager.getAvailableCommunicationDevices()){
                if(d.getType()==AudioDeviceInfo.TYPE_BLUETOOTH_SCO || d.getType()==AudioDeviceInfo.TYPE_BLE_HEADSET){
                    manager.setCommunicationDevice(d);break;
                }
            }
        }
        int encoding=AudioFormat.ENCODING_PCM_16BIT;
        mic=new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,RATE,AudioFormat.CHANNEL_IN_MONO,
                encoding,Math.max(7680,AudioRecord.getMinBufferSize(RATE,AudioFormat.CHANNEL_IN_MONO,encoding)));
        if(AcousticEchoCanceler.isAvailable()){
            echo=AcousticEchoCanceler.create(mic.getAudioSessionId());
            if(echo!=null)echo.setEnabled(true);
        }
        output=new AudioTrack.Builder().setAudioAttributes(attrs)
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE).setEncoding(encoding)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(5760,AudioTrack.getMinBufferSize(RATE,AudioFormat.CHANNEL_OUT_MONO,encoding)))
                .setTransferMode(AudioTrack.MODE_STREAM).build();
        mic.startRecording();
        output.play();
        state="listening";
        var ws=socket;
        player=new Thread(()->{
            try{
                while(ws==socket){
                    byte[] data=playback.take();
                    outputLevel=Math.max(outputLevel,measure(data,data.length));
                    if(output.write(data,0,data.length)<0)break;
                }
            }catch(InterruptedException ignored){Thread.currentThread().interrupt();}
        },"voice-speaker");
        player.start();
        audio.execute(()->{
            byte[] data=new byte[1920];
            while(ws==socket){
                int n=mic.read(data,0,data.length);
                if(n<=0||ws.queueSize()>48000)break;
                if(state.equals("muted"))java.util.Arrays.fill(data,(byte)0);
                else level=Math.max(level,measure(data,n));
                if(!ws.send(ByteString.of(data,0,n)))break;
            }
            lost(ws);
        });
    }

    @Override public void onDestroy(){
        if(socket!=null)socket.close(1000,"end");
        socket=null;
        active=null;
        if(!state.equals("error"))state="ended";
        if(mic!=null&&mic.getRecordingState()==AudioRecord.RECORDSTATE_RECORDING)mic.stop();
        if(player!=null)player.interrupt();
        if(output!=null&&output.getState()==AudioTrack.STATE_INITIALIZED)output.pause();
        audio.execute(()->{
            if(echo!=null)echo.release();
            if(mic!=null)mic.release();
            if(output!=null)output.release();
        });
        audio.shutdown();
        if(manager!=null){
            if(Build.VERSION.SDK_INT>=31)manager.clearCommunicationDevice();
            manager.setMode(AudioManager.MODE_NORMAL);
            manager.abandonAudioFocusRequest(focus);
        }
        if(wake!=null && wake.isHeld())wake.release();
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent){return null;}
}
