package com.chat.client.ui;

import com.chat.client.voice.CallSession;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.Timer;

/**
 * 通话窗口：计时、静音、挂断。窗口关闭等同于挂断。
 */
public final class CallDialog extends JDialog {

    private final CallSession session;
    private final Runnable onHangup;
    private final JLabel timerLabel = new JLabel("00:00");
    private final JButton muteButton = new JButton("静音");
    private final Timer ticker = new Timer(500, event -> tick());
    private final long startedAt = System.currentTimeMillis();

    private boolean closed;
    private boolean muted;

    public CallDialog(JFrame owner, String peerName, CallSession session, Runnable onHangup) {
        super(owner, "与 " + peerName + " 通话中", false);
        this.session = session;
        this.onHangup = onHangup;

        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setLayout(new BorderLayout(0, 10));

        JPanel center = new JPanel();
        center.setLayout(new BoxLayout(center, BoxLayout.Y_AXIS));
        center.setBorder(BorderFactory.createEmptyBorder(20, 24, 4, 24));
        JLabel peer = new JLabel("正在与 " + peerName + " 通话");
        peer.setAlignmentX(CENTER_ALIGNMENT);
        timerLabel.setFont(timerLabel.getFont().deriveFont(Font.BOLD, 26f));
        timerLabel.setAlignmentX(CENTER_ALIGNMENT);
        JLabel hint = new JLabel("仅局域网演示，挂断即释放端口");
        hint.setForeground(new Color(0x9AA0A6));
        hint.setFont(hint.getFont().deriveFont(11f));
        hint.setAlignmentX(CENTER_ALIGNMENT);
        center.add(peer);
        center.add(Box.createVerticalStrut(6));
        center.add(timerLabel);
        center.add(Box.createVerticalStrut(6));
        center.add(hint);
        add(center, BorderLayout.CENTER);

        JPanel south = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 0));
        south.setBorder(BorderFactory.createEmptyBorder(0, 0, 14, 0));
        muteButton.addActionListener(e -> {
            muted = !muted;
            session.setMuted(muted);
            muteButton.setText(muted ? "取消静音" : "静音");
        });
        JButton hangup = new JButton("挂断");
        hangup.addActionListener(e -> hangup());
        south.add(muteButton);
        south.add(hangup);
        add(south, BorderLayout.SOUTH);

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                hangup();
            }
        });

        setSize(320, 210);
        setResizable(false);
        setLocationRelativeTo(owner);
        ticker.start();
    }

    /** 对端挂断或超时时静默收起。 */
    public void terminate() {
        if (closed) {
            return;
        }
        closed = true;
        ticker.stop();
        session.close();
        dispose();
    }

    private void hangup() {
        if (closed) {
            return;
        }
        closed = true;
        ticker.stop();
        session.close();
        dispose();
        onHangup.run();
    }

    private void tick() {
        long seconds = (System.currentTimeMillis() - startedAt) / 1000;
        timerLabel.setText(String.format("%02d:%02d", seconds / 60, seconds % 60));
    }
}
