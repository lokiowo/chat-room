package com.chat.client.media;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Clip;
import javax.sound.sampled.LineEvent;

/**
 * 语音工具：16kHz、16bit、单声道 PCM 与 WAV 互转，以及本地播放。
 */
public final class VoiceClip {

    public static final AudioFormat FORMAT = new AudioFormat(16_000f, 16, 1, true, false);

    private VoiceClip() {
    }

    public static byte[] toWav(byte[] pcm) throws IOException {
        AudioInputStream stream = new AudioInputStream(
                new ByteArrayInputStream(pcm), FORMAT, pcm.length / FORMAT.getFrameSize());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        AudioSystem.write(stream, AudioFileFormat.Type.WAVE, out);
        return out.toByteArray();
    }

    /** 播放到结束自动释放 Clip，避免长会话累积音频句柄。 */
    public static void play(byte[] wav) throws Exception {
        try (AudioInputStream stream = AudioSystem.getAudioInputStream(new ByteArrayInputStream(wav))) {
            Clip clip = AudioSystem.getClip();
            clip.addLineListener(event -> {
                if (event.getType() == LineEvent.Type.STOP) {
                    clip.close();
                }
            });
            clip.open(stream);
            clip.start();
        }
    }

    public static int durationMs(byte[] wav) {
        // WAV 头 44 字节，PCM 每秒字节数固定
        int pcmBytes = Math.max(0, wav.length - 44);
        return pcmBytes * 1000 / (int) FORMAT.getSampleRate() / FORMAT.getFrameSize();
    }
}
