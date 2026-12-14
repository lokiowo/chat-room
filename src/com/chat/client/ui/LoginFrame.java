package com.chat.client.ui;

import com.chat.client.core.ChatClient;
import com.chat.common.protocol.Envelope;
import com.chat.common.protocol.ErrorCode;
import com.chat.common.protocol.MsgType;
import com.google.gson.JsonObject;
import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.io.IOException;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

/**
 * 登录窗口。网络请求在后台线程，界面更新回到 EDT。
 */
public final class LoginFrame extends JFrame {

    private final JTextField usernameField = new JTextField();
    private final JPasswordField passwordField = new JPasswordField();
    private final JTextField nicknameField = new JTextField();
    private final JLabel statusLabel = new JLabel(" ");
    private final JButton loginButton = new JButton("登录");
    private final JButton registerButton = new JButton("注册");

    private ChatClient client;
    private String pendingUsername;
    private String pendingPassword;

    public LoginFrame() {
        super("实时聊天室 · 登录");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setSize(380, 260);
        setLocationRelativeTo(null);
        setLayout(new BorderLayout(0, 12));

        JPanel form = new JPanel(new GridLayout(3, 2, 8, 8));
        form.setBorder(BorderFactory.createEmptyBorder(24, 28, 0, 28));
        form.add(new JLabel("用户名"));
        form.add(usernameField);
        form.add(new JLabel("密码"));
        form.add(passwordField);
        form.add(new JLabel("昵称（注册用）"));
        form.add(nicknameField);
        add(form, BorderLayout.CENTER);

        JPanel south = new JPanel(new BorderLayout(0, 8));
        south.setBorder(BorderFactory.createEmptyBorder(0, 28, 20, 28));
        JPanel buttons = new JPanel(new GridLayout(1, 2, 8, 0));
        buttons.add(registerButton);
        buttons.add(loginButton);
        south.add(buttons, BorderLayout.CENTER);
        south.add(statusLabel, BorderLayout.SOUTH);
        add(south, BorderLayout.SOUTH);

        loginButton.addActionListener(e -> submit(MsgType.LOGIN));
        registerButton.addActionListener(e -> submit(MsgType.REGISTER));
        getRootPane().setDefaultButton(loginButton);
    }

    private void submit(String type) {
        String username = usernameField.getText().trim();
        String password = new String(passwordField.getPassword());
        if (username.isEmpty() || password.isEmpty()) {
            statusLabel.setText("用户名和密码不能为空");
            return;
        }
        pendingUsername = username;
        pendingPassword = password;

        JsonObject data = new JsonObject();
        data.addProperty("username", username);
        data.addProperty("password", password);
        if (MsgType.REGISTER.equals(type)) {
            data.addProperty("nickname", nicknameField.getText().trim());
        }

        setBusy(true);
        new Thread(() -> {
            try {
                if (client == null) {
                    client = new ChatClient();
                    client.start();
                }
                Envelope response = client.request(type, data);
                SwingUtilities.invokeLater(() -> handleResponse(response));
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    setBusy(false);
                    statusLabel.setText("连接失败：" + ex.getMessage());
                    closeClient();
                });
            }
        }, "auth-worker").start();
    }

    private void handleResponse(Envelope response) {
        setBusy(false);
        if (response.code == ErrorCode.OK && response.data != null && response.data.has("token")) {
            long userId = response.data.get("userId").getAsLong();
            String nickname = response.data.get("nickname").getAsString();
            client.setToken(response.data.get("token").getAsString());
            client.setCredentials(pendingUsername, pendingPassword);
            new MainFrame(client, userId, nickname).setVisible(true);
            dispose();
            return;
        }
        if (response.code == ErrorCode.OK) {
            statusLabel.setText(response.msg + "，请登录");
            return;
        }
        statusLabel.setText("[" + response.code + "] " + response.msg);
    }

    private void closeClient() {
        if (client != null) {
            try {
                client.close();
            } catch (IOException ignored) {
                // 已断开
            }
            client = null;
        }
    }

    private void setBusy(boolean busy) {
        loginButton.setEnabled(!busy);
        registerButton.setEnabled(!busy);
        usernameField.setEnabled(!busy);
        passwordField.setEnabled(!busy);
        nicknameField.setEnabled(!busy);
    }
}
