package com.chat.client.ui;

import com.chat.client.media.VoiceClip;
import java.awt.BorderLayout;
import java.awt.Font;
import java.io.ByteArrayOutputStream;
import java.util.function.Consumer;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.TargetDataLine;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * 录音对话框：打开即录，最长 60 秒自动停止，发送时转成 WAV 字节。
 */
public final class VoiceDialog extends JDialog {

    /** wav 为完整 WAV 文件字节，durationMs 用于消息气泡展示。 */
    public record Result(byte[] wav, int durationMs) {
    }

    private static final int MAX_SECONDS = 60;
    private static final int BYTES_PER_SECOND = 16_000 * 2;

    private final Consumer<Result> onSend;
    private final ByteArrayOutputStream pcm = new ByteArrayOutputStream();
    private final JLabel timerLabel = new JLabel("00:00");
    private final JProgressBar level = new JProgressBar(0, MAX_SECONDS);
    private final JButton sendButton = new JButton("发送");
    private final Timer ticker = new Timer(100, e -> onTick());

    private TargetDataLine line;
    private volatile boolean recording;
    private long startedAt;

    private VoiceDialog(JFrame owner, Consumer<Result> onSend) {
        super(owner, "语音消息", true);
        this.onSend = onSend;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setLayout(new BorderLayout(0, 12));

        JPanel center = new JPanel();
        center.setLayout(new BoxLayout(center, BoxLayout.Y_AXIS));
        center.setBorder(BorderFactory.createEmptyBorder(22, 36, 8, 36));
        JLabel tip = new JLabel("正在录音…");
        tip.setAlignmentX(CENTER_ALIGNMENT);
        timerLabel.setFont(timerLabel.getFont().deriveFont(Font.BOLD, 28f));
        timerLabel.setAlignmentX(CENTER_ALIGNMENT);
        level.setValue(0);
        level.setAlignmentX(CENTER_ALIGNMENT);
        center.add(tip);
        center.add(timerLabel);
        center.add(javax.swing.Box.createVerticalStrut(8));
        center.add(level);
        add(center, BorderLayout.CENTER);

        JPanel south = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.CENTER, 10, 0));
        south.setBorder(BorderFactory.createEmptyBorder(0, 0, 18, 0));
        JButton cancel = new JButton("取消");
        cancel.addActionListener(e -> dispose());
        sendButton.setEnabled(false);
        sendButton.addActionListener(e -> finish());
        south.add(cancel);
        south.add(sendButton);
        add(south, BorderLayout.SOUTH);

        setSize(320, 210);
        setLocationRelativeTo(owner);
        setResizable(false);
    }

    /** 麦克风不可用时只提示一次，不留下空窗口。 */
    public static void open(JFrame owner, Consumer<Result> onSend) {
        VoiceDialog dialog = new VoiceDialog(owner, onSend);
        if (!dialog.startCapture()) {
            JOptionPane.showMessageDialog(owner, "无法访问麦克风，请检查设备是否被占用",
                    "语音消息", JOptionPane.WARNING_MESSAGE);
            dialog.dispose();
            return;
        }
        dialog.setVisible(true);
    }

    private boolean startCapture() {
        try {
            AudioFormat format = VoiceClip.FORMAT;
            DataLine.Info info = new DataLine.Info(TargetDataLine.class, format);
            if (!AudioSystem.isLineSupported(info)) {
                return false;
            }
            line = (TargetDataLine) AudioSystem.getLine(info);
            line.open(format);
            line.start();
        } catch (Exception e) {
            return false;
        }
        recording = true;
        startedAt = System.currentTimeMillis();
        Thread capture = new Thread(() -> {
            byte[] buffer = new byte[3200];
            while (recording) {
                int read = line.read(buffer, 0, buffer.length);
                if (read > 0) {
                    pcm.write(buffer, 0, read);
                }
            }
        }, "voice-capture");
        capture.setDaemon(true);
        capture.start();
        ticker.start();
        return true;
    }

    private void onTick() {
        long elapsed = System.currentTimeMillis() - startedAt;
        int seconds = (int) Math.min(MAX_SECONDS, elapsed / 1000);
        timerLabel.setText(String.format("%02d:%02d", seconds / 60, seconds % 60));
        int progress = (int) Math.min(MAX_SECONDS, elapsed / 1000);
        level.setValue(progress);
        sendButton.setEnabled(pcm.size() > 0);
        if (elapsed >= MAX_SECONDS * 1000L) {
            stopCapture();
            timerLabel.setText("01:00");
            sendButton.setEnabled(pcm.size() > 0);
        }
    }

    private void finish() {
        stopCapture();
        byte[] raw = pcm.toByteArray();
        if (raw.length == 0) {
            dispose();
            return;
        }
        try {
            Result result = new Result(VoiceClip.toWav(raw), raw.length * 1000 / BYTES_PER_SECOND);
            dispose();
            SwingUtilities.invokeLater(() -> onSend.accept(result));
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "生成语音失败：" + e.getMessage(),
                    "语音消息", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void stopCapture() {
        if (!recording) {
            return;
        }
        recording = false;
        ticker.stop();
        try {
            line.stop();
            line.close();
        } catch (Exception ignored) {
            // 设备已关闭
        }
    }

    @Override
    public void dispose() {
        stopCapture();
        super.dispose();
    }
}
