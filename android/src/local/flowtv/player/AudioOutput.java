package local.flowtv.player;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioProfile;

final class AudioOutput {
    private AudioOutput() {}

    static int channels(Context context) {
        AudioManager manager=context.getSystemService(AudioManager.class);
        AudioAttributes movie=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build();
        int limit=8;
        boolean routed=false;
        for (AudioDeviceInfo device : manager.getAudioDevicesForAttributes(movie)) {
            routed=true;
            int maximum=2;
            for (AudioProfile profile : device.getAudioProfiles()) {
                int format=profile.getFormat();
                if (format!=AudioFormat.ENCODING_PCM_16BIT && format!=AudioFormat.ENCODING_PCM_FLOAT) continue;
                int[] masks=profile.getChannelMasks();
                int[] counts=new int[masks.length];
                for (int i=0;i<masks.length;i++) counts[i]=Integer.bitCount(masks[i]);
                maximum=Math.max(maximum,Viewing.channels(counts));
            }
            limit=Math.min(limit,maximum);
        }
        return routed ? limit : 2;
    }
}
